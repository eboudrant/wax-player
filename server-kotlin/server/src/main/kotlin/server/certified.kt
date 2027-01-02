package server

import base.*
import server.upnp.*
import server.upnp.device.Device

/**
 * wax-player: certified models
 * server/devices.json comes with each version: the models whose device test reports were read and accepted on GitHub, a copy of devices.json
 * in eboudrant/wax-player-certified (docs/device-certification.md, tools/device_list.py brings it). Nothing is asked of GitHub from here, and
 * the list only says what to expect: what a device can do is found out from the device itself (server/capabilities.py). */
object certified {
    var LIST = Path(__file__).withName("devices.json")
    val STATUS = listOf("certified", "limits")
    val FIELDS = listOf("key", "maker", "model", "status", "people", "firmware", "not_ok")

    /** What is wrong with a list; [] when it is good. For the tests and for tools/device_list.py. */
    fun problems(listed: Any?): List<String> {
        if (listed !is Map<*, *> || listed["devices"] !is List<*>) {
            return listOf("not {\"devices\": [...]}")
        }
        val out = mutableListOf<String>(); val seen = mutableSetOf<Any?>()
        for (d in listed["devices"] as List<*>) {
            if (d !is Map<*, *> || d.keys != FIELDS.toSet()) {
                out.add("not the fields of a device: ${s(d)}")
                continue
            }
            val texts = listOf(d["maker"], d["model"]) + d["firmware"] as List<*>
            if (!texts.all { t -> (t is String) && truthy(devicereport.WORDS.fullmatch(t)) }) {
                out.add("${s(d["key"])}: not plain words")
            // a key can end with a model number (devicereport.SPLIT)
            } else if (!"${s(d["key"])}/".startsWith("${devicereport.key(d["maker"] as String, d["model"] as String)}/")) {
                out.add("${s(d["key"])}: not the key of ${s(d["maker"])} ${s(d["model"])}")
            }
            if (d["status"] !in STATUS || d["people"] !is Int || (d["people"] as Int) < 1) {
                out.add("${s(d["key"])}: status or people")
            }
            if ((d["not_ok"] as? Map<*, *> ?: throw AttributeError("no attribute 'items'")).any { (s, v) -> s !in devicetest.STEPS || v !in devicetest.VALUES }) {
                out.add("${s(d["key"])}: steps")
            }
            if (d["key"] in seen) {
                out.add("${s(d["key"])}: twice")
            }
            seen.add(d["key"])
        }
        return out
    }

    var _models = Cached0<Map<Any?, Dict>>(1) {  // a test puts its own in its place
        try {
            ((json.loads(LIST.readText(encoding = "utf-8")) as Dict).getValue("devices") as List<*>).associate { d -> (d as Dict).getValue("key") to (d as Dict) }
        } catch (e: Exception) { if (e !is OSError && e !is ValueError && e !is KeyError && e !is TypeError) throw e
            print("  the list of certified devices could not be read: ${s(e)}", flush = true)
            mapOf<Any?, Dict>()
        }
    }

    /** The model's certificate, for the page. None: not certified (yet), or a browser. */
    fun of(dev: Device): Dict? {
        if (dev.udn.startsWith("browser:")) {
            return null
        }
        val (maker, model) = listOf(dev.manufacturer, dev.model).map { t -> devicereport.words(t, dev.name) }
        val d = _models().get(devicereport.key(maker, model, devicereport.words(dev.modelNumber)))
        if (d.isNullOrEmpty()) {
            return null
        }
        return dictOf(*
            listOf("status", "people", "firmware", "not_ok").associateWith { k -> d.getValue(k) }.pairs,
            "url" to "https://github.com/${devicereport.REPO}",  // its table, with the reports
        )
    }

    /** Whether to offer the test for this device in the picker: not certified, not tested here, and the offer not closed. */
    fun ask(dev: Device): Boolean {
        if (dev.udn.startsWith("browser:") || !of(dev).isNullOrEmpty() || !devicetest.last(dev.udn).isNullOrEmpty()) {
            return false
        }
        val closed = renderers.loadSettings()["devicetest_closed"]
        return !((closed is List<*>) && dev.udn in closed)
    }

    fun closeAsk(udn: String) {
        var closed = renderers.loadSettings()["devicetest_closed"] as? List<Any?> ?: listOf()
        if (udn !in closed) {
            renderers.saveSettings("devicetest_closed" to (closed + listOf(udn)))
        }
    }
}
