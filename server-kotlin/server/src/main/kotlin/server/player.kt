package server

import base.*
import kotlin.math.abs
import server.pausetimes.PauseTimes
import server.upnp.*
import server.upnp.device.AVT
import server.upnp.device.Device
import server.upnp.device.RC
import server.upnp.device.UpnpError
import server.upnp.device.actionNames
import server.upnp.device.hms
import server.upnp.device.seconds
import server.upnp.didl.didl
import server.turns as takingTurns
import server.upnp.ssdp

/**
 * wax-player: player engine
 * The queue lives on the server, so playback continues with the phone asleep. Gapless (docs/PLAN.md, Phase 0):
 * each time the renderer starts a track from our queue, the following one is queued with SetNextAVTransportURI and the
 * renderer chains on its own. Renderers without SetNext, or that stop anyway, are advanced by the server on STOPPED.
 * A poll thread (GetTransportInfo + GetPositionInfo, every second) follows the renderer. Queue entries have stable ids
 * and media URLs carry them (?e=<entry>), so the current track maps back to the queue even when a track appears twice
 * and after the queue is edited. Editing what comes next re-sends SetNextAVTransportURI, so gapless follows the new order. */
object player {
    val MIME = mapOf(".flac" to "audio/flac", ".mp3" to "audio/mpeg", ".wav" to "audio/wav", ".aif" to "audio/aiff", ".aiff" to "audio/aiff", ".m4a" to "audio/mp4")
    val EXTENSIONS = mapOf("audio/flac" to ".flac", "audio/mpeg" to ".mp3", "audio/wav" to ".wav", "audio/aiff" to ".aiff", "audio/mp4" to ".m4a", "audio/aac" to ".aac")  // an episode's
    val UNKNOWN = "audio/mpeg"  // most are
    val EPISODE = "//episode/"  // and its number and kind: in a saved queue, for a path. No path begins like that, so an older server leaves it out
    var POLL_SECONDS = 1.0
    val JUMP_MOST = 600  // seconds of one jump
    val ACTIVE_STATES = mutableSetOf("play", "pause", "buffering", "connecting")  // StreamMagic states where another source is on
    val REPEAT_MODES = listOf("off", "all", "one")
    val NAMED = 10.0  // seconds after our track paused in which its name in the device's own API says that it is our music
    val HALTED = 8.0  // seconds after a stop of ours in which a device that still says "playing" is late, not played again
    val STARTS_AGAIN = 5 * 60  // seconds after the end of a queue in which a guest's song starts the music again
    val NEXT_STAYS = 20.0  // seconds before the end of a song in which nobody's turn changes the next one
    var SETTLES = 3.0  // seconds after a Pause or a Play of ours in which the device's two APIs may disagree
    var LOOK_AGAIN = listOf(0.0, 0.3, 0.7)  // seconds before each look at a device that refused a command, and no more looks after LOOK_SECONDS
    var LOOK_SECONDS = 2.0
    var TRY_AGAIN = 0.3  // seconds between two tries of a command that the device refuses right after the opposite one
    val SO_ALREADY = mapOf("pause" to listOf("PAUSED_PLAYBACK", "STOPPED", "NO_MEDIA_PRESENT", "pause", "stop"), "play" to listOf("PLAYING", "play"))
    val END_MARGIN = history.END_MARGIN  // where a STOPPED renderer is taken as "finished the track"
    val PAUSE_ENDS_LISTEN = 30 * 60  // a pause longer than this closes the listen in the history (stopped)
    val HANDOVER_SECONDS = 15.0  // after the music of a Sonos group went quiet here: how long the speaker that took it over is looked for
    var BY_HAND = 3.0  // a shared queue goes to the device that plays it by its own remote after this long: a chosen one that starts its next track keeps it
    val VOLUME_FOLLOWS = 4.0  // seconds a device has to report a volume it was given
    val POLL_COUNTS = 3.0  // seconds that one look at the device counts as heard, at most
    val AWAY_SHORT = browser.AWAY_SHORT
    val GONE_SECONDS = 120.0  // a device that played and has not answered for this long no longer plays (switched off, a page closed)
    val LED_NEAR = 30.0; val LED_AGAIN = 10.0; val LED_MOST = 3  // an episode that is so far before its place is sent there again after so many seconds, so often
    val NOT_PLAYED_SECONDS = 6.0  // seconds a device stays stopped on a track it was just given: it cannot play it
    val BUSY_SECONDS = 35.0  // an episode whose turn has come waits so long for a place at the publishers: longer than one of them may take (outward.EPISODE)
    val MISSING_MOST = 5  // episodes in a row that could not be had: then only music is looked for
    val NOT_PLAYED_MOST = 3  // that many in a row, and it stays there
    val NOTICE_SECONDS = 12.0  // how long the page is told of a track that was passed over
    var GLANCE_SECONDS = 0.25  // a page that looks waits this long for a command on its way, then gets the last known state
    var KNOWN_FOR = 10.0  // seconds that state is good for: nobody looked since, and much may have changed
    var _lastEntry = 0L  // the highest entry id given or restored, of every queue
    val _entryLock = threading.Lock()

    /** A seek sent to the device, shown until the device reports it: its target, when it was sent, the queue entry it
     * was made in, how long the device has played since, and the last poll that looked. */
    data class SeekHold(

        var target: Double,
        var at: Double,
        var index: Any?,  // in our queue; `_theirs` for another server's music
        var seen: Double,
        var was: Double,  // where it was before
        var sent: Double,  // when the device was told: it may play from there long before it answers
        var played: Double = 0.0,
    )

    /** The last seek the device took: from when it may be silent for a moment, and that is no stop (`_silent_after_a_seek`). */
    data class Sought(

        var at: Double,
        var target: Double,
        var started: Int,  // the counts of tracks started and of commands at that moment: another one since, and it is over
        var told: Int,
    )

    data class Entry(
        var entry: Long,  // stable id, carried in the media URL
        var track: Long,  // library track id
        var by: String = profiles.MAIN,  // the profile that put it in the queue: its listen and play are theirs (server/profiles.py)
        var ear: String = "",  // of an episode: another profile that listens to it, and does not follow its podcast. Nothing of that is kept, for nobody
        var kind: String = "",  // of an episode's file, once its publisher was asked (podcastrelay.kind): it is in the address a device was given
        var guest: Int = 0,  // who added it, of those who take turns and are no profile here (server/turns.py)
        var uncounted: Boolean = false,  // a guest added it, now or once: it plays, and is nobody's listening
    )

    /** The device's own API names this very track. */
    fun _isCalled(other: Dict, track: Dict?): Boolean {
        if (track.isNullOrEmpty() || !truthy(other["title"])) {
            return false
        }
        return listOf("title", "artist").filter { k -> truthy(other[k]) && (k == "title" || truthy(track[k])) }.all { k -> str(other[k]).casefold() == str(track[k] or { "" }).casefold() }
    }

    fun _whose(e: Entry): String {
        return profiles.chosen(e.ear or { e.by })
    }

    /** The episode that is on, while its publisher is asked what its file is: the device has nothing yet. */
    data class Asked(

        var entry: Entry,
        var at: Double,  // where it is to begin
    )

    /** How far an episode got, for the profile it plays for: kept in server/podcasts.py now and then. */
    data class Spot(

        var track: Long,
        var who: String,
        var position: Double,
        var length: Double,
        var seen: Double,  // when the device said so
        var kept: Boolean = false,
    )

    /** Where the music is (Player._where). */
    data class Place(

        var at: Double,
        var length: Double,  // of the track; 0: not known
        var paused: Boolean,
        var entry: Entry?,  // of our queue
        var elsewhere: otherserver.Music?,  // another server's music
        var goesOn: MutableList<Number?>?,  // Player._goes_on
    )

    /** What `_hand_over` tells of the turns: Player.turns, _left, _modes and turns_of. */
    data class Turns(val turns: MutableList<Int>?, val left: MutableSet<Int>, val modes: Pair<String, Boolean>, val of: Any?)

    fun _newEntryId(): Long {
        _entryLock.hold {
            _lastEntry += 1
            return _lastEntry
        }
    }

    /** New queue entries, put there by the request's profile. */
    fun _entries(trackIds: List<Long>): List<Entry> {
        return trackIds.map { t -> Entry(_newEntryId(), long(t), profiles.current()) }
    }

    /** What `_hand_over` gave, with the music only. What played goes on when it is music. */
    fun _withoutEpisodes(moved: Dict): Dict {
        val queue = moved.list<Entry>("queue"); val index = moved.int("index")
        val music = queue.filter { e -> !podcasts.isOne(e.track) }
        if (len(music) == len(queue)) {
            return moved
        }
        val here = 0 <= index && index < len(queue) && podcasts.isOne(queue[index].track)
        val before = queue.cut(0, maxOf(0, index)).count { e -> !podcasts.isOne(e.track) }
        return dictOf(*moved.pairs, "queue" to music, "index" to (if (index >= 0) minOf(before, len(music) - 1) else -1), *(if (here) dictOf("mode" to "", "at" to 0.0) else dictOf()).pairs)
    }

    /** New entries get ids above the restored ones, so no two entries ever share an id. Each device's queue is restored on
     * its own, some long after the start (a browser's, when its page comes back): the ids only ever go up. */
    fun _reserveEntryIds(used: List<Long>) {
        _entryLock.hold {
            _lastEntry = (used + listOf(_lastEntry)).max()
        }
    }

    /** The file of an episode that this player was sent. Not of one that it never played: somebody else may have, in private. */
    fun _sent(entry: Entry): podcastrelay.File? {
        return if (entry.kind.isNotEmpty()) podcastrelay.known(entry.track) else null
    }

    /** What an entry of a queue is: a track of the library, or an episode (server/podcasts.py). */
    fun _track(number: Long, plays: podcastrelay.File? = null): Dict? {
        if (!podcasts.isOne(number)) {
            return database.getTrack(number)
        }
        val episode = podcasts.asTrack(number, plays)
        return if (!episode.isNullOrEmpty()) episode or dictOf("waveform" to episodewave.there(number)) else episode  // it can come while the episode plays
    }

    /** Where it last stopped for this profile. */
    fun _resumePoint(number: Long, who: String): Double {
        return if (podcasts.isOne(number)) podcasts.beginsAt(number, who) else history.resumePoint(number, who)
    }

    /** Another server's track, in place of the number a track of ours has in the queue. */
    fun _theirs(music: otherserver.Music): Pair<String, Long> {
        return Pair(music.base, music.track.long("id"))
    }

    /** "seconds" of a request: a plain number, JUMP_MOST at most each way. */
    fun jumpSeconds(body: Dict): Double {
        val by = body["seconds"]
        if (by is Boolean || by !is Number || by.toDouble() !in -JUMP_MOST.toDouble()..JUMP_MOST.toDouble()) {  // NaN is in no range
            throw ValueError("seconds")
        }
        return float(by)
    }

    /** Where a jump of `by` seconds leads: never before the start, and a second before the end at most, so that one press too many is not the
     * end of it. A rule of every client: shared/cases/jump.json. */
    fun jumped(at: Double, by: Double, duration: Double): Double {
        if (by < 0.0) {
            return maxOf(0.0, at + by)
        }
        return if (duration > 0.0) maxOf(at, minOf(at + by, duration - 1)) else at + by
    }

    /** What the readings of a track say: between `lo` and `hi` (epoch seconds) it started. Never changed, only another one put in its place: one
     * thread reads the device while others tell it things, and nobody may see half of two. */
    data class Window(
        val key: Any?,
        val lo: Double,
        val hi: Double,
        val seen: Double,  // when the last reading was taken
    ) {
        fun position(now: Double): Double {
            return now - (lo + hi) / 2
        }

        fun spread(): Double {
            return hi - lo
        }

        /** The first moment from `after` when the device's count ticks over, if the track started in the middle of
         * the window: a reading then splits the window in two. */
        fun nextTick(after: Double): Double {
            val mid = (lo + hi) / 2
            return mid + kotlin.math.ceil(after - mid)
        }
    }

    /** Where the track really is, to a few hundredths of a second, from positions given in whole seconds.
     *
     * The Evo reports 0:04:24 for anything from 264.0 to 264.99 s. Each reading, taken at a known time, bounds the moment
     * the track started: between `at - pos - 1` and `at - pos`. The player then times its next reading for the moment the
     * device's count should tick over if the track started in the middle of that window (`next_tick`): whichever second
     * it reports, half the window goes. After 6 to 8 readings the position is known to a few hundredths of a second. A
     * reading outside the window (a seek, a pause, another track) starts a new one. The window also widens a little with
     * time, for clocks that drift apart over a long track. The VU meters use it to move with the sound. */
    class PositionClock {
        val DRIFT = 0.002  // seconds of widening per second (2000 ppm: far more than any clock drifts)

        @Volatile var window: Window? = null  // who needs two things of it takes it once

        init {
            reset()
        }

        fun reset() {
            window = null
        }

        /** A reading: position `pos` (whole seconds or not) for track `key`, taken at `at` (+/- spread). */
        fun observe(key: Any?, pos: Double, at: Double, spread: Double = 0.0) {
            val whole = pos % 1.0 == 0.0
            val lo = at - pos - (if (whole) 1.0 else 0.0) - spread; val hi = at - pos + spread
            val was = window
            if (was != null && eq(key, was.key)) {
                val grow = DRIFT * maxOf(0.0, at - was.seen)
                val curLo = was.lo - grow; val curHi = was.hi + grow
                if (lo <= curHi && hi >= curLo) {  // consistent: narrow the window
                    window = Window(key, maxOf(curLo, lo), minOf(curHi, hi), at)
                    return
                }
            }
            window = Window(key, lo, hi, at)
        }

        fun position(now: Double): Double? {
            val w = window
            return if (w != null) w.position(now) else null
        }

        fun spread(): Double? {
            val w = window
            return if (w != null) w.spread() else null
        }

        fun nextTick(after: Double): Double? {
            val w = window
            return if (w != null) w.nextTick(after) else null
        }
    }

    class Player(queueFile: Path? = null, poll: Boolean = true, udn: String? = null) {
        @Volatile var _listenMissing: Long? = null
        var _historySeen: MutableSet<String> = mutableSetOf()
        var lock = threading.RLock()
        var udn = udn  // the device of this zone (None: the saved one; "": no device chosen)
        var queueFile = queueFile  // where the queue is kept across restarts (None: not kept, e.g. in tests)
        @Volatile var _savedVersion = -1
        var _writing = threading.Lock()  // the queue's file
        @Volatile var device: Device? = null
        @Volatile var queue: MutableList<Entry> = sharedList()
            set(x) { field = SharedList(x) }  // pages read it without the lock
        val whole: List<Entry> get() = (queue as SharedList<Entry>).toList()  // a copy as it is at one moment, for who has not the lock
        @Volatile var version = 0  // bumped on every queue change, so the UI knows when to reload the list
        val leaving = threading.Lock()  // one choice of another device at a time moves its queue (choose). Taken before any other lock
        @Volatile var _looks = 0L; val _looking = threading.Lock(); @Volatile var _lastLook = 0L  // several ask the device at once: its own thread, and who pressed a button
        @Volatile var index = -1
        @Volatile var transport = "NO_MEDIA_PRESENT"
        @Volatile var position = 0.0
        @Volatile var duration = 0.0
            set(x) { field = x; _length = null }
        @Volatile var _length: Any? = null  // the same as the track has it, a whole number or not, when the device said none: Python's number is one or the other
        @Volatile var volume: Int? = null
        @Volatile var _volumeAsked: Triple<Int, Int, Double>? = null  // (asked for, before, when): did the device follow? (capabilities.py)
        @Volatile var error = ""
        @Volatile var _pollError = ""  // the error the last failed poll set, cleared when the device answers again
        @Volatile var connected = false  // the last poll of the device answered
        @Volatile var looked = false  // its device was found and asked once, answer or not
        @Volatile var _silentSince: Double? = null  // when it stopped answering
        @Volatile var standby = false  // the device says it is in standby (StreamMagic devices)
        @Volatile var _going = false  // it is being sent there: that takes seconds, in which it still says that it is on
        var _powering = threading.RLock()  // one after the other: on and off. Taken before self.lock, never after
        @Volatile var external = false  // renderer playing something that is not ours (StreamMagic app, radio, ...)
        @Volatile var now: Dict? = null  // what the device says it plays when it is not ours (StreamMagic devices)
        var times = PauseTimes()
        @Volatile var _commands = 0  // what a client asks (pause, play, stop, next, a start) is numbered as it comes: the last one wins
        var _waiting: MutableSet<Int> = mutableSetOf()  // those that wait for the device to wake up, before their music starts
        @Volatile var _starts = 0  // the last one of them that starts music, if it can
        @Volatile var _leaned = 0  // and the one that a Play was left to
        @Volatile var _held = 0  // Pause was the last word on the commands up to this one: what has not started by now does not
        @Volatile var _chosen = 0  // the last of them that chose music: an earlier one that still waits for the device does not take its place
        @Volatile var _wanted = 0  // the last of them that asked for music, no pause and no stop
        @Volatile var _pausing = -1  // the number of the pause that is being sent
        var _numbers = threading.Lock()
        var _sending = threading.Lock()  // one pause or play at a time is sent and judged. Taken before self.lock, never after
        @Volatile var _stillSince: Double? = null  // when the device was first seen not playing
        @Volatile var _said = Pair("", 0.0)  // the last pause or play that the device took, and when
        @Volatile var _switchedAt = 0.0; @Volatile var _startedAt = 0.0  // when we last told it to pause or play what came by UPnP, and started a track
        @Volatile var _over = false  // another source is on over a paused file
        @Volatile var _fileOn = false  // a wax-player's file is what is heard, or was when it was paused
        /** Not in Python. The radio station that we put on here (radio.station). For the queue it is another source: that waits as it is, and nothing of it is counted. */
        @Volatile var station: Dict? = null
        @Volatile var other: otherserver.Music? = null  // it is the music of another wax-player of the house: still external, but shown in full
        @Volatile var userStopped = true
        @Volatile var _haltedAt = 0.0  // when the music was last stopped by us (_halt)
        @Volatile var _anew: Long? = null  // entry id of the track after the sleep timer's last one: Play begins it, whatever was heard of it once
        var _given: deque<Long> = deque(maxlen = 50)  // entry ids sent with SetNextAVTransportURI: a device can keep them after they left our queue
        @Volatile var _untold: Long? = null  // entry id of a track that was started and has not been seen playing yet
        @Volatile var _asking: Asked? = null
        @Volatile var _unaskedAt = 0.0  // when a pause ended that: the device may still be heard with the track before, until it was seen quiet
        @Volatile var _missing = 0  // episodes in a row that could not be had
        @Volatile var _silentStart: Double? = null  // since when the device has stopped on it
        @Volatile var _unplayable: MutableList<String> = mutableListOf()  // titles of the tracks in a row that it did not play
        @Volatile var _notice: Pair<String, Double> = Pair("", 0.0)  // what the page is told about them, and until when
        @Volatile var ended = false  // the queue played to its end: Play goes on with what was added since, or starts it over
        @Volatile var nextQueued: Long? = null  // entry id already sent with SetNextAVTransportURI
        @Volatile var wasPlaying = false
        @Volatile var lastPlayingPosition = 0.0  // where the renderer was at the last poll that saw it playing
        // play counting: time actually heard of the current entry, counted once per start
        @Volatile var listenEntry: Long? = null
        @Volatile var listened = 0.0
        @Volatile var counted = false
        @Volatile var _firstListen = true  // since the server started: the device may be in the middle of one that the start cut off
        // listening history (server/history.py): the open row of the current listen
        @Volatile var listenId: Long? = null
        @Volatile var listenPos = 0.0  // position of that listen at the last poll that saw it playing
        @Volatile var listenDur = 0.0
        @Volatile var listenHeard = 0.0  // seconds heard since the row was opened
        @Volatile var _playIn: Long? = null  // the row in which the play was made: one track paused for long has two rows, and one play
        @Volatile var _listenSaved = 0.0
        @Volatile var _pausedSince: Double? = null
        @Volatile var _pausedAt: Double? = null  // since when the device is paused, whether a listen was open or not
        @Volatile var historyCursor: Long? = null  // Back past the start of the queue: the history row played last
        @Volatile var _quietEntry: Long? = null  // the queue entry that started playing while incognito
        @Volatile var _lastPoll = time.time()
        @Volatile var _lastWord = 0.0  // what a page or a client that plays last said, when it was counted
        var _wake = threading.Event()
        var _made = time.time()
        @Volatile var _endedForGood = false  // a browser that left: its thread ends (end_browser)
        @Volatile var _started = 0  // bumped on every start of a track: a poll begun before it is out of date
        @Volatile var _wentQuiet = true  // it did not play for a moment, while its queue was elsewhere and quiet too: what plays now was begun on the device
        @Volatile var _byHand: Pair<Double, Int>? = null  // since when it plays the shared queue of another one (time.monotonic), and that one's `_commands`
        @Volatile var _vanished = false  // it played, and has not answered since (`_gone`)
        @Volatile var _volumeTold = 0  // bumped after each change of the volume: a reading from before it is dropped
        var _volumeLock = threading.Lock()  // for the volume alone, as `lock` may be busy for seconds. Nothing else is taken inside
        @Volatile var _told = 0  // bumped after each command to the device (pause, play, stop): the same
        var clock = PositionClock()  // the precise position, for the VU meters
        @Volatile var _seekHold: SeekHold? = null  // a seek the device has not reported yet
        @Volatile var _sought: Sought? = null
        @Volatile var _goesOn: MutableList<Number?>? = null  // [when it was started, where it is to go on] for a track that does not play yet
        @Volatile var _spot: Spot? = null  // of the episode that plays
        @Volatile var _spotKept = 0.0  // when it was last kept, or the episode began; 0: it was moved since
        @Volatile var _spotSince = 0.0  // what was said by hand after this is the later word (podcasts.keep_place)
        @Volatile var _listened: Long? = null  // the entry of the episode that somebody has listened to: written down once
        @Volatile var _outlineFrom: Pair<Long, Double>? = null  // the entry of the episode that plays, and since when without a pause (server/episodewave.py)
        @Volatile var _leadsTo = 0.0  // where the track just started is to go on: until it is there, how far it got is no news
        @Volatile var _led = 0; @Volatile var _ledAt = 0.0  // how often it was sent there, and when
        var _jumps = threading.RLock()  // one jump after the other: each counts from where the one before leads
        @Volatile var outside = false  // of a browser that is not at home (server/access.py)
        @Volatile var listens = ""  // their profile, while it is whose
        @Volatile var whose = ""  // of somebody who signed in there: nobody else is given it (server/door.py)
        @Volatile var testing = false  // a device test has it (server/devicetest.py): no command either. `calibrating` is on too
        @Volatile var calibrating = false  // a timing calibration has the device (server/calibrate.py): no polling meanwhile
        @Volatile var _lastState: MutableMap<String, Dict> = sharedMap()  // each profile's, for pages that look while a command is on its way (glance)
        var lev = levelling.Leveller(this)  // volume levelling between albums (server/levelling.py)
        var sleep = sleeptimer.SleepTimer(this)  // server/sleeptimer.py
        @Volatile var _quietSince: Double? = null  // since when the device plays nothing (renderers.idle_sleep)
        @Volatile var _slept: Pair<Long, Double>? = null  // (entry, position) of our track when the device went to standby: it forgets
        @Volatile var _unheard: Long? = null  // the entry, an episode, that was current when the server started, until it plays or a device has a place in it
        @Volatile var _ready: Long? = null  // its entry, when a Pause held it while the device woke up: Play is for it, whatever the device has on
        @Volatile var _fresh = false  // it was chosen then, and never played: from its beginning
        @Volatile var _hushed = 0.0  // when: what the device plays by itself as it wakes up is paused about then
        @Volatile var _lead = 0.02
        @Volatile var _group: Pair<Set<String>, Double>? = null  // the Sonos group our music last played in, and when
        @Volatile var volumeDb: Double? = null  // the device's volume in dB, when it says (StreamMagic, a browser)
        // repeat (off, all: the queue starts over, one: the track again) and shuffle (the tracks after the current one in
        // a random order; _original keeps the order to go back to), kept with the queue
        @Volatile var repeat = "off"
        @Volatile var shuffle = false
        @Volatile var _original: MutableList<Long>? = null
        @Volatile var turns: MutableList<Int>? = null  // who takes turns with their songs, in the order they joined; None: nobody does (server/turns.py)
        @Volatile var turnsOf: Any? = null  // what they take turns in (server/jam.py): a player with an old one is behind
        @Volatile var handed = 0  // how often its queue went to another device
        @Volatile var _left: MutableSet<Int> = mutableSetOf()  // those of them who left: their number is never given again
        @Volatile var _ranOut = 0.0  // time.monotonic when the queue came to its end by itself, 0.0: it did not, or something else came since
        @Volatile var _silenced = 0.0  // since when Pause or Stop is the last word (time.time), 0.0: it is not. No guest of a jam starts music then
        @Volatile var _modes = Pair("off", false)  // repeat and shuffle, as they were before that
        @Volatile var _keptAt = 0.0  // when the queue was last saved before this start
        init {
            _loadQueue()
        }
        init {
            if (poll) {  // tests drive _poll() themselves
                threading.Thread(target = ::_loop, name = "player", daemon = true).start()
            }
        }

