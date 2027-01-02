package server

import base.*

/** Not in Python. The order each profile gave the tags and the tabs of the library: kept in data/settings.json, as its theme is, and so in the backup. What is answered is
 * the whole list as it is to be shown, with what came since: a new tag at the end, a new tab after the one it stands behind for everybody else.
 * server-kotlin/shared/order.md and cases/order.json. */
object orders {
    val TABS = listOf("albums", "playlists", "podcasts", "radio", "artists", "genres", "labels", "tags", "folders", "tracks")  // as static/index.html has them
    val MOST = 200  // tags: those behind them stand in their usual order
    val LONGEST = 200  // letters of one

    /** `own` with the others of `usual` at its end, and without what there is no more. */
    fun tagsLike(own: List<String>, usual: List<String>): List<String> {
        val there = usual.toSet()
        return (own.filter { it in there } + usual).distinct()
    }

    /** `own`, and each of `usual` that it lacks after the one that is before it there; the first of all at the beginning. */
    fun tabsLike(own: List<String>, usual: List<String> = TABS): List<String> {
        val out = own.filter { it in usual }.distinct().toMutableList()
        for ((i, tab) in usual.withIndex()) {
            if (tab !in out) {
                out.add(if (i == 0) 0 else out.indexOf(usual[i - 1]) + 1, tab)
            }
        }
        return out
    }

    fun _own(key: String): List<String> {
        val saved = profiles.setting(key, profiles.current())
        return if (saved is List<*>) saved.filterIsInstance<String>() else listOf()
    }

    /** {"tabs", "tags", "changed"}: both whole, in the order of the request's profile; `changed`: which of them have an order of their own. */
    fun public(): Dict {
        val tabs = _own("tab_order"); val tags = _own("tag_order")
        return dictOf(
            "tabs" to tabsLike(tabs), "tags" to tagsLike(tags, userdata.allTags().map { t -> t.str("tag") }),
            "changed" to listOf("tabs" to tabs, "tags" to tags).filter { (_, own) -> own.isNotEmpty() }.map { (name, _) -> name },
        )
    }

    fun _checked(list: Any?, what: String): List<String> {
        if (list !is List<*> || len(list) > MOST || list.any { it !is String || it.isEmpty() || len(it) > LONGEST } || list.toSet().size != len(list)) {
            throw ValueError("$what: a list of names, each once")
        }
        val names = list.map { it as String }
        if (what == "tabs" && names.any { it !in TABS }) {
            throw ValueError("tabs: ${", ".join(TABS)}")
        }
        return names
    }

    /** POST /api/order {"tabs"?, "tags"?}: nothing is saved unless all of it is good. An empty list: the usual order again. */
    fun choose(body: Dict): Dict {
        val said = listOf("tabs", "tags").filter { it in body }.map { it to _checked(body[it], it) }
        if (said.isEmpty()) {
            throw ValueError("tabs or tags: a list of names")
        }
        for ((what, names) in said) {
            profiles.keep(if (what == "tabs") "tab_order" else "tag_order", names, profiles.current())
        }
        return public()
    }
}
