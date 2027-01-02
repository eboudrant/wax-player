package server

import base.*
import server.upnp.*
import server.upnp.device.Device
import server.upnp.device.UpnpError
import server.upnp.device.parseXml

/**
 * wax-player: Sonos groups
 * Every Sonos speaker is a MediaRenderer of its own, named by its address and serial number. Which speakers are a room, and which
 * rooms play together, is in Sonos's own service, ZoneGroupTopology, which any speaker answers for its whole system. A group plays
 * through one speaker, its coordinator (here: the leader); the others follow it, and say they are playing whatever happens.
 * Used only for a device that has that service: nothing here is asked of another player. wax-player makes and changes no group.
 *
 * Sonos does not document this side of its speakers. Written from https://sonos.svrooij.io and the SoCo project, not tried on a real one. */
object sonos {
    val ZGT = "urn:schemas-upnp-org:service:ZoneGroupTopology:1"
    val GRC = "urn:schemas-upnp-org:service:GroupRenderingControl:1"

    var MAX_AGE = 3.0  // seconds the groups are taken as known
    val SILENT_HOLD = 120.0  // a speaker that did not answer (switched off) is not asked for its groups again before this: the others are
    val REFUSED_HOLD = 600.0  // one that refused: systems of about 20 speakers and more do (HTTP 501)
    val SNAPSHOT_EVERY = 10.0  // seconds between two readings of the balance between rooms

    data class Group(
        val leader: String,  // udn of the speaker that plays for the group
        val rooms: List<Pair<String, String>>,  // (udn, room name) of the speakers people see, the leader's first
        val speakers: Set<String>,  // every udn, with the second halves of stereo pairs and home theatre satellites
        val location: String,  // the leader's description URL
    ) {
        val name: String get() {
            val first = if (rooms.isNotEmpty()) rooms[0].second else ""
            return if (len(rooms) > 1) "${s(first)} + ${len(rooms) - 1}" else first
        }
    }

    val _lock = threading.Lock()
    var _asking = threading.Lock()  // one reading at a time
    var _groups: MutableMap<String, Group> = sharedMap()  // udn -> the group it is in
    var _readAt: MutableMap<String, Double> = sharedMap()  // udn -> when its system was last read
    var _notBefore: MutableMap<String, Double> = mutableMapOf()  // udn -> not asked before this time
    var _snapshotAt: MutableMap<String, Double> = sharedMap()  // leader udn -> when the balance of its group was last read, or its volume set

    fun isSonos(dev: Device?): Boolean {
        return dev != null && dev.has(ZGT)
    }

    // ── the groups ────────────────────────────────────────────

    fun _local(tag: String): String {
        return tag.rsplit("}", 1).last()
    }

    /** The groups in a ZoneGroupState document. Before version 10.1 there was no ZoneGroups element around them. */
    fun parse(state: String): List<Group> {
        val out: MutableList<Group> = mutableListOf()
        for (el in parseXml(state.encode()).iter()) {
            if (_local(el.tag) != "ZoneGroup") {
                continue
            }
            val leader = "uuid:${s(el.get("Coordinator", ""))}"
            val rooms = mutableListOf<Pair<String, String>>(); val speakers = mutableSetOf<String>(); var location = ""
            for (m in el.iter()) {
                if (_local(m.tag) !in listOf("ZoneGroupMember", "Satellite") || m.get("UUID").isNullOrEmpty()) {
                    continue
                }
                val udn = "uuid:${s(m.get("UUID"))}"
                speakers.add(udn)
                if (udn == leader) {
                    location = m.get("Location", "")!!
                }
                if (_local(m.tag) == "ZoneGroupMember" && m.get("Invisible") != "1") {
                    rooms.add(Pair(udn, m.get("ZoneName", "")!!))
                }
            }
            if (leader in speakers) {
                rooms.sortWith(compareBy<Pair<String, String>>({ r -> r.first != leader }, { r -> r.second.lower() }))
                out.add(Group(leader, rooms.toList(), speakers.toSet(), location))
            }
        }
        return out
    }