        // ── queue persistence ─────────────────────────────────

        /** Restore the queue saved before a restart, at the same position, paused (never starts playing by itself). */
        fun _loadQueue() {
            if (queueFile == null) {
                return
            }
            val saved: Dict
            try {
                saved = json.loads(queueFile!!.readText()) as Dict
                _keptAt = queueFile!!.stat().stMtime
            } catch (e: Exception) { if (e !is OSError && e !is ValueError) throw e
                return
            }
            val paths = (saved.get("paths", listOf<Any?>()) as List<*>).filterIsInstance<String>()
            var savedEntries = saved["entries"] as? List<*>
            if (!(savedEntries != null && len(savedEntries) == len(paths) && savedEntries.all { e -> e is Int || e is Long })) {
                savedEntries = null  // queue files from before entry ids were kept
            }
            var savedBy = saved["by"] as? List<*>
            if (!(savedBy != null && len(savedBy) == len(paths) && savedBy.all { b -> b is String })) {
                savedBy = List(len(paths)) { profiles.MAIN }  // queue files from before profiles: the first profile's
            }
            val ears_ = saved["ears"]
            val ears = if (ears_ is Map<*, *>) ears_ else dictOf()
            val ids = database.trackIdsByPath(paths.filter { p -> !p.startsWith(EPISODE) }, since = _keptAt)
            val episodes = paths.filter { p -> re.fullmatch(re.escape(EPISODE) + """[0-9]{12}\.\w{2,5}""", p) != null }.associate { p -> p to long(p.cut(len(EPISODE)).split(".")[0]) }
            if (episodes.isNotEmpty() && podcasts.ready()) {
                val there = podcasts.there(episodes.values.toList())
                ids.putAll(episodes.filter { (_, n) -> n in there })
            }
            var index: Int
            try {
                index = nearInt(saved.get("index", -1))
            } catch (e: Exception) { if (e !is TypeError && e !is ValueError) throw e
                index = -1
            }
            val queue = mutableListOf<Long>(); val keptEntries = mutableListOf<Long>(); val keptBy = mutableListOf<String>(); var newIndex = -1
            for ((i, p) in paths.withIndex()) {
                if (p in ids) {
                    if (i == index) {
                        newIndex = len(queue)
                    }
                    queue.add(ids.getValue(p))
                    keptBy.add(profiles.chosen(savedBy[i] as String))  // a profile deleted since: the first one
                    if (!savedEntries.isNullOrEmpty()) {
                        keptEntries.add(long(savedEntries[i]))
                    }
                }
            }
            if (!savedEntries.isNullOrEmpty()) {
                // same entry ids as before the restart: the renderer may still be playing one of our URLs (?e=<entry>)
                _reserveEntryIds(keptEntries)
                this.queue = keptEntries.zip(queue).zip(keptBy) { (e, t), b -> Entry(e, t, b) }.toMutableList()
            } else {
                this.queue = queue.zip(keptBy).map { (t, b) -> Entry(_newEntryId(), t, b) }.toMutableList()
            }
            val kinds = episodes.associate { (p, n) -> n to (EXTENSIONS.entries.firstOrNull { (_, ending) -> p.endsWith(ending) }?.key ?: "") }
            for (e in this.queue) {
                e.kind = kinds.get(e.track, "")
                val ear = ears[str(e.entry)]
                if (e.kind.isNotEmpty() && ear is String) {
                    e.ear = ear
                }
            }
            val guests = saved["guests"]
            for (e in if (guests is List<*>) this.queue else listOf()) {
                e.uncounted = (guests as List<*>).any { g -> eq(g, e.entry) }  // as the file gives them: Int, where an entry is a Long
            }
            this.index = if (newIndex >= 0) newIndex else if (queue.isNotEmpty() && index >= 0) minOf(index, len(queue) - 1) else -1
            ended = saved["ended"] == true
            val e = _current()
            if (e != null && podcasts.isOne(e.track)) {
                _unheard = e.entry
            }
            repeat = if (saved["repeat"] in REPEAT_MODES) saved.str("repeat") else "off"
            shuffle = saved["shuffle"] == true
            val original = saved["original"]
            _original = if (shuffle && original is List<*>) SharedList(original.filter { e -> e is Int || e is Long }.map { e -> long(e) }) else null
            sleep.restore(saved["sleep"])
            version += 1
            _savedVersion = version
        }

        fun _saveQueue() {
            if (queueFile == null || this.version == _savedVersion) {
                return
            }
            if (this.version == 0) {
                return  // nothing was ever in it: no file for each browser that looked in
            }
            val entries: List<Entry>
            var index: Int
            val version: Int
            val modes: Dict
            lock.hold {
                entries = queue.toList()
                index = this.index; version = this.version
                val (repeat, shuffle) = if (turns == null) Pair(this.repeat, this.shuffle) else _modes  // after a start nobody takes turns any more
                modes = dictOf("repeat" to repeat, "shuffle" to shuffle, "original" to _original, "ended" to ended, "sleep" to sleep.saved())
            }
            val paths = (moved.going + database.trackPaths(entries.map { e -> e.track })).toMutableMap()
            paths.putAll(entries.filter { e -> podcasts.isOne(e.track) }.associate { e -> e.track to "$EPISODE${e.track}${EXTENSIONS.getValue(e.kind or { UNKNOWN })}" })
            val kept = entries.filter { e -> e.track in paths }
            if (0 <= index && index < len(entries)) {  // a track before it has left the library: the place moves with the tracks
                index = minOf(entries.cut(0, index).count { e -> e.track in paths }, len(kept) - 1)
            }
            val ears = kept.filter { e -> e.ear.isNotEmpty() }.associate { e -> str(e.entry) to e.ear }
            val guests = kept.filter { e -> e.uncounted }.map { e -> e.entry }
            val data = dictOf(
                "udn" to renderers.said(udn or { "" }),
                "index" to index,
                "paths" to kept.map { e -> paths[e.track] },
                "entries" to kept.map { e -> e.entry },
                "by" to kept.map { e -> e.by },
                *(if (ears.isNotEmpty()) dictOf("ears" to ears) else dictOf()).pairs,
                *(if (guests.isNotEmpty()) dictOf("guests" to guests) else dictOf()).pairs,
                *modes.pairs,
            )
            val tmp = queueFile!!.withSuffix(".tmp")
            _writing.hold {  // the server's stop saves too, beside the player's own thread; the player's lock is never taken in here
                if (version < _savedVersion) {
                    return  // a newer one was written meanwhile
                }
                try {
                    tmp.parent.mkdir(parents = true, existOk = true)
                    tmp.writeText(json.dumps(data))
                    tmp.replace(queueFile!!)
                    _savedVersion = version
                } catch (e: OSError) {
                    error = "could not save the queue: ${_reason(e)}"
                }
            }
        }

        /** Outside: what is wrong with a file, never where it is. */
        fun _reason(e: Throwable): String {
            return if (whose.isNotEmpty() && e is OSError) (if (e.errno == null) null else e.strerror) or { traceback.typeName(e) } else str(e)
        }

        // ── renderer selection ────────────────────────────────

        /** Move this player to another device. The queue goes with it: what was playing goes on there from about the
         * same point and the previous device stops; a paused track waits on the new device (Play resumes where it was). */
        fun select(udn: String): Dict {
            val dev = renderers.get(udn)
            if (dev == null) {
                throw UpnpError("renderer not found, search again")
            }
            lock.hold {
                val moved = if (device != null && device!!.udn != udn) _handOver() else null
                if (device !== dev) {
                    connected = false  // until the first poll of the new device answers
                }
                device = dev
                error = ""
                nextQueued = null
                if (moved != null) {
                    _takeOver(moved)
                }
            }
            renderers.saveSettings("renderer_udn" to dev.udn, "renderer_location" to dev.location)
            _wake.set()
            return state()
        }

        fun _current(): Entry? {
            return if (0 <= index && index < len(queue)) queue[index] else null
        }

        /** (lock held) Somebody presses Play on a queue whose music is over: it ended, was stopped, or has been paused for so long that
         * its listen has ended too (PAUSE_ENDS_LISTEN). From `pos` on it is theirs, all of it when it repeats. While it plays, or is
         * paused for a moment, only a track they picked (`picked`: Next, Previous, a tap) changes that: `_picked`. Refused by the device:
         * it stays with who had it. */
        inline fun <T> _theirs(pos: Int, picked: Boolean = false, block: () -> T): T {
            val still = transport !in listOf("PLAYING", "TRANSITIONING", "PAUSED_PLAYBACK") || external || standby || _slept != null
            val longPaused = _longPaused()
            val who = profiles.chosen(profiles.current())
            val entries = if (repeat == "all") queue else queue.cut(pos)
            val over = still || longPaused
            val before = (if (over) entries else if (picked) _picked(pos, entries, who) else listOf()).filter { e -> (e.ear or { e.by }) != who }.map { e -> Triple(e, e.by, e.ear) }
            val heard = listenEntry
            if (before.isNotEmpty() && over) {
                _closeListen("stopped")
                listenEntry = null  // a listen of their own: what the other one heard of this track is not theirs
            }
            if (before.isNotEmpty()) {
                val episodes = before.filter { (e, _by, _ear) -> podcasts.isOne(e.track) }.map { (e, _by, _ear) -> e.track }
                val follows = if (episodes.isNotEmpty()) podcasts.followed(episodes, who) else setOf()
                for ((e, _by, _ear) in before) {
                    if (podcasts.isOne(e.track) && e.track !in follows) {
                        e.ear = who  // its file is still had through who put it here
                    } else {
                        e.by = who; e.ear = ""
                    }
                }
                version += 1  // saved with the queue
            }
            try {
                return block()
            } catch (error: UpnpError) {
                if (before.isNotEmpty()) {
                    for ((e, by, ear) in before) {
                        e.by = by; e.ear = ear
                    }
                    listenEntry = heard
                    version += 1
                }
                throw error
            }
        }

        fun _longPaused(): Boolean {
            return transport == "PAUSED_PLAYBACK" && _pausedAt != null && time.time() - _pausedAt!! > PAUSE_ENDS_LISTEN
        }

        /** (lock held) Whoever follows the podcast and takes over an episode from somebody who does not: their own place in it, None for all others. */
        fun _ownPlace(e: Entry): Double? {
            val who = profiles.chosen(profiles.current())
            return if (e.ear.isNotEmpty() && e.ear != who && podcasts.follows(e.track, who)) podcasts.beginsAt(e.track, who) else null
        }

        /** (lock held) `who` picks the track `pos` while the music goes on: what is theirs with it. All that follows (`entries`), when one
         * person queued it all from what plays now. When several did, each keeps their own. While their own music plays, going back gives them that track. */
        fun _picked(pos: Int, entries: List<Entry>, who: String): List<Entry> {
            if ((queue[pos].ear or { queue[pos].by }) == who) {
                return listOf()
            }
            val now = _current()
            if (len((queue.cut(maxOf(0, minOf(pos, index))) + entries).filter { e -> e.guest == 0 }.map { e -> _whose(e) }.toSet()) <= 1) {
                return entries
            }
            return if (now != null && (now.ear or { now.by }) == who && pos < index) listOf(queue[pos]) else listOf()
        }

        fun _playingOurs(): Boolean {
            return !external && 0 <= index && index < len(queue) && transport in listOf("PLAYING", "TRANSITIONING")
        }

        /** The device plays something: our queue, or another source. */
        fun _busy(): Boolean {
            return _playingOurs() || external && (now or { dictOf() }).get("state", "play") == "play"
        }

        /** It is heard now, whatever the source, as last seen (never asked, no lock). */
        fun sounds(): Boolean {
            val now = if (external) this.now else null
            return connected && (if (!now.isNullOrEmpty()) now["state"] == "play" else transport in listOf("PLAYING", "TRANSITIONING"))
        }

        /** (lock held) Give the queue away to another device: our track stops here (another source is left alone; `stop`
         * False: nothing is sent, the music has gone there by itself), what was heard stays in the history, and this player
         * is left empty. Returns what goes on elsewhere. */
        fun _handOver(stop: Boolean = true): Dict {
            val pausing = _pausing == _commands
            _newCommand(quiet = true)  // a Play still being tried again was for this device
            val ours = !external && 0 <= index && index < len(queue)
            var mode = ""
            if (ours && transport in listOf("PLAYING", "TRANSITIONING")) {
                mode = if (pausing && stop) "pause" else "play"  // a pause this device has not taken yet goes along
            } else if (ours && transport == "PAUSED_PLAYBACK") {
                mode = "pause"
            }
            if (stop && mode.isNotEmpty() && device != null) {
                try {
                    device!!.call(AVT, "Stop", "InstanceID" to 0)  // the music moves: this device goes quiet
                } catch (e: UpnpError) {
                    // unreachable: nothing to stop
                }
            }
            val moved = dictOf(
                "queue" to queue.toMutableList(),
                "index" to index,
                "cursor" to historyCursor,
                "at" to goesOnFrom(),
                "mode" to mode,
                "repeat" to repeat,
                "shuffle" to shuffle,
                "original" to _original,
                "ended" to ended,
                "ran_out" to _ranOut,
                "quiet" to _silenced,
                "sleep" to sleep.saved(),
                "turns" to Turns(turns, _left, _modes, turnsOf),
            )
            if (turns != null) {  // they go along
                turns = null; _left = mutableSetOf(); repeat = _modes.first; shuffle = _modes.second
            }
            handed += 1
            _closeListen("stopped")  // Play resumes from it
            _leadsTo = 0.0; _asking = null
            listenEntry = null
            lev.cancel()  // a volume change waiting for the end of this album
            sleep.cancel()  // it goes with the music
            _slept = null; _ready = null
            _started += 1  // a poll still in flight is out of date
            queue = mutableListOf(); index = -1; historyCursor = null; ended = false
            version += 1
            transport = "NO_MEDIA_PRESENT"; position = 0.0; duration = 0.0
            external = false; now = null; wasPlaying = false; userStopped = true; nextQueued = null
            _group = null
            _wentQuiet = false; _byHand = null
            return moved
        }

        /** (lock held) Take a queue handed over by _hand_over: it plays on from about the same point, or waits paused. */
        fun _takeOver(moved: Dict) {
            var moved = moved
            _closeListen("stopped")
            listenEntry = null; _asking = null; _unaskedAt = 0.0
            if (!podcasts.ready()) {  // turned off while the queue was on its way
                moved = _withoutEpisodes(moved)
            }
            var staying: List<Entry>? = null
            if (turns != null && (moved["turns"] as Turns?)?.turns == null) {  // they go on here, with what comes
                staying = queue.cut(index + 1).filter { e -> e.guest != 0 }
                val here = Turns(turns, _left, Pair(moved.str("repeat", "off"), moved.flag("shuffle", false)), turnsOf)
                moved = dictOf(*moved.pairs, "queue" to moved.list<Entry>("queue") + staying, "repeat" to "off", "shuffle" to false, "original" to null, "turns" to here)
            }
            queue = moved.list("queue"); index = moved.int("index"); historyCursor = moved.longOrNull("cursor")
            repeat = moved.str("repeat", "off"); shuffle = moved.flag("shuffle", false); _original = moved.listOrNull("original")
            ended = moved.flag("ended", false)
            _ranOut = moved.num("ran_out", 0.0); _silenced = moved.num("quiet", 0.0)
            val (turns_, left_, modes_, turnsOf_) = moved.get("turns", Turns(null, mutableSetOf(), Pair("off", false), null)) as Turns; turnsOf = turnsOf_  // whose they are first: a jam looks without the lock
            turns = turns_; _left = left_; _modes = modes_
            if (!staying.isNullOrEmpty()) {
                _inTurn()
            }
            if (truthy(moved["sleep"])) {
                sleep.restore(moved["sleep"])
            }
            _slept = null; _ready = null
            version += 1
            error = ""; nextQueued = null
            try {
                if (moved.str("mode") == "play") {
                    _playAt(index)
                    if (moved.num("at") >= 5) {
                        _seekOncePlaying(moved.num("at"))
                    }
                } else if (moved.str("mode") == "pause") {  // the track waits on this device, stopped, and Play resumes where it was
                    val (url, meta) = _item(index)
                    _dev().call(AVT, "SetAVTransportURI", "InstanceID" to 0, "CurrentURI" to url, "CurrentURIMetaData" to meta)
                    _started += 1
                    transport = "STOPPED"
                    _halt()
                }
            } catch (e: UpnpError) {
                error = str(e)
            }
        }

        /** (lock held) A queue handed over by _hand_over, whose music is here already: nothing is sent to the device. */
        fun _playsAlready(moved: Dict, duration: Double, position: Double) {
            _takeOver(dictOf(*moved.pairs, "mode" to ""))
            transport = "PLAYING"; external = false; now = null; userStopped = false
            this.duration = duration; this.position = position; lastPlayingPosition = position
            _started += 1
        }

        /** A page (or a client that plays by itself) reports what it plays, and nothing was told to it yet: the server started again, or had
         * forgotten this browser after a long silence. When it is a place in this browser's own queue, at the very address it was given for
         * it, it goes on as it is, and the queue with it. False: anything else, and it is told that nothing plays.
         *
         * What has gone quiet meanwhile, waiting for the server or at the end of its track, sounds again only when the server was not away for
         * long: nobody expects music the next morning. Nor does it when the hour of the sleep timer has passed: then it is paused.
         * A page says for hours that its track is over, also when that was the end of the music (the queue's, the sleep timer's). So the next track
         * starts only when the start cut off this browser's listen of that very track: it was not over yet when the server was last there. */
        fun goesOn(dev: browser.BrowserDevice, tab: String, report: Dict): Boolean {
            val state = report["state"]
            if (!dev.untouched || browser.counters(report) == null || state !in listOf("PLAYING", "TRANSITIONING", "PAUSED_PLAYBACK", "ENDED")) {
                return false
            }
            lock.hold {
                val pos = _entryPos(str(report["uri"] or { "" }))
                if (pos == null) {
                    return false
                }
                val was = index; device = dev; index = pos
                var quiet = sleep.missed != 0.0
                if (state in listOf("TRANSITIONING", "ENDED") && !quiet) {
                    val e = if (0 <= was && was < len(queue)) queue[was] else queue[pos]
                    val who = profiles.chosen(e.by); val episode = podcasts.isOne(e.track)
                    val cut = if (episode) podcasts.heardAt(e.track, who) else history.cutAt(e.track, dev.name, who)
                    quiet = time.time() - maxOf(cut, _keptAt) > AWAY_SHORT
                    if (state == "ENDED") {
                        quiet = quiet || ended || pos != was || cut == 0.0
                        // two browsers can have one name, and the same track last: this queue was saved when the track began, at the latest
                        var length: Double? = null
                        quiet = quiet || time.time() - _keptAt > AWAY_SHORT + (_track(e.track) or { dictOf("duration" to 0) }).num("duration").also { length = it }
                        if (episode && !quiet && length!! != 0.0 && e.ear.isEmpty() && !_incognito(who)) {
                            podcasts.keepPlace(e.track, who, length!!, length!!, cut)
                        }
                    }
                }
                val then = if (state == "ENDED" && !quiet) _nextPos() else null
                val uri = try {
                    _item(pos).first
                } catch (e: UpnpError) {  // no longer in the library
                    ""
                }
                if (uri != report["uri"] || state == "ENDED" && then == null || !dev.takeWord(tab, report, uri, state != "PAUSED_PLAYBACK" && !quiet)) {
                    index = was
                    return false
                }
                if (pos != was || sleep.missed != 0.0) {
                    version += 1  // saved
                }
                _told += 1  // a poll that asked before is out of date
                ended = false; userStopped = false; sleep.missed = 0.0
                nextQueued = null  // a device made anew was not told of it
                try {
                    if (then != null) {
                        _playAt(then)
                    } else {
                        _queueNext()  // at once: near the end of a track, the page needs it to go on without a gap
                    }
                } catch (e: UpnpError) {
                    error = str(e)
                }
            }
            _wake.set()
            return true
        }

        /** Take this player's device (or the saved one) once discovery has found it. */
        fun restore() {
            val udn = if (this.udn != null) this.udn else renderers.loadSettings().strOrNull("renderer_udn")
            if (!udn.isNullOrEmpty() && device == null && renderers.get(udn) != null) {
                device = renderers.get(udn)
            }
        }

        /** The device as it is known now: taken when there is none yet, and the new one when it was found or made again. False: none yet, or
         * only just now. */
        fun follow(): Boolean {
            if (device == null) {
                restore()
                return false
            }
            val fresh = renderers.get(device!!.udn)
            if (fresh != null && fresh !== device) {
                device = fresh  // found again at a new address (DHCP, reboot), or a browser that came back
            }
            return true
        }

        fun _dev(): Device {
            if (device == null) {
                throw UpnpError("no renderer selected")
            }
            return device!!
        }

        // ── URLs and metadata ─────────────────────────────────

        fun _baseUrl(): String {
            if (browser.isBrowser(device)) {
                return ""  // the page fetches from the server it was loaded from: relative URLs
            }
            val host = config.PUBLIC_HOST or { ssdp.localIpTowards(_dev().host) }
            return "http://$host:${config.HTTP_PORT}"
        }

        /** (url, DIDL-Lite) for queue position pos. */
        fun _item(pos: Int): Pair<String, String> {
            val e = queue[pos]
            val t = _track(e.track)
            if (t.isNullOrEmpty()) {
                throw UpnpError("track no longer in the library")
            }
            if (podcasts.isOne(e.track)) {
                if (!podcasts.ready()) {
                    throw UpnpError("podcasts are turned off")
                }
                val kind = podcastrelay.knownKind(e.track) or { e.kind or { UNKNOWN } }; e.kind = kind
                val url = "${_baseUrl()}/media/${e.track}${EXTENSIONS.getValue(kind)}?e=${e.entry}"
                val art = if (truthy(t["art_hash"])) "${_baseUrl()}/art/${s(t["art_hash"])}-800.jpg" else ""
                return Pair(url, didl(url, kind, t.str("title"), t.str("artist"), t.str("album"), art, t.num("duration"), itemId = str(e.track), byTime = false))
            }
            val album = database.albumHead(t.long("album_id"))
            val ext = "." + t.str("path").rsplit(".", 1).last().lower()
            val base = _baseUrl()
            val url = "$base/media/${s(t["id"])}$ext?e=${e.entry}"
            val art = if (truthy(album["art_hash"])) "$base/art/${s(album["art_hash"])}-800.jpg" else ""
            val meta = didl(
                url,
                MIME.get(ext, "audio/*"),
                t.str("title"),
                t.str("artist"),
                album.get("title", t["album"]) as String,
                art,
                t.num("duration"),
                itemId = str(t["id"]),
                byTime = ext != ".m4a",
            )
            waveform.prefetch(libraries.resolve(t.str("path")), t.num("duration"), outside)  // the seek bar is ready when the track starts
            return Pair(url, meta)
        }

        /** The place in the queue that a media URL was made for. No other place, also not one with the same track. */
        fun _entryPos(uri: String?): Int? {
            val m = re.search("""/media/(\d+)\.\w+\?e=(\d+)""", uri or { "" })
            val (track, entry) = if (m != null) Pair(m[1]!!.toLongOrNull(), m[2]!!.toLongOrNull()) else Pair(0L, 0L)  // null: too long, and like no other
            return if (m != null) queue.withIndex().firstOrNull { (_, e) -> e.entry == entry && e.track == track }?.index else null
        }

        /** One of our tracks that this device was given as its next, and that has left the queue since. */
        fun _wasGiven(uri: String): Boolean {
            val m = if (_isOurHost(uri)) re.search("""/media/\d+\.\w+\?e=(\d+)""", uri or { "" }) else null
            return m != null && m[1]!!.toLongOrNull() in _given
        }

        /** Queue position of the entry a media URL points to, or None if it is not (or no longer) in the queue. */
        fun _queuePos(uri: String?): Int? {
            val m = re.search("""/media/(\d+)\.\w+\?e=(\d+)""", uri or { "" })
            if (m == null) {
                return null
            }
            val track = m[1]!!.toLongOrNull(); val entry = m[2]!!.toLongOrNull()
            val queue = this.whole; val index = this.index  // asked without the lock too: the queue may be another one a moment later
            val pos = queue.withIndex().firstOrNull { (_, e) -> e.entry == entry }?.index
            if (pos != null && queue[pos].track == track) {
                return pos
            }
            // an entry id we do not know (queue restored from an older file): the current track if it is that track
            if (0 <= index && index < len(queue) && queue[index].track == track) {
                return index
            }
            return null
        }

        // ── commands ──────────────────────────────────────────

