package server

import base.*

/** The simple settings as a list (GET /api/settings): what each is called, what it may be, what it is now and where a change goes.
 *
 * For clients: they draw what is listed, so a new setting shows in a client that was made before it. What a page of Settings needs beyond that
 * (the folders, the backups, a device test) is a screen of the client's own, on the page of the same id. The names and texts are in settingslist.json;
 * here is only what changes: the values, and why one cannot be changed now. The web page has its own (static/js/settings.js).
 *
 * kind: switch (true, false), choice (one of `choices`), range (a slider: min, max, step), number (typed), time ("HH:MM").
 * says: how a number is said: for that very number, else "+" or "-" by its sign, "{}" being the number without it.
 * large: of use in a large window only (the meters). off: why it cannot be changed now, "" when it can.
 * Not listed: the switch for podcasts (/api/settings/podcasts), which would do nothing in a client that has none. One that has them asks for it itself.
 * A change is a POST to `path` with `with` and {field: the value}; then the list is asked again. A choice with `ask` is confirmed first. */
object settingslist {
    val PAGES = json.loads((Path(__file__).parent / "settingslist.json").readText(encoding = "utf-8")) as List<Dict>
    val EMPTY = dictOf("help" to "", "words" to "", "choices" to mutableListOf<Any?>(), "min" to 0, "max" to 0, "step" to 0, "says" to dictOf(), "large" to false, "off" to "", "with" to dictOf())
    val NOT_ADMIN = "Only an admin can change this."
    val NOT_HOME = "Can only be changed from your home network."
    val VOLUME_OFF: Map<Any?, String> = mapOf(
        "none" to "This device has no volume to change from here: use the amplifier it plays through.",
        "off" to "Volume is turned off in this device's own settings.",
        "refused" to "This device did not take a volume change. It may be turned off in its own settings.",
    )
    val LEVELLING_OFF: Map<Any?, String> = mapOf("volume" to "Needs a volume that can be changed from here.")
    val NO_DB = "Not available: this device does not tell its volume in dB."

    /** A device's values, and what is off. Without a value, a setting is not listed. */
    fun _device(r: Dict): Pair<Dict, Dict> {
        val can = (r["capabilities"] or { dictOf() }) as Dict; val meters = r.dict("meters")
        val values = dictOf(
            "max_volume" to r["max_volume"],
            "levelling" to r["levelling"],
            "meter_delay" to meters["delay_ms"],
            "meter_sensitivity" to meters["sensitivity"],
            "meter_power" to meters["power_w"],
        )
        if (truthy(r["power"])) {
            values["idle_sleep"] = r["idle_sleep"]
        }
        val volume = can.get("volume", "" as Any?); val levelling = can.get("levelling", "" as Any?)
        return Pair(values, dictOf("max_volume" to (VOLUME_OFF[volume] ?: ""), "levelling" to (if (truthy(levelling)) LEVELLING_OFF[levelling] ?: NO_DB else "")))
    }

    /** The server's values, what is off, and the questions before a choice: {id: {value: question}}. */
    fun _own(queueMode: String): Triple<Dict, Dict, Dict> {
        val b = backup.settings(); val u = updates.public(); val h = history.usage()
        val values = dictOf(
            "queue_mode" to queueMode,
            "scan_check" to scanner.checkMinutes(),
            "history_limit" to h["limit_mb"],
            "backup_daily" to b["local_on"],
            "backup_time" to b["time"],
            "backup_keep" to b["keep"],
            "backup_library" to b["include_library"],
            "update_check" to (if (truthy(u.dict("check")["on"])) !truthy(u.dict("check")["offline"]) else u.dict("check")["on"]),
        )
        val small = streamed.public()
        values["small_stream"] = small["on"]
        val off = dictOf("small_stream" to small["off"])
        if (truthy(u.dict("check")["locked"])) {
            off["update_check"] = "Turned off for this server (UPDATE_CHECK=0)."
        } else if (truthy(u.dict("check")["offline"])) {
            off["update_check"] = config.staysOffline("To look for new versions")
        }
        if (truthy(u["self_update"]) && truthy(u["release"])) {
            val night = autoupdate.settings()
            values["update_auto"] = if (truthy(night["on"])) autoupdate.available() else night["on"]
            if (truthy(values["update_auto"])) {
                values["update_time"] = night["time"]
            } else if (!autoupdate.available()) {
                off["update_auto"] = "Needs “Tell me about new versions”."
            }
        }
        val gone = history.LIMITS_MB.filter { mb -> mb != 0 }.associate { mb -> mb to h.long("listens") - long(truediv(mb * 1e6, history.ROW_BYTES)) }
        val ask = dictOf("history_limit" to gone.filter { (_, n) -> n > 0 }.map { (mb, n) -> mb to "This removes your ${f(n, ",")} oldest listens." }.toMap())
        return Triple(values, off, ask)
    }

    fun _filled(settings: List<Dict>, values: Dict, off: Dict, ask: Dict, extra: Dict, atHome: Boolean, admin: Boolean): List<Dict> {
        val out: MutableList<Dict> = mutableListOf()
        for (s in settings) {
            if (s["id"] !in values) {
                continue
            }
            val questions = (ask[s["id"]] ?: mapOf<Any?, Any?>()) as Map<Any?, Any?>
            val choices = (s.get("choices", listOf<Any?>()) as List<Dict>).map { c -> dictOf("help" to "", "ask" to (questions.entries.firstOrNull { eq(it.key, c["value"]) }?.value ?: ""), *c.pairs) }
            val why = if (!admin) NOT_ADMIN else if (truthy(s["home"]) && !atHome) NOT_HOME else off.get(s["id"] as String, "" as Any?)
            out.add(dictOf(*EMPTY.pairs, *s.filter { (k, v) -> k != "home" }.associate { (k, v) -> k to v }.toMutableMap().pairs, "choices" to choices, "value" to values[s["id"]], "off" to why, "with" to extra))
        }
        return out
    }

    /** `devices`: as /api/renderers lists them. */
    fun answer(devices: List<Dict>, queueMode: String, atHome: Boolean, admin: Boolean = true): Dict {
        val (values, off, ask) = _own(queueMode)
        val pages = mutableListOf<Dict>()
        for (page in PAGES) {
            val groups = mutableListOf<Dict>()
            for (g in page.list<Dict>("groups")) {
                if (g["each"] == "device") {
                    for (r in devices) {
                        val (its, itsOff) = _device(r)
                        val about = listOf(r["manufacturer"], r["model"]).filter { x -> truthy(x) }.joinToString(" ")
                        groups.add(
                            dictOf(
                                "name" to r["name"],
                                "about" to about,
                                "device" to r["udn"],
                                "settings" to _filled(g.list<Dict>("settings"), its, itsOff, dictOf(), dictOf("udn" to r["udn"]), atHome, admin),
                            ),
                        )
                    }
                } else {
                    groups.add(dictOf("name" to "", "about" to "", "device" to "", "settings" to _filled(g.list<Dict>("settings"), values, off, ask, dictOf(), atHome, admin)))
                }
            }
            pages.add(dictOf("id" to page["id"], "name" to page["name"], "groups" to groups))
        }
        return dictOf("at_home" to atHome, "pages" to pages)
    }
}