    /** Read the groups again when they are not fresh (`now`: whatever their age), and name the speakers after their rooms.
     * A house can have two systems: each is asked. Returns the description URLs of leaders that were not found yet. */
    fun refresh(devices: List<Device>, now: Boolean = false): List<String> {
        val mine = devices.filter { d -> isSonos(d) }
        if (mine.isEmpty()) {
            return listOf()
        }
        val began = time.time()
        _asking.hold {
            for (dev in mine) {
                val age = if (now) began else began - MAX_AGE
                if (_readAt.get(dev.udn, 0.0) >= age || time.time() < _notBefore.get(dev.udn, 0.0)) {
                    continue
                }
                val groups: List<Group>
                try {
                    groups = parse(dev.call(ZGT, "GetZoneGroupState").get("ZoneGroupState", ""))
                } catch (e: UpnpError) {
                    _notBefore[dev.udn] = time.time() + (if (e.code.isNotEmpty()) REFUSED_HOLD else SILENT_HOLD)
                    continue
                }
                _keep(groups, time.time())
                _readAt[dev.udn] = time.time()  // also when it says nothing of itself
            }
        }
        var g: Group?
        for (dev in mine) {
            g = group(dev.udn)
            if (g != null && dev.udn == g.leader && g.name.isNotEmpty()) {
                dev.name = g.name
            } else if (g != null) {
                dev.name = g.rooms.toMap()[dev.udn] or { dev.name }
            }
        }
        val known = mine.map { d -> d.udn }.toMutableSet()
        _lock.hold {
            return (_groups.values).toMutableSet().filter { g -> g.leader !in known && ssdp.isAtHome(g.location) }.map { g -> g.location }
        }
    }

    /** One system's groups, in place of what was known of it. */
    fun _keep(groups: List<Group>, at: Double) {
        val told = if (groups.isNotEmpty()) groups.flatMap { g -> g.speakers }.toMutableSet() else mutableSetOf()
        _lock.hold {
            val gone = (_groups.values).toMutableSet().filter { g -> g.speakers.any { it in told } }.flatMap { g -> g.speakers }.toMutableSet() - told
            for (udn in gone) {
                _groups.remove(udn)
            }
            for (g in groups) {
                for (udn in g.speakers) {
                    _groups[udn] = g; _readAt[udn] = at
                }
            }
        }
    }

    fun group(udn: String): Group? {
        _lock.hold {
            return _groups[udn]
        }
    }

    /** The speaker that plays for this one: itself, unless it follows another. */
    fun leader(udn: String): String {
        val g = group(udn)
        return if (g != null) g.leader else udn
    }

    fun follows(udn: String): Boolean {
        return leader(udn) != udn
    }

    /** A speaker with no line of its own in Sonos's app either, though nothing leads it (a bridge). */
    fun unseen(udn: String): Boolean {
        val g = group(udn)
        return g != null && g.rooms.isEmpty()
    }

    /** The rooms that play together through this speaker; [] when it plays for its own room only. */
    fun roomNames(udn: String): List<String> {
        val g = group(udn)
        return if (g != null && g.leader == udn && len(g.rooms) > 1) g.rooms.map { (_, name) -> name } else listOf()
    }

    /** The speakers whose volume limits hold for this one's volume: every room's of its group. */
    fun roomUdns(udn: String): List<String> {
        val g = group(udn)  // once: the speaker may leave it meanwhile
        return if (g != null && g.leader == udn && len(g.rooms) > 1) g.rooms.map { (u, _) -> u } else listOf(udn)
    }

    // ── the volume of a group ─────────────────────────────────

    fun _isGroup(dev: Device?): Boolean {
        return dev != null && isSonos(dev) && dev.has(GRC) && roomNames(dev.udn).isNotEmpty()
    }

    /** The group's volume (the average of its rooms), or None: not a group, or it does not say. */
    fun volume(dev: Device): Int? {
        if (!_isGroup(dev)) {
            return null
        }
        try {
            var level = nearInt(dev.call(GRC, "GetGroupVolume", "InstanceID" to 0).get("CurrentVolume", ""))
            // The balance between rooms may have been changed in one of them: read again. Not right after a change from here,
            // nor at 0, where every room is equal and the balance to go back to would be lost.
            if (level > 0 && time.time() - _snapshotAt.get(dev.udn, 0.0) >= SNAPSHOT_EVERY) {
                _snapshot(dev)
                level = nearInt(dev.call(GRC, "GetGroupVolume", "InstanceID" to 0).get("CurrentVolume", ""))
            }
            return level
        } catch (e: Exception) { if (e !is UpnpError && e !is ValueError) throw e
            return null
        }
    }

    fun _snapshot(dev: Device) {
        dev.call(GRC, "SnapshotGroupVolume", "InstanceID" to 0)
        _snapshotAt[dev.udn] = time.time()
    }

    /** Set the group's volume; Sonos moves each room in proportion. False: not a group, set the speaker's own. */
    fun setVolume(dev: Device, level: Int): Boolean {
        if (!_isGroup(dev)) {
            return false
        }
        if (dev.udn !in _snapshotAt) {
            _snapshot(dev)  // the proportions it keeps
        }
        dev.call(GRC, "SetGroupVolume", "InstanceID" to 0, "DesiredVolume" to maxOf(0, minOf(100, int(level))))
        _snapshotAt[dev.udn] = time.time()  // a slider being dragged: one balance for all of it
        return true
    }
}
