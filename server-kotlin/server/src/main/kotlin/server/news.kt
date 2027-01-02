package server

import base.*

/** That the library changed, or what /api/status says of the person and the server, told with what plays (/api/player, and so /api/events): a client
 * reads it again then, and never asks on a timer.
 *
 * It stands in each look of each open connection, so all of it comes from memory: no table is read, and no file but after a change (that
 * admin.json is there is asked each time: deleting it is the way back from a forgotten PIN). */
object news {
    var GAP = 5.0  // seconds between two words while much happens, as in a scan: each one has every client read the library again

    var _key = secrets.tokenBytes(
        16,
    )  // of this start, where the counts begin anew: clients that come back then read once. And nobody finds a folder's name in the number
    val _lock = threading.Lock()
    var _told: Dict = dictOf()
    var _toldAt = 0.0
    var COVERS_GAP = 60.0  // seconds between two words about covers that came by themselves: a search for hundreds finds one a second, for an hour
    var _covers = 0  // as many were changed when it was told last
    var _coversAt = -math.inf
    var _scanned = false  // a scan went on at the last look
    val LABELS_GAP = 60.0  // the same for the search for record labels, which goes on for an hour or more
    var _labels = Pair(0, false)  // labels.progress() when it was told last
    var _labelsAt = -math.inf
    var _choices: MutableMap<String, Long> = mutableMapOf()  // by profile
    var _choicesOf: List<Any?> = listOf()  // the counts they were made at
    val SEEN = listOf("theme", "meter_look", "cover_colors")
    val OWN = listOf("tab_order", "tag_order")  // not in Python; the first profile's are nobody else's

    fun _number(of: String): Long {
        return int.fromBytes(hashlib.blake2s(of.encode("utf-8", "surrogatepass"), key = _key, digestSize = 4).digest()) or { 1L }
    }

    /** Another number once this profile's theme, its meters' look, its cover colours or its order of tabs and tags changed (the first one's, where it has not chosen), the
     * profiles, whether there is a PIN, or whether podcasts are on. What somebody else chose for themselves gives nobody a new one. */
    fun _choicesTurn(): Long {
        val who = profiles.current(); val counts = listOf(renderers.saves, profiles.changes, admins.changes, admins.locked())
        _lock.hold {
            if (counts != _choicesOf) {
                _choices.clear()
                _choicesOf = counts
            }
            if (who in _choices) {
                return _choices[who]!!
            }
        }
        val chosen = SEEN.map { key -> profiles.setting(key, who) or { profiles.setting(key, profiles.MAIN) } } + OWN.map { key -> profiles.setting(key, who) }
        val turn = _number("${s(chosen)} ${s(podcasts.ready())} ${s(counts.cut(1))}")
        _lock.hold {
            if (counts == _choicesOf) {
                _choices[who] = turn
            }
        }
        return turn
    }

    fun _now(): Dict {
        val scan = scanner.progress()
        return dictOf("library_turn" to _number("${scanner.groupingCount()} ${_coversNow(scan != null)} ${userdata.tagsCount}"), "scan" to scan)
    }

    /** (lock held) How many covers are another one, as far as it is told: those of a scan at its end, all others now and then, the last one too. */
    fun _coversNow(scans: Boolean): Int {
        val n = scanner.coversCount(); val at = time.monotonic()
        if (!scans && n != _covers && (_scanned || at - _coversAt >= COVERS_GAP)) {
            _covers = n; _coversAt = at
        }
        _scanned = scans
        return _covers
    }

    /** (lock held) Another number when labels were found, or the search began: at its beginning, now and then while it goes on, and at its end. */
    fun _labelsTurn(): Long {
        val said = labels.progress(); val at = time.monotonic()
        if (said.first != _labels.first && (!said.second || !_labels.second || at - _labelsAt >= LABELS_GAP)) {
            _labels = said; _labelsAt = at
        }
        return _number("labels ${_labels.first}")
    }

    /** For /api/status: another number when a page is to read the albums again. */
    fun regrouped(): Int {
        _lock.hold {
            return scanner.groupingCount() + _coversNow(scanner.progress() != null)
        }
    }

    /** {"library_turn": another one each time the albums, their covers or their tags changed, or music began or ended to arrive, "scan": how far one
     * is, or None}. A single change is told at once, and so are the beginning and the end of a scan; of many, one every GAP seconds, and always the last.
     * "choices_turn": `_choices_turn`, at once. "labels_turn": `_labels_turn`, in a time of its own: the albums need not be read again for it. */
    fun now(): Dict {
        val choices = dictOf("choices_turn" to _choicesTurn())
        _lock.hold {
            val said = _now(); val at = time.monotonic()
            if (said != _told && (_told.isEmpty() || at - _toldAt >= GAP || (said["scan"] == null) != (_told["scan"] == null))) {
                _told = said; _toldAt = at
            }
            return _told or choices or dictOf("labels_turn" to _labelsTurn())
        }
    }
}