        /** (lock held) A change of the queue made for a track that is to play now: put back when the device refuses it or does not answer. */
        inline fun <T> _orAsBefore(block: () -> T): T {
            val queue = this.queue.toMutableList(); val index = this.index; val original = _original; val cursor = historyCursor; val shuffle = this.shuffle
            try {
                return block()
            } catch (e: UpnpError) {
                this.queue = queue; this.index = index; _original = original; historyCursor = cursor; this.shuffle = shuffle
                version += 1
                throw e
            }
        }

        fun _roomFor(tracks: Int) {
            if (whose.isNotEmpty() && tracks > MOST_OUTSIDE) {
                throw UpnpError("from outside, a queue holds $MOST_OUTSIDE tracks at most")
            }
        }

        /** Somebody who signed in: what is in their queue is their profile's, also when the owner has just given them another one. */
        fun listensAs(profile: String) {
            lock.hold {
                if (listens == profile) {
                    return
                }
                listens = profile
                if (queue.any { e -> e.by != profile }) {
                    _closeListen("stopped")
                    listenEntry = null  // what the one before heard of this track stays theirs
                    for (e in queue) {
                        e.by = profile; e.ear = ""
                    }
                    version += 1
                }
            }
        }

        /** An episode of a podcast that the request's profile follows (else podcasts.NotHere), from its place, or from `at`: alone in the queue. */
        fun playEpisode(episode: Any?, fromStart: Boolean = false, at: Double? = null): Dict {
            var at = at
            val address = podcasts.address(episode, mine = true)
            val episode = long(episode)  // a whole number, or there is no address
            val long = if (at != null && at != 0.0) (podcasts.asTrack(episode) or { dictOf() }).numOrNull("duration") or { 0.0 } else 0.0
            if (at != null && long != 0.0) {
                at = minOf(at, maxOf(0.0, long - podcasts.END_MARGIN))
            }
            val number = _newCommand()  // before its publisher is asked: a Pause pressed meanwhile is the later word
            try {
                podcastrelay.file(episode, address)  // no lock held: it may take seconds. What it is, and whether it is there at all
            } catch (e: podcastrelay.Failed) {
                throw UpnpError(if (e.status == 503) "too many episodes play at once" else "this episode cannot be had from its publisher now")
            }
            return playTracks(listOf(episode), at = if (fromStart) 0.0 else at, number = _chooses(number))
        }

        /** Not in Python. A radio station, live (server/radio.kt). The queue stays where it is, and Play goes on with it once the radio was stopped. */
        fun playStation(id: Long): Dict {
            val on = radio.station(id)  // or NotHere
            val number = _chooses(_newCommand())
            _wakeFor(number)
            lock.hold {
                val held = _holds(number)
                if (held || number < _chosen) {
                    return state()  // held by a Pause, or other music was chosen, while the device woke up
                }
                val dev = _dev(); val before = station
                val url = "${_baseUrl()}/media/${radio.NUMBERS + id}.${radiosound.codecOf(on.str("kind"))}"
                station = on  // from now on its stream is answered: the device asks for it before it has answered us
                try {
                    dev.call(AVT, "SetAVTransportURI", "InstanceID" to 0, "CurrentURI" to url, "CurrentURIMetaData" to didl(url, on.str("kind"), on.str("name"), "", "", if (on.str("art_hash").isNotEmpty()) "${_baseUrl()}/art/${on.str("art_hash")}-800.jpg" else "", byTime = false))
                    dev.call(AVT, "Play", "InstanceID" to 0, "Speed" to "1")
                } catch (e: UpnpError) {
                    station = before
                    throw e
                }
                lev.cancel(); lev.nothingToLevel()
                _closeListen("stopped"); listenEntry = null
                val entry = _current()
                if (entry != null && _slept == null) {
                    _slept = Pair(entry.entry, if (external) 0.0 else goesOnFrom())  // as after a sleep: the device has it no more, and it goes on from there
                }
                _seekHold = null; _asking = null; _untold = null; _unheard = null; nextQueued = null
                _started += 1  // a look still under way is about what was before
                _startedAt = time.time()
                wasPlaying = false; ended = false; error = ""
                transport = "TRANSITIONING"; position = 0.0; duration = 0.0
                external = true; now = _onAir(on)
                clock.reset()
                _wake.set()
                return state()
            }
        }

        /** What a page is told of a station that plays, in the place of another source's words. */
        fun _onAir(on: Dict): Dict {
            val song = radiorelay.title(on.long("id"))
            return dictOf(
                "title" to on["name"], "artist" to song, "album" to "", "source" to "Radio", "duration" to 0, "position" to 0.0, "art_url" to "", "state" to "play",
                "encoding" to "${radiosound.codecOf(on.str("kind")).upper()} ${s(on["kbps"])} kbit/s",
            )
        }

        /** (lock held) The radio is off here: our queue stands where it was. */
        fun _offAir() {
            if (station != null) {
                station = null; external = false; now = null; position = _slept?.second ?: 0.0
            }
        }

        fun _isStation(uri: String): Boolean {
            val on = station ?: return false
            return uri.endsWith("/media/${radio.NUMBERS + on.long("id")}.${radiosound.codecOf(on.str("kind"))}") && _isOurHost(uri)
        }

        /** `shuffle`: switched on with it; as it was, otherwise. `start` None: from any of them when shuffled, else from the first.
         * `at`, `number`: from play_episode. */
        fun playTracks(trackIds: List<Long>, start: Int? = 0, shuffle: Boolean = false, at: Double? = null, number: Int = 0): Dict {
            var number = number
            var shuffle = shuffle
            var start = start
            var trackIds = trackIds
            if (trackIds.isEmpty()) {
                throw UpnpError("nothing to play")
            }
            _roomFor(len(trackIds))
            if (number == 0 && trackIds.any { podcasts.isOne(it) }) {
                number = _newCommand()  // before a publisher is asked, as in play_episode
                start = if (start != null) maxOf(0, minOf(start, len(trackIds) - 1)) else if (shuffle) random.randrange(len(trackIds)) else 0
                val wanted = start; start = _toBeHad(trackIds, start, number)
                if (start != wanted) {
                    val t = _track(trackIds[wanted])
                    _notice = Pair("${s(if (!t.isNullOrEmpty()) t["title"] else "An episode")} could not be had: on to the next one", time.time() + NOTICE_SECONDS)
                }
                _chooses(number)
            }
            number = number or { _chooses(_newCommand()) }
            _wakeFor(number)
            lock.hold { _orAsBefore {
                val held = _holds(number)
                if (number < _chosen) {
                    return state()  // other music was chosen while the device woke up
                }
                if (trackIds.any { podcasts.isOne(it) } && !podcasts.ready()) {
                    throw UpnpError("podcasts are turned off")  // while the device woke up
                }
                val guests = if (turns != null) queue.cut(index + 1).filter { e -> e.guest != 0 } else listOf()  // theirs stay
                if (turns != null && shuffle) {  // in any order, but the turns go on
                    start = if (start == null) random.randrange(len(trackIds)) else maxOf(0, minOf(start!!, len(trackIds) - 1))
                    val rest = (trackIds.cut(0, start!!) + trackIds.cut(start!! + 1)).toMutableList()
                    random.shuffle(rest)
                    trackIds = listOf(trackIds[start!!]) + rest; start = 0; shuffle = false
                }
                queue = (_entries(trackIds) + guests).toMutableList()
                version += 1
                historyCursor = null
                this.shuffle = this.shuffle || shuffle
                if (start == null) {
                    start = if (shuffle) random.randrange(len(queue)) else 0
                }
                start = maxOf(0, minOf(start!!, len(trackIds) - 1))
                if (this.shuffle) {  // the track asked for first, the others after it in a random order
                    _original = SharedList(queue.map { e -> e.entry })
                    val first = queue.removeAt(start!!)
                    random.shuffle(queue)
                    queue.add(0, first)
                    start = 0
                }
                if (!held) {
                    return _playAt(start!!, at)
                }
                _standReady(start!!, at)
            } }
            return _quiet(number)
        }

        /** Play an album from position start, or from track_id when given (e.g. a search result). */
        fun playAlbum(albumId: Long, start: Int = 0, trackId: Long? = null): Dict {
            var start = start
            val album = database.getAlbum(albumId)
            if (album.isNullOrEmpty()) {
                throw UpnpError("album not found")
            }
            val ids = album.list<Dict>("tracks").map { t -> t.long("id") }
            if (trackId != null && trackId in ids) {
                start = ids.indexOf(trackId)
            }
            return playTracks(ids, start)
        }

        /** `at`: where an episode begins; None: at its place. `asked`: its publisher was. */
        fun _playAt(pos: Int, at: Double? = null, asked: Boolean = false): Dict {
            val dev = _dev()
            if (!asked && _toBeAsked(queue[pos])) {
                return _askFirst(pos, at)
            }
            val (url, meta) = _item(pos)
            lev.cancel()
            _seekHold = null  // another track: a seek made in the previous one is over
            val album = _albumOf(pos)
            if (album != null && (album != lev.albumKey || lev.carried)) {
                lev.albumStarts(album)  // before Play: the album starts at its level
            } else if (podcasts.isOne(queue[pos].track)) {
                lev.nothingToLevel()
            }
            times.step("sent")
            dev.call(AVT, "SetAVTransportURI", "InstanceID" to 0, "CurrentURI" to url, "CurrentURIMetaData" to meta)
            dev.call(AVT, "Play", "InstanceID" to 0, "Speed" to "1")
            times.step("taken")
            _said = Pair("play", time.time()); _startedAt = time.time()
            _isOn(pos)
            _untold = queue[pos].entry
            val begins = if (!podcasts.isOne(queue[pos].track)) 0.0 else if (at == null) _beginsAt(pos) else at
            if (begins != 0.0) {
                _seekOncePlaying(begins)
            }
            _wake.set()
            return state()
        }

        /** (lock held) The entry there is what plays from now on, whatever was before. */
        fun _isOn(pos: Int) {
            // the renderer took the new track: the previous listen ends (skipped, or finished when it was at the end)
            _closeListen("skipped")
            if (pos != index) {
                version += 1  // saved with the queue, and an open queue shows it
            }
            index = pos; position = 0.0; duration = 0.0; nextQueued = null
            transport = "TRANSITIONING"  // until a poll sees the new track: a resume seek must not hit the previous one
            lastPlayingPosition = 0.0
            listenEntry = null  // a new start of the same entry counts again
            _slept = null; _ready = null; _unheard = null; sleep.missed = 0.0
            _started += 1
            _asking = null; _unaskedAt = 0.0
            _untold = null; _silentStart = null; _anew = null
            wasPlaying = false  // what played before it says nothing about this one
            userStopped = false; external = false; error = ""; ended = false
            station = null
            _leadsTo = 0.0
            _spotSince = time.time(); _spotKept = _spotSince
            _led = 0
            _inTurn()
        }

        /** Where an episode begins for whoever it plays for. Music: at its start. */
        fun _beginsAt(pos: Int): Double {
            val e = queue[pos]
            return if (podcasts.isOne(e.track) && e.ear.isEmpty()) podcasts.beginsAt(e.track, profiles.chosen(e.by)) else 0.0
        }

        /** (lock held) The position for a page. After a start of the server a device mostly has nothing of ours: then it is where Play goes on in an
         * episode, looked up anew each time. Only shown: whatever is done goes by what the device says. */
        fun _shownAt(): Double {
            val e = _current()
            if (e == null || e.entry != _unheard || position != 0.0 || external || ended) {
                return position
            }
            // one that is awake and paused has it, at its beginning: Play alone goes on from there
            val beginsAnew = standby || _slept != null || transport in listOf("STOPPED", "NO_MEDIA_PRESENT", "")
            return if (beginsAnew) _beginsAt(index) else position
        }

        /** (lock held) Where the music goes on after it was taken off: where it is, or, for an episode that has not come to its place yet, there. */
        fun goesOnFrom(): Double {
            val e = _current()
            val waits = e != null && podcasts.isOne(e.track) && position < _leadsTo - LED_NEAR
            return if (waits) _leadsTo else position
        }

        /** (lock held) Chosen, but Pause was pressed before it could start: the current track, not started. Play starts it, at `at` or
         * from its beginning (an episode: its place). */
        fun _standReady(pos: Int, at: Double? = null) {
            var at = at
            lev.cancel()
            _seekHold = null; _asking = null
            _offAir()
            _closeListen("stopped")
            version += 1
            at = if (at == null) _beginsAt(pos) else at
            index = pos; position = at; duration = 0.0; nextQueued = null
            val entry = queue[pos].entry
            _unheard = null
            _slept = Pair(entry, at); _ready = entry; _fresh = at == 0.0  // as after a sleep: the device does not have it
            _hushed = time.time()
            listenEntry = null
            _started += 1  // a poll still in flight describes what was before
            wasPlaying = false; error = ""; ended = false
            _inTurn()
            _halt()
            _wake.set()
        }

        /** Play, Next or Back that woke the device, held by a Pause: all is as it was when it went to sleep. */
        fun _stays(number: Int): Dict {
            lock.hold {
                _staysPut()
            }
            return _quiet(number)
        }

        /** (lock held) Our music stands ready where it was. */
        fun _staysPut(): Dict {
            if (_slept != null) {
                _fresh = _fresh && _isReady()  // chosen while it slept, and held before
                _ready = _slept!!.first; _hushed = time.time()
            }
            return state()
        }

        /** The current track was held by a Pause while the device woke up: Play, Next and Back are for our music, not for the radio it has on. */
        fun _isReady(): Boolean {
            val slept = _slept  // asked without the lock too
            return _ready != null && slept != null && _ready == slept.first
        }

        /** Held by a Pause: also what the device plays by itself as it wakes up (the radio it had, say). Not what was asked for since. */
        fun _quiet(number: Int): Dict {
            if (number == _commands && (external || transport in listOf("PLAYING", "TRANSITIONING"))) {
                suppress<UpnpError> {
                    return _pause(number)
                }
            }
            return state()
        }

        /** (lock held) The queue position that plays after the current one: the next, the first again (repeat all), the
         * same one (repeat one), or None at the end, which the sleep timer may have put here. */
        fun _nextPos(sleep: Boolean = true): Int? {
            if (!(0 <= index && index < len(queue))) {
                return null
            }
            if (sleep && this.sleep.endsHere()) {
                return null
            }
            if (repeat == "one" && !podcasts.isOne(queue[index].track)) {
                return index
            }
            return _after(index)
        }

        /** (lock held) What follows that place, whatever plays; after some episodes in a row that could not be had, only music. */
        fun _after(pos: Int): Int? {
            val music = _missing >= MISSING_MOST
            val after = _firstThere(pos + 1, music)
            if (after != null) {
                return after
            }
            return _overAgain(music)
        }

        /** (lock held) The first place in the queue, from this one on, whose track is still in the library: the others are passed over.
         * `music`: episodes too. */
        fun _firstThere(start: Int, music: Boolean = false): Int? {
            if (start < len(queue) && !(music && podcasts.isOne(queue[start].track)) && !_track(queue[start].track).isNullOrEmpty()) {
                return start
            }
            for (n in start until len(queue) step 500) {  // not one by one: a whole folder may have gone
                val some = queue.cut(n, n + 500)
                var there: Set<Long> = database.trackPaths(some.filter { e -> !podcasts.isOne(e.track) }.map { e -> e.track }).keys
                val episodes = some.filter { e -> podcasts.isOne(e.track) }.map { e -> e.track }
                if (!music && episodes.isNotEmpty() && podcasts.ready()) {
                    there = there + podcasts.there(episodes)
                }
                for ((i, e) in some.withIndex()) {
                    if (e.track in there) {
                        return n + i
                    }
                }
            }
            return null
        }

        /** (lock held) Where the queue begins again when it repeats. Episodes alone do not: after the last one it is quiet. */
        fun _overAgain(music: Boolean = false): Int? {
            if (repeat == "off" || queue.isEmpty()) {
                return null
            }
            if (queue.any { e -> podcasts.isOne(e.track) }) {
                val here = _current()
                val first = if (repeat == "one" && here != null && podcasts.isOne(here.track)) null else _firstThere(0, music = true)
                if (first == null) {
                    return null
                }
                if (music) {
                    return first
                }
            }
            return _firstThere(0)
        }

        // ── an episode's turn ─────────────────────────────────

        /** An episode's publisher is asked what its file is, and whether it is there, only now that its turn has come. A page's own player asks by itself. */
        fun _toBeAsked(e: Entry): Boolean {
            if (!podcasts.isOne(e.track) || browser.isBrowser(device)) {
                return false
            }
            return !(podcastrelay.knownKind(e.track).isNotEmpty() && podcasts.follows(e.track, profiles.chosen(e.by)))
        }

        /** (lock held) The episode there is on from now, as a track is that the device still loads: what played before it stops, and what is
         * pressed is about this one. It starts when its publisher has answered, which no lock waits for. */
        fun _askFirst(pos: Int, at: Double?): Dict {
            try {  // also one that was last seen stopped: it may have been started since
                _dev().call(AVT, "Stop", "InstanceID" to 0)
            } catch (e: UpnpError) {
                if (!(e.code.isNotEmpty() || e.status != 0)) {
                    throw e  // it does not answer; one that says no plays another source, which ends when the episode starts
                }
            }
            lev.cancel()
            lev.nothingToLevel()
            clock.reset()
            _seekHold = null; _goesOn = null
            _isOn(pos)
            val e = queue[pos]
            position = if (at == null) _beginsAt(pos) else at
            val asked = Asked(e, position); _asking = asked
            threading.Thread(target = ::_ask, args = listOf(asked, e.track, profiles.chosen(e.by)), daemon = true).start()
            return state()
        }

        fun _ask(asked: Asked, episode: Long, who: String) {
            var there = false
            try {
                try {
                    if (podcasts.ready() && podcasts.follows(episode, who)) {
                        _lookAt(episode, podcasts.address(episode, mine = false), BUSY_SECONDS, { _asking === asked })
                        there = true
                    }
                } catch (e: Exception) { if (e !is podcasts.NotHere && e !is podcastrelay.Failed && e !is sqlite3.Error) throw e }
            } finally {
                lock.hold {
                    if (_asking === asked) {  // else something else was wanted meanwhile
                        _answered(asked, there)
                    }
                }
                _wake.set()
            }
        }

        /** Its publisher is asked. While all places there are taken, by what was tapped just before say, it waits for one: busy is not gone. */
        fun _lookAt(episode: Long, address: String, seconds: Double, wanted: () -> Boolean) {
            val until = time.monotonic() + seconds
            while (true) {
                try {
                    podcastrelay.file(episode, address)
                    return
                } catch (e: podcastrelay.Failed) {
                    if (e.status != 503 || time.monotonic() > until || !wanted()) {
                        throw e
                    }
                }
                time.sleep(0.25)
            }
        }

        /** (lock held) */
        fun _answered(asked: Asked, there: Boolean) {
            _asking = null; transport = "STOPPED"
            try {
                val nxt = if (there) null else _notHad()
                if (there) {
                    _playAt(index, asked.at, asked = true)
                } else if (nxt != null) {
                    _playAt(nxt)
                } else {
                    _endOfQueue()
                    _ranOut = 0.0
                    ended = false  // it was not heard: Play tries it again
                }
            } catch (e: UpnpError) {
                error = str(e)
                _halt()  // it stays the current one, for Play to try again
            }
        }

        /** (lock held) The episode that is on cannot be had: what comes in its stead, and it is said. */
        fun _notHad(): Int? {
            _missing += 1
            val t = _track(queue[index].track)
            val nxt = _after(index)
            val told = "${s(if (!t.isNullOrEmpty()) t["title"] else "An episode")} could not be had"
            if (nxt != null) {
                _notice = Pair("$told: on to the next one", time.time() + NOTICE_SECONDS)
            } else {
                error = if (_missing < 2) told else "$_missing episodes in a row could not be had"; _notice = Pair("", 0.0)
            }
            return nxt
        }

        /** (lock held) Pause, Stop or sleep while its publisher is asked: the episode does not start, and waits for Play at its place. */
        fun _unasked(): Boolean {
            if (_asking == null) {
                return false
            }
            _standReady(index, _asking!!.at)
            transport = "STOPPED"; _unaskedAt = time.time()
            return true
        }

        /** (lock held) The device played, was just told to seek, and now says that it stopped, or that it has nothing: it opens the file anew (an episode:
         * at its publisher), which takes a moment. No news: it is on its way, and the next jump counts from where this one leads. At the end of
         * the track, or after a while, it is believed. */
        fun _silentAfterASeek(transport: String, uri: String, other: Dict?): Boolean {
            val s = _sought
            if (s == null) {
                return false
            }
            val now = time.time()
            if (
                !(0 <= now - s.at && now - s.at < SILENT)
                || Pair(s.started, s.told) != Pair(_started, _told)
                || external
                || userStopped
                || !(0 <= index && index < len(queue))
                || this.transport !in listOf("PLAYING", "TRANSITIONING")  // paused: Play is to start it anew where the device has nothing
            ) {
                _sought = null
                return false
            }
            if (transport !in listOf("STOPPED", "NO_MEDIA_PRESENT", "TRANSITIONING") || uri.isNotEmpty() && _queuePos(uri) != index) {
                return false
            }
            if (transport == "TRANSITIONING" && uri.isNotEmpty()) {
                return false  // it says so itself
            }
            val track = _track(queue[index].track)
            if (!other.isNullOrEmpty() && other["state"] == "play" && !_isCalled(other, track)) {
                return false  // another source is on
            }
            val length = duration or { (if (!track.isNullOrEmpty()) track.numOrNull("duration") else null) or { 0.0 } }
            if (0 < length && length <= s.target + now - s.at + END_MARGIN) {
                return false  // the track is over
            }
            if (_seekHold != null) {
                _seekHold!!.at = now; _seekHold!!.seen = now
            } else {  // it had reported its new place already, and played on from there
                val at = if (this.transport == "PLAYING") clock.position(now) else null
                _holdSeek(if (at == null) position else at, index, now)
            }
            this.transport = "TRANSITIONING"
            lastPlayingPosition = position  // not the place before a jump back from the end
            _lastPoll = now  // nobody hears it meanwhile
            return true
        }

        /** (lock held) An episode was paused before it started, and the device is seen with our track before it, which it was told to stop: no
         * news, it is slow. When it plays on after a while, it is told once more. Long after, somebody started it there. */
        fun _stillTheOneBefore(transport: String, qpos: Int?): Boolean {
            val since = time.time() - _unaskedAt
            if (!(0.0 <= since && since < SETTLES * 4)) {
                _unaskedAt = 0.0
                return false
            }
            if (transport !in listOf("PLAYING", "TRANSITIONING") || qpos == null || qpos == index) {
                _unaskedAt = 0.0
                return false
            }
            if (since >= SETTLES) {
                _unaskedAt = 0.0
                suppress<UpnpError> {  // refused: it is shown as it is
                    _dev().call(AVT, "Pause", "InstanceID" to 0)
                }
            }
            return true
        }

        /** Where a new queue begins that is asked for from `start`, an episode: there, or at the next one that can be had. No lock is held. */
        fun _toBeHad(trackIds: List<Long>, start: Int, number: Int): Int {
            for (n in start until len(trackIds)) {
                if (!podcasts.isOne(trackIds[n])) {
                    return n
                }
                if (n - start >= MISSING_MOST) {
                    continue
                }
                try {
                    _lookAt(trackIds[n], podcasts.address(trackIds[n], mine = true), BUSY_SECONDS / 7, { number == _commands })
                    return n
                } catch (e: Exception) { if (e !is podcasts.NotHere && e !is podcastrelay.Failed) throw e }
                if (number != _commands) {  // paused, or something else was chosen meanwhile
                    return start
                }
            }
            throw UpnpError("this episode cannot be had from its publisher now")
        }

        /** Send the following entry with SetNextAVTransportURI, again whenever the queue edit changed it. The same track
         * again (repeat one, a queue of one) is not chained: the end-of-track fallback starts it again. */
        fun _queueNext() {
            val dev = device
            var nxt = _nextPos()
            if (dev == null || !dev.has(AVT) || "SetNextAVTransportURI" !in _actions(dev)) {
                return
            }
            if (nxt != null && listOf(nxt, index).any { i -> podcasts.isOne(queue[i].track) }) {
                nxt = null  // an episode begins at its place, and may be over before its end: started, never chained
            }
            val wanted = if (nxt != null && nxt != index) queue[nxt].entry else null
            if (wanted == nextQueued) {
                return
            }
            val current = if (0 <= index && index < len(queue)) queue[index].entry else null
            if (wanted == null && nextQueued in listOf(null, current)) {
                nextQueued = null  // natural end of the queue: nothing was queued beyond it, nothing to clear
                return
            }
            try {
                if (wanted == null) {  // the next entry was removed: clear it on the renderer
                    dev.call(AVT, "SetNextAVTransportURI", "InstanceID" to 0, "NextURI" to "", "NextURIMetaData" to "")
                } else {
                    val (url, meta) = _item(nxt!!)
                    // some renderers (the Evo) add a next track to their own queue instead of replacing the one they have:
                    // never send the one they already have next (after a restart, a second Play), or it plays twice
                    if (_rendererNext(dev) != url) {
                        _given.append(wanted)
                        dev.call(AVT, "SetNextAVTransportURI", "InstanceID" to 0, "NextURI" to url, "NextURIMetaData" to meta)
                    }
                }
            } catch (e: UpnpError) {
                if (wanted != null) {
                    error = str(e)  // some renderers refuse an empty NextURI: harmless, the queue ends there anyway
                }
            }
            nextQueued = wanted  // once per change; the STOPPED fallback still advances if the renderer refused
        }

