"""The search for players, measured.  In a network that leads nowhere: search.sh starts all of this.

search.py players FOLDER       fake players, and two things at port 80 that are none: in containers of their own (--only hangs, --only web)
search.py look FOLDER --name one --command COMMAND [--work FOLDER]   a server in a container of its own searches, and what it sends is listened to
search.py compare FOLDER       Python's server (one) against the program (two)

Each searches three times: once by itself as it starts, twice as it is asked to. Compared of each: how many questions to the group and their words, which addresses it tries,
by name of the port, how long it takes, what it found with everything that it says of it, and its log. There are players that answer at once, late, twice, in odd letters,
only by announcing themselves, by the StreamMagic question alone; and answers that lead elsewhere, that are too late, broken, or of something that plays nothing.
"N counted, M differ" at the end; exit code 0 when nothing differs."""

import argparse
import contextlib
import http.server
import importlib.util
import json
import re
import shutil
import socket
import struct
import sys
import threading
import time
from pathlib import Path

HERE = Path(__file__).resolve().parent
sys.dont_write_bytecode = True
spec = importlib.util.spec_from_file_location("tls", HERE / "tls.py")
tls = importlib.util.module_from_spec(spec)
spec.loader.exec_module(tls)
tool, both = tls.tool, tls.both

GROUP, ROUNDS, PORT = "239.255.255.250", 3, 49152
RENDERER = "urn:schemas-upnp-org:device:MediaRenderer:1"
LATEST = 2.0  # seconds that one may take longer than the other for a round of about seven: the first is beside all that a start does
# name: when it answers the question (seconds), None: it does not
PLAYERS = {"at once": [0.05], "late": [2.5], "twice": [0.1, 0.4], "odd letters": [0.2], "too late": [4.5], "slow to tell": [0.1], "plays nothing": [0.1], "broken": [0.1], "silent": [],
           "elsewhere commanded": [0.1]}  # fmt: skip
# what somebody else may say that leads nowhere at home
LEADS = ("http://11.9.8.7/d.xml", "https://{me}:49152/at%20once/description.xml", "http://127.0.0.1:49152/at%20once/description.xml", "http://player.example/d.xml", "ftp://{me}/d.xml",
         "http://user@{me}:49152/at%20once/description.xml", "", "x" * 3000)  # fmt: skip


def mine() -> str:
    return socket.gethostbyname(socket.gethostname())


# ── the players ──


class Answers(both.PlayerAnswers):
    def do_GET(self) -> None:
        name = self.server.name
        if name == "slow to tell":
            time.sleep(1)
        if name == "broken":
            return self.say(500, "")
        self.path = "/" + self.path.rsplit("/", 1)[-1]
        super().do_GET()


class Fake(both.Player):
    def __init__(self, name: str, port: int):
        self.name = name
        self.uri = self.next = self.meta = self.next_meta = ""
        self.state, self.rel, self.volume, self.down, self.refuses, self.told, self.read = "NO_MEDIA_PRESENT", 0, 20, False, "", [], []
        http.server.ThreadingHTTPServer.__init__(self, ("0.0.0.0", port), Answers)  # nosec B104 - in a network that leads nowhere
        threading.Thread(target=self.serve_forever, args=(0.05,), daemon=True).start()

    def description(self) -> str:
        said = super().description().replace("Pretend &amp; Söhne", f"Fake {self.name}").replace("00000000face", f"{self.server_address[1]:012d}")
        if self.name == "plays nothing":
            said = said.replace("MediaRenderer:1", "MediaServer:1").replace("AVTransport", "ContentDirectory")
        if self.name == "elsewhere commanded":
            said = said.replace("<controlURL>/AVTransport/do", "<controlURL>http://10.77.0.99:80/AVTransport/do")
        return said


