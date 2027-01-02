package server

import base.*

/** Release notes people read, in the app (docs/release-notes.md): one file per release, server/releases/<version>.md, written by hand with
 * each release and read by the owner before it goes out. Three uses of the same text: the page after an update (the files that came with
 * the code), the notice before one (GitHub's text of the latest release, read with the daily check), and the release's page on GitHub.
 *
 * The text is shown as plain text, never as HTML or Markdown: what GitHub answers is not signed. An entry can name a setting or a page of
 * the app ("show", the Show me button) and what it is about ("for"): an entry about something this server does not use moves to "Also". That
 * is decided here, with what the server already knows. Nothing is sent anywhere.
 *
 *     <!-- wax-player 26.2.0 2026-12-20 -->
 *
 *     ### A few words for each change
 *     <!-- show: Meter sensitivity -->
 *     <!-- for: drive -->
 *
 * Before 26.46 an entry had a text under its title, and there were "### Also" (a list) and "### Getting ready": still read. */
object releasenotes {
    var FOLDER = Path(__file__).parent / "releases"
    val HEAD = re.compile("""^<!-- wax-player (\d{1,3}\.\d{1,3}\.\d{1,3}) (\d{4}-\d{2}-\d{2}) -->[ \t]*$""", re.M)
    val TAG = re.compile("""<!--\s*(show|for):\s*(.*?)\s*-->""")
    val COMMENT = re.compile("<!--.*?-->", re.S)
    val END = re.compile("""^(?:## |</?details|\*\*Full Changelog)""", re.M)  // what follows the notes on GitHub: its own list of changes
    val ALSO = "Also"; val SOON = "Getting ready"
    val SHOWN = 2  // releases the app tells: the newest and the one before it. The others are on GitHub
    val EARLIER = 5  // releases told again under the newest one on GitHub: a server that skipped some shows them all
    val MAX_RELEASES = 30; val MAX_ITEMS = 20; val MAX_TITLE = 80; val MAX_TEXT = 400
    var SHORT = listOf(26, 46, 0); val MAX_LINE = 60  // from this version on: one line for each change, a title and nothing under it
    val _BY_ORDER = Comparator<List<Int>> { a, b -> a.zip(b).firstOrNull { (x, y) -> x != y }?.let { (x, y) -> x.compareTo(y) } ?: a.size.compareTo(b.size) }  // as tuples compare

    // what an entry can be "for": is it used here?
    var USED: MutableMap<String, () -> Boolean> = mutableMapOf(
        "devices" to { len(renderers.allDevices().filter { d -> !d.udn.startsWith("browser:") }) > 1 },
        "discogs" to { truthy(discogs.state()["configured"]) },
        "drive" to { gdrive.connected() },
        "nas" to { launch.present() },   // the Docker image, which updates itself
        "streamer" to { renderers.allDevices().any { d -> !d.udn.startsWith("browser:") } },
    )

    fun _said(text: String): String {
        return " ".join(COMMENT.sub("", text).split()).cut(0, MAX_TEXT)
    }

    fun _entry(title: String, body: String): Dict {
        val tags = TAG.findallGroups(body).associate { it[0] to it[1] }
        return dictOf("title" to title.cut(0, MAX_TITLE), "text" to _said(body), "show" to tags.get("show", "").cut(0, MAX_TITLE), "for" to tags.get("for", "").cut(0, 20))
    }

    /** The releases told in a text, newest first; [] when there are none (a release without notes of this kind). */
    fun parse(text: String): List<Dict> {
        val heads = HEAD.finditer(text).toList().cut(0, MAX_RELEASES)
        val out = mutableListOf<Dict>()
        for ((i, m) in heads.withIndex()) {
            val body = text.cut(m.end(), if (i + 1 < len(heads)) heads[i + 1].start() else len(text))
            val end = END.search(body)
            val parts = re.split("""^### +(.+?)[ \t]*$""", if (truthy(end)) body.cut(0, end!!.start()) else body, flags = re.M)
            val r = dictOf("version" to m[1], "name" to versions.name(m[1]!!), "date" to m[2], "items" to mutableListOf<Dict>(), "also" to mutableListOf<Dict>(), "soon" to "")
            for ((title, said) in parts.filterIndexed { n, _ -> n % 2 == 1 }.zip(parts.filterIndexed { n, _ -> n > 0 && n % 2 == 0 }).cut(0, MAX_ITEMS)) {
                if (title == ALSO) {
                    r["also"] = re.split("^- ", said, flags = re.M).cut(1).map { line -> _entry("", line) }.cut(0, MAX_ITEMS)
                } else if (title == SOON) {
                    r["soon"] = _said(said)
                } else {
                    r.list<Dict>("items").add(_entry(title, said))
                }
            }
            if (truthy(r["items"]) || truthy(r["also"])) {
                out.add(r)
            }
        }
        return out.sortedWith(compareBy(_BY_ORDER.reversed()) { r -> _order(r.str("version")) })
    }

    fun _order(version: String): List<Int> {
        return version.split(".").map { x -> int(x) }.toList()
    }