        /** The next track the renderer has (GetMediaInfo NextURI), or None when it does not say. */
        fun _rendererNext(dev: Device): String? {
            try {
                return dev.call(AVT, "GetMediaInfo", "InstanceID" to 0)["NextURI"]?.ifEmpty { null }
            } catch (e: UpnpError) {
                return null
            }
        }

        // ── repeat and shuffle ────────────────────────────────

        fun setRepeat(mode: String): Dict {
            if (mode !in REPEAT_MODES) {
                throw ValueError("repeat must be one of ${", ".join(REPEAT_MODES)}")
            }
            lock.hold {
                if (turns != null) {
                    throw UpnpError("everybody takes turns now: repeat is off")
                }
                repeat = mode
                return _edited()  // the next track may change (the first again, the same one)
            }
        }

        /** On: the tracks after the current one in a random order (the one playing goes on). Off: the queue back in its
         * order, from where it is. */
        fun setShuffle(on: Boolean): Dict {
            lock.hold {
                if (on == shuffle) {
                    return state()
                }
                if (turns != null) {
                    throw UpnpError("everybody takes turns now: shuffle is off")
                }
                val current = if (0 <= index && index < len(queue)) queue[index].entry else null
                if (on) {
                    _original = SharedList(queue.map { e -> e.entry })
                    val rest = queue.cut(index + 1)
                    random.shuffle(rest)
                    queue = (queue.cut(0, index + 1) + rest).toMutableList()
                } else {
                    val rank = (_original ?: listOf()).withIndex().associate { (i, e) -> e to i }
                    queue.sortBy { e -> rank.get(e.entry, len(rank)) }  // stable: tracks added since keep their order, at the end
                    _original = null
                    if (current != null) {
                        index = queue.withIndex().first { (_, e) -> e.entry == current }.index
                    }
                }
                shuffle = on
                return _edited()
            }
        }

        // ── queue editing ─────────────────────────────────────

        // ── taking turns (server/turns.py) ────────────────────

        /** From now on the songs that wait play in turns. Repeat and shuffle rest meanwhile; the order that is there stays the house's own. */
        fun beginTurns(of: Any? = null) {
            lock.hold {
                if (turns == null) {
                    turnsOf = of; _ranOut = 0.0
                    turns = mutableListOf(takingTurns.HOUSE); _left = mutableSetOf(); _modes = Pair(repeat, shuffle)
                    repeat = "off"; shuffle = false; _original = null
                    _edited()
                }
            }
        }

        /** Nobody takes turns any more. What waits stays as it stands, the house's from now on, and nobody knows who added it. */
        fun endTurns() {
            lock.hold {
                if (turns == null) {
                    return
                }
                for (e in queue) {
                    e.guest = takingTurns.HOUSE
                }
                turns = null; _left = mutableSetOf(); repeat = _modes.first; shuffle = _modes.second
                _edited()
            }
        }

        fun _takesPart(guest: Int): Boolean {
            return turns != null && guest != takingTurns.HOUSE && guest in turns!! && guest !in _left
        }

        /** `guest`: a number that nobody had before, above 0. */
        fun joins(guest: Int) {
            lock.hold {
                if (turns != null && guest !in turns!!) {
                    turns!!.add(guest)
                }
            }
        }

        /** Their songs that wait go. The one that plays plays to its end, and the round goes on after their place. */
        fun leaves(guest: Int) {
            lock.hold {
                if (!_takesPart(guest)) {
                    return
                }
                _left.add(guest)
                val here = index + 1
                queue = (queue.cut(0, here) + queue.cut(here).filter { e -> e.guest != guest }).toMutableList()
                _edited()
            }
        }

        /** These and nobody else: for one who came or went while the queue was on its way to another device. */
        fun takesTurnsWith(guests: Set<Int>) {
            lock.hold {
                if (turns == null) {
                    return
                }
                for (guest in guests.sorted()) {
                    joins(guest)
                }
                for (guest in (turns!! + queue.cut(index + 1).map { e -> e.guest }).toSet() - guests - _left - takingTurns.HOUSE) {
                    joins(guest)  // else it could not leave
                    leaves(guest)
                }
            }
        }

        /** The entry of a song that somebody added, None when `most` of theirs wait already. `by`: the profile of whoever asked them in, which
         * is not theirs and is told to none of them. It starts no music, but for one case: the queue came to its end by itself a moment ago (STARTS_AGAIN),
         * in this jam, and nobody pressed Pause or Stop since. */
        fun guestAdds(trackId: Long, guest: Int, by: String, most: Int): Long? {
            if (podcasts.isOne(trackId) || database.getTrack(trackId).isNullOrEmpty()) {
                throw UpnpError("this song is not in the library")
            }
            lock.hold {
                if (!_takesPart(guest)) {
                    throw UpnpError("they take no turns here")
                }
                if (queue.cut(index + 1).count { e -> e.guest == guest } >= most) {
                    return null
                }
                val e = Entry(_newEntryId(), trackId, by, guest = guest, uncounted = true)
                queue.add(e)
                _edited()
                val quiet = _silenced != 0.0 || external || standby || _slept != null
                if (ended && !quiet && _ranOut != 0.0 && time.monotonic() - _ranOut < STARTS_AGAIN) {
                    val nxt = _nextPos()
                    if (nxt != null) {
                        try {
                            _playAt(nxt)
                        } catch (why: UpnpError) {  // it waits for Play, as any other
                            error = str(why)
                            _halt()
                        }
                    }
                }
                return e.entry
            }
        }

        /** The song that plays, if it is still this one: the next one comes. It picks nothing: the queue stays with who it was. */
        fun guestSkips(entry: Long): Boolean {
            lock.hold {
                val e = _current()
                if (turns == null || external || transport != "PLAYING" || e == null || e.entry != entry) {
                    return false
                }
                val nxt = _after(index)
                if (nxt == null) {
                    return false
                }
                _numbers.hold {
                    if (_silenced != 0.0) {
                        return false  // Pause or Stop was pressed, and the device may not have taken it yet
                    }
                    _numbered()
                }
                _playAt(nxt)
                return true
            }
        }

        /** Only their own song, and only while it waits. */
        fun guestTakesBack(entry: Long, guest: Int): Boolean {
            lock.hold {
                val at = queue.withIndex().firstOrNull { (_, e) -> e.entry == entry && e.guest == guest }?.index ?: -1
                if (!_takesPart(guest) || at <= index) {
                    return false
                }
                queue.removeAt(at)
                _edited()
                return true
            }
        }

        /** (lock held) The songs that wait, put in the order of the turns. Near the end of a song the next one stays: the device has it already. */
        fun _inTurn() {
            if (turns == null) {
                return
            }
            val here = index + 1
            var rest: List<Entry> = queue.cut(here); var before = if (0 <= index && index < len(queue)) queue[index].guest else null
            var stays = listOf<Entry>()
            if (nextQueued != null && duration != 0.0 && duration - position < NEXT_STAYS) {
                stays = rest.filter { e -> e.entry == nextQueued }
            }
            if (stays.isNotEmpty()) {
                rest = rest.filter { e -> e !== stays[0] }; before = stays[0].guest
            }
            queue = (queue.cut(0, here) + stays + takingTurns.order(rest, { e -> e.guest }, turns!!, before)).toMutableList()
        }

        /** How many songs of each guest wait. */
        fun waitingFor(): Map<Int, Int> {
            lock.hold {
                return Counter(queue.cut(index + 1).filter { e -> e.guest != 0 }.map { e -> e.guest }).toMap()
            }
        }

        /** (lock held) The music goes on with the song at `at`, further down. What guests added before it is not passed over: it waits behind it.
         * Where that song stands then. */
        fun _pastGuests(at: Int): Int {
            val between = if (turns != null) queue.cut(index + 1, at) else listOf()
            val wait = between.filter { e -> e.guest != 0 && !_track(e.track).isNullOrEmpty() }
            if (wait.isNotEmpty()) {
                queue = (queue.cut(0, index + 1) + between.filter { e -> e !in wait } + queue[at] + wait + queue.cut(at + 1)).toMutableList()
            }
            return at - len(wait)
        }

        /** (lock held) Where a song of the house goes, moved from `at` to `to` while people take turns: only its place among the house's own counts. */
        fun _ownStep(at: Int, to: Int): Int {
            val own = queue.withIndex().filter { (i, e) -> i > index && e.guest == 0 }.map { (i, _) -> i }
            if (at !in own) {
                throw UpnpError("a guest added this song: its turn decides the place")
            }
            val passed = if (to != at) maxOf(1, own.count { i -> i in minOf(at, to)..maxOf(at, to) } - 1) else 0
            val k = own.indexOf(at) + (if (to > at) passed else -passed)
            return own[maxOf(0, minOf(len(own) - 1, k))]
        }

        fun _edited(): Dict {
            _inTurn()
            version += 1
            if (transport in listOf("PLAYING", "PAUSED_PLAYBACK", "TRANSITIONING") && !external) {
                try {
                    _queueNext()
                } catch (e: UpnpError) {
                    error = str(e)
                }
            }
            return state()
        }

        /** Add tracks after the current one ("next") or at the end ("end"). */
        fun add(trackIds: List<Long>, where: String = "end"): Dict {
            if (trackIds.isEmpty()) {
                throw UpnpError("nothing to add")
            }
            lock.hold {
                _roomFor(len(queue) + len(trackIds))
                val items = _entries(trackIds)
                val at = if (where == "next" && index >= 0) index + 1 else len(queue)
                queue = (queue.cut(0, at) + items + queue.cut(at)).toMutableList()
                if (_original != null) {  // shuffled: they keep that place when the order comes back
                    val current = if (where == "next" && 0 <= index && index < len(queue)) queue[index].entry else null
                    val spot = if (current != null && current in _original!!) _original!!.indexOf(current) + 1 else len(_original!!)
                    _original!!.addAll(spot, items.map { e -> e.entry })
                }
                return _edited()
            }
        }

        /** (lock held) A track from the history comes into the queue, before the current one or `after` it. Shuffled: there too when the order comes back. */
        fun _insert(at: Int, trackId: Long, after: Boolean) {
            val e = Entry(_newEntryId(), trackId, profiles.current()); val current = _current()
            queue.add(at, e)
            if (_original != null) {  // a new list: the old one is put back when the device refuses the track (_or_as_before)
                val spot = if (current != null && current.entry in _original!!) _original!!.indexOf(current.entry) + (if (after) 1 else 0) else 0
                _original = SharedList(_original!!.cut(0, spot) + e.entry + _original!!.cut(spot))
            }
            version += 1
        }

        fun addAlbum(albumId: Long, where: String = "end"): Dict {
            val album = database.getAlbum(albumId)
            if (album.isNullOrEmpty()) {
                throw UpnpError("album not found")
            }
            return add(album.list<Dict>("tracks").map { t -> t.long("id") }, where)
        }

        /** Where the track is that a tap was about. `entry`, its lasting number (queue_view), goes before the place, which may be from a list of a moment
         * ago: another track must never go in its stead. Without a number, as older clients ask, the place counts. The lock is held. */
        fun _place(pos: Int, entry: Long = 0): Int {
            if (entry == 0L) {
                return pos
            }
            for ((at, e) in queue.withIndex()) {
                if (e.entry == entry) {
                    return at
                }
            }
            throw UpnpError("this track is no longer in the queue")
        }

        fun remove(pos: Int, entry: Long = 0): Dict {
            var pos = pos
            lock.hold {
                pos = _place(pos, entry)
                if (!(0 <= pos && pos < len(queue))) {
                    throw UpnpError("no such queue entry")
                }
                if (pos == index) {
                    throw UpnpError("this track is playing; skip it instead")
                }
                queue.removeAt(pos)
                if (pos < index) {
                    index -= 1
                }
                return _edited()
            }
        }

        /** With `entry` the track goes as many places up or down as from `pos` to `to`, from where it is now, and never past the one that plays:
         * it would be skipped, or heard again. */
        fun move(pos: Int, to: Int, entry: Long = 0): Dict {
            var pos = pos
            var to = to
            lock.hold {
                val n = len(queue)
                if (entry != 0L) {
                    val at = _place(pos, entry)
                    if (at == index) {
                        throw UpnpError("this track is playing")
                    }
                    val (first, last) = if (at > index) Pair(index + 1, n - 1) else Pair(0, index - 1)
                    val (pos_, to_) = Pair(at, maxOf(first.toLong(), minOf(last.toLong(), at.toLong() + to - pos)).toInt()); pos = pos_; to = to_
                }
                if (turns != null && index < pos && pos < n) {
                    to = _ownStep(pos, to)
                }
                if (!(0 <= pos && pos < n && 0 <= to && to < n)) {
                    throw UpnpError("no such queue entry")
                }
                val current = if (0 <= index && index < n) queue[index].entry else null
                queue.add(to, queue.removeAt(pos))
                if (current != null) {
                    index = queue.withIndex().first { (_, e) -> e.entry == current }.index
                }
                return _edited()
            }
        }

        fun jump(pos: Int, entry: Long = 0): Dict {
            var pos = pos
            val number = _newCommand()  // before the lock, which may be busy: a pause pressed after this is the later command
            val wanted: Long
            lock.hold {
                pos = _place(pos, entry)
                if (!(0 <= pos && pos < len(queue))) {
                    throw UpnpError("no such queue entry")
                }
                wanted = queue[pos].entry  // a device takes seconds to wake up, and the queue may be changed meanwhile
                _chooses(number)
            }
            _wakeFor(number)
            var held = false
            _orPlay(number) { lock.hold {
                held = _holds(number) && number == _commands
                if (number == _commands) {
                    var at = queue.withIndex().firstOrNull { (_, e) -> e.entry == wanted }?.index ?: throw UpnpError("this track is no longer in the queue")
                    val goes = { ->
                        at = _pastGuests(at)
                        if (!held) _playOn(at) else null
                    }
                    val played = if (turns != null) _orAsBefore(goes) else goes()
                    if (played != null) {
                        return played
                    }
                    _standReady(at)
                }
            } }
            if (held) {
                return _quiet(number)
            }
            return state()  // a later command is the last word: another track was tapped, or a pause
        }

        /** Podcasts were turned off: what plays of one ends, and none waits in the queue any more. How far it got stays kept. */
        fun noEpisodes() {
            lock.hold {
                val music = queue.filter { e -> !podcasts.isOne(e.track) }
                if (len(music) == len(queue)) {
                    return
                }
                val e = _current(); val before = queue.cut(0, maxOf(0, index)).count { e -> !podcasts.isOne(e.track) }
                if (e == null || !podcasts.isOne(e.track)) {
                    queue = music.toMutableList(); index = if (e != null) before else -1
                    _edited()
                    return
                }
                val left = _handOver(stop = _slept == null)  // a device that sleeps is left alone
                val (turns_, left_, modes_, turnsOf_) = left["turns"] as Turns; turns = turns_; _left = left_; _modes = modes_; turnsOf = turnsOf_
                if (music.isNotEmpty() || turns != null) {
                    repeat = left.str("repeat"); shuffle = left.flag("shuffle"); _original = left.listOrNull("original")
                }
                if (music.isNotEmpty()) {  // it waits where the episode was
                    queue = music.toMutableList()
                    _standReady(minOf(before, len(music) - 1), 0.0)
                }
            }
        }

        fun clearUpcoming(): Dict {
            lock.hold {
                queue = queue.cut(0, index + 1)
                return _edited()
            }
        }

        /** The queue shown. `own`: ours, whoever plays. */
        fun queueView(own: Boolean = false): Dict {
            val elsewhere: otherserver.Music?
            lock.hold {
                elsewhere = if (external && !own) other else null
            }
            if (elsewhere != null) {
                return otherserver.queue(elsewhere)
            }
            val entries: List<Entry>
            val index: Int
            val version: Int
            lock.hold {
                entries = queue.toList()
                index = this.index; version = this.version
            }
            val tracks = database.getTracks(entries.map { e -> e.track })
            var places: Map<Long, Dict> = mapOf()
            val episodes = entries.filter { e -> podcasts.isOne(e.track) }.associate { e -> e.track to _sent(e) }
            if (episodes.isNotEmpty()) {
                tracks.putAll(podcasts.asTracks(episodes))
                places = podcasts.places(episodes.keys.toList())
            }
            val items = mutableListOf<Dict>(); val asks = profiles.chosen(profiles.current())  // how far somebody is in an episode is told to nobody else
            for ((pos, e) in entries.withIndex()) {
                val t = tracks[e.track]
                if (!t.isNullOrEmpty()) {
                    val ownPlace =
                        if (podcasts.isOne(e.track) && e.ear.isEmpty() && profiles.chosen(e.by) == asks) places.get(e.track, dictOf("position" to 0, "played" to false)) else dictOf()
                    items.add(
                        dictOf(
                            "pos" to pos,
                            "entry" to e.entry,
                            *t.pairs,
                            *ownPlace.pairs,
                            *(if (e.guest != 0) dictOf("guest" to e.guest) else dictOf()).pairs,
                            "by" to profiles.chosen(e.by),
                            "current" to (pos == index),
                        ),
                    )
                }
            }
            return dictOf("index" to index, "version" to version, "items" to items)
        }

        /** A button, while the music of another wax-player plays: that server does it. None: it is for this one. */
        fun tellOther(command: String, body: Dict): Dict? {
            val elsewhere: otherserver.Music?
            lock.hold {
                times.waited()
                elsewhere = if (external) other else null
                if (elsewhere == null || command in listOf("play", "volume")) {  // play: our own music takes the device
                    return null
                }
            }
            if (command == "jump") {
                return jumpBy(jumpSeconds(body))
            }
            return _tellServer(elsewhere!!, command, body)
        }

        fun _tellServer(elsewhere: otherserver.Music, command: String, body: Dict): Dict {
            _newCommand()
            times.step("sent on to the other server")
            val sent = time.time()
            otherserver.tell(elsewhere, command, body)
            times.step("taken")
            lock.hold {
                _told += 1
                if (command in listOf("pause", "resume")) {
                    _switchedAt = time.time()
                    _said = Pair(if (command == "pause") "pause" else "play", _switchedAt)
                }
                if (command != "seek") {
                    _seekHold = null
                } else {
                    _holdSeek(maxOf(0.0, float(body.get("position", 0))), _theirs(elsewhere), sent)
                }
            }
            return _refresh()
        }

        /** Another source plays (radio, Spotify...): drive the device itself when it allows it. */
        fun _deviceControl(action: String, number: Int = 0): Dict? {
            if (station != null) {
                return state()  // a station of ours knows no next and no back, and it plays already
            }
            if (!(external && streammagic.supported(device))) {
                return null
            }
            if (action in listOf("pause", "play")) {
                // a wax-player's file, no longer in the queue or another server's: it came by UPnP, and is driven by it
                val (tell, state) = if (_fileOn) Pair(_fileTeller(number), ::_fileState) else Pair<(String) -> Any?, () -> String>(::_tellOther, ::_otherState)
                _command(action, tell, state, number)
            } else {
                streammagic.control(_dev(), action)
            }
            _told += 1
            return _refresh()
        }

        /** The device's own API names this very track, just paused: it is the music it got by UPnP, whatever it says of its state. Not
         * for longer than NAMED: a stream can play the same song. */
        fun _names(other: Dict, track: Dict?): Boolean {
            val since = _stillSince  // each look writes it, and two may be under way
            if (track.isNullOrEmpty() || since == null || time.time() - since > NAMED) {
                return false
            }
            return _isCalled(other, track)
        }

        /** What says a pause or a play (`_command`) to the file that is on. */
        fun _fileTeller(number: Int): (String) -> Any? {
            fun tell(action: String): Boolean {
                lock.hold {  // not between the two requests that start a track: a pause would be lost
                    if (number != _commands || action == "pause" && _unasked()) {
                        return false
                    }
                    _tellFile(action)
                }
                return true
            }

            return ::tell
        }

        fun _tellFile(action: String) {
            if (action == "play") {
                _tell(_dev(), "Play", "Speed" to "1")
            } else {
                _tell(_dev(), "Pause")
            }
        }

        fun _tellOther(action: String) {
            times.step("sent")
            streammagic.control(_dev(), action)
            times.step("taken")
            _said = Pair(action, time.time())
        }

        fun _fileState(): String {
            return _dev().call(AVT, "GetTransportInfo", "InstanceID" to 0).get("CurrentTransportState", "")
        }

        fun _otherState(): String {
            return (streammagic.nowPlaying(_dev()) or { dictOf() }).str("state", "")
        }

        /** `quiet`: it asks for no music, so a Pause or a Stop before it is still the last word on that. */
        fun _newCommand(quiet: Boolean = false): Int {
            _numbers.hold {
                if (quiet) {
                    return _numbered()
                }
                _silenced = 0.0
                _wanted = _numbered()
                return _wanted
            }
        }

        /** (_numbers held) */
        fun _numbered(): Int {
            _commands += 1
            times.command(_commands)
            return _commands
        }

        /** This command chooses music, and it can be played: what was asked for before is not wanted any more. */
        fun _chooses(number: Int): Int {
            _numbers.hold {
                if (number > _chosen) {
                    _chosen = number
                    _waiting.clear()  // a Pause from here on is for this one
                }
            }
            return number
        }

        /** `wake`, for a command that starts music after it: a Pause pressed meanwhile holds it (`_hold`). `starts` False: it may
         * only go to another place. True when it waited for the device. */
        fun _wakeFor(number: Int, starts: Boolean = true): Boolean {
            val waits = device != null && (standby || _going)
            if (waits) {
                _numbers.hold {
                    _waiting.add(number)
                    _starts = if (starts) number else 0
                }
            }
            try {
                return wake() || waits
            } catch (e: Throwable) {
                _holds(number)
                throw e
            }
        }

        /** The device is awake: whether a Pause pressed since holds this command. */
        fun _holds(number: Int): Boolean {
            _numbers.hold {
                _waiting.remove(number)
                return number <= _held
            }
        }

        /** Pause or Stop: what waits for the device to wake up does not start. The number for telling the device, 0 when there is nothing
         * to tell: it plays nothing yet, or something else was asked for meanwhile. */
        fun _hold(): Int {
            val last: Int
            _numbers.hold {
                _silenced = time.time()
                last = _commands; _held = last
                if (_waiting.isEmpty()) {
                    return _numbered()
                }
            }
            lock.hold {  // not while one that was not held starts its track: that one is heard, and the device is told
                if (!sounds()) {
                    return 0
                }
            }
            _numbers.hold {
                return if (_commands == last) _numbered() else 0
            }
        }

        /** Play, Next or Back: what waits for the device to wake up may start again. True: the last of them starts music by itself, a
         * Play has nothing to add. */
        fun _goOn(): Boolean {
            _numbers.hold {
                if (_waiting.isNotEmpty()) {
                    _held = 0
                }
                if (_starts != _commands || _starts !in _waiting) {
                    return false
                }
                _leaned = _starts
                return true
            }
        }

        /** Next or a tap on a track that cannot be done after all: a Play that was left to it (`_go_on`) is done now. */
        inline fun <T> _orPlay(number: Int, block: () -> T): T {
            try {
                return block()
            } catch (e: UpnpError) {
                val left: Boolean
                _numbers.hold {
                    left = _leaned == number && number == _commands && number > _held
                }
                if (left) {
                    suppress<UpnpError> {  // what the press itself says comes first
                        resume()
                    }
                }
                throw e
            }
        }

        /** Say pause or play, until the device takes it. Right after the opposite command some refuse it, still busy with that one: said
         * again every TRY_AGAIN seconds while that can be (SETTLES). "" when it was taken, how the device is when it is as wanted already,
         * None when a later command came: that one is the last word. self.lock is not held while it waits. */
        fun _command(action: String, tell: (String) -> Any?, state: () -> String, number: Int): String? {
            var tries = 0
            while (true) {
                tries += 1
                _sending.hold {
                    if (number != _commands) {
                        return null
                    }
                    try {
                        return if (tell(action) == false) null else ""  // False: a later command came while it waited for the player
                    } catch (e: UpnpError) {
                        if (e.code.isNotEmpty() || e.status != 0) {
                            times.refused()
                        }
                        val so = _soAlready(action, e, state, number)
                        if (so.isNotEmpty()) {
                            times.step("taken")
                            return so
                        }
                        if (number != _commands) {
                            return null
                        }
                        val (said, at) = _said
                        if (!(e.code.isNotEmpty() || e.status != 0) || said == action || time.time() - at >= SETTLES || tries * TRY_AGAIN >= SETTLES) {
                            throw e
                        }
                    }
                }
                time.sleep(TRY_AGAIN)
            }
        }

