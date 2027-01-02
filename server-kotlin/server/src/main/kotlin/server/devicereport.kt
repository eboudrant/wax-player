package server

import base.*

/**
 * wax-player: a device test's report, for GitHub
 * The app has no GitHub login. The page opens a form there, filled in (tools/certified-repo/, the files of REPO), and the person sends it.
 * On GitHub, tools/device_reports.py checks it with the same `check`, and files it once the owner accepted it.
 *
 * A report holds what FIELDS says and nothing else: the maker, the model, versions and how each step went. Never the device's name, an
 * address, a UDN, a serial number, nor anything of the library. The words in it come from a device or from anybody who edits the form: only
 * letters, digits and a few signs pass, so nothing in a report is a link, a mention or a command. */
object devicereport {
    var VERSION = 1
    val REPO = "eboudrant/wax-player-certified"
    val FORM = "https://github.com/$REPO/issues/new"
    val WORDS = re.compile("""[\w .,+&'()/-]{0,60}""")  // no : @ # < > ` [ ], so no address, mention, tag or code
    val FIELDS = listOf("report", "test", "app", "maker", "model", "number", "firmware", "verdict", "steps", "formats", "counts")
    val FORMATS = listOf("flac", "mp3", "wav", "aiff")
    val MAX_BYTES = 4000
    var SPLIT: MutableSet<String> = mutableSetOf()  // keys of names that several products share: their model number is part of the name

    val _PERSONAL = re.compile(
        """(?i)uuid:\S*|\b[0-9a-f]{8}-[0-9a-f-]{20,}\b|\b(?:[0-9a-f]{2}[:-]){5}[0-9a-f]{2}\b|\brincon_\w+|\b[0-9a-f]{12,}\b|\b\d{1,3}(?:\.\d{1,3}){3}\b""",
    )

    class ReportError(words: String = "") : ValueError(words)

    /** A name as it may go in a report: no address or id, not the device's own name in brackets ("Kodi (Living room)"), plain signs. */
    fun words(value: Any?, deviceName: String = ""): String {
        var text = unicodedata.normalize("NFC", str(value or { "" }))
        text = _PERSONAL.sub("", text)
        if (deviceName.isNotEmpty()) {
            text = re.sub("""\s*(?:\(\s*${re.escape(deviceName)}\s*\)|[-:]\s*${re.escape(deviceName)}\s*$)""", "", text)
        }
        text = re.sub("""[^\w .,+&'()/-]""", " ", text)
        return re.sub("""\(\s*\)""", "", re.sub("""\s+""", " ", text)).strip(" -/,").cut(0, 60).strip()
    }

    /** One model, one key: without case, accents, spaces or signs. Firmware is never part of it. */
    fun key(maker: String, model: String, number: String = ""): String {
        fun plain(text: String): String {
            var text = text
            text = unicodedata.normalize("NFKD", text).casefold()
            return "-".join(re.findall("""[^\W_]+""", text.filter { c -> unicodedata.combining(c.toString()) == 0 }))
        }

        val k = "${s(plain(maker))}/${s(plain(model))}"
        return if (k in SPLIT && number.isNotEmpty()) "$k/${s(plain(number))}" else k
    }

    /** The report of a test (devicetest.last). `firmware`: typed by the person when the device does not say it. */
    fun make(tested: Dict, firmware: String = "", deviceName: String = ""): Dict {
        return check(
            dictOf(
                "report" to VERSION,
                "test" to tested["test"],
                "app" to words(tested["app"]),
                "maker" to words(tested["maker"], deviceName),
                "model" to words(tested["model"], deviceName),
                "number" to words(tested["number"]),
                "firmware" to words(tested["firmware"] or { firmware }),
                "verdict" to tested["verdict"],
                "steps" to tested["steps"],
                "formats" to tested["formats"],
                "counts" to tested["counts"],
            ),
        )
    }

