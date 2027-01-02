package server

import base.*

/** The app's theme (Settings > Appearance): each profile's own, on every page and every device where it is chosen. A profile that
 * chose none has the first profile's (server/profiles.py `setting`).
 *
 * The themes are wax-design's, one file per theme in static/wax-design/themes/ (tokens.css holds the roles they start
 * from) (static/wax-design/theme.js lists their names for the page). The choice is kept in data/settings.json, with the
 * look of the meters for a theme that has two (Graphite: dark or light, styles.css --wx-meter-choice), and with how much of
 * the cover's colour the player takes (static/js/cover-colors.js). */
object appearance {
    val DEFAULT = "black-hifi"  // when nothing is written down: nobody who has the app sees another theme after an update
    val FIRST = "wax"  // what a new installation begins with
    val RENAMED: Map<Any?, String> = mapOf("warm" to DEFAULT, "ember" to DEFAULT, "silver-face" to "silver-hifi", "black-face" to "black-hifi")  // gone, or named anew
    val METER_LOOKS = listOf("dark", "light")  // the first is the one a theme starts with
    val COVER_COLORS = listOf("slight", "off", "more")  // the first is the one a profile starts with
    val NO_COVER_COLOR = listOf("wax")  // themes in black and white: "off" until a level is chosen
    val THEMES_DIR = config.STATIC_DIR / "wax-design" / "themes"

    fun themes(): List<String> {
        return THEMES_DIR.glob("*.css").map { p -> p.stem }.sorted().toList()
    }

    /** The theme of the request's profile. */
    fun theme(): String {
        val who = profiles.current()
        if (who != profiles.MAIN) {
            var own = profiles.setting("theme", who)
            own = RENAMED[own] ?: own
            if (own in themes()) {
                return own as String
            }
            profiles.use(profiles.MAIN) {
                return theme()
            }
        }
        val s = renderers.loadSettings()
        val saved = s["theme"]
        if (saved in themes()) {
            return saved as String
        }
        if (saved in RENAMED) {
            return setTheme(RENAMED.getValue(saved))  // the page shows the same look, or the one that took its place
        }
        // Before themes were global, Blue glow was a look of the meters, chosen per device: a device that had it gives
        // it to the whole app, once
        val meters = s.get("meters", dictOf() as Any?)
        if (saved == null && (meters is Map<*, *>) && "blue-glow" in themes()) {
            if (meters.values.any { m -> (m is Map<*, *>) && m["theme"] == "blue" }) {
                return setTheme("blue-glow")
            }
        }
        return DEFAULT
    }

    /** Before the databases are opened: a new installation begins with FIRST; one that has data keeps the theme it shows,
     * written down when it never chose one. */
    fun atStart() {
        val settings = renderers.SETTINGS_FILE
        if (!settings.exists() && settings.withName("${s(settings.name)}.bak").exists()) {
            return  // lost, but for the copy beside it: a save now would take its place
        }
        val new = !listOf(config.DATA_DIR / "user.db", config.DATA_DIR / "library.db", settings).any { f -> f.exists() }
        if (!new && renderers.loadSettings()["theme"] != null) {
            return
        }
        profiles.use(profiles.MAIN) {
            try {
                setTheme(if (new) FIRST else theme())
            } catch (e: OSError) {
                print("  the theme could not be written down: ${s(e)}", flush = true)
            }
        }
    }

    fun setTheme(name: String): String {
        if (name !in themes()) {
            throw ValueError("theme must be one of ${", ".join(themes())}")
        }
        profiles.keep("theme", name, profiles.current())
        return name
    }

    /** The meters' look, for a theme that has two: kept whatever the theme, so it is there when the theme comes back. */
    fun meters(): String {
        val saved = profiles.setting("meter_look", profiles.current()) or { profiles.setting("meter_look", profiles.MAIN) }
        return if (saved in METER_LOOKS) saved as String else METER_LOOKS[0]
    }

    fun setMeters(look: String): String {
        if (look !in METER_LOOKS) {
            throw ValueError("meters must be one of ${", ".join(METER_LOOKS)}")
        }
        profiles.keep("meter_look", look, profiles.current())
        return look
    }

    /** How much of the cover's colour the player and the Now Playing screen take. */
    fun coverColors(): String {
        val saved = profiles.setting("cover_colors", profiles.current()) or { profiles.setting("cover_colors", profiles.MAIN) }
        if (saved in COVER_COLORS) {
            return saved as String
        }
        return if (theme() in NO_COVER_COLOR) "off" else COVER_COLORS[0]
    }

    fun setCoverColors(level: String): String {
        if (level !in COVER_COLORS) {
            throw ValueError("cover_colors must be one of ${", ".join(COVER_COLORS.sorted())}")
        }
        profiles.keep("cover_colors", level, profiles.current())
        return level
    }

    /** POST /api/settings/theme: the theme, the meters' look, the cover's colours, or several; nothing is saved unless all are good. */
    fun choose(body: Dict): Dict {
        if ("meters" in body && str(body["meters"]) !in METER_LOOKS) {
            throw ValueError("meters must be one of ${", ".join(METER_LOOKS)}")
        }
        if ("cover_colors" in body && str(body["cover_colors"]) !in COVER_COLORS) {
            throw ValueError("cover_colors must be one of ${", ".join(COVER_COLORS.sorted())}")
        }
        if (("theme" in body || body.keys.none { k -> k in setOf("meters", "cover_colors") }) && str(body.get("theme", "" as Any?)) !in themes()) {
            throw ValueError("theme must be one of ${", ".join(themes())}")
        }
        if ("meters" in body) {
            setMeters(str(body["meters"]))
        }
        if ("cover_colors" in body) {
            setCoverColors(str(body["cover_colors"]))
        }
        if ("theme" in body) {
            setTheme(str(body["theme"]))
        }
        return dictOf("theme" to theme(), "meters" to meters(), "cover_colors" to coverColors())
    }
}