        /** The device refused a "pause" or a "play": no error when it is so already (its state is the answer, "" when it is not). A
         * client whose page is late, or a second tap, says it twice, and some devices refuse that. A command is always sent, never left
         * out because we think it is so: what we know can be old, and what the device says can be late too. So right after the opposite
         * command its word is not enough. self.lock is not held: a slow device is asked up to three times. */
        fun _soAlready(action: String, refused: UpnpError, state: () -> String, number: Int): String {
            val (said, at) = _said
            val began = time.time()
            if (!(refused.code.isNotEmpty() || refused.status != 0) || said != action && began - at < SETTLES) {  // without a code it did not answer
                return ""
            }
            for (wait in LOOK_AGAIN) {
                time.sleep(wait)
                if (number != _commands) {
                    break
                }
                val now = try {
                    state()
                } catch (e: UpnpError) {
                    return ""
                }
                if (now in SO_ALREADY.getValue(action)) {
                    _told += 1
                    return now
                }
                if (time.time() - began > LOOK_SECONDS) {
                    break
                }
            }
            return ""
        }

        /** A command that changes whether the device plays. A poll that asked before it is out of date: its answer may come after. */
        fun _tell(dev: Device, action: String, vararg args: Pair<String, Any?>) {
            val before = _switchedAt
            times.step("sent")
            if (action in listOf("Pause", "Play")) {
                _switchedAt = time.time()  // a poll can see it before its answer is here
            }
            try {
                dev.call(AVT, action, "InstanceID" to 0, *args)
            } catch (e: UpnpError) {
                _switchedAt = before
                throw e
            }
            times.step("taken")
            _told += 1
            if (action in listOf("Pause", "Play")) {
                _switchedAt = time.time()
                _said = Pair(action.lower(), _switchedAt)
            }
        }

        fun pause(): Dict {
            if (station != null) {
                return stop()  // a live stream has no pause: it would go on where it is no more
            }
            val number = _hold()
            if (_asking != null) {
                lock.hold {
                    if (_unasked()) {
                        return state()
                    }
                }
            }
            return if (number != 0) _pause(number) else state()
        }

        fun _pause(number: Int): Dict {
            val done = _deviceControl("pause", number)
            if (done != null) {
                return done
            }
            val tell = _fileTeller(number)
            var started = _started
            _pausing = number
            var so: String?
            try {
                so = _command("pause", tell, ::_fileState, number)
                if (!so.isNullOrEmpty() && _started != started) {  // the next track started by itself just then: the pause is for that one
                    started = _started
                    so = _command("pause", tell, ::_fileState, number)
                }
            } finally {
                if (_pausing == number) {
                    _pausing = -1
                }
            }
            lock.hold {
                if (number == _commands && _unasked()) {  // one track was over just then, and it is an episode's turn
                    return state()
                }
                if (so == "STOPPED" && _started == started) {  // between two tracks: the next one does not start, somebody said pause
                    _halt()
                }
                if (so == "" && number == _commands && transport == "PLAYING" && !external && _started == started) {
                    // said at once: a poll asks the device up to six things, one after the other, and a button that changes seconds late
                    // is pressed again. The poll comes right after: it saves the listen, and puts this right when the device says otherwise
                    val at = clock.position(time.time())
                    if (at != null) {
                        position = maxOf(0.0, if (duration != 0.0) minOf(at, duration) else at)
                    }
                    transport = "PAUSED_PLAYBACK"
                    clock.reset()  // as the poll does: a Play that comes before it goes on from here, not from the old clock
                    lev.cancel()
                    _wake.set()
                    return state()
                }
            }
            return _refresh()
        }

        fun resume(): Dict {
            if (_goOn()) {
                return this.state()  // what waits starts, as it was asked to
            }
            if (_asking != null) {
                return this.state()  // as soon as its publisher has answered
            }
            val number = _newCommand()
            val waited = _wakeFor(number)  // then our music, not the input the device woke up on
            if (_holds(number) && waited) {
                return _stays(number)
            }
            val done = if (!(_slept != null && (waited || _isReady()))) _deviceControl("play", number) else null
            if (done != null) {
                return done
            }
            lock.hold {
                if (waited && _holds(number)) {
                    return _staysPut()  // pressed just now: that Pause was told to the device itself
                }
                if (_slept != null && 0 <= index && index < len(queue) && queue[index].entry == _slept!!.first) {
                    // it slept since: a Play alone may find no track there. Ours again, from where it was
                    if (ended) {
                        return _playOn(_nextPos() ?: 0)
                    }
                    val e = queue[index]; var at = _slept!!.second; val fresh = _fresh && _isReady()
                    val was = if (e.ear.isNotEmpty() || e.uncounted) "" else profiles.chosen(e.by); val elsewhere = _elsewhere(); val anew = _beginsAnew(e)
                    val own = _ownPlace(e)
                    val state = _playOn(index, if (fresh) 0.0 else null)
                    if (own != null) {
                        at = own
                    } else if (!fresh && (elsewhere || at == 0.0)) {
                        at = if (anew || was.isEmpty()) 0.0 else _resumePoint(e.track, was)
                    }
                    if (at != 0.0 && at >= 5.0) {
                        _seekOncePlaying(at)
                    }
                    return state
                }
                val anew = browser.isBrowser(device) && (device as browser.BrowserDevice).uri.isEmpty()  // it came back and holds no track, whatever it did before
                if ((anew || transport in listOf("STOPPED", "NO_MEDIA_PRESENT")) && queue.isNotEmpty()) {
                    if (anew) {
                        _closeListen("stopped")  // if it is still open: its page closed there, and Play goes on from it
                    }
                    if (ended) {  // what was added after the end, or the queue from its start
                        return _playOn(_nextPos() ?: 0)
                    }
                    val pos = minOf(maxOf(index, 0), len(queue) - 1)
                    val e = queue[pos]
                    val own = _ownPlace(e)
                    val was = if (e.ear.isNotEmpty() || e.uncounted) "" else profiles.chosen(e.by)
                    val begins = _beginsAnew(e)  // who it played for, also when another person goes on with it
                    val state = _playOn(pos)
                    val at = if (own != null) own else if (begins || was.isEmpty()) 0.0 else _resumePoint(e.track, was)  // where this track last stopped, if part way
                    if (at != 0.0) {
                        _seekOncePlaying(at)
                    }
                    return state
                }
                if (queue.isEmpty() && browser.isBrowser(device)) {
                    throw UpnpError("nothing to play")  // another device may have music of its own, a page has only our queue
                }
                if (transport == "PAUSED_PLAYBACK" && number == _commands) {
                    if (_elsewhere()) {
                        val e = queue[index]
                        val at = if (e.uncounted) 0.0 else _resumePoint(e.track, profiles.chosen(e.by))  // who it played for, also when another person goes on with it
                        _theirs(index) {
                            return _playAt(index, at)
                        }
                    }
                    val own =
                        if (_longPaused()
                            && !external
                            && 0 <= index && index < len(queue)) _ownPlace(queue[index]) else null
                    if (own != null) {
                        _theirs(index) {
                            return _playAt(index, own)
                        }
                    }
                    _spotSince = time.time()  // what is heard from here on is later than what was said while it was paused
                }
            }

            fun tell(action: String): Any? {
                lock.hold {
                    if (number != _commands) {
                        return false
                    }
                    _theirs(maxOf(index, 0)) {
                        _tellFile(action)
                    }
                }
                return true
            }

            if (_command("play", ::tell, ::_fileState, number) != null) {
                lock.hold {
                    if (number == _commands) {  // no Stop since
                        userStopped = false
                    }
                }
            }
            return _refresh()
        }

        /** (lock held) The music stopped before this track, by the sleep timer. An episode goes on at its place all the same. */
        fun _beginsAnew(e: Entry): Boolean {
            return e.entry == _anew && !podcasts.isOne(e.track)
        }

        /** (lock held) Somebody plays the queue from `pos`: it may now be theirs (`_theirs`). `at`: `_play_at`. */
        fun _playOn(pos: Int, at: Double? = null): Dict {
            _missing = 0
            return _theirs(pos, picked = true) {
                _playAt(pos, at)
            }
        }

        /** The request's profile is incognito: nothing of theirs is recorded (no history, no plays, no resume point) until it is
         * turned off, on any device; kept across restarts. */
        val incognito: Boolean get() {
            return _incognito(profiles.current())
        }

        /** Private listening is on for this profile, or for whoever queued what plays. */
        fun privateFor(profile: String): Boolean {
            return _incognito(profile) || queue.cut(maxOf(index, 0)).filter { e -> e.guest == 0 }.map { e -> e.by }.toSet().any { by -> _incognito(profiles.chosen(by)) }
        }

        /** Incognito on: the profile's current listen ends where it is (what was heard before stays), and nothing more of theirs is
         * recorded. The track playing when it is turned off is not recorded either; the next one is. */
        fun setIncognito(on: Boolean): Dict {
            val who = profiles.current()
            profiles.keep("incognito", on, who)
            for (pl in if (on) (listOf(this) + _zones.values).toSet() else setOf()) {  // one setting for every device
                pl.lock.hold {
                    val playing = pl._current()
                    if (playing != null && profiles.chosen(playing.by) == who) {
                        pl._closeListen("stopped")
                    }
                }
            }
            return state()
        }

        /** (lock held) Stop the renderer at the end of our queue; the last track stays the current one. */
        fun devStop() {
            if (transport !in listOf("STOPPED", "NO_MEDIA_PRESENT")) {  // it may have stopped by itself
                _dev().call(AVT, "Stop", "InstanceID" to 0)
                transport = "STOPPED"
            }
            _endOfQueue()
            _closeListen("finished")
            _started += 1  // a poll still in flight describes the leftover
        }

        /** (lock held) The last track is over, or the last one before the sleep timer: then Play goes on with what follows. */
        fun _endOfQueue() {
            ended = true; _missing = 0
            _halt()
            _ranOut = time.monotonic()
            if (sleep.endsHere()) {
                _ranOut = 0.0
                sleep.reached = true
                val nxt = _nextPos(sleep = false)
                if (nxt != null) {
                    _anew = queue[nxt].entry
                    index = nxt; ended = false; position = 0.0; duration = 0.0
                }
            }
            version += 1  // saved with the queue
        }

        fun stop(): Dict {
            val number = _hold()
            lock.hold {
                if (number != _commands || _unasked()) {  // something else was asked for since: that is the last word
                    return state()
                }
                _halt()
                _tell(_dev(), "Stop")
                _halt()  // from now on: the device may have taken long
                _offAir()
            }
            return _refresh()
        }

        /** (lock held) The music is to stay quiet: no next track starts by itself, also not when the device still says for a while that it plays. */
        fun _halt() {
            userStopped = true; _haltedAt = time.time()
        }

        /** `skipped`: by the page itself, a track it cannot play. Nobody picked the next one: it stays with who queued it. */
        fun next(skipped: Boolean = false): Dict {
            _goOn()  // music is wanted again
            val number = _newCommand()
            val waited = _wakeFor(number)
            if (_holds(number) && waited) {
                return _stays(number)
            }
            if (waited && number < _chosen) {
                return state()  // other music was chosen while the device woke up
            }
            val done = if (!_isReady()) _deviceControl("next") else null
            if (done != null) {
                return done
            }
            _orPlay(number) { lock.hold {
                if (waited && _holds(number)) {
                    return _staysPut()  // pressed just now: that Pause was told to the device itself
                }
                if (waited && number < _chosen) {
                    return state()
                }
                val itself = skipped || !device?.error.isNullOrEmpty()  // a client tells the error first
                val play: (Int) -> Dict = if (itself) { n -> _playAt(n) } else { n -> _playOn(n) }
                val e = _current()
                val unheard = itself && e != null && podcasts.isOne(e.track)
                _missing = if (unheard) _missing + 1 else 0
                val after = _after(index)
                if (after != null) {
                    return play(after)  // or, when it repeats, the start again
                }
                throw UpnpError("end of the queue")
            } }
        }

        fun previous(): Dict {
            _goOn()  // music is wanted again
            val number = _newCommand()
            val waited = _wakeFor(number, starts = false)  // it may go to the start of the track only
            if (_holds(number) && waited) {
                return _stays(number)
            }
            if (waited && number < _chosen) {
                return state()  // other music was chosen while the device woke up
            }
            val done = if (!_isReady()) _deviceControl("previous") else null
            if (done != null) {
                return done
            }
            lock.hold {
                if (waited && _holds(number)) {
                    return _staysPut()  // pressed just now: that Pause was told to the device itself
                }
                if (waited && number < _chosen) {
                    return state()
                }
                if (external && !_isReady()) {
                    return state()  // another source plays and the device cannot be driven: leave it alone
                }
                if (position > 3.0 && 0 <= index && index < len(queue)) {
                    return if (_isReady()) _playOn(index) else seek(0.0)  // the device does not have it yet
                }
                val before = (index - 1 downTo 0).firstOrNull { i -> !_track(queue[i].track).isNullOrEmpty() }
                if (before != null) {
                    return _playOn(before)
                }
                // the start of the queue: go on into the history, one listen further back on each press
                val current = if (0 <= index && index < len(queue)) queue[index].track else null
                val earlier = historyCursor or { listenId }
                val r = history.previousPlayable(earlier, skipTrack = current)
                if (r.isNullOrEmpty()) {
                    if (_isReady()) {
                        return _playOn(index)
                    }
                    return if (current != null && current != 0L) seek(0.0) else state()
                }
                _orAsBefore {
                    _insert(0, r.long("track_id"), after = false)
                    index += if (index >= 0) 1 else 0
                    historyCursor = r.long("id")
                    return _playOn(0)
                }
            }
        }

        /** Play a track from the history now, then go on with the queue; `resume` continues where it stopped. */
        fun playHistory(listenId: Long, resume: Boolean = false): Dict {
            val r = history.get(listenId)
            if (r.isNullOrEmpty() || !truthy(r["track_id"])) {
                throw UpnpError("this track is no longer in the library")
            }
            val number = _chooses(_newCommand())
            _wakeFor(number)
            lock.hold { _orAsBefore {
                val held = _holds(number)
                if (number < _chosen) {
                    return this.state()  // as in play_tracks
                }
                val at = if (0 <= index && index < len(queue)) index + 1 else 0
                _insert(at, r.long("track_id"), after = true)
                val goesOn = resume && r["outcome"] == "stopped" && 10 <= r.num("position") && r.num("position") < (r.numOrNull("duration") or { 0.0 }) - 10
                if (!held) {
                    val state = _playOn(at)
                    if (goesOn) {
                        _seekOncePlaying(r.num("position"))
                    }
                    return state
                }
                _standReady(at, if (goesOn) r.num("position") else 0.0)
            } }
            return _quiet(number)
        }

        /** Seek as soon as the renderer plays the track just started (a Seek right after Play is refused by some). */
        fun _seekOncePlaying(position: Double) {
            if (_asking != null) {
                _asking!!.at = position; this.position = position
                return
            }
            val mine = sharedList<Number?>(_started, position); _goesOn = mine
            _leadsTo = position; _ledAt = time.time()

            fun run() {
                for (_ in 0 until 40) {
                    time.sleep(0.25)
                    if (_started != mine[0] || transport == "PLAYING") {
                        break  // another track started meanwhile, or it plays
                    }
                }
                _jumps.hold {  // a jump until then has moved it
                    val started = mine[0]; mine[0] = null  // over, also for a tap that is refused only later
                    if (_goesOn !== mine) {
                        return
                    }
                    _goesOn = null  // also when it never played: from now on a jump is a seek again
                    if (_started == started && transport == "PLAYING") {
                        suppress<UpnpError> {
                            _seekTo(mine[1]!!.toDouble(), byItself = true, only = started?.toInt())
                            _refresh()
                        }
                    }
                }
            }

            threading.Thread(target = { run() }, name = "resume-seek", daemon = true).start()
        }

        companion object {
            val SEEK_HOLD = 6.0  // seconds a seek's target is shown while the device still reports where it was
            val SILENT = 10.0  // seconds after a seek in which a device that says it stopped is still opening the file
        }

        fun seek(position: Double): Dict {
            _seekTo(position)
            return _refresh()
        }

        /** So many seconds forward, or back, from where the device is now: several quick presses add up. It starts nothing. */
        fun jumpBy(by: Double): Dict {
            _jumps.hold {
                var place = _where()
                if (place.length != 0.0 && place.at > place.length - 3 && !place.paused) {  // the next track may have begun since the last look
                    _refresh()
                    place = _where()
                }
                val to = jumped(place.at, by, place.length)
                if (to == place.at) {
                    // nothing
                } else if (place.goesOn != null) {
                    place.goesOn!![1] = to; _leadsTo = to  // it is to begin somewhere, once it plays: there then
                } else if (place.elsewhere != null) {
                    return _tellServer(place.elsewhere!!, "seek", dictOf("position" to to))  // a server from before has no jump
                } else {
                    _seekTo(to, place.entry)
                }
            }
            return _refresh()
        }

        /** Where the music is at this moment. */
        fun _where(): Place {
            lock.hold {
                val elsewhere = if (external) other else null
                val ours = !external && 0 <= index && index < len(queue) && _slept == null && !standby
                if (transport !in listOf("PLAYING", "TRANSITIONING", "PAUSED_PLAYBACK") || !(elsewhere != null || ours)) {
                    throw UpnpError("nothing is playing that can be moved")
                }
                val now = time.time(); val playing = transport == "PLAYING"; val hold = _seekHold; var at = position
                val goesOn = if (ours && _goesOn != null && _goesOn!![0] == _started) _goesOn else null
                val precise = if (playing) clock.position(now) else null
                if (goesOn != null) {
                    at = goesOn[1]!!.toDouble()
                } else if (hold != null && hold.index == (if (elsewhere != null) _theirs(elsewhere) else index)) {  // on its way to the place of the last seek
                    at = hold.target + hold.played + (if (playing) now - hold.seen else 0.0)
                } else if (precise != null) {
                    at = precise
                }
                val entry = if (elsewhere != null) null else queue[index]
                var length = if (elsewhere != null) elsewhere.track.num("duration") else duration
                if (entry != null && length <= 0) {  // the device has not said it yet
                    val track = _track(entry.track)
                    length = (if (!track.isNullOrEmpty()) track.numOrNull("duration") else null) or { 0.0 }
                }
                return Place(maxOf(0.0, if (length != 0.0) minOf(at, length) else at), length, transport == "PAUSED_PLAYBACK", entry, elsewhere, goesOn)
            }
        }

        /** `entry`, `only`: only while that one is on, or no other track was started since. `by_itself`: nobody asked for this place just now. */
        fun _seekTo(position: Double, entry: Entry? = null, byItself: Boolean = false, only: Int? = null) {
            val dev = _dev()
            val index: Int
            val started: Int
            val told: Int
            val waits: MutableList<Number?>?
            val track: Long?
            lock.hold {
                index = this.index; started = _started; told = _told  // another track may begin while the device answers
                if (entry != null && !(0 <= index && index < len(queue) && queue[index] === entry) || only != null && only != started) {
                    return
                }
                if (_asking != null) {
                    _asking!!.at = position; this.position = position
                    return
                }
                waits = _goesOn; _goesOn = null  // the last word is this one
                _ledAt = math.inf  // no look at the device sends it back to its place meanwhile
                track = if (0 <= index && index < len(queue)) queue[index].track else null
            }
            val hinted = track != null && !podcasts.isOne(track) && !dev.udn.startsWith("browser:")
            if (hinted) {
                seektime.hint(track, position)  // the media server corrects a lost byte request (before: the device asks at once)
            }
            val sent = time.time()
            try {
                dev.call(AVT, "Seek", "InstanceID" to 0, "Unit" to "REL_TIME", "Target" to hms(position))
            } catch (e: Throwable) { if (e is BaseException) throw e
                if (hinted) {
                    seektime.dropHint(track)  // no seek: the device's next request is its own
                }
                lock.hold {
                    _goesOn = _goesOn ?: waits
                    _ledAt = time.time()
                }
                throw e
            }
            lock.hold {
                lev.cancel()  // the album no longer ends when it was going to: timed again once the position is known
                _holdSeek(position, index, sent)
                _sought = Sought(time.time(), position, started, told)
                _ledAt = time.time()
                if (!byItself) {
                    _leadsTo = 0.0  // wanted there: this is its place
                }
            }
        }

        /** (lock held) Devices take a moment to report the new place. */
        fun _holdSeek(target: Double, index: Any?, sent: Double) {
            val now = time.time(); val hold = _seekHold
            val was = if (hold != null && eq(hold.index, index)) hold.was else position
            clock.reset()
            position = target
            _seekHold = SeekHold(target, now, index, now, was, sent)
            _spotKept = 0.0  // an episode's place: the next look keeps it
        }

        /** (lock held) The seek target, moved on by the time the device has played since, while the device still reports
         * its old place in the track the seek was made in. Another track, or the hold run out: the device's own word. */
        fun _heldPosition(reported: Double, playing: Boolean, qpos: Any?): Double? {
            val hold = _seekHold
            if (hold == null) {
                return null
            }
            val now = time.time()
            if (!eq(qpos, hold.index) || now - hold.at > SEEK_HOLD) {
                _seekHold = null
                return null
            }
            if (playing) {
                hold.played += now - hold.seen  // buffering after the seek (TRANSITIONING) does not move it on
            }
            hold.seen = now
            val expected = hold.target + hold.played
            var there = abs(reported - expected) <= 3.0
            if (there && abs(hold.target - hold.was) <= 6.0) {  // the place before is near too: on the right side of it? Devices say whole seconds
                there = if (hold.target >= hold.was) nearLong(reported) >= nearLong(hold.target) else nearLong(reported) <= nearLong(hold.target + now - hold.sent)
            }
            if (there) {
                _seekHold = null  // the device is there
                return null
            }
            return expected
        }

        fun setVolume(volume: Int): Dict {
            var volume = volume
            val dev = _dev()
            lev.setAt = 0.0  // the listener's own change: the next reading is the new volume, not levelling
            volume = minOf(int(volume), _maxVolume(dev)); val was = this.volume  // the limit set for this device in Settings
            if (streammagic.supported(dev)) {
                _volumeOrWhy(dev)
                streammagic.setVolume(dev, volume)  // UPnP SetVolume on the Evo lands at half the level
                volumeIs(volume)
            } else if (sonos.setVolume(dev, volume)) {  // a group of rooms, all of them
                volumeIs(volume)
                lock.hold {
                    _volumeAsked = null  // Sonos shares it out between the rooms
                }
            } else {
                _volumeOrWhy(dev)
                volume = maxOf(0, volume)
                try {
                    dev.call(RC, "SetVolume", "InstanceID" to 0, "Channel" to "Master", "DesiredVolume" to volume)
                } catch (e: UpnpError) {
                    if (e.code.isNotEmpty()) {  // it answered, with a refusal
                        capabilities.volumeRefused(dev.udn)
                        _volumeOrWhy(dev)
                    }
                    throw e
                }
                volumeIs(volume)
                lock.hold {
                    val before = if (_volumeAsked != null) _volumeAsked!!.second else was
                    _volumeAsked = if (before != null) Triple(volume, before, time.time()) else null
                }
            }
            return _refresh()
        }

        /** The device has just been told so: true until it says what came of it. Never waits for `lock`. */
        fun volumeIs(volume: Int) {
            _volumeLock.hold {
                _volumeTold += 1
                this.volume = maxOf(0, volume)
                if (volumeDb != null) {
                    volumeDb = if (device != null) renderers.dbAtStep(device!!.udn, this.volume!!) else null
                }
            }
        }

        fun _volumeOrWhy(dev: Device) {
            val why = capabilities.volumeOff(dev)
            if (why.isNotEmpty()) {
                throw UpnpError(if (why == "none") "${dev.name} has no volume to change" else "The volume is turned off in the settings of ${dev.name}")
            }
        }

        /** (lock held) Some seconds after a change: the level moved, or it is where it was (a device whose volume is fixed says yes to
         * a change and does nothing). */
        fun _volumeFollowed(vol: Int?) {
            if (_volumeAsked == null || vol == null || standby) {
                return
            }
            val (asked, before, at) = _volumeAsked!!
            if (vol != before) {
                capabilities.volumeMoved(device!!.udn, true)
            } else if (abs(asked - before) < 2) {
                // too small to tell
            } else if (time.time() - at < VOLUME_FOLLOWS) {
                return
            } else {
                capabilities.volumeMoved(device!!.udn, false)
            }
            _volumeAsked = null
        }

        // ── sleep and wake ────────────────────────────────────