def players(folder: Path) -> None:
    me = mine()
    there = {name: Fake(name, PORT + n) for n, name in enumerate(PLAYERS)}
    magic = Fake("magic", 8050)

    class Magic(http.server.BaseHTTPRequestHandler):
        def do_GET(self) -> None:
            body = json.dumps(
                {"zone": "ZONE1", "data": {"name": "Fake magic", "model": "Sample", "udn": "sample-magic"}} if self.path == "/smoip/system/info" else {}
            ).encode()
            self.send_response(200 if self.path == "/smoip/system/info" else 404)
            self.send_header("Content-Type", "application/json")
            self.send_header("Content-Length", str(len(body)))
            self.end_headers()
            self.wfile.write(body)

        def log_message(self, *_) -> None:
            pass

    web = http.server.ThreadingHTTPServer(("0.0.0.0", 80), Magic)  # nosec B104
    threading.Thread(target=web.serve_forever, daemon=True).start()
    s = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
    s.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
    s.bind(("", 1900))  # nosec B104
    s.setsockopt(socket.IPPROTO_IP, socket.IP_ADD_MEMBERSHIP, socket.inet_aton(GROUP) + socket.inet_aton(me))
    out = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
    out.setsockopt(socket.IPPROTO_IP, socket.IP_MULTICAST_IF, socket.inet_aton(me))
    at = {name: f"http://{me}:{p.server_address[1]}/{name.replace(' ', '%20')}/description.xml" for name, p in there.items()}

    def announces() -> None:
        while True:
            for name, nts in (("silent", "ssdp:alive"), ("too late", "ssdp:byebye")):
                out.sendto(
                    f"NOTIFY * HTTP/1.1\r\nHOST: {GROUP}:1900\r\nLOCATION: {at[name]}\r\nNT: {RENDERER}\r\nNTS: {nts}\r\nUSN: uuid:x::{RENDERER}\r\n\r\n".encode(),
                    (GROUP, 1900),
                )
            time.sleep(2)

    threading.Thread(target=announces, daemon=True).start()

    def answer(to, location: str, odd: bool) -> None:
        words = f"HTTP/1.1 200 OK\r\nCACHE-CONTROL: max-age=1800\r\nEXT:\r\nLOCATION: {location}\r\nST: {RENDERER}\r\nUSN: uuid:x::{RENDERER}\r\n\r\n"
        if odd:
            words = f"HTTP/1.1 200 OK\r\next:\r\nsT:{RENDERER}\r\nlOcAtIoN:\t{location} \t\r\n\r\n"
        with contextlib.suppress(OSError):
            s.sendto(words.encode(), to)

    (folder / "serves-players").write_text(" ".join(at.values()) + f" http://{me}:{magic.server_address[1]}/")
    answered: dict = {}
    while True:
        data, to = s.recvfrom(8192)
        if not data.startswith(b"M-SEARCH") or answered.get(to, 0) > time.monotonic() - 2:
            continue  # its second question: each player answers a search once, or as often as it stands above
        answered[to] = time.monotonic()
        for name, when in PLAYERS.items():
            for seconds in when:
                threading.Timer(seconds, answer, (to, at[name], name == "odd letters")).start()
        for lead in LEADS:
            threading.Timer(0.3, answer, (to, lead.replace("{me}", me), False)).start()


def at_port_80(folder: Path, only: str) -> None:
    """Something else answers there: words that are no answer, or nothing at all, for as long as one likes to wait."""
    s = socket.create_server(("0.0.0.0", 80))  # nosec B104
    (folder / f"serves-{only}").write_text("")
    kept = []
    while True:
        c, _ = s.accept()
        kept.append(c)
        if only == "web":
            with contextlib.suppress(OSError):
                c.sendall(b'HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: 20\r\nConnection: close\r\n\r\n["nothing", {"a": 1}')
                c.close()


# ── listening ──


