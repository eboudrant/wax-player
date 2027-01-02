/** Java's engine, which runs what `re` has turned Python's pattern into. */
package base

import java.util.regex.Matcher
import java.util.regex.Pattern
import java.util.regex.PatternSyntaxException

/** A match comes as the start and end of each group, -1 for one that took no part; places are those of the String. */
internal class ReEngine(source: String, ignoreCase: Boolean, unicodeCase: Boolean) {
    private val flags = (if (ignoreCase) Pattern.CASE_INSENSITIVE else 0) or (if (ignoreCase && unicodeCase) Pattern.UNICODE_CASE else 0)
    private val java =
        try {
            Pattern.compile(source, flags)
        } catch (e: PatternSyntaxException) {
            throw re.error(e.description)
        }

    /** The same, but where the search begins it must take something. */
    private val something by lazy { Pattern.compile("(?:$source)(?!\\G)", flags) }

    val groups: Int = java.matcher("").groupCount()

    private fun <T> safely(work: () -> T): T =
        try {
            work()
        } catch (e: StackOverflowError) {
            throw RuntimeError("maximum recursion depth exceeded in a regular expression")
        }

    private fun spans(m: Matcher) = IntArray(2 * groups + 2) { if (it % 2 == 0) m.start(it / 2) else m.end(it / 2) }

    /** At the start only. */
    fun match(string: String): IntArray? = safely { java.matcher(string).let { if (it.lookingAt()) spans(it) else null } }

    fun fullmatch(string: String): IntArray? = safely { java.matcher(string).let { if (it.matches()) spans(it) else null } }

    /** Each call gives the next match, then null. After one that took nothing the next takes something, or is further on, as in Python: Java only goes further on. */
    fun scan(string: String): () -> IntArray? {
        var m = java.matcher(string)
        var plain = true // `m` is of the pattern itself
        var at = 0
        var empty = false
        fun begin(own: Boolean, place: Int) {
            m = (if (own) java else something).matcher(string).useTransparentBounds(true).useAnchoringBounds(false).region(place, string.length)
            plain = own
        }
        // Java steps one Char on after an empty match, into the middle of a character of two
        fun inside(at: Int) = at > 0 && at < string.length && string[at].isLowSurrogate() && string[at - 1].isHighSurrogate()
        fun next(): Boolean {
            if (empty) begin(false, at) else if (!plain) begin(true, at)
            while (m.find()) {
                if (m.start() == m.end() && inside(m.start())) {
                    begin(true, m.start() + 1)
                    continue
                }
                at = m.end()
                empty = m.start() == at
                return true
            }
            return false
        }
        return { safely { if (next()) spans(m) else null } }
    }
}
