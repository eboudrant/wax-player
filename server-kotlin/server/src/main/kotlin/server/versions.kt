package server

import base.*

/** How a version is said (docs/version-names.md): 26.1.1 is app-2026.1.1, and 26.1.0 is app-2026.1: the year, the release of that year,
 * the fix. The image it runs in has a name of its own: base-2026.1, the year and the new image of that year. base-2026.1.1 is that image with
 * a fix the app does not need (docs/version-names.md).
 *
 * The number itself has three parts of at most three digits: the launcher in the images takes nothing else (launcher.VERSION_RE). It stays in
 * the tag, the project's file, release.json, /api/status and the requests. Only what people read goes through here. */
object versions {
    val FIRST_YEAR = 26  // 0.11.0 and before keep their number
    // The image's count (launcher/runtime.json "runtime", what the launcher compares): its name, given once. Only a third number is added or raised
    // later, for a fix of that image ("fix" in the same file)
    val BASES = mutableMapOf(1 to "2026.1")
    val NUMBER = re.compile("""(?<![\d.])(\d{1,3})\.(\d{1,3})\.(\d{1,3})(?!\.?\d)""")

    /** The text, with its numbers as they are said. */
    fun namesIn(text: String): String {
        fun said(m: re.Match): String {
            val (year, release, fix) = m.groups().map { x -> int(x!!) }
            return if (year < FIRST_YEAR) m.group()!! else "app-${s(2000 + year)}.${s(release)}" + (if (fix != 0) ".${s(fix)}" else "")
        }

        return NUMBER.sub(::said, text)
    }

    /** app-2026.1 for 26.1.0; anything that is no such number ("0.11.0", "dev", "") as it is. */
    fun name(version: String): String {
        return if (NUMBER.fullmatch(version) != null) namesIn(version) else version
    }

    /** base-2026.1 for 1, base-2026.1.2 with its second fix. One this code does not know yet has the name its release gives (release.json
     * "base"), else its count. */
    fun base(count: Int, said: String = "", fix: Int = 0): String {
        val known = ".".join((BASES[count] ?: "").split(".").cut(0, 2))
        return if (count != 0) "base-${s(known.ifEmpty { said.ifEmpty { "$count" } })}" + (if (fix != 0) ".$fix" else "") else ""
    }

    /** The last fix of an image, as far as this code knows: 0 for none. */
    fun baseFix(count: Int): Int {
        return int(((BASES[count] ?: "").split(".") + listOf("0", "0", "0"))[2])
    }
}