class Listener(threading.Thread):
    """Everything that this container sends: questions to the group, whom it looks for, and which lines it begins."""

    def __init__(self, me: str):
        super().__init__(daemon=True)
        self.me, self.lock = socket.inet_aton(me), threading.Lock()
        self.line = socket.socket(socket.AF_PACKET, socket.SOCK_RAW, socket.htons(3))
        self.line.setsockopt(socket.SOL_SOCKET, socket.SO_RCVBUF, 1 << 22)
        self.anew()

    def anew(self) -> dict:
        with self.lock:
            had = self.__dict__.get("heard")
            self.heard = {"questions": [], "times": [], "looked for": set(), "lines": {}}
        return had

    def run(self) -> None:
        while True:
            data, (_, kind, *_) = self.line.recvfrom(65535)
            p = data[14:]
            with self.lock:
                if kind == 0x0806 and p[6:8] == b"\0\1" and p[14:18] == self.me:
                    self.heard["looked for"].add(socket.inet_ntoa(p[24:28]))
                elif kind == 0x0800 and p[12:16] == self.me:
                    rest, to = p[(p[0] & 15) * 4 :], socket.inet_ntoa(p[16:20])
                    port = struct.unpack("!H", rest[2:4])[0]
                    if p[9] == 17 and to == GROUP and port == 1900:
                        self.heard["questions"].append(rest[8:].decode("latin-1"))
                        self.heard["times"].append(time.monotonic())
                    elif p[9] == 6 and rest[13] & 0x12 == 2:  # the first packet of a line
                        key = f"{to}:{port}"
                        self.heard["lines"][key] = self.heard["lines"].get(key, 0) + 1


class Searches(both.Server):
    def start(self) -> None:
        argv, env = self.how
        self.how = argv, env | {"RENDERER_FILTER": "", "PYTHONUNBUFFERED": "1"}  # else the last lines of its log are not there yet when it is stopped
        super().start()


def look(folder: Path, name: str, command: str, work: Path) -> int:
    if found := tls.closed():
        print("the network is OPEN, nothing is started: " + ", ".join(found))
        return 2
    until = time.monotonic() + 60
    while not all((folder / f"serves-{w}").exists() for w in ("players", "hangs", "web")):
        if time.monotonic() > until:
            print("nobody plays here")
            return 2
        time.sleep(0.2)
    time.sleep(3)  # each announced itself once before
    me = mine()
    listener = Listener(me)
    listener.start()
    source = both.music(work)
    work = work / f"search-{name}"
    shutil.rmtree(work / "run", ignore_errors=True)
    (work / "run").mkdir(parents=True)
    port, door = both.free_ports(2)
    began, rounds = time.monotonic(), []
    server = Searches(name, command, work, source, port, door)

    def state() -> dict:
        with contextlib.suppress(OSError, ValueError):
            return tool.ask(server, "GET", "/api/renderers").json or {}
        return {}

    try:
        for n in range(ROUNDS):
            before = state().get("last_search", 0) if n else 0
            if n:
                time.sleep(6)  # the late answers of the round before have come
                listener.anew()
                began = time.monotonic()
                tool.ask(server, "POST", "/api/renderers/search", {})
            until = time.monotonic() + 60
            while time.monotonic() < until and not ((d := state()).get("last_search", 0) > before and not d.get("searching")):
                time.sleep(0.05)
            ended = time.monotonic()
            heard = listener.anew()
            first = heard["times"][0] if heard["times"] else began
            rounds.append({"seconds": round(ended - first, 2), "questions": heard["questions"], "looked for": sorted(heard["looked for"]), "lines": heard["lines"],
                           "found": [{k: v for k, v in r.items() if k != "last_seen"} for r in d.get("renderers", [])], "listener_error": d.get("listener_error")})  # fmt: skip
            print(
                f"  {name}, search {n + 1}: {rounds[-1]['seconds']} s, {len(heard['questions'])} questions, {len(heard['looked for'])} addresses, {len(rounds[-1]['found'])} found",
                flush=True,
            )
        # Python writes a line and its end apart, so that lines of two threads can stand in one
        said = re.split(r"\n|  (?=renderer (?:found:|at ))", server.log.read_text(errors="replace"))
        log = sorted(x.strip() for x in said if x.strip().startswith("renderer "))
    finally:
        server.stop()
        shutil.copy(server.log, work / "said.txt")
    (folder / f"{name}.json").write_text(json.dumps({"me": me, "rounds": rounds, "log": log}))
    return 0


