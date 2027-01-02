"""Runs a command where no other machine can be reached, and only there. Linux.

shut.py COMMAND...   goes into a network of its own that has nothing but this machine, looks whether that is so, and becomes COMMAND. Exit code 1: it is not so,
                     and nothing was started
shut.py --look       says whether it is so here

It is looked at first without sending anything: which ways out there are, and whether the system knows a way to the internet, the home network or a group. Only
when it knows none, one packet is tried to addresses that are nobody's (RFC 5737, 6676).

One machine is closed in another way: by a firewall for everybody whose group is `offline`, and a program there may not have a network of its own. There the system
does know ways out. So in that group, and in no other, each way is tried instead, one after the other, until one gets through: see `behind_a_wall`. The group's
name alone opens nothing."""

import errno
import fcntl
import grp
import os
import shutil
import socket
import struct
import sys
from pathlib import Path

NOWHERE = (("the internet", "1.1.1.1"), ("a home network", "192.168.1.1"), ("a home network", "10.0.0.1"), ("a home network", "172.16.0.1"), ("a neighbour", "169.254.1.1"),
           ("a group", "239.255.255.250"), ("a group", "224.0.0.251"), ("the internet", "2606:4700:4700::1111"), ("a group", "ff02::1"), ("a home network", "fd00::1"))  # fmt: skip


def refused(f) -> bool:
    try:
        f()
    except OSError:
        return True
    return False


def flags(name: str) -> int:
    """Of an interface; 1 is that it is up."""
    with socket.socket(socket.AF_INET, socket.SOCK_DGRAM) as s:
        return struct.unpack_from("H", fcntl.ioctl(s, 0x8913, struct.pack("16sH14x", name.encode(), 0)), 16)[0]


def ways_out() -> list[str]:
    """By what the system says of itself."""
    found = [f"interface {name}" for _, name in socket.if_nameindex() if name != "lo" and flags(name) & 1]  # not /sys: it may still show those of the network before

    def knows(address: str) -> bool:
        try:
            s = socket.socket(socket.AF_INET6 if ":" in address else socket.AF_INET, socket.SOCK_DGRAM)
        except OSError:
            return False  # no such kind of address here at all
        with s:
            return not refused(lambda: s.connect((address, 9)))  # a socket for packets: it looks for the way, and sends nothing

    return found + [f"a way to {what} ({address})" for what, address in NOWHERE if knows(address)]


def tried() -> list[str]:
    """One packet each to nobody."""

    def packet(address: str) -> None:
        with socket.socket(socket.AF_INET, socket.SOCK_DGRAM) as s:
            s.setsockopt(socket.IPPROTO_IP, socket.IP_MULTICAST_TTL, 0)
            s.sendto(b"x", (address, 9))

    def line(address: str) -> None:
        with socket.socket() as s:
            s.settimeout(2)
            try:
                s.connect((address, 9))
            except TimeoutError:
                return  # it went out, and nobody answered

    ways = (("a connection", lambda: line("192.0.2.1")), ("a packet", lambda: packet("192.0.2.1")), ("a packet to a group", lambda: packet("233.252.0.1")))
    found = [what for what, f in ways if not refused(f)]
    return found + ([] if refused(lambda: socket.getaddrinfo("example.com", 443)) else ["the name of another machine"])


WALL = "offline"  # the group


def behind_a_wall() -> list[str]:
    """The first way out that is not closed, or not closed as a firewall does it. Packets are refused at once, connections may also be met with silence."""

    def packet(address: str) -> str:
        with socket.socket(socket.AF_INET, socket.SOCK_DGRAM) as s:
            s.setsockopt(socket.IPPROTO_IP, socket.IP_MULTICAST_TTL, 0)
            try:
                s.sendto(b"x", (address, 9))
            except OSError as e:
                return "" if e.errno == errno.EPERM else f"another error: {e}"
        return "it was sent"

    def name(host: str) -> str:
        try:
            socket.getaddrinfo(host, 443)
        except socket.gaierror:
            return ""
        return "it was found"

    def line(address: str, port: int) -> str:
        with socket.socket() as s:
            s.settimeout(2)
            try:
                s.connect((address, port))
            except TimeoutError:
                return ""
            except OSError as e:
                return "" if e.errno in (errno.EPERM, errno.ENETUNREACH, errno.EHOSTUNREACH) else f"another error: {e}"  # refused: somebody answered
        return "it came about"

    ways = (
        ("a packet to nobody", lambda: packet("192.0.2.1")),
        ("a packet to a group", lambda: packet("239.255.255.250")),
        ("the name of another machine", lambda: name("example.com")),
        ("a connection to the internet", lambda: line("1.1.1.1", 443)),
        *((f"a connection to a home network ({x})", lambda x=x: line(x, 80)) for x in ("192.168.1.1", "10.0.0.1")),
    )
    for what, f in ways:
        if said := f():
            return [f"{what}: {said}"]
    return []


def walled() -> bool:
    try:
        return os.getgid() == os.getegid() == grp.getgrnam(WALL).gr_gid
    except KeyError:
        return False


def itself() -> None:
    with socket.create_server(("0.0.0.0", 0)) as a, socket.create_connection(("127.0.0.1", a.getsockname()[1]), timeout=2):
        a.accept()[0].close()


def look() -> list[str]:
    """What is not as it should be: [] when only this machine can be reached."""
    if sys.platform != "linux":
        return ["this is not Linux"]
    found = behind_a_wall() if walled() else ways_out() or tried()
    return found + (["this machine cannot reach itself"] if not found and refused(itself) else [])


def lo_up() -> None:
    with socket.socket(socket.AF_INET, socket.SOCK_DGRAM) as s:
        fcntl.ioctl(s, 0x8914, struct.pack("16sH14x", b"lo", flags("lo") | 1))


def enter() -> None:
    """A network of our own, as the same user."""
    uid, gid = os.getuid(), os.getgid()
    os.unshare(os.CLONE_NEWUSER | os.CLONE_NEWNET)
    Path("/proc/self/setgroups").write_text("deny")
    Path("/proc/self/uid_map").write_text(f"{uid} {uid} 1")
    Path("/proc/self/gid_map").write_text(f"{gid} {gid} 1")
    lo_up()


def main(words: list[str]) -> int:
    if not words or words[0] in ("-h", "--help"):
        print(__doc__)
        return 2
    if words == ["--look"]:
        found = look()
        print("the network is shut: nothing but this machine" if not found else "the network is OPEN: " + ", ".join(found))
        return 1 if found else 0
    if words[0] == "--inside":
        words = words[1:]
        lo_up()
    elif look():
        try:
            enter()
        except (OSError, AttributeError) as e:
            print(f"no network of our own this way ({e})", file=sys.stderr, flush=True)
            if shutil.which("unshare"):
                os.execvp("unshare", ["unshare", "-rn", sys.executable, "-I", __file__, "--inside", *words])
    if found := look():
        print("the network is OPEN, nothing is started: " + ", ".join(found))
        return 1
    print("the network is shut: nothing but this machine" + (" (by a wall around this group)" if walled() else ""), flush=True)
    os.execvp(words[0], words)


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