        /** The sleep timer (server/sleeptimer.py): in so many minutes, or after the "track" or the "album". Neither: off. */
        fun setSleep(minutes: Double? = null, after: String = ""): Dict {
            _dev()
            lock.hold {
                if (standby && (minutes != null && minutes != 0.0 || after.isNotEmpty())) {
                    throw UpnpError("${device!!.name} is asleep already")
                }
                if (minutes != null && minutes != 0.0 || after.isNotEmpty()) {
                    sleep.set(minutes, after)
                } else {
                    sleep.cancel()
                }
                return _edited()  // what plays next may change; saved with the queue
            }
        }

        /** Our music pauses, its place kept, and the device goes to its standby if it has one. */
        fun goToSleep(): Dict {
            _hold()  // nor one that waits for the device to wake up
            val number = _newCommand(quiet = true)  // a Play that is still being tried again does not start the music after it
            val dev = _dev()
            val ours: Boolean
            val playing: Boolean
            lock.hold {
                if (_wanted > number) {
                    return _wantedAwake()
                }
                _unasked()
                ours = 0 <= index && index < len(queue) && !external
                playing = _playingOurs()
                if (playing) {
                    _tell(dev, "Pause")
                }
            }
            if (playing) {
                _poll()  // the exact place
            }
            val hasStandby = streammagic.supported(dev)
            _powering.hold {
                _going = hasStandby  // who wants music from here on waits for it, and wakes it up. Set before it is looked whether somebody does
                try {
                    val state = _lieDown(number, ours, hasStandby)
                    if (state != null) {
                        return state
                    }
                    if (hasStandby) {
                        streammagic.setPower(dev, false)
                    }
                    lock.hold {
                        sleep.cancel()
                        version += 1
                        standby = standby || hasStandby  // it has just said so: before `_going` ends, or music would find neither
                        _told += 1
                    }
                } finally {
                    _going = false
                }
            }
            return _refresh()
        }

        /** (_powering held) All that is to be done before the power. Its state when it stays awake after all. */
        fun _lieDown(number: Int, ours: Boolean, hasStandby: Boolean): Dict? {
            lock.hold {
                if (_wanted > number || (ours && !(0 <= index && index < len(queue)))) {  // the music was taken to another device meanwhile
                    return _wantedAwake()
                }
                if (ours && hasStandby) {
                    if (_slept == null) {
                        val stopped = transport in listOf("STOPPED", "NO_MEDIA_PRESENT")  // then the history says where, if part way
                        _slept = Pair(queue[index].entry, if (stopped) 0.0 else goesOnFrom())
                    }
                    _closeListen("stopped")  // the history has the place too
                }
            }
            return null
        }

        /** (lock held) Somebody plays something in the moment in which it was to go to sleep, or has taken the music along: it stays awake, and the
         * timer is over. */
        fun _wantedAwake(): Dict {
            sleep.cancel()
            version += 1
            return state()
        }

        /** A device in standby wakes up before music starts. No lock held: it takes a few seconds. True when it was asleep. */
        fun wake(): Boolean {
            if (!(device != null && (standby || _going))) {
                return false
            }
            _powering.hold {
                val dev = device ?: return false
                streammagic.setPower(dev, true)
            }
            _refresh()
            return true
        }

        fun _sleepIfDue() {
            if (!sleep.due()) {
                return
            }
            try {
                goToSleep()
            } catch (e: UpnpError) {
                lock.hold {
                    error = "sleep timer: ${s(e)}"
                    if (sleep.reached || sleep.givenUp()) {  // at the end of an album it is quiet at least
                        sleep.cancel()
                        version += 1
                    }
                }
            }
        }

        /** A device with a standby that plays nothing, from us or any source, for its idle minutes goes to it. Its own power-down
         * does not: our polls keep it awake. Paused counts as nothing; an input that is on (Aux) plays. */
        fun _sleepIfIdle() {
            val dev = device
            if (dev == null || !streammagic.known(dev)) {
                return
            }
            lock.hold {
                if (standby || !connected || calibrating || sleep.armed || _busy()) {
                    _quietSince = null
                    return
                }
                val now = time.time()
                if (_quietSince == null) {
                    _quietSince = now
                }
                val minutes = if (now - _quietSince!! >= 60) renderers.idleSleep(dev.udn) else 0  // the setting read once a minute is enough
                if (minutes == 0 || now - _quietSince!! < minutes * 60) {
                    return
                }
                _quietSince = null
            }
            try {
                goToSleep()
            } catch (e: UpnpError) {
                lock.hold {
                    error = "sleep when idle: ${s(e)}"
                }
            }
        }

        // ── polling ───────────────────────────────────────────

        fun _refresh(): Dict {
            try {
                _poll()
            } catch (e: UpnpError) {
                error = str(e)
            }
            return state()
        }

        fun _poll() {
            val dev = device
            if (dev == null) {
                return
            }
            if (sonos.isSonos(dev) && _followsAGroup(dev)) {
                return
            }
            capabilities.look(dev)  // once per device
            val look = _looking.hold { _looks += 1; _looks }
            val started = _started; val told = _told; val volumeTold = _volumeTold
            val began = time.time()
            val info = dev.call(AVT, "GetTransportInfo", "InstanceID" to 0)
            val asked = time.time(); val saidAt = time.monotonic()
            val pos = dev.call(AVT, "GetPositionInfo", "InstanceID" to 0)
            val answered = time.time()
            val uri = pos.get("TrackURI", "")
            if (_group != null && _groupMoved(info.get("CurrentTransportState", ""), uri)) {
                return
            }
            // not one of our URLs, or ours but not playing: ask the device itself what it plays (any source), outside the lock.
            // A device switched to another input (the Evo on Aux) keeps our paused track loaded: its UPnP side says nothing.
            val oursLoaded = _queuePos(uri) != null && _isOurHost(uri)
            val idle = info.get("CurrentTransportState", "") !in listOf("PLAYING", "TRANSITIONING")
            val otherAsked = time.time()
            _stillSince = if (idle) _stillSince or { otherAsked } else null
            val onAir = _isStation(uri) && !idle  // not in Python: a radio station of ours. The device's own words about it say no more than ours
            val other = if ((!oursLoaded || idle) && !onAir) streammagic.nowPlaying(dev) else null
            val loaded = info.get("CurrentTransportState", "") in listOf("PLAYING", "TRANSITIONING", "PAUSED_PLAYBACK")
            var elsewhere = if (loaded && !_isOurHost(uri)) otherserver.follow(dev.udn, uri, this.other) else null
            if (elsewhere != null && idle && other != null && other["state"] == "play" && !_names(other, elsewhere.track)) {
                elsewhere = null  // paused there, and the device plays something else since
            }
            val zone = streammagic.zone(dev)
            val standby = zone.flag("standby")
            var vol: Int? = null
            val groupVolume = sonos.volume(dev)
            if (groupVolume != null) {
                vol = groupVolume
            } else if (dev.has(RC)) {
                try {
                    vol = nearInt(dev.call(RC, "GetVolume", "InstanceID" to 0, "Channel" to "Master").get("CurrentVolume", ""))
                } catch (e: Exception) { if (e !is UpnpError && e !is ValueError) throw e
                    vol = null
                }
            }
            var volumeDb = zone.numOrNull("volume_db")
            if (volumeDb == null && dev.udn.startsWith("browser:") && vol != null) {
                volumeDb = if (vol > 0) 20 * math.log10(truediv(vol, 100)) else -120.0  // the page's gain: what the ear gets
            }
            if (volumeDb != null && zone["volume_percent"] != null) {
                renderers.learnVolume(dev.udn, zone.int("volume_percent"), volumeDb)  // the device's volume curve, for levelling
            }
            val levAlbum: String?
            val levPosition: Double
            val atWork: Int
            val levEntry: Long?
            val byHand: Boolean
            lock.hold {
                if (started != _started || told != _told) {
                    return  // a track was started, or the device told to do something, while we asked: this answer describes what was before
                }
                if (look < _lastLook) {
                    return  // another look that began later has answered already
                }
                _lastLook = look
                if (_asking != null) {  // it has nothing of ours yet, and says how it was left
                    if (standby && _unasked()) {
                        this.standby = true  // sent to sleep meanwhile, by its remote or its app
                    }
                    return
                }
                if (!standby && _stillTheOneBefore(info.get("CurrentTransportState", ""), _queuePos(uri))) {
                    return
                }
                if (!standby && _silentAfterASeek(info.get("CurrentTransportState", ""), uri, other)) {
                    return
                }
                transport = info.get("CurrentTransportState", "")
                if (standby) {
                    if (!this.standby && _slept == null && !external && 0 <= index && index < len(queue)) {
                        _slept = Pair(queue[index].entry, goesOnFrom())  // sent to sleep elsewhere: its remote, its app
                    }
                    if (sleep.armed) {
                        sleep.cancel()
                        version += 1
                    }
                }
                this.standby = standby
                position = seconds(pos.get("RelTime", ""))
                val read: Boolean
                _volumeLock.hold {
                    read = volumeTold == _volumeTold
                    if (read) {
                        volume = vol; this.volumeDb = volumeDb
                    }
                }
                if (read) {
                    _volumeFollowed(vol)
                } else {
                    vol = null; volumeDb = null  // changed while we asked: the next reading tells
                }
                var qpos = _queuePos(pos.get("TrackURI", ""))
                val ours = qpos != null && qpos < len(queue) && _isOurHost(pos.get("TrackURI", ""))
                if (ours && (transport == "PLAYING" || position > 0.0 && _slept == null)) {  // what one says that slept is not where it is
                    _unheard = null
                }
                val held = _heldPosition(position, transport == "PLAYING", if (ours) qpos else if (elsewhere != null) _theirs(elsewhere) else null)
                if (held != null) {
                    position = held
                } else if (_slept != null && transport !in listOf("PLAYING", "TRANSITIONING")) {
                    position = _slept!!.second  // the device has forgotten it: where Play goes on
                }
                // our track loaded but paused or stopped while the device plays something else: that source is on
                var over = other != null && other["state"] == "play" && transport !in listOf("PLAYING", "TRANSITIONING")
                // we just paused or started it: one of the two APIs is late, it is no other source
                val since = if (transport == "PAUSED_PLAYBACK") _switchedAt else if (wasPlaying) 0.0 else maxOf(_switchedAt, _startedAt)
                if (over && (otherAsked - since < SETTLES && !_over || ours && _names(other!!, _track(queue[qpos!!].track)))) {
                    over = false
                }
                _over = over
                val takenOver = ours && over
                if (!(loaded && otherserver.isFile(uri)) || over) {
                    _fileOn = false  // and stays so when that source is paused: Play is for it, not for the file under it
                } else if (transport != "PAUSED_PLAYBACK") {
                    _fileOn = true
                }
                if (this.other != null && elsewhere == null && transport in listOf("STOPPED", "NO_MEDIA_PRESENT")) {
                    external = false  // its music is over
                }
                this.other = elsewhere
                if (!onAir && (standby || began - _startedAt >= SETTLES)) {
                    _offAir()  // stopped on the device, asleep, or something else is on: never begun again by itself
                }
                val on = station
                if (on != null) {
                    external = true; now = _onAir(on); position = 0.0
                } else if (elsewhere != null) {
                    external = true; now = other
                } else if (other != null && (!ours || takenOver)) {
                    external = other["state"] in ACTIVE_STATES
                    now = if (external) other else null
                    if (external) {
                        position = other.num("position")
                    }
                } else if (ours) {
                    external = false  // back on our track (also stopped): no other source any more
                } else if (transport in listOf("PLAYING", "TRANSITIONING", "PAUSED_PLAYBACK")) {
                    external = !ours && !pos["TrackURI"].isNullOrEmpty()
                } else if (other == null && !streammagic.known(dev)) {  // one that has the other API did not answer it just now
                    external = false  // what it had is over
                }
                if (ours && !takenOver) {
                    now = null
                }
                if (_ready != null && external && sounds() && time.time() - _hushed >= SETTLES) {
                    _ready = null  // somebody put another source on since: Play is for that one
                }
                if (external || standby) {
                    _ranOut = 0.0  // what was put on since is not to be followed by a guest's song
                }
                val follows = index  // which of ours plays, unless the device moved on
                val removed = qpos == null && wasPlaying && transport in listOf("PLAYING", "TRANSITIONING") && _wasGiven(uri)
                if ((ours || removed) && qpos != index) {
                    val finished = 0 <= index && index < len(queue) && (duration <= 0.0 || lastPlayingPosition >= duration - END_MARGIN)
                    if (finished && (removed || qpos != _nextPos()) && !userStopped && transport != "PAUSED_PLAYBACK") {
                        // the track ended and the renderer went on with a leftover of its own queue (the Evo keeps every
                        // track it was given next): our queue decides, the next of ours or, at its end, the music stops
                        val nxt = _nextPos(); external = false
                        try {
                            if (nxt != null) {
                                _playAt(nxt)
                            } else {
                                devStop()
                            }
                        } catch (e: UpnpError) {
                            error = str(e)
                        }
                        return
                    }
                    // a stopped renderer plays nothing to follow: at the end of its queue the Evo points at its first track
                    // nor does one in standby, or just out of it, which says "paused" with the track it had before (a CXN100)
                    val asleep = standby || _slept != null && transport == "PAUSED_PLAYBACK"
                    if (qpos != null && transport !in listOf("STOPPED", "NO_MEDIA_PRESENT") && !asleep) {
                        if (finished && transport == "TRANSITIONING") {  // one that it cannot play is passed over, as when we start it
                            _untold = queue[qpos].entry; _silentStart = null
                        }
                        qpos = _pastGuests(qpos); index = qpos  // the renderer moved on by itself (gapless SetNext, its own Next button)
                        _inTurn()
                        version += 1
                    }
                }
                if (ours && qpos == index) {
                    duration = seconds(pos.get("TrackDuration", ""))
                    if (duration <= 0.0 && 0 <= index && index < len(queue)) {
                        val t = _track(queue[index].track)
                        duration = if (!t.isNullOrEmpty()) t.num("duration") else 0.0  // the Evo reports 0:00:00 for WAV
                        _length = t?.get("duration")
                    }
                }
                if (transport != "TRANSITIONING" || !now.isNullOrEmpty()) {
                    times.seen(if (!now.isNullOrEmpty()) now!!["state"] == "play" else transport == "PLAYING", saidAt)
                }
                val playing = transport == "PLAYING" && ours
                if (playing && held == null) {  // a held seek target is not a reading: the precise clock waits for real ones
                    clock.observe(Pair(index, uri), position, (asked + answered) / 2, (answered - asked) / 2)
                    _lead = (asked + answered) / 2 - began  // from the start of a poll to the moment it reads the position
                } else if (elsewhere != null && transport == "PLAYING" && held == null) {
                    clock.observe(Pair(elsewhere.base, uri), position, (asked + answered) / 2, (answered - asked) / 2)
                    _lead = (asked + answered) / 2 - began
                    lev.cancel()
                } else {
                    clock.reset()
                    if (external || transport != "TRANSITIONING") {
                        lev.cancel()  // paused, stopped, another source: the album does not end when it was going to
                    }
                }
                _countListening(playing)
                _pausedAt = if (transport == "PAUSED_PLAYBACK") _pausedAt or { time.time() } else null
                if (playing) {
                    val g = sonos.group(dev.udn)
                    _group = if (g != null && len(g.rooms) > 1) Pair(g.speakers, time.time()) else null
                    error = ""; ended = false; _slept = null
                    _untold = null; _unplayable = mutableListOf()
                    _missing = 0
                    if (time.time() - _haltedAt > HALTED && sleep.missed == 0.0) {  // the sleep timer's hour passed while the server was away: no more
                        userStopped = false  // it plays: after a restart of the server, or by its own remote
                    }
                    if (time.time() - _silenced > HALTED && _pausing < 0) {
                        _silenced = 0.0
                    }
                    _queueNext()
                }
                // fallback: the renderer stopped at the end of a track without chaining. Only at the end: a Stop from
                // the device itself (its remote, the StreamMagic app) mid-track must not start the next track. Nor does one put to sleep near its end.
                val nearEnd = duration <= 0.0 || lastPlayingPosition >= duration - END_MARGIN
                if (transport == "STOPPED" && wasPlaying && nearEnd && !userStopped && !external && !standby) {
                    val nxt = _nextPos()
                    if (nxt != null) {
                        _startNext(nxt)
                    } else {
                        _endOfQueue()
                    }
                }
                if (transport == "STOPPED" && wasPlaying && !nearEnd) {
                    userStopped = true  // stopped on the device: stay stopped
                }
                if (began - _startedAt >= SETTLES && (standby || external || transport == "PAUSED_PLAYBACK")) {  // sooner it may be from before
                    _untold = null  // somebody wanted something else since: that it stops one day says nothing of the file
                }
                _notPlayed(began)
                if (playing) {
                    lastPlayingPosition = position
                    _scheduleLevelling()
                }
                // between the end of a track and its stop a look may see it change over
                wasPlaying = playing || wasPlaying && ours && transport == "TRANSITIONING" && index == follows
                levAlbum = if (ours && !sleep.reached) _albumOf(index) else null
                atWork = _started
                levPosition = position; levEntry = if (!levAlbum.isNullOrEmpty()) queue[index].entry else null
                _wentQuiet = _wentQuiet || transport !in listOf("PLAYING", "TRANSITIONING")
                byHand = transport == "PLAYING" && qpos == null && !onAir && _isOurHost(uri)
            }
            if (volumeDb != null && atWork == _started) {  // not for an album that began in this moment
                lev.observe(if (zone["volume_percent"] != null) zone.int("volume_percent") else vol, volumeDb, levAlbum, levPosition, levEntry)
            }

            if (!byHand || !_playedByHand(this, uri, seconds(pos.get("RelTime", "")))) {
                _byHand = null
            }
        }

        /** (lock held) A track that was started, and the device stopped on it without ever playing it (a format it does not know, a damaged
         * file): on to the next one, and it is said. After a few in a row it is the device, or all of the files: it stays there. A browser
         * says it itself, and skips (static/js/browser-player.js). */
        fun _notPlayed(now: Double) {
            val waits = 0 <= index && index < len(queue) && _untold == queue[index].entry
            if (
                !waits
                || userStopped
                || external
                || standby
                || transport !in listOf("STOPPED", "NO_MEDIA_PRESENT")
                || browser.isBrowser(device)
            ) {
                _silentStart = null
                return
            }
            if (_silentStart == null) {
                _silentStart = now
            }
            val t = _track(queue[index].track)
            val nxt = _nextPos()
            if (!t.isNullOrEmpty() && 0 < t.num("duration") && t.num("duration") <= END_MARGIN && now - _silentStart!! >= t.num("duration")) {  // so short that it played between two polls
                _untold = null
                if (nxt == null) {
                    _endOfQueue()
                } else {
                    _startNext(nxt)
                }
                return
            }
            if (now - _silentStart!! < NOT_PLAYED_SECONDS) {
                return
            }
            _unplayable.add(if (!t.isNullOrEmpty()) t.str("title") else "a track")
            var told = "${device!!.name} could not play ${_unplayable.last()}"
            if (len(_unplayable) < NOT_PLAYED_MOST && nxt != null && nxt != index) {
                _notice = Pair("$told: on to the next track", now + NOTICE_SECONDS)
                _startNext(nxt)
                return
            }
            if (len(_unplayable) > 1) {
                told = "${device!!.name} could not play ${len(_unplayable)} tracks in a row, ${_unplayable.last()} the last one"
            }
            error = told; _notice = Pair("", 0.0)
            userStopped = true; _untold = null; _unplayable = mutableListOf()
        }

        fun _startNext(pos: Int) {
            try {
                _playAt(pos)
            } catch (e: UpnpError) {
                error = str(e)
            }
        }

        /** This Sonos speaker plays with a group another one leads: it says "playing", with a track that is not what is
         * heard. Not asked then; its own queue waits, stopped, until it plays for itself again. */
        fun _followsAGroup(dev: Device): Boolean {
            renderers.refreshGroups()
            if (renderers.playsFor(dev.udn) == dev.udn) {
                return false
            }
            if (_group != null && _groupMoved("", "")) {
                return true
            }
            lock.hold {
                _closeListen("stopped")
                listenEntry = null
                lev.cancel()
                clock.reset()
                transport = "STOPPED"; wasPlaying = false; userStopped = true; _asking = null
                external = false; now = null; nextQueued = null
            }
            return true
        }

        /** Our music played on a Sonos group and this speaker no longer plays it: Sonos may have handed the group to another
         * one of its speakers (this one left it), where the music goes on. Then the queue goes there too. */
        fun _groupMoved(transport: String, uri: String): Boolean {
            val group = _group  // another look may have found out meanwhile
            if (group == null) {
                return false
            }
            val (speakers, seen) = group
            if (_isOurHost(uri) && transport in listOf("PLAYING", "TRANSITIONING")) {
                return false
            }
            if (time.time() - seen > HANDOVER_SECONDS) {
                _group = null
                return false
            }
            renderers.refreshGroups(now = true)
            for (udn in speakers.map { u -> renderers.playsFor(u) }.toSet() - device!!.udn) {
                val heir = renderers.get(udn)
                if (heir == null) {
                    continue
                }
                val playing: Boolean
                val there: String
                try {
                    playing = heir.call(AVT, "GetTransportInfo", "InstanceID" to 0)["CurrentTransportState"] in listOf("PLAYING", "TRANSITIONING")
                    there = heir.call(AVT, "GetPositionInfo", "InstanceID" to 0).get("TrackURI", "")
                } catch (e: UpnpError) {
                    continue
                }
                if (playing && _isOurHost(there) && _musicMoved(this, heir, there)) {
                    return true
                }
            }
            return false
        }

        /** The key of the album at this queue position (in a set, its disc's own, unless it was made one disc), for levelling. */
        fun _albumOf(pos: Int): String? {
            if (!(0 <= pos && pos < len(queue))) {
                return null
            }
            return database.levelKey(queue[pos].track).ifEmpty { null }
        }

        /** Our queue plays, and this entry is the one playing or the next. */
        fun reaches(entry: Long): Boolean {
            lock.hold {
                if (!_playingOurs()) {
                    return false
                }
                val nxt = _nextPos()
                return entry == queue[index].entry || nxt != null && entry == queue[nxt].entry
            }
        }

        /** (lock held) The next entry starts another album: level for it when the previous album ends, as heard (the
         * precise position, the device's sound delay), so the volume changes between the two albums. */
        fun _scheduleLevelling() {
            val nxtPos = _nextPos()
            if (!lev.on() || nxtPos == null || nxtPos == index) {
                return
            }
            val nxt = _albumOf(nxtPos)
            if (nxt == null || nxt == _albumOf(index)) {
                return
            }
            loudness.want(nxt)  // measured before it starts, if it was not
            val now = time.time()
            val w = clock.window
            if (w == null || w.spread() > 0.2 || duration == 0.0) {
                return  // not precise yet: the next poll schedules it (or the poll that sees the new album levels it)
            }
            val delay = renderers.meterSettings(device!!.udn).num("delay_ms") / 1000
            lev.schedule(queue[nxtPos].entry, nxt, now + (duration - w.position(now)) + delay)
        }

        /** Seconds of music since the last look, if it plays. A page or a client that plays may have gone silent: the server
         * still takes it as playing for a while (browser.STALE), but only time that it spoke for counts. More than POLL_COUNTS
         * after a silence: then its position says how much of it was heard (`_count_listening`). */
        fun _heardSince(now: Double): Double {
            if (!browser.isBrowser(device)) {
                return maxOf(0.0, minOf(now - _lastPoll, POLL_COUNTS))  // a stalled poll, or the clock set back, must not count
            }
            val word = (device as browser.BrowserDevice).reportedAt; val before = _lastWord
            _lastWord = word
            return maxOf(0.0, word - before)
        }

        /** Seconds of the current listen; past half the track or 4 minutes it is a play. */
        fun _heard(seconds: Double, entry: Entry?) {
            listened += seconds
            listenHeard += seconds
            if (counted || entry == null) {
                return
            }
            val t = database.getTrack(entry.track)
            if (!t.isNullOrEmpty() && userdata.countsAsPlay(listened, t.num("duration"))) {
                counted = true; _playIn = listenId
                userdata.recordPlay(entry.track, if (device != null) device!!.name else "", profiles.chosen(entry.by), listenId)
                _listenSaved = 0.0  // save the row now, with counted set
            }
        }

