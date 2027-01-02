package server

import base.*

/**
 * wax-player: the sleep timer. The music pauses after some minutes, or when the track or the album playing ends, and a
 * device that has a standby (Cambridge StreamMagic, server/streammagic.py) goes to it. Any other device only goes quiet.
 *
 * One timer per player (server/player.py), kept with its queue across a restart. It is wax-player's own, not the streamer's:
 * that one knows nothing of albums and turns the volume down by itself. Here the volume is never touched. */
object sleeptimer {
    var AFTER = listOf("track", "album")
    val MAX_MINUTES = 12 * 60
    val TRIES = 120.0  // seconds a device that does not answer at the hour is asked again

    class SleepTimer(pl: player.Player) {
        var pl = pl
        @Volatile var at: Double? = null  // the hour it sleeps at
        @Volatile var after = ""  // or at the end of the "track" or the "album" that plays then
        @Volatile var reached = false  // that end has come
        @Volatile var missed = 0.0  // its hour, when that passed while the server was away (restore)

        val armed: Boolean get() {
            return at != null || after.isNotEmpty()
        }

        fun cancel() {
            at = null; after = ""; reached = false; missed = 0.0
        }

        fun set(minutes: Double? = null, after: String = "") {
            if (after.isNotEmpty()) {
                if (after !in AFTER) {
                    throw ValueError("after must be one of ${", ".join(AFTER)}")
                }
                at = null; this.after = after
            } else {
                if ((minutes or { 0.0 }) !in 1.0..MAX_MINUTES.toDouble()) {
                    throw ValueError("minutes must be between 1 and $MAX_MINUTES")
                }
                at = time.time() + float(minutes) * 60; this.after = ""
            }
            reached = false; missed = 0.0
        }

        /** (player's lock held) The music stops after the current track, whatever follows it in the queue. */
        fun endsHere(): Boolean {
            if (after.isEmpty()) {
                return false
            }
            val pl = this.pl
            if (after == "track" || pl.repeat == "one") {  // the same track again and again: its album has no other end
                return true
            }
            val nxt = pl._firstThere(pl.index + 1)
            if (nxt == null) {
                return true
            }
            val (now, then) = listOf(pl.index, nxt).map { i -> database.getTrack(pl.queue[i].track) }
            return now.isNullOrEmpty() || then.isNullOrEmpty() || !eq(now["album_id"], then["album_id"])
        }

        fun due(): Boolean {
            val at = at  // somebody may turn it off in this moment
            return reached || at != null && time.time() >= at
        }

        fun givenUp(): Boolean {
            val at = at
            return at != null && time.time() - at > TRIES
        }

        // ── kept with the queue, and gone with it to another device ──

        fun saved(): Dict? {
            if (missed != 0.0) {  // until the music goes on: the server may start once more before that
                return dictOf("at" to missed, "after" to "")
            }
            return if (armed) dictOf("at" to at, "after" to after) else null
        }

        fun restore(saved: Any?) {
            cancel()
            if (saved !is Map<*, *>) {
                return
            }
            val at = saved["at"]; val after = saved["after"]
            if (after is String && after in AFTER) {
                this.after = after
            } else if (at is Number) {
                if (time.time() - at.toDouble() < TRIES) {
                    this.at = float(at)
                } else {
                    missed = float(at)  // its hour passed while we were away
                }
            }
        }

        fun json(): Dict? {
            if (!armed) {
                return null
            }
            val at = at
            return dictOf("after" to after, "left" to (if (at != null) maxOf(0L, round(at - time.time())) else null))
        }
    }
}
