package server

import base.*

/** What a client asks first (GET /api/hello): whether this is wax-player, its version, and what it can do.
 *
 * A client can be older or newer than the server. So the API only gets additions, and API stays 1 for as long as an old client still works.
 * CAN names what came later and matters to a client: one that does not find a name there hides what needs it. The answers' shapes are in
 * shared/api.json. "library" names library.db: under another name the numbers of albums and tracks that a client keeps are worth nothing.
 * "server" names this server, for what a client keeps by path or album key: it lasts longer (server/database.py). */
object hello {
    val API = 1
    val CAN: List<String> = listOf(
        "events",
        "settings",
        "play_here",
        "profiles",
        "catalog",
        "files",
        "admins",
        "outbox",
        "queue_auto",
        "invitations",
        "proves",
        "signs_in",
        "playlists",
        "queue_entries",
        "typed_code",
        "one_disc",
        "jump",
        "labels",
        "library_news",
        "track_format",
        "order",
        "hidden_labels",
    )  // events: /api/events, what plays is sent when it changes; settings: /api/settings, a list of them
    // play_here: a client may be the device that plays (/api/browser/*, server/browser.py); catalog: /api/catalog, every track at once, for a client to keep
    // files: /api/files/<id>, a music file with its version (server/files.py). /api/catalog says "small" for a track that has a smaller copy
    // admins: a PIN keeps the settings to the admins, X-Wax-Admin (server/admins.py)
    // outbox: /api/outbox, likes, tags, listens and (episode_lines) places in episodes that a client tells later, each once (server/outbox.py)
    // queue_auto: the setting Queue may be "auto", and /api/playing says which devices play (server/player.py now_playing)
    // invitations: a device comes in at the port for outside with an invitation and a key of its own, X-Wax-Key (server/invitation.py)
    // proves: at home, such a device can tell that this is its server, /api/outside/prove (server/invitation.py)
    // signs_in: a person of the list can let a device in from outside, /auth/device at that port (server/letin.py)
    // playlists: /api/playlists, each profile's own, at home and outside (server/playlists.py)
    // queue_entries: queue/remove, move and jump take "entry", the number of the line in /api/player/queue, and act on that one wherever it is now
    // typed_code: a device without a camera takes an invitation at home by 8 digits, "code" in /api/outside/reserve (server/invitation.py)
    // one_disc: a set of albums, or one album of several discs, can be one disc: "merged" and "tracks" in /api/sets/draft and /api/sets (server/albumsets.py)
    // jump: /api/player/jump, so many seconds from where the device is now (server/player.py)
    // labels: /api/labels, the record labels with their albums, and "labels" of an album (server/labels.py)
    // library_news: "library_turn", "choices_turn", "scan" (and "labels_turn", newer than this word) in /api/player and /api/events,
    //   so that nobody asks /api/status for these on a timer (server/news.py)
    // track_format: "codec", "sample_rate" and "bits" of the track that plays, and "as_it_is", in /api/player and /api/events (server/player.kt). Not in Python
    // order: /api/order, the tabs and the tags in the order a profile gave them (server/orders.kt). Not in Python
    // hidden_labels: /api/labels/hidden, record labels that are left out of /api/labels (server/labels.kt). Not in Python
    // podcasts: only while turned on (Settings > Experimental): /api/podcasts, and {"episode"} in /api/player/play (server/podcasts.py). Added at home only
    // episode_lines: with podcasts, /api/outbox takes how far one got in an episode without the server (server/outbox.py)
    // episode_likes: with podcasts, an episode can be liked: "kind": "episode" in /api/like and in a line of /api/outbox, /api/podcasts/liked (server/podcasts.py)
    // jam: only while turned on (Settings > Experimental): /api/jam, at home, and "guest" in the lines of a queue (server/jam.py)
    // bookmarks: with podcasts, marks in an episode: /api/podcasts/bookmark, the line "bookmark" of /api/outbox, "at" in /api/player/play (server/podcastmarks.py)
    // bookmarks_all: with podcasts, all marks of a profile, /api/podcasts/bookmarks (server/podcastmarks.kt). Not in Python
    // episode_news: with podcasts, a client can be told of a new episode while it is not open: /api/podcasts/tell (server/tell.kt). Not in Python, and asleep so far: never said
    // lyrics: only while turned on (Settings > Experimental): /api/tracks/<id>/lyrics, and "lyrics" of a track that has some (server/lyrics.kt). Not in Python
    // radio: only while turned on (Settings > Experimental): /api/radio, stations that were added by their address (server/radio.kt). Not in Python
    // small_stream: only while it is turned on (Settings > Wax Everywhere): /api/files/<id>.mp3?stream=1, music made smaller while it plays (server/streamed.py)
    // profiles: who listens, chosen with the header X-Wax-Profile (/api/profiles, server/profiles.py)

    /** `home`: False through the port for outside, where whoever is signed in has nothing of a jam. */
    fun answer(home: Boolean = true): Dict {
        return dictOf(
            "app" to "wax-player",
            "api" to API,
            "version" to config.VERSION,
            "can" to mutableListOf(
                *CAN.toTypedArray(),
                *(if (podcasts.ready()) arrayOf("podcasts", "episode_lines", "episode_likes", "bookmarks", "episodes_in_lists", "bookmarks_all") else arrayOf()),
                *(if (home && jam.ready()) arrayOf("jam") else arrayOf()),
                *(if (streamed.ready()) arrayOf("small_stream") else arrayOf()),
                *(if (tell.ready()) arrayOf("episode_news") else arrayOf()),
                *(if (lyrics.ready()) arrayOf("lyrics") else arrayOf()),
                *(if (radio.ready()) arrayOf("radio") else arrayOf()),
            ),
            "library" to database.libraryId(),
            "server" to database.serverId(),
        )
    }

    /** Notes that a client other than the page was here, at home: the page then shows what only such a client can use. Not a browser that somebody
     * typed the address into, not curl, and not another wax-player, whatever a client calls itself: a server says so in a header of its own
     * (server/otherserver.py), and looks at itself with a "?" (server/outsidecheck.py). It opens nothing. */
    fun met(headers: email.message.Message, path: String = "") {
        val agent = headers["User-Agent"] or { "" }
        if ("?" in path || otherserver.FROM in headers || re.match("Mozilla/|curl/|Wget/|\$", agent) != null || access.fromOutside(headers) || hasMet()) {
            return
        }
        try {
            renderers.saveSettings("client_met" to true)
        } catch (e: OSError) {
            print("  settings: it could not be noted that a client was here (${s(e)})")
        }
    }

    fun hasMet(): Boolean {
        return renderers.loadSettings()["client_met"] == true
    }
}