def compare(folder: Path) -> int:
    one, two = (json.loads((folder / f"{n}.json").read_text()) for n in ("one", "two"))
    check = tool.check

    def plain(d: dict, other: str) -> dict:
        """Each has its own address, and looks at the other's."""
        text = re.sub(rf"(?<![\d.]){re.escape(d['me'])}(?![\d.])", "<me>", json.dumps(d))
        return json.loads(re.sub(rf"(?<![\d.]){re.escape(other)}(?![\d.])", "<the other>", text))

    a, b = plain(one, two["me"]), plain(two, one["me"])
    for n, (x, y) in enumerate(zip(a["rounds"], b["rounds"], strict=True), 1):
        check(f"search {n}: as many questions to the group", len(x["questions"]) == len(y["questions"]) > 0, (len(x["questions"]), len(y["questions"])))
        check(f"search {n}: in the same words", set(x["questions"]) == set(y["questions"]), (x["questions"][:1], y["questions"][:1]))
        # a machine that is there is known to the system after the first time, and not looked for again
        p, q = ({*z["looked for"], *(k.partition(":")[0] for k in z["lines"])} - {"<me>"} for z in (x, y))
        check(
            f"search {n}: the same addresses, all of this network",
            p == q and len(p) >= 253,
            f"{len(p)} and {len(q)}, only one {sorted(p - q)[:8]}, only two {sorted(q - p)[:8]}",
        )
        p, q = set(x["lines"]), set(y["lines"])
        check(f"search {n}: the same ports of them", p == q, f"only one {sorted(p - q)[:8]}, only two {sorted(q - p)[:8]}")
        # not a player that was found: this test asks for the list again and again, and for that the server asks some of them
        often = [{k: v for k, v in z["lines"].items() if k.partition(":")[0] not in {r["host"] for r in z["found"]}} for z in (x, y)]
        check(
            f"search {n}: as often each",
            often[0] == often[1],
            {k: (often[0].get(k), often[1].get(k)) for k in {*often[0], *often[1]} if often[0].get(k) != often[1].get(k)},
        )
        check(f"search {n}: about as long", abs(x["seconds"] - y["seconds"]) <= LATEST, (x["seconds"], y["seconds"]))
        names = [[r["name"] for r in z["found"]] for z in (x, y)]
        check(f"search {n}: the same players", names[0] == names[1] and len(names[0]) >= 5, names)
        check(f"search {n}: the same said of them", x["found"] == y["found"], [(r, s) for r, s in zip(x["found"], y["found"], strict=False) if r != s][:1])
        check(f"search {n}: it listens as well", x["listener_error"] == y["listener_error"] == "", (x["listener_error"], y["listener_error"]))
    wanted = {"Fake at once", "Fake late", "Fake twice", "Fake odd letters", "Fake slow to tell", "Fake silent", "Fake magic"}
    for name, d in (("one", a), ("two", b)):
        found = [r["name"] for r in d["rounds"][-1]["found"]]
        check(f"{name}: each of those that should be found, once", sorted(found) == sorted(wanted), found)
    check(
        "the same lines in the log",
        a["log"] == b["log"],
        f"\n    only one {[x for x in a['log'] if x not in b['log']][:5]}\n    only two {[x for x in b['log'] if x not in a['log']][:5]}",
    )
    print("seconds of each search: " + ", ".join(f"{x['seconds']} and {y['seconds']}" for x, y in zip(a["rounds"], b["rounds"], strict=True)))
    print(f"{tool.counted} counted, {tool.differ} differ")
    return 1 if tool.differ else 0


def main() -> int:
    p = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    p.add_argument("what", choices=("players", "look", "compare"))
    p.add_argument("folder", type=Path)
    p.add_argument("--only", choices=("hangs", "web"))
    p.add_argument("--name", choices=("one", "two"))
    p.add_argument("--command")
    p.add_argument("--work", type=Path, default=Path(both.WORK))
    a = p.parse_args()
    sys.stdout.reconfigure(line_buffering=True)
    folder = a.folder.resolve()
    folder.mkdir(parents=True, exist_ok=True)
    if a.what == "players":
        at_port_80(folder, a.only) if a.only else players(folder)
    if a.what == "look":
        return look(folder, a.name, a.command, a.work.resolve())
    return compare(folder) if a.what == "compare" else 0


if __name__ == "__main__":
    sys.exit(main())