    /** The notes that came with this code, newest first. */
    fun withTheCode(): List<Dict> {
        return parse(FOLDER.glob("*.md").sortedWith(compareBy(_BY_ORDER.reversed()) { f -> _order(f.stem) }).map { f -> f.readText(encoding = "utf-8") }.joinToString("\n"))
    }

    /** The same notes, with what is not used here moved to "Also"; what a newer version is "for" and this one does not know stays. */
    fun tailored(release: Dict): Dict {
        val used = mutableMapOf<String, Boolean>()

        fun here(e: Dict): Boolean {
            val what = e.str("for")
            if (what !in USED) {
                return true
            }
            if (what !in used) {
                used[what] = USED.getValue(what)()
            }
            return used.getValue(what)
        }

        var keep = release.list<Dict>("items").filter { e -> here(e) }
        var moved: List<Dict> = release.list<Dict>("items").filter { e -> !here(e) }.map { e -> dictOf(*e.pairs, "text" to (if (truthy(e["text"])) "${s(e["title"])}. ${s(e["text"])}" else e["title"]), "title" to "") }
        if (keep.isEmpty()) {  // everything about something else: as it was written
            keep = release.list<Dict>("items"); moved = mutableListOf()
        }
        return dictOf(*release.pairs, "items" to keep, "also" to release.list<Dict>("also").sortedByDescending { here(it) } + moved)
    }

    /** What the app tells, newest first: the last SHOWN of this code ("installed"), and of the newer ones GitHub's text tells. */
    fun public(latestText: String): Dict {
        val ours = withTheCode()
        val known = ours.map { r -> r["version"] }.toMutableSet()
        val current = versions.NUMBER.fullmatch(config.VERSION)
        val news = parse(latestText).filter { r -> r["version"] !in known && (current == null || _BY_ORDER.compare(_order(r.str("version")), _order(config.VERSION)) > 0) }
        val told = news.cut(0, SHOWN).map { r -> dictOf(*tailored(r).pairs, "installed" to false) } + ours.cut(0, SHOWN).map { r -> dictOf(*tailored(r).pairs, "installed" to true) }
        return dictOf("releases" to told.sortedWith(compareBy(_BY_ORDER.reversed()) { r -> _order(r.str("version")) }))
    }

    // ── writing them ──────────────────────────────────────────

    /** Why these notes cannot go out with a release ([] when they can): tools/make_release.py and the tests. */
    fun problems(version: String, text: String): List<String> {
        val told = parse(text)
        if (len(told) != 1 || told[0].str("version") != version) {
            return listOf("the first line has to be \"<!-- wax-player $version YYYY-MM-DD -->\", with an entry (\"### A title\") or \"### ${s(ALSO)}\" under it")
        }
        val out: MutableList<String> = mutableListOf()
        val shown = re.sub("^(?:### |- )", "", COMMENT.sub("", text), flags = re.M)
        if (truthy(re.search("""[*`_\[\]<>#]|https?://|\u2014""", shown))) {
            out.add("plain words only: no Markdown, links or long dashes, the app shows them as they are")
        }
        if (truthy(told[0]["soon"]) && _BY_ORDER.compare(_order(version), SHORT) >= 0) {
            out.add("${s(SOON)}: one line for each change, and nothing else")
        }
        for (e in told[0].list<Dict>("items") + told[0].list<Dict>("also")) {
            val name = e.str("title") or { e.str("text").cut(0, 40) }
            if (_BY_ORDER.compare(_order(version), SHORT) >= 0) {
                if (truthy(e["text"]) || len(e.str("title")) > MAX_LINE) {
                    out.add("${s(name)}: one line for each change, ${s(MAX_LINE)} characters at most, and nothing under it")
                }
            } else if (!truthy(e["text"])) {
                out.add("${s(name)}: no text")
            }
            if (len(e.str("text")) >= MAX_TEXT || len(e.str("title")) >= MAX_TITLE) {
                out.add("${s(name)}: too long")
            }
            if (truthy(e["for"]) && e["for"] !in USED) {
                out.add("${s(name)}: \"for: ${s(e["for"])}\" is not one of ${", ".join(USED.keys)}")
            }
        }
        return out
    }

    /** The text of a release's page on GitHub: its notes, then the ones before it, folded (GitHub adds its own list of changes below). */
    fun forGithub(version: String): String {
        val files = FOLDER.glob("*.md").filter { f -> _BY_ORDER.compare(_order(f.stem), _order(version)) <= 0 }.sortedWith(compareBy(_BY_ORDER.reversed()) { f -> _order(f.stem) })
        if (files.isEmpty() || files[0].stem != version) {
            throw FileNotFoundError(null, "server/releases/$version.md")
        }
        var out = files[0].readText(encoding = "utf-8").strip() + "\n"
        val before = files.cut(1, EARLIER + 1).map { f -> f.readText(encoding = "utf-8").strip() }
        if (before.isNotEmpty()) {
            val told = before.map { t -> HEAD.sub({ m -> "${s(m[0])}\n\n**${versions.name(m[1]!!)}**, ${s(m[2])}" }, t, count = 1) }.joinToString("\n\n")
            out += "\n<details><summary>The releases before</summary>\n\n$told\n\n</details>\n"
        }
        return out
    }
}