    /** The report, if it is one: known fields and known values only. ReportError otherwise. */
    fun check(report: Any?): Dict {
        if (report !is Map<*, *> || report.keys != FIELDS.toSet()) {
            throw ReportError("not the fields of a report")
        }
        val test = report["test"]
        if (!eq(report["report"], VERSION) || (test !is Int && test !is Long) || !(long(test) in 1..99)) {
            throw ReportError("another version of the report")
        }
        for (name in listOf("app", "maker", "model", "number", "firmware")) {
            val v = report[name]
            if (v !is String || WORDS.fullmatch(v) == null || v != v.strip()) {
                throw ReportError("$name: not plain words")
            }
        }
        val maker = report["maker"] as String; val model = report["model"] as String
        if ("/" in listOf(key(maker, model).cut(0, 1), key(maker, model).cut(-1))) {
            throw ReportError("no maker or no model")
        }
        val steps = report["steps"]; val formats = report["formats"]
        if (steps !is Map<*, *> || steps.keys != devicetest.STEPS.toSet() || steps.values.any { v -> v !in devicetest.VALUES }) {
            throw ReportError("not the steps of the test")
        }
        if (formats !is List<*> || formats.any { f -> f !in FORMATS } || formats.toSet().size != formats.size) {
            throw ReportError("not a list of formats")
        }
        if (report["counts"] !in listOf("seconds", "fractions")) {
            throw ReportError("counts: not a known value")
        }
        if (report["verdict"] != devicetest.verdict(steps, dictOf("formats" to formats))) {
            throw ReportError("the verdict does not follow from the steps")
        }
        return FIELDS.associate { name -> name to report[name] }.toMutableMap()
    }

    /** As sent: one line for each field and for each step, so a person can read it. */
    fun text(report: Dict): String {
        fun of(value: Any?, indent: String): String {
            fun lines(values: Map<*, *>, indent: String): String {
                return values.entries.map { (k, v) -> "$indent${json.dumps(k)}: ${s(of(v, indent))}" }.joinToString(",\n")
            }

            return if (value is Map<*, *>) "{\n${s(lines(value, indent + "  "))}\n$indent}" else json.dumps(value, ensureAscii = false)
        }

        return of(FIELDS.associate { k -> k to report[k] }.toMutableMap(), "")
    }

    fun title(report: Dict): String {
        return "Device report: ${s(report["maker"])} ${s(report["model"])}"
    }

    /** GitHub's form, filled in. It says "414" to a link that is too long, without a number: this one is under 2 KB. */
    fun link(report: Dict): String {
        val q = dictOf("template" to "device-report.yml", "title" to title(report), "report" to text(report))
        return "${s(FORM)}?${urllib.parse.urlencode(q)}"
    }

    /** The report in an issue made with the form. ReportError when there is none. */
    fun read(body: String?): Dict {
        val m = re.search("""^### Report\s+```(?:json)?\s*\n(.*?)\n```""", (body or { "" }).replace("\r\n", "\n"), re.DOTALL or re.MULTILINE)
        if (m == null || len(m[1]!!.encode()) > MAX_BYTES) {
            throw ReportError("no report in it")
        }
        val found: Any?
        try {
            found = json.loads(m[1]!!)
        } catch (e: Throwable) { if (e !is ValueError && e !is RuntimeError && e !is StackOverflowError) throw e  // RecursionError: base says it as a RuntimeError
            throw ReportError("the report is not JSON")
        }
        return check(found)
    }

    /** What the page shows before anything is sent. */
    fun forPage(udn: String, firmware: String = ""): Dict {
        val tested = devicetest.last(udn)
        if (tested.isNullOrEmpty()) {
            throw ReportError("test the device first")
        }
        val dev = renderers.get(udn)
        val name = if (dev != null) dev.name else ""
        val report = make(tested, firmware, name)
        return dictOf(
            "text" to text(report),
            "url" to link(report),
            "ask_firmware" to !truthy(tested["firmware"]),
            "firmware" to report["firmware"],
            "volume_off" to (report.dict("steps")["volume"] == "off"),
            // a maker's default name is often the model itself, so it stays; the person decides
            "name_in_model" to (len(name) >= 4 && name.casefold() in report.str("model").casefold()),
        )
    }
}
