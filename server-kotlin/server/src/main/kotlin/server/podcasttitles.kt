package server

import base.*

/** Shorter titles of episodes: many publishers begin each one with the podcast's name, so that on a phone they all read the same. What nearly
 * all of them begin with is left out, only where a title is shown: the publisher's own stays beside it. Words in, words out. */
object podcasttitles {
    val LEAST = 5  // episodes: with fewer nobody can tell what is a habit
    val NEARLY_ALL = 0.8
    val LETTERS = 4  // of the podcast's name: "The" alone says nothing

    val _SIGN = re.compile("""\s*[:|\u00b7\u2022]\s+|\s+[-\u2013\u2014/]\s+""")  // what stands between two parts of a title: "A: b", "A - b", not "A-b"
    val _WORD = re.compile("""\S+""")
    val _NUMBER = re.compile("""\s+[#(\[]?\d""")

    fun _begins(title: String, first: String): Boolean {
        return first.isNotEmpty() && title.cut(0, len(first)).casefold() == first.casefold()  // of the same length: what follows is cut there
    }

    /** "A : A - b" says A twice: "A - b". Not a number: "7: 7 rules". */
    fun once(title: String): String {
        for (sign in _SIGN.finditer(title).toList().cut(0, 12).reversed()) {
            val first = title.cut(0, sign.start()); val rest = title.cut(sign.end())
            if (first.chars_.any { x -> x.isalpha() } && _begins(rest, first) && !rest.cut(len(first)).cut(0, 1).isalnum()) {
                return rest
            }
        }
        return title
    }

    /** What this title may be said to begin with -> what stays of it then: words, never nothing or only a number. After a part that ends with a
     * sign also the first words of the podcast's name: "Otto Brandt : Night Drive May" in "Night Drive with Otto Brandt". */
    fun _parts(title: String, name: String): Map<String, String> {
        val found: MutableMap<String, String> = mutableMapOf()
        val names = name.casefold().split().cut(0, 12)
        for (sign in _SIGN.finditer(title).toList().cut(0, 12)) {
            val first = _SIGN.sub("\u0000", title.cut(0, sign.start())).casefold(); val rest = title.cut(sign.end())
            found.getOrPut(first) { rest }
            var said = ""
            for ((word, own) in _WORD.finditer(rest).zip(names.asSequence())) {  // as far as both go
                if (word[0]!!.casefold() != own) {
                    break
                }
                said = "$said $own".strip()
                if (said.chars_.count { x -> x.isalpha() } >= LETTERS) {
                    found.getOrPut("$first\u0000$said") { _after(rest.cut(word.end())) }
                }
            }
        }
        if (_begins(title, name) && _NUMBER.match(title.cut(len(name))) != null) {  // without a sign it may be a part of what is said: "Night Drive with Rain"
            found.getOrPut(name.casefold()) { title.cut(len(name)).lstrip() }
        }
        return found.filter { (first, rest) -> first.isNotEmpty() && rest.chars_.any { x -> x.isalpha() } }
    }

    fun _after(rest: String): String {
        val sign = _SIGN.match(rest)
        return if (sign != null) rest.cut(sign.end()) else rest.lstrip()
    }

    /** What nearly all of a podcast's titles begin with, or "". */
    fun beginning(titles: List<String>, name: String): String {
        if (len(titles) < LEAST) {
            return ""
        }
        val seen = Counter(titles.flatMap { t -> _parts(once(t), name).keys })
        return seen.filter { (_, n) -> n >= NEARLY_ALL * len(titles) }.map { (first, _) -> first }.maxByOrNull { len(it) } ?: ""
    }

    fun short(title: String, begins: String, name: String): String {
        val said = once(title)
        return if (begins.isNotEmpty()) _parts(said, name).get(begins, said) else said
    }
}