        /** Follow the current listen: seconds heard (one play past half the track or 4 min, as before) and its row in
         * the history (opened when it starts playing, saved every 30 s, closed when it ends, is skipped or stops). */
        fun _countListening(playing: Boolean) {
            val now = time.time()
            var elapsed = _heardSince(now)
            var silent = elapsed > POLL_COUNTS
            _lastPoll = now
            val entry = if (0 <= index && index < len(queue) && !external) queue[index] else null
            if ((if (entry != null) entry.entry else null) != listenEntry) {
                if (silent) {  // it went on to this track meanwhile: up to its position is this one's, before that the end of the other
                    val byItself = entry != null && listenId != null  // a command closes the listen first
                    val here = if (byItself) minOf(elapsed, position) else 0.0
                    val rest = if (byItself) minOf(elapsed - here, maxOf(0.0, listenDur - listenPos)) else 0.0
                    if (rest != 0.0) {
                        listenPos += rest
                        _heard(rest, queue.firstOrNull { e -> e.entry == listenEntry })
                    }
                    elapsed = here; silent = false
                }
                _closeListen("stopped")  // the renderer moved on by itself (finished), or another source took over
                listenEntry = if (entry != null) entry.entry else null; listened = 0.0; counted = false
                _quietEntry = null
            }
            if (silent) {  // no more than its position has moved on
                var on = position - listenPos
                if (on < 0.0 && repeat == "one" && elapsed >= on + listenDur - POLL_COUNTS) {  // to the end, and again from the start
                    on += listenDur
                }
                elapsed = if (listenId != null) minOf(elapsed, maxOf(0.0, on)) else 0.0
            }
            if (entry == null) {
                return
            }
            val by = profiles.chosen(entry.by)  // a profile removed since: the first one
            val episode = podcasts.isOne(entry.track)
            if (_incognito(by) || entry.uncounted || _quietEntry == listenEntry) {
                // a guest's song is nobody's listening. Incognito: the track playing then is never recorded, even if incognito is turned off before its end
                _quietEntry = listenEntry
                return
            }
            if (episode) {
                _followEpisode(entry, by, playing, now)  // not in the history, nor a play
                return
            }
            if (!playing) {
                if (listenId != null) {
                    if (silent && elapsed != 0.0) {  // it played on before it paused
                        listenPos = position
                        _heard(elapsed, entry)
                        _pausedSince = null  // saved below
                    }
                    if (_pausedSince == null) {  // just paused: save where, so a restart resumes from here
                        _pausedSince = now
                        history.updateListen(listenId!!, listenPos, listenHeard, _playIn == listenId)
                    }
                    if (transport in listOf("STOPPED", "NO_MEDIA_PRESENT") || now - _pausedSince!! > PAUSE_ENDS_LISTEN) {
                        _closeListen("stopped")
                    }
                }
                return
            }
            _pausedSince = null
            if (listenId == null && listenEntry != _listenMissing) {
                val t = database.getTrack(entry.track)
                listenHeard = 0.0
                _goOnAfterAStart(entry, by, now)
                if (listenId == null) {
                    listenId = history.openListen(entry.track, position, if (device != null) device!!.name else "", by)
                }
                if (listenId == null) {
                    _listenMissing = listenEntry  // no longer in the library: do not look it up every second
                }
                listenDur = duration or { (if (!t.isNullOrEmpty()) t.num("duration") else 0.0) }
                _listenSaved = now
            }
            listenPos = position
            if (duration != 0.0) {
                listenDur = duration
            }
            _heard(elapsed, entry)
            if (listenId != null && now - _listenSaved >= history.SAVE_EVERY) {
                history.updateListen(listenId!!, listenPos, listenHeard, _playIn == listenId)
                _listenSaved = now
            }
        }

        /** (lock held) How far it got: kept every 30 s, and when it pauses, stops or leaves (`_close_listen`). */
        fun _followEpisode(entry: Entry, who: String, playing: Boolean, now: Double) {
            if (_leadsTo != 0.0 && position < _leadsTo - LED_NEAR) {
                // Not at its place yet: it was slow to start, was paused at once, or refused to go there. The place stays as it is, until it
                // gets there or somebody moves it
                if (playing && _goesOn == null && _led < LED_MOST && now - _ledAt > LED_AGAIN) {
                    _led += 1
                    _seekOncePlaying(_leadsTo)
                }
                return
            }
            if (entry.ear.isNotEmpty()) {
                if (playing && _seekHold == null) {
                    _leadsTo = 0.0
                }
                return
            }
            if (!playing) {
                _outlineFrom = null
            } else if (_outlineFrom == null || _outlineFrom!!.first != entry.entry) {
                _outlineFrom = Pair(entry.entry, time.monotonic())
            } else if (time.monotonic() - _outlineFrom!!.second >= episodewave.WAITS) {
                suppress<sqlite3.Error> {  // the music goes on
                    if (_listened != entry.entry) {
                        _listened = entry.entry
                        podcasts.heardNow(entry.track, who)
                        episodewave.saw(entry.track)
                        if (!outside) {
                            episodeahead.played(entry.track)
                        }
                    }
                    if (!outside) {
                        episodewave.want(entry.track, who)
                    }
                }
            }
            if (playing) {
                if (_seekHold == null) {  // the device says so itself
                    _leadsTo = 0.0
                }
                _spot = Spot(entry.track, who, position, duration, _saidAt(now))
                if (now - _spotKept < history.SAVE_EVERY) {
                    return
                }
            } else if (_spotSince == 0.0 && _spot == null) {  // paused since before the server started: what is said from here on is later
                _spotSince = now
            } else if (_spot != null && _spotKept == 0.0 && transport == "PAUSED_PLAYBACK") {  // moved while it is paused
                _spot = Spot(entry.track, who, position, duration, now)
            }
            _keepSpot()
        }

        /** (lock held) When the position was the device's word, or a seek's. A page or a client that has gone silent is taken as playing for a
         * while: what is said elsewhere meanwhile is later than its last word. */
        fun _saidAt(now: Double): Double {
            if (!browser.isBrowser(device)) {
                return now
            }
            return minOf(now, maxOf((device as browser.BrowserDevice).reportedAt, if (_seekHold != null) _seekHold!!.sent else 0.0) or { now })
        }

        /** (lock held) Once for each look at the device. */
        fun _keepSpot() {
            val spot = _spot
            if (spot == null || spot.kept) {
                return
            }
            spot.kept = true
            val kept = try {
                podcasts.keepPlace(spot.track, spot.who, spot.position, spot.length, _spotSince, spot.seen)
            } catch (e: sqlite3.Error) {  // a full disk: the music goes on
                print("  the place in an episode could not be kept: ${s(e)}")
                false
            }
            _spotKept = time.time()
            if (kept) {
                _spotSince = minOf(_spotKept, maxOf(_spotSince, spot.seen))
            }
        }

        /** (lock held) Whoever the episode here plays for got to another place in it since it was heard here: Play goes on there. */
        fun _elsewhere(): Boolean {
            val e = _current(); var who = ""
            if (_spotSince == 0.0 || e == null || external || !podcasts.isOne(e.track) || e.ear.isNotEmpty() || _incognito(profiles.chosen(e.by).also { who = it })) {
                return false
            }
            return podcasts.gotElsewhere(e.track, who, _spotSince, if (_slept != null) _slept!!.second else position)
        }

        /** The server started again while the device played on: the same listen goes on, and makes one play at most. */
        fun _goOnAfterAStart(entry: Entry, by: String, now: Double) {
            val first = _firstListen; _firstListen = false
            val cut = if (first && _started == 0 && device != null) history.cutOff(entry.track, position, device!!.name, by) else null
            if (cut.isNullOrEmpty()) {
                return
            }
            listened = cut.num("listened"); counted = cut.flag("counted")
            if (now - cut.num("ended_at") <= PAUSE_ENDS_LISTEN) {  // else a row of its own, as after any long pause
                listenId = cut.long("id"); listenHeard = cut.num("listened")
                _playIn = if (counted) cut.long("id") else null
                history.updateListen(listenId!!, position, listenHeard, counted)  // open again: another start may follow soon
            }
        }

        /** Close the open history row: finished when it was at the end of the track, else `outcome`. An episode's place is kept. */
        fun _closeListen(outcome: String) {
            var outcome = outcome
            _keepSpot()
            _spot = null
            if (listenId == null) {
                return
            }
            if (listenDur != 0.0 && listenPos >= listenDur - END_MARGIN) {
                outcome = "finished"
            }
            try {
                if (outcome == "skipped" && listenHeard < history.PASS_THROUGH && !counted) {
                    history.discard(listenId!!)  // only passed through (Back, Next pressed quickly): not a listen
                } else {
                    history.updateListen(listenId!!, listenPos, listenHeard, _playIn == listenId, outcome)
                }
            } finally {
                listenId = null; _pausedSince = null
            }
        }

        fun _isOurHost(uri: String): Boolean {
            if (uri.startsWith("/media/")) {
                return true  // a browser on this server (relative URL)
            }
            val at: urllib.parse.ParseResult
            try {
                at = urllib.parse.urlparse(uri)
                if (at.port != config.HTTP_PORT) {
                    return false
                }
            } catch (e: ValueError) {
                return false
            }
            // another wax-player of the house has the same port: its music is another source, not ours
            return at.hostname == config.PUBLIC_HOST || at.hostname in ssdp.ownIps() || at.hostname == ssdp.localIpTowards(_dev().host)
        }

        /** Since when a browser's page has not synced (now, while it does). */
        fun silentFrom(): Double {
            if (device == null) {
                return _made  // it never came
            }
            return _silentSince or { time.time() }
        }

        /** This is the player of a browser whose page has been gone for long. */
        fun _pageLeft(): Boolean {
            return (udn or { "" }).startsWith("browser:") && time.time() - silentFrom() >= browser.FORGET
        }

        /** Nothing follows this device any more (end_browser). */
        fun end() {
            lock.hold {
                _closeListen("stopped")
                _endedForGood = true
            }
            _saveQueue()
            _wake.set()
        }

        fun _loop() {
            while (!_endedForGood) {
                var wait: Double
                try {
                    wait = _nextPoll()
                } catch (e: Throwable) { if (e is BaseException) throw e  // nor for this
                    wait = POLL_SECONDS
                }
                _wake.wait(timeout = wait)
                _wake.clear()
                if (_endedForGood) {
                    return
                }
                try {
                    _step()
                } catch (e: Throwable) { if (e is BaseException) throw e
                    lock.hold {
                        error = "player error: ${_reason(e)}"
                    }
                }
            }
        }

        fun _step() {
            if (_pageLeft()) {
                endBrowser(this)
                return
            }
            _saveQueue()
            if (!follow()) {
                return
            }
            if (!calibrating) {  // else the clicks play: the calibration times the device itself, and gives it back after
                pollOnce()
                if (connected && !standby && devicetest.leftVolume(device!!.udn)) {
                    devicetest.giveVolumeBack(device!!)  // a restart cut a device test short
                }
                _sleepIfDue()
                _sleepIfIdle()
            }
        }

        /** (lock held) */
        fun _doesNotAnswer(why: String) {
            error = why; _pollError = error
            connected = false
            val now = time.time()
            if (_silentSince == null) {
                _silentSince = now
            } else if (now - _silentSince!! >= GONE_SECONDS && (external || transport in listOf("PLAYING", "TRANSITIONING"))) {
                _gone()
            }
        }

        /** One poll of the device; an unreachable device is "not connected" until it answers again. */
        fun pollOnce() {
            val before: Long
            lock.hold {
                _lastState = SharedMap(_lastState.filter { (_, s) -> time.time() - s.num("server_time") < KNOWN_FOR })
                before = _lastLook
            }
            try {
                _poll()
                lock.hold {
                    connected = true; _silentSince = null; _vanished = false
                    if (error.isNotEmpty() && error == _pollError) {
                        error = ""  // the device answers again: its "unreachable" is over, or a fault of ours (an action's own error stays)
                    }
                    _pollError = ""
                }
            } catch (e: UpnpError) {
                lock.hold {
                    if (_lastLook == before) {  // else another look has got its answer since, and this one began earlier
                        _doesNotAnswer(str(e))
                    }
                }
            } catch (e: Throwable) { if (e is BaseException) throw e
                lock.hold {
                    error = "player error: ${_reason(e)}"; _pollError = error
                }
            }
            looked = looked || device != null
        }

        /** (lock held) The device has not answered for GONE_SECONDS while something played: taken as stopped where it was. Left as
         * it was, it would play for ever: its listen stayed open, and new versions never installed (anything_plays). Should it
         * answer again, the next poll takes what it says. */
        fun _gone() {
            _closeListen("stopped")
            listenEntry = null
            lev.cancel()
            clock.reset()
            transport = "STOPPED"; wasPlaying = false; userStopped = true
            external = false; now = null; other = null; station = null; _asking = null
            _vanished = true
        }

        // ── state for the UI ──────────────────────────────────

        /** Whether the request's profile has a history to go back into. */
        fun _hasHistory(): Boolean {
            val seen = _historySeen
            if (profiles.current() !in seen && _historyExists()) {
                seen.add(profiles.current())  // once true, stays true (rows are only removed by the size limit)
            }
            return profiles.current() in seen
        }

        fun zoneUdn(): String {
            return if (udn != null) udn!! else if (device != null) device!!.udn else ""
        }

        /** Seconds to the next poll: about POLL_SECONDS, timed to narrow the position while it is not yet precise. */
        fun _nextPoll(): Double {
            val now = time.time()
            val w = clock.window
            if (w != null && w.spread() > 0.02) {
                return minOf(1.6, maxOf(0.3, w.nextTick(now + POLL_SECONDS * 0.6) - now - _lead))
            }
            return POLL_SECONDS * random.uniform(0.9, 1.1)
        }

        fun _clockJson(playing: Boolean): Dict? {
            val now = time.time()
            val elsewhere = if (external) other else null
            val w = if (playing && (elsewhere != null || !external)) clock.window else null
            if (w == null) {
                return null
            }
            var pos = w.position(now)
            val duration = if (elsewhere != null) elsewhere.track.num("duration") else this.duration
            if (duration != 0.0) {
                pos = minOf(pos, duration)
            }
            return dictOf("position" to round(maxOf(0.0, pos), 3), "at" to now, "spread" to round(w.spread(), 3))
        }

        /** The state for a page that only looks. A command on its way to a slow or silent device holds the lock for some seconds: the
         * page gets what was known just before, not a wait. The clock says when its position was read, so it still moves. The volume is the last
         * known one, as the next step up or down starts from it. */
        fun glance(): Dict {
            val who = profiles.current()
            val last = _lastState[who]
            if (lock.acquire(timeout = if (!last.isNullOrEmpty()) GLANCE_SECONDS else -1)) {
                val s: Dict
                try {
                    s = state(); _lastState[who] = s
                } finally {
                    lock.release()
                }
                return s
            }
            _volumeLock.hold {
                return dictOf(*last!!.pairs, "volume" to volume, "volume_db" to volumeDb, "server_time" to time.time())
            }
        }

        fun state(): Dict {
            lock.hold {
                var track: Dict? = null
                val elsewhere = if (external) other else null
                if (elsewhere != null && !elsewhere.ours) {
                    track = dictOf(*elsewhere.track.pairs, "liked" to false)
                } else if (elsewhere != null || 0 <= index && index < len(queue) && !external) {
                    val t = if (elsewhere != null) _track(elsewhere.track.long("id")) else _track(queue[index].track, _sent(queue[index]))
                    if (!t.isNullOrEmpty() && truthy(t["kind"])) {
                        val color = covercolors.known(t.str("art_hash"))
                        if (color == null) {
                            covercolors.soon(t.str("art_hash"))
                        }
                        val length = (_length ?: duration) or { t["duration"] }
                        val who = if (elsewhere != null) "" else profiles.chosen(queue[index].by)  // another server makes them for what it plays
                        val quiet = who.isEmpty() || queue[index].ear.isNotEmpty() || _incognito(who) || _quietEntry == queue[index].entry
                        track = dictOf(*t.pairs, "cover_color" to color, "duration" to length, "liked" to podcasts.likes(t.long("id")))
                        track = track or (dictOf("marks_turn" to podcastmarks.turn(t.long("id") - podcasts.NUMBERS)) or episodewave.words(t.long("id"), who, float(length), outside, quiet))
                    } else if (!t.isNullOrEmpty()) {
                        val album = database.albumHead(t.long("album_id"))  // at every poll of every page: not the whole album
                        if (album.isNotEmpty() && album["cover_color"] == null) {
                            covercolors.soon(album.str("art_hash"))
                        }
                        track = dictOf(
                            "id" to t["id"],
                            "title" to t["title"],
                            "artist" to t["artist"],
                            "album" to album.get("title", t["album"]),
                            "album_id" to t["album_id"],
                            "disc_no" to t["album_disc"],
                            "disc_name" to t["disc_name"],
                            "art_hash" to album.get("art_hash", ""),
                            "cover_color" to album["cover_color"],
                            "duration" to ((if (elsewhere != null) elsewhere.track["duration"] else _length ?: duration) or { t["duration"] }),
                            // Not in Python: what the file is that plays (an episode says it too). Another server's file is its own, not ours
                            *listOf("codec", "sample_rate", "bits").map { k -> k to (if (elsewhere != null) elsewhere.track[k] else t[k]) }.toTypedArray(),
                            "liked" to database.query("SELECT 1 FROM u.likes WHERE profile = wax_profile() AND kind = 'track' AND key = ?", t["path"]).isNotEmpty(),
                        )
                        val words = (t["path"] as? String)?.let { p -> lyrics.kind(p) } ?: ""  // not in Python
                        if (words.isNotEmpty()) {
                            track!!["lyrics"] = words
                        }
                    }
                }
                val dev = device
                var now: Dict? = null
                if (external && !this.now.isNullOrEmpty() && track.isNullOrEmpty()) {
                    val n = this.now!!
                    now = listOf("title", "artist", "album", "source", "duration", "encoding", "state").associate { k -> k to n.getValue(k) }.toMutableMap()
                    // a short key of the cover URL: the browser asks /api/player/art?v=<key>, a new cover gets a new key
                    now["art"] = if (truthy(n["art_url"])) hashlib.sha1(n.str("art_url").encode(), usedforsecurity = false).hexdigest().cut(0, 12) else ""
                }
                val playing: Boolean
                if (!now.isNullOrEmpty()) {
                    playing = now["state"] == "play"
                } else {
                    playing = transport in listOf("PLAYING", "TRANSITIONING") && (!external || track != null)
                }
                val entry = _current()
                val state = dictOf(
                    "zone" to renderers.said(zoneUdn()),  // the device this state is about (also before it is found again)
                    "renderer" to (if (dev != null) dev.toJson() else null),
                    "transport" to transport,
                    "playing" to playing,
                    "external" to (external && track.isNullOrEmpty()),
                    "incognito" to incognito,
                    "profile" to profiles.chosen(profiles.current()),  // who this answer is about: not who asked, when that one is gone
                    "likes" to userdata.likesSaid(profiles.chosen(profiles.current())),
                    "by" to (if (entry != null && !external) profiles.chosen(entry.by) else ""),  // who it counts for
                    "now" to now,  // the device's own playback (another source), when it tells
                    *(station?.let { on -> arrayOf("station" to dictOf("id" to on["id"], "name" to on["name"], "codec" to radiosound.codecOf(on.str("kind")), "kbps" to on["kbps"], "art_hash" to on["art_hash"], "song" to radiorelay.title(on.long("id")))) } ?: arrayOf()),  // not in Python
                    "track" to track,
                    // Not in Python. The device gets the bytes of the file: always, but for a browser away from home, which may ask for smaller music
                    "as_it_is" to (track != null && !(outside && browser.isBrowser(dev))),
                    "position" to _shownAt(),
                    "index" to index,
                    "queue_length" to len(queue),
                    "queue_version" to version,
                    "has_next" to (!now.isNullOrEmpty() && station == null || !external && (_firstThere(index + 1) != null || _overAgain() != null)),
                    "repeat" to repeat,  // off, all, one
                    "shuffle" to shuffle,
                    // Back also goes past the start of the queue, into the history
                    "has_previous" to (!now.isNullOrEmpty() && station == null || !external && (index > 0 || _hasHistory())),
                    "volume" to volume,
                    // no volume control while the device does not answer or sleeps: a change would not be heard
                    // nor when its own settings keep it off, or it refused one (server/capabilities.py)
                    "can_volume" to (capabilities.volumeOff(dev).isEmpty() && connected && !standby),
                    "max_volume" to (if (dev != null) _maxVolume(dev) else 100),
                    "volume_db" to volumeDb,  // the device's own volume in dB, when it says (shown; the meters ignore it)
                    "meters" to (if (dev != null) renderers.meterSettings(dev.udn) else renderers.METER_DEFAULTS.toMutableMap()),
                    "clock" to _clockJson(playing),  // the precise position at server time `at` (VU meters)
                    "server_time" to time.time(),
                    "calibrating" to calibrating,
                    "levelling" to lev.json(),
                    "connected" to (dev != null && connected && !standby),
                    "standby" to (dev != null && connected && standby),
                    "can_sleep" to streammagic.known(dev),  // it has a standby wax-player can send it to, and wake it from
                    "sleep" to sleep.json(),  // the sleep timer: {"left": seconds} or {"after": "track" | "album"}
                    "error" to (error or { if (time.time() < _notice.second) _notice.first else "" }),
                )
                // the queue is the other server's, and what is done with it
                return if (elsewhere != null && !track.isNullOrEmpty()) dictOf(*state.pairs, *elsewhere.queue.pairs) else state
            }
        }
    }

    fun _incognito(profile: String): Boolean {
        return truthy(profiles.setting("incognito", profile))
    }

    fun _historyExists(): Boolean {
        return database.query("SELECT 1 FROM u.listens WHERE profile = wax_profile() LIMIT 1").isNotEmpty()
    }

    fun nowArtUrl(pl: Player): String {
        pl.lock.hold {
            return if (pl.external) (pl.now or { dictOf() }).str("art_url", "") else ""
        }
    }

    /** The device's limit; for a group of rooms, the lowest of theirs. */
    fun _maxVolume(dev: Device): Int {
        return sonos.roomUdns(dev.udn).map { udn -> renderers.maxVolume(udn) }.min()
    }

    var _actionCache: MutableMap<String, Set<String>> = sharedMap()

    /** AVTransport actions (cached per device). Unknown: assume SetNext, the STOPPED fallback covers a refusal. */
    fun _actions(dev: Device): Set<String> {
        if (dev.udn !in _actionCache) {
            _actionCache[dev.udn] = actionNames(dev, AVT) or { setOf("SetNextAVTransportURI") }
        }
        return _actionCache.getValue(dev.udn)
    }

    // ── zones: one player per device ──────────────────────────
    // Each device has its own player (queue, what plays, the listen being recorded). How pages use them is a setting:
    // A browser, a phone or a tablet is a device for itself only, in every one of them: nobody else sees it, chooses it or plays on it
    // (shared/cases/own-device.json).
    //   "device": each browser chooses its device and sees that device's queue. Choosing another device while music plays takes the
    //            music along, unless that device is already playing.
    //   "shared" (like Spotify): one current device of the house for every browser; choosing another one moves the queue there. Who plays on
    //           the very phone or browser they hold has a queue of their own there, and the one for all stays as it is.
    //           So does pressing Play on another device that still has a track of that queue (`_played_by_hand`), when the current one is quiet.
    //   "auto": the same as "device" for the server. A page or another client that is opened then shows what plays at home, unless it plays
    //           itself (static/js/rooms.js): `now_playing` is what it asks. `queue_mode` never says "auto", for the clients that do not know it.

    val QUEUE_MODES = listOf("auto", "device", "shared")
    val START_TAKES = 15.0  // seconds after a start in which a device that has a queue may not have been found yet
    var POLL_ZONES = true  // tests drive the polls themselves
    var _zones: MutableMap<String, Player> = sharedMap()
    val _zonesLock = threading.RLock()
    val EACH_BROWSERS = 4  // of them, for one person who signed in from outside
    var QUEUES_KEPT = 10  // of each person outside, one for each browser
    var MOST_OUTSIDE = 20_000  // tracks in the queue of somebody who signed in there
    var MAX_BROWSERS = 24  // players of browsers at once: each has a thread. The longest silent one makes room for a new one
    var _movedTo: MutableMap<String, String> = sharedMap()  // a Sonos speaker that left its group -> the one the music went on with, for the pages that were on it
    @Volatile var player: Player? = null  // tests: the player of requests that name no device (else the saved device's zone)

    /** How the queues are kept: "device" or "shared". */
    fun queueMode(): String {
        return if (renderers.loadSettings()["queue_mode"] == "shared") "shared" else "device"
    }

    /** The setting is "auto". */
    fun queueAuto(): Boolean {
        return renderers.loadSettings()["queue_mode"] == "auto"
    }

    @Volatile var _began = time.monotonic()

    /** What a client asks as it opens, answered from what the players last saw: no device is asked, so none makes it wait. A browser's
     * own music is not in it: only that browser may know. "known" is false for a moment after a start, while devices are still looked for. */
    fun nowPlaying(): Dict {
        val first = _playsFor(str(renderers.loadSettings()["renderer_udn"] or { "" }))
        val players: List<Player>
        _zonesLock.hold {
            players = _zones.filter { (udn, _) -> udn.isNotEmpty() && !udn.startsWith("browser:") && renderers.playsFor(udn) == udn }.map { (_, pl) -> pl }
        }
        val known = time.monotonic() - _began > START_TAKES || players.all { pl -> pl.looked }
        val seen = players.map { pl -> Pair(pl, pl.device) }
        val devices = seen.filter { (_, dev) -> dev != null }.map { (pl, dev) -> dictOf("udn" to pl.udn, "name" to dev!!.name, "playing" to pl.sounds(), "ours" to pl._playingOurs()) }.toMutableList()
        devices.sortWith(compareBy({ d -> d["udn"] != first }, { d -> d.str("name").casefold() }, { d -> d.str("udn") }))  // the one chosen last, then by name
        return dictOf("queue_auto" to queueAuto(), "known" to known, "devices" to devices)
    }

    /** `current`: the device of the page that changes it; going to "shared", it becomes the device of every page, unless it is that page itself. */
    fun setQueueMode(mode: String, current: String = ""): String {
        if (mode !in QUEUE_MODES) {
            throw ValueError("queue mode must be one of ${", ".join(QUEUE_MODES)}")
        }
        val dev = if (current.isNotEmpty()) renderers.get(current) else null
        if (mode == "shared" && dev != null && !browser.isBrowser(dev)) {
            renderers.saveSettings("queue_mode" to mode, "renderer_udn" to dev.udn, "renderer_location" to dev.location)
        } else {
            renderers.saveSettings("queue_mode" to mode)
        }
        return mode
    }

    fun _short(text: String): String {
        return hashlib.sha1(text.encode(), usedforsecurity = false).hexdigest().cut(0, 16)
    }

    /** `whose`: somebody who signed in from outside. Theirs has another name, so nobody else is given it, also after a restart. */
    fun _queueFile(udn: String, whose: String = ""): Path {
        var udn = udn
        udn = renderers.said(udn)
        return config.DATA_DIR / "queues" / (if (whose.isNotEmpty()) "${_short(whose)}-${_short(udn)}.json" else "${_short(udn)}.json")
    }

    /** Each browser that person ever used leaves a queue: the last ones stay. */
    fun _forgetOldQueues(whose: String, but: String) {
        val inUse = (listOf(_queueFile(but, whose)) + _zones.values.map { pl -> pl.queueFile }).toSet()
        suppress<OSError> {  // a disk that is away: another time
            val files = (config.DATA_DIR / "queues").glob("${_short(whose)}-*.json").sortedByDescending { f -> f.stat().stMtime }
            for (f in files.cut(QUEUES_KEPT)) {
                if (f !in inUse) {
                    f.unlink(missingOk = true)
                }
            }
        }
    }

    /** The player of a device (created on first use, with the queue it had before a restart). "": no device chosen. */
    fun zone(udn: String, whose: String = ""): Player {
        _zonesLock.hold {
            var pl = _zones[udn]
            if (pl == null) {
                val qfile = if (udn.isNotEmpty()) _queueFile(udn, whose) else null
                pl = Player(queueFile = qfile, poll = udn.isNotEmpty() && POLL_ZONES, udn = udn)
                _zones[udn] = pl
            }
            return pl
        }
    }

    fun _syncs(udn: String): Boolean {
        val dev = renderers.get(udn)
        return browser.isBrowser(dev) && (dev as browser.BrowserDevice).alive
    }

    /** The player of a browser, made when there is room. None: MAX_BROWSERS of them have their page open, or half of that from outside
     * (server/access.py). `whose`: who signed in there; the udn is theirs alone (browser.udn_of), and they do not get all of the places. */
    fun browserZone(udn: String, outside: Boolean = false, whose: String = ""): Player? {
        var gone: Player? = null
        val pl: Player
        _zonesLock.hold {
            if (udn !in _zones) {
                var others = _zones.filter { (u, _) -> u.startsWith("browser:") }.map { (_, pl) -> pl }
                val theirs = others.filter { pl -> pl.outside }
                val theirOwn = others.filter { pl -> pl.whose == whose }
                var full = whose.isNotEmpty() && len(theirOwn) >= EACH_BROWSERS
                if (full) {
                    others = theirOwn
                } else if (outside && len(theirs) >= MAX_BROWSERS.floorDiv(2)) {
                    full = true; others = theirs
                }
                if (full || len(others) >= MAX_BROWSERS) {
                    val silent = others.filter { pl -> !_syncs(pl.udn!!) }
                    if (silent.isEmpty()) {
                        return null
                    }
                    gone = _zones.pop(silent.minBy { pl -> pl.silentFrom() }.udn!!)
                }
            }
            if (whose.isNotEmpty() && udn !in _zones) {
                _forgetOldQueues(whose, but = udn)
            }
            pl = zone(udn, whose)
            pl.outside = outside; pl.whose = whose
        }
        if (gone != null) {
            endBrowser(gone!!)
        }
        return pl
    }

    /** The page of this browser has gone: its player and its thread end. The queue stays on disk, for when the page comes back. */
    fun endBrowser(pl: Player) {
        _zonesLock.hold {
            if (pl.udn != null && _zones[pl.udn!!] === pl) {
                _zones.pop(pl.udn!!)
                browser.forget(pl.udn!!)
            }
        }
        pl.end()
    }

    fun _known(udn: String): Boolean {
        return udn in _zones || renderers.get(udn) != null || _queueFile(udn).exists()
    }

    /** The server stops: how far the episodes got. A player that is busy with its device is not waited for. */
    fun keepPlaces() {
        for (pl in _zones.values.toList()) {
            if (pl.lock.acquire(timeout = GLANCE_SECONDS)) {
                try {
                    pl._keepSpot()
                    pl._saveQueue()  // changed just now
                } catch (e: Throwable) { if (e is BaseException) throw e
                    print("  the queue of a player was not saved: ${traceback.typeName(e)}")
                } finally {
                    pl.lock.release()
                }
            }
        }
    }

    /** The owner corrected an album: the pages read their queue again. Nothing is sent to a device: a renderer may add a
     * next track sent twice to the one it has (_queue_next), so it shows the new names from the next track it is given. */
    fun namesChanged() {
        val players: Set<Player>
        _zonesLock.hold {
            players = (_zones.values + (if (player != null) listOf(player!!) else listOf())).toSet()
        }
        for (pl in players) {
            pl.lock.hold {
                pl.version += 1
            }
        }
    }

    /** Where several people's songs take turns (server/jam.py): one player. None while its queue goes to another device, which takes as
     * long as the old one needs to stop: whoever changes something then looks again later (`jam.look`). */
    fun inTurns(): List<Player> {
        val players: Set<Player>
        _zonesLock.hold {
            players = (_zones.values + (if (player != null) listOf(player!!) else listOf())).toSet()
        }
        return players.filter { pl -> pl.turns != null }
    }

    /** Settings > Experimental. Off: at once, for everybody. */
    fun switchPodcasts(on: Boolean): Dict {
        podcasts.turnOn(on)
        if (!on) {
            val players: Set<Player>
            _zonesLock.hold {
                players = (_zones.values + (if (player != null) listOf(player!!) else listOf())).toSet()
            }
            for (pl in players) {
                pl.noEpisodes()
            }
            podcastrelay.endAll()
            episodewave.stop()
        }
        return podcasts.public()
    }

    /** Not in Python. Settings > Experimental. Off: at once, for everybody. */
    fun switchRadio(on: Boolean): Dict {
        radio.turnOn(on)  // first: a room that does not answer must not hold this up, nor may one begin meanwhile
        if (!on) {
            stopStation(null)
        }
        return radio.public()
    }

    /** Not in Python. This station, or any, stops wherever it plays: it was taken away, or radio was turned off. */
    fun stopStation(id: Long?) {
        for (pl in _everyPlayer()) {
            val on = pl.station
            if (on != null && (id == null || on.long("id") == id)) {
                suppress<UpnpError> { pl.stop() }
            }
        }
    }

    /** Not in Python. Whether a player was told to play this station: only then its stream is answered. */
    fun playsStation(id: Long): Boolean = _everyPlayer().any { pl -> pl.station?.long("id") == id }

    fun _everyPlayer(): Set<Player> = _zonesLock.hold { (_zones.values + (if (player != null) listOf(player!!) else listOf())).toSet() }

    /** A device or a browser plays our music (another source goes on without us), or the meters are being calibrated. */
    fun anythingPlays(): Boolean {
        val players: Set<Player>
        _zonesLock.hold {
            players = (_zones.values + (if (player != null) listOf(player!!) else listOf())).toSet()
        }
        return players.any { pl -> pl.calibrating || pl._playingOurs() || pl.station != null }
    }

    /** The tracks in every queue. No player's lock is taken: a scan asks. */
    fun queuedIds(): Set<Long> {
        val players: Set<Player>
        _zonesLock.hold {
            players = (_zones.values + (if (player != null) listOf(player!!) else listOf())).toSet()
        }
        return players.flatMap { pl -> pl.whole.map { e -> e.track } }.toSet()
    }

    /** Something plays through this server, or a device is being tested. */
    fun inUse(): Boolean {
        val players: Set<Player>
        _zonesLock.hold {
            players = (_zones.values + (if (player != null) listOf(player!!) else listOf())).toSet()
        }
        return players.any { pl -> pl.testing || pl.calibrating || pl._playingOurs() }
    }

    /** This episode plays at home, and not in private. */
    fun heardOpenly(number: Long): Boolean {
        val players: Set<Player>
        _zonesLock.hold {
            players = (_zones.values + (if (player != null) listOf(player!!) else listOf())).toSet()
        }
        for (pl in players) {
            val entry: Entry?
            pl.lock.hold {
                entry = if (pl._playingOurs() && !pl.outside) pl.queue[pl.index] else null
            }
            if (entry != null && entry.track == number && entry.ear.isEmpty() && !_incognito(profiles.chosen(entry.by)) && pl._quietEntry != entry.entry) {
                return true
            }
        }
        return false
    }

    /** The player of a device, if it has one (none is made). */
    fun existingZone(udn: String): Player? {
        _zonesLock.hold {
            return _zones[udn]
        }
    }

    /** Wake a device, or put it to sleep (the music playing there pauses). */
    fun setPower(udn: String, on: Boolean) {
        val dev = renderers.get(udn)
        if (dev == null) {
            throw UpnpError("renderer not found, search again")
        }
        if (!streammagic.supported(dev)) {
            throw UpnpError("${dev.name} cannot be put to sleep from here")
        }
        val pl = existingZone(udn)
        if (pl != null && pl.testing) {
            throw UpnpError("a device test is running: finish or stop it first")
        }
        if (pl == null || pl.device == null) {
            streammagic.setPower(dev, on)
        } else if (on) {
            pl._powering.hold {
                streammagic.setPower(dev, true)
            }
            pl._refresh()
        } else {
            pl.goToSleep()
        }
    }

    /** "on", "standby", or "" for a device that has no standby of this kind or does not say. Those no player follows are asked. */
    fun powers(devices: List<Device>): Map<String, String> {
        val out = mutableMapOf<String, String>(); val ask = mutableListOf<Device>()
        for (dev in devices) {
            val pl = existingZone(dev.udn)
            if (browser.isBrowser(dev)) {
                out[dev.udn] = ""
            } else if (pl != null && pl.device != null && pl.connected) {
                out[dev.udn] = if (streammagic.known(dev)) (if (pl.standby) "standby" else "on") else ""
            } else {
                ask.add(dev)
            }
        }
        if (ask.isNotEmpty()) {
            with_(concurrent.futures.ThreadPoolExecutor(maxWorkers = 8)) { pool ->
                for ((dev, on) in ask.zip(pool.map(streammagic::isOn, ask))) {
                    out[dev.udn] = if (on == null) "" else if (on) "on" else "standby"
                }
            }
        }
        return out
    }

    /** The device of a page that has not chosen one: the last network device chosen (in "shared" mode, the current one). */
    fun defaultUdn(client: String = ""): String {
        val udn = str(renderers.loadSettings()["renderer_udn"] or { "" })
        if (udn.startsWith("browser:") && udn != browser.udnOf(client)) {
            return ""  // another browser: it plays for itself only. Saved by an older version, which let one be the device of all
        }
        return _playsFor(udn)
    }

    /** The device a page is on, when Sonos rooms were grouped or parted since it chose. */
    fun _playsFor(udn: String): String {
        return renderers.playsFor(_movedTo.get(udn, udn))
    }

    /** Too many browsers from outside play already. */
    class NoPlace(words: String = "") : Exception(words)

    /** The player a request is about: the device its page chose (X-Wax-Zone), if it may use it. */
    fun zoneFor(client: String, wanted: String, outside: Boolean = false): Player {
        var wanted = wanted
        if (player != null && wanted.isEmpty()) {
            return player!!
        }
        if (wanted.isEmpty() || queueMode() == "shared" && !wanted.startsWith("browser:")) {
            return zone(defaultUdn(client))
        }
        if (wanted.startsWith("browser:")) {
            val mine = client.isNotEmpty() && wanted == browser.udnOf(client)  // a browser plays only for itself
            val own = if (mine) browserZone(wanted, outside) else null
            if (mine && outside && own == null) {  // said, not answered with another player: the page would stay with that one, in the living room
                throw NoPlace("too many browsers are playing: close Wax Player in one of them, or choose another device")
            }
            return own ?: zone(defaultUdn(client))
        }
        val ok = _known(wanted)
        wanted = _playsFor(wanted)
        return zone(if (ok) wanted else defaultUdn(client))
    }

    val _chosen: MutableMap<String, Triple<String, String, Double>> = linkedMapOf()  // page -> what it chose last: from which device, to which, when
    val _chosenLock = threading.Lock()  // for the lines above alone: nothing else is taken inside
    val CHOSEN_LATELY = 15.0  // seconds: a tap put right at once still names the device the page was on

    /** A page chooses the device to play on (see the modes above); returns that device's state. Of two choices that leave the same device one comes
     * after the other: two taps in a row would each move the queue from there, and the second would find none. Another room does not wait. */
    fun choose(client: String, current: Player, udn: String): Dict {
        var current = current
        val left = if (queueMode() == "shared") zone(defaultUdn()) else current
        val got = left.leaving.acquire(timeout = 20)  // a silent device does not hold the others for longer
        try {
            val (was, to, at) = _chosenLock.hold { _chosen[client] ?: Triple("", "", 0.0) }
            if (client.isNotEmpty() && was == current.zoneUdn() && time.monotonic() - at < CHOSEN_LATELY && to in _zones && current.queue.isEmpty()) {
                current = zone(to)  // the music went there a moment ago
            }
            val here = current.zoneUdn(); val had = current.queue.isNotEmpty()
            val state = _choose(client, current, udn)
            val target = renderers.playsFor(udn)
            if (client.isNotEmpty() && had && current.queue.isEmpty() && target != here) {  // its music went along
                _chosenLock.hold {
                    _chosen.remove(client)
                    _chosen[client] = Triple(here, target, time.monotonic())
                    while (len(_chosen) > 50) {
                        _chosen.remove(_chosen.keys.first())
                    }
                }
            }
            return state
        } finally {
            if (got) {
                left.leaving.release()
            }
        }
    }

    fun _choose(client: String, current: Player, udn: String): Dict {
        var udn = udn
        udn = renderers.playsFor(udn)
        val dev = renderers.get(udn)
        if (dev == null || browser.isOutside(udn)) {
            throw UpnpError("renderer not found, search again")
        }
        _movedTo.pop(udn, null)
        val own = browser.isBrowser(dev); val shared = queueMode() == "shared"
        if (own && udn != browser.udnOf(client)) {
            throw UpnpError("a browser plays only for itself")
        }
        val target = zone(udn)
        val everybodys = if (shared && !own) zone(defaultUdn()) else current
        val alone = current.zoneUdn().startsWith("browser:")  // it plays on its own
        if (target.testing || !(shared && own) && (current.testing || everybodys.testing)) {
            throw UpnpError("a device test is running: finish or stop it first")
        }
        target.lock.hold {
            if (target.device !== dev) {
                target.device = dev; target.connected = false  // until the first poll of the device answers
            }
        }
        if (!shared) {
            transfer(current, target, everything = false)
        } else if (own) {
            transfer(target, target, everything = false)  // only a look at it: the queue of all stays where it is
        } else {  // one queue moves, never two after each other: a device that has just been told to play may not say so yet, and would lose its music
            if (everybodys.device != null && !everybodys.looked) {
                everybodys.pollOnce()  // just after a start: does it play?
            }
            val sounds: Boolean
            everybodys.lock.hold {
                sounds = everybodys._playingOurs()
            }
            if (sounds || !alone || !transfer(current, target, everything = false)) {  // its music goes along, as in the other modes, but over none that plays
                transfer(everybodys, target, everything = true)
            }
        }
        if (!own) {
            renderers.saveSettings("renderer_udn" to dev.udn, "renderer_location" to dev.location)
        }
        if (shared && !own && alone && current._playingOurs()) {
            // its music stayed behind: who went back to the queue of all does not hear both, and finds it at its place
            try {
                current.pause()
            } catch (e: UpnpError) {  // its page is silent just now: told when it is back
                if (current.device is browser.BrowserDevice) {
                    (current.device as browser.BrowserDevice).beQuiet()
                }
            }
        }
        target._wake.set()
        return target.state()
    }

    /** This browser is the device of its own player, and nothing else changes: no queue moves, and home's choice of a device stays. */
    fun playIn(pl: Player, dev: Device): Dict {
        pl.lock.hold {
            if (pl.device !== dev) {
                pl.device = dev; pl.connected = false  // until its first poll
            }
        }
        pl._wake.set()
        return pl.state()
    }

    /** Move the queue from one device to another. `everything` ("shared" mode): the queue always goes, playing,
     * paused or not. Otherwise only music that plays goes along, and only to a device that is not playing already. */
    fun transfer(src: Player, dst: Player, everything: Boolean): Boolean {
        if (dst.device != null && (!dst.looked || src !== dst && (!everything || src._playingOurs()))) {
            dst.pollOnce()  // is it playing, or asleep? (its player may not have polled it yet)
        }
        if (src === dst) {
            return false
        }
        val commands: Int
        dst.lock.hold {
            commands = dst._commands
            if (!everything && dst._busy()) {
                return false
            }
        }
        if (src._playingOurs()) {
            if (dst.wake() && !dst.connected) {  // the music goes there: awake first, and if it does not wake the music stays where it is
                dst.pollOnce()  // asleep it did not answer
            }
            if (!dst.connected && !browser.isBrowser(dst.device)) {
                throw UpnpError("${dst.device!!.name} does not answer: the music stays where it is")
            }
        }
        val moved: Dict
        src.lock.hold {
            if (!(if (!everything) src._playingOurs() else src.queue.isNotEmpty() || src.turns != null && dst.queue.isEmpty())) {
                return false
            }
            moved = src._handOver()
        }
        val newer: Boolean
        dst.lock.hold {
            newer = !everything && dst._commands != commands && dst._busy()  // somebody began something there while the music was on its way
            if (!newer) {
                if (moved.str("mode").isEmpty() && moved.int("index") >= 0 && dst.transport == "PAUSED_PLAYBACK" && !dst.external) {
                    moved["mode"] = "pause"  // it holds a track of the queue it had: Play is for this one
                }
                dst._takeOver(moved)
            }
        }
        if (newer) {
            src.lock.hold {
                if (src.queue.isEmpty()) {  // back to where it came from: nobody else has it
                    src._takeOver(moved)
                }
            }
            src._wake.set()
            return false
        }
        src._wake.set()
        dst._wake.set()
        return true
    }

    /** The music of a Sonos group goes on with another of its speakers, by itself: the queue follows, nothing is played again. False: what plays
     * there is not in this queue, or not any more: another look at the same moment has moved it. */
    fun _musicMoved(src: Player, heir: Device, uri: String): Boolean {
        val dst = zone(heir.udn)
        val duration: Double
        val length: Any?
        val position: Double
        val moved: Dict
        val pos: Int
        src.lock.hold {
            pos = src._queuePos(uri) ?: return false
            duration = src.duration; length = src._length; position = src.lastPlayingPosition
            moved = src._handOver(stop = false)
        }
        dst.lock.hold {
            dst.device = heir
            dst._playsAlready(dictOf(*moved.pairs, "index" to pos), duration, position)
            dst._length = length
        }
        _movedTo.pop(heir.udn, null)
        _movedTo[src.zoneUdn()] = heir.udn
        if (renderers.loadSettings()["renderer_udn"] == src.zoneUdn()) {
            renderers.saveSettings("renderer_udn" to heir.udn, "renderer_location" to heir.location)
        }
        dst._wake.set()
        return true
    }

    /** One queue for all, and `pl` is not the device chosen, but plays a track of that queue: it had it from before, and somebody pressed
     * Play on the device. When the chosen one does not play, the queue goes where the music is. False: nothing of the kind, or no longer. */
    fun _playedByHand(pl: Player, uri: String, position: Double): Boolean {
        if (queueMode() != "shared" || browser.isBrowser(pl.device) || pl.testing || pl.calibrating) {
            return false
        }
        val chosen = existingZone(defaultUdn())
        if (chosen == null || chosen === pl || chosen.whose.isNotEmpty() || chosen.testing || chosen.calibrating) {
            return false
        }
        if (!chosen.zoneUdn().startsWith("browser:") && !chosen.looked && time.monotonic() - _began < START_TAKES) {
            return false  // just started: it may play, and has not been asked yet
        }
        if (!chosen.lock.acquire(timeout = GLANCE_SECONDS)) {
            return false  // it is being told something: perhaps to play
        }
        val pos: Int?
        var commands: Int
        val track: Dict?
        val moved: Dict
        val quiet: Device?
        try {
            if (chosen._busy()) {
                if (chosen.connected) {
                    pl._wentQuiet = false  // both play: a pause of the chosen one is no wish to hear the other
                }
                return false
            }
            pos = chosen._entryPos(uri)
            if (pos == null || !(pl._wentQuiet || chosen._vanished)) {
                return false
            }
            val (since_, commands_) = pl._byHand ?: Pair(0.0, -1); var since = since_; commands = commands_
            if (commands != chosen._commands) {  // counted from the last button for the chosen one
                since = time.monotonic(); commands = chosen._commands; pl._byHand = Pair(since, commands)
            }
            if (time.monotonic() - since < BY_HAND) {
                return true
            }
            track = _track(chosen.queue[pos].track)
            moved = chosen._handOver(stop = false)
            commands = chosen._commands; quiet = if (moved.str("mode").isNotEmpty() && chosen.connected && !chosen.standby) chosen.device else null
            _movedTo.pop(pl.zoneUdn(), null)
            try {
                renderers.saveSettings("renderer_udn" to pl.device!!.udn, "renderer_location" to pl.device!!.location)
            } catch (e: OSError) {  // a full disk: the queue is on its way all the same
                print("  the device chosen could not be saved: ${s(e.strerror or { e })}")
            }
        } finally {
            chosen.lock.release()
        }
        pl.lock.hold {
            pl._playsAlready(dictOf(*moved.pairs, "index" to pos), if (!track.isNullOrEmpty()) track.num("duration") else 0.0, position)
            pl._length = track?.get("duration")
        }
        if (quiet != null && chosen._commands == commands) {
            suppress<UpnpError> {
                quiet.call(AVT, "Stop", "InstanceID" to 0)  // paused there: what it had is played elsewhere
            }
        }
        chosen._wake.set()
        pl._wake.set()
        return false
    }

    /** Before zones, one queue for the server (data/queue.json): it becomes the queue of the saved device. */
    fun _migrateQueueFile() {
        val old = config.DATA_DIR / "queue.json"
        val udn = str(renderers.loadSettings()["renderer_udn"] or { "" })
        if (old.exists() && udn.isNotEmpty() && !_queueFile(udn).exists()) {
            _queueFile(udn).parent.mkdir(parents = true, existOk = true)
            old.replace(_queueFile(udn))
        }
    }

    /** At startup: the players of devices that had a queue (browsers come back when their page syncs). */
    fun start(): Player {
        _began = time.monotonic()
        _migrateQueueFile()
        var last = ""; var lastAt = -1.0  // the device of the house whose queue changed last
        for (f in (config.DATA_DIR / "queues").glob("*.json").sorted()) {
            val udn: String
            val at: Double
            try {
                udn = str((json.loads(f.readText()) as Dict)["udn"] or { "" }); at = f.stat().stMtime
            } catch (e: Exception) { if (e !is OSError && e !is ValueError && e !is AttributeError && e !is TypeError) throw e
                continue
            }
            if (udn.isNotEmpty() && !udn.startsWith("browser:")) {
                zone(udn)
                if (at > lastAt) {
                    last = udn; lastAt = at
                }
            }
        }
        if (str(renderers.loadSettings()["renderer_udn"] or { "" }).startsWith("browser:")) {
            // up to 26.39 a browser could be the device of everybody: it keeps its queue, and they are on a device of the house again. Nothing is played there
            try {
                renderers.saveSettings("renderer_udn" to last, "renderer_location" to "")
            } catch (e: OSError) {  // a full disk stops no server
                print("  the device of everybody is not saved: ${s(e)}", flush = true)
            }
        }
        return get()
    }

    /** The player of requests that name no device. */
    fun get(client: String = ""): Player {
        return if (player != null) player!! else zone(defaultUdn(client))
    }
}
