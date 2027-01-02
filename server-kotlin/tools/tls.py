"""Whom does the server believe on a secured line?  In a network that leads nowhere: tls.sh starts all of this.

tls.py make FOLDER                        certificates made on the spot by openssl: a root, those under it, and some that nobody may believe
tls.py serve FOLDER [--only old|plain|cut|reset]  a web server for all of these names at port 443, by the name it is asked for; or one that speaks TLS 1.1 only, no TLS, or says nothing at all
tls.py ask FOLDER --one COMMAND --two COMMAND [--work FOLDER]   both servers fetch a cover and look at a podcast at each name. Python's server is one

Both servers know the root by SSL_CERT_FILE, as on a real machine, and nothing in them is switched off. For each name: is it believed, as it should be, by each; do both
say the same, word by word (a cover's error holds Python's own words); and did a name that is not believed get no request at all: nothing goes out before the certificate
is looked at. "N counted, M differ" at the end; exit code 0 when nothing differs."""

import argparse
import contextlib
import http.server
import importlib.util
import re
import shutil
import socket
import ssl
import struct
import subprocess
import sys
import threading
import time
from pathlib import Path

HERE = Path(__file__).resolve().parent
sys.dont_write_bytecode = True
spec = importlib.util.spec_from_file_location("restore", HERE / "restore.py")
tool = importlib.util.module_from_spec(spec)
spec.loader.exec_module(tool)
both = tool.both
# covers are fetched from a few places only: every name here is made up below the first of them, and no name of this network leads out of it
PLACE = re.search(r'^IMAGE_HOSTS = \("[^"]+", "[^"]+", "([^"]+)"', (both.PROJECT / "server/covers.py").read_text(), re.M)[1]

GOOD = {
    "good": "a root, one under it, and the name's own",
    "ec": "the same with the other kind of key",
    "long": "two between the root and the name",
    "withroot": "the root is sent along",
    "swapped": "sent in another order",
    "a.wild": "a certificate for *.wild",
    "tls12": "a server that speaks TLS 1.2 at most",
    "cnonly": "its name stands only where it stood long ago, which Python's ssl still takes",
}
BAD = {
    "expired": "ended yesterday",
    "notyet": "begins tomorrow",
    "wrongname": "another's certificate",
    "a.b.wild": "two names deep, for *.wild",
    "nointermediate": "the one between is not sent",
    "expiredbetween": "the one between ended yesterday",
    "noauthority": "the one between may sign nobody",
    "constrained": "the one between may sign other names only",
    "otherkey": "signed with another key than the one between has",
    "stranger": "under a root that nobody knows",
    "itself": "signed by itself",
    "client": "a certificate for who asks, not for who answers",
    "weak": "a key that is too short",
}
OTHER = {"old": "TLS 1.1 only", "plain": "no TLS there", "cut": "the line is closed once we have said hello", "reset": "the line is torn then"}


def name(short: str) -> str:
    return f"{short}.{PLACE}"


# ── making ──


def make(folder: Path) -> None:
    folder.mkdir(parents=True, exist_ok=True)

    def openssl(*words: str) -> None:
        done = subprocess.run(["openssl", *words], capture_output=True, text=True, cwd=folder)
        if done.returncode:
            raise SystemExit(f"openssl {' '.join(words)}: {done.stderr}")

    day = lambda n: time.strftime("%Y%m%d%H%M%SZ", time.gmtime(time.time() + n * 86400))  # noqa: E731

    def one(who: str, by: str | None, what: str, subject: str = "", key: tuple = ("rsa:2048",), begins: float = -2, ends: float = 30) -> None:
        """A key and a certificate, signed by `by` (None: by itself)."""
        more = ["-pkeyopt", f"ec_paramgen_curve:{key[1]}"] if len(key) > 1 else []
        openssl("req", "-new", "-newkey", key[0], *more, "-nodes", "-keyout", f"{who}.key", "-out", f"{who}.csr", "-subj", subject or f"/CN={who}")
        (folder / f"{who}.ext").write_text(what)
        signed = ["-signkey", f"{who}.key"] if by is None else ["-CA", f"{by}.pem", "-CAkey", f"{by}.key", "-CAcreateserial"]
        openssl(
            "x509", "-req", "-in", f"{who}.csr", "-out", f"{who}.pem", "-extfile", f"{who}.ext", "-not_before", day(begins), "-not_after", day(ends), *signed
        )

    authority = "basicConstraints=critical,CA:TRUE\nkeyUsage=critical,keyCertSign,cRLSign\nsubjectKeyIdentifier=hash\n"
    under = authority + "authorityKeyIdentifier=keyid\n"
    leaf = lambda *names, use="serverAuth": f"basicConstraints=CA:FALSE\nextendedKeyUsage={use}\nsubjectAltName={','.join('DNS:' + n for n in names)}\n"  # noqa: E731

    one("root", None, authority, "/CN=Sample root")
    one("between", "root", under, "/CN=Sample between")
    one("between2", "between", under, "/CN=Sample between 2")
    one("rootec", None, authority, "/CN=Sample root EC", ("ec", "prime256v1"))
    one("betweenec", "rootec", under, "/CN=Sample between EC", ("ec", "secp384r1"))
    one("foreignroot", None, authority, "/CN=Root of a stranger")
    one("foreignbetween", "foreignroot", under, "/CN=Between of a stranger")
    one("oldbetween", "root", under, "/CN=Sample between that ended", ends=-1)
    one("nobetween", "root", "basicConstraints=critical,CA:FALSE\n", "/CN=Sample that may sign nobody")
    one("narrow", "root", under + "nameConstraints=critical,permitted;DNS:other.example\n", "/CN=Sample for other names")
    one("anotherkey", None, authority, "/CN=Sample between")

    for short in ("good", "withroot", "swapped", "tls12", "nointermediate"):
        one(short, "between", leaf(name(short)))
    one("ec", "betweenec", leaf(name("ec")), key=("ec", "prime256v1"))
    one("long", "between2", leaf(name("long")))
    one("a.wild", "between", leaf(f"*.{name('wild')}"))
    one("expired", "between", leaf(name("expired")), ends=-1)
    one("notyet", "between", leaf(name("notyet")), begins=1)
    one("wrongname", "between", leaf("other.example"))
    one("cnonly", "between", "basicConstraints=CA:FALSE\n", f"/CN={name('cnonly')}")
    one("expiredbetween", "oldbetween", leaf(name("expiredbetween")))
    one("noauthority", "nobetween", leaf(name("noauthority")))
    one("constrained", "narrow", leaf(name("constrained")))
    one("stranger", "foreignbetween", leaf(name("stranger")))
    one("itself", None, leaf(name("itself")))
    one("client", "between", leaf(name("client"), use="clientAuth"))
    one("weak", "between", leaf(name("weak")), key=("rsa:1024",))
    # signed by somebody of the same name, who has another key
    one("otherkey", "anotherkey", leaf(name("otherkey")))

    chains = {
        "withroot": ("withroot", "between", "root"), "swapped": ("swapped", "root", "between"), "long": ("long", "between2", "between"), "ec": ("ec", "betweenec"),
        "nointermediate": ("nointermediate",), "expiredbetween": ("expiredbetween", "oldbetween"), "noauthority": ("noauthority", "nobetween"),
        "constrained": ("constrained", "narrow"), "stranger": ("stranger", "foreignbetween", "foreignroot"), "itself": ("itself",),
    }  # fmt: skip
    for short in (*GOOD, *BAD):
        if short != "a.b.wild":
            (folder / f"{short}.chain").write_text("".join((folder / f"{n}.pem").read_text() for n in chains.get(short, (short, "between"))))
    (folder / "known.pem").write_text((folder / "root.pem").read_text() + (folder / "rootec.pem").read_text())
    both.picture(folder / "cover.png", "purple", 700)
    (folder / "asked.txt").write_text("")
    (folder / "made").write_text("")
    print(f"{len(GOOD) + len(BAD)} names below {PLACE}, certificates in {folder}")


# ── answering ──


def serve(folder: Path, only: str | None) -> None:
    until = time.monotonic() + 60
    while not (folder / "made").exists() and time.monotonic() < until:
        time.sleep(0.2)
    picture = (folder / "cover.png").read_bytes()
    sys.path.insert(0, str(HERE))
    import publisher

    class Answers(http.server.BaseHTTPRequestHandler):
        timeout = 20

        def do_GET(self) -> None:
            with (folder / "asked.txt").open("a") as f:
                f.write(f"{self.headers.get('Host')} {self.path}\n")
            kind, body = {"/cover.png": ("image/png", picture), "/feed": ("application/rss+xml", publisher.feed("good", 20))}.get(
                self.path, ("text/plain", b"")
            )
            self.send_response(200 if body else 404)
            self.send_header("Content-Type", kind)
            self.send_header("Content-Length", str(len(body)))
            self.end_headers()
            self.wfile.write(body)

        def log_message(self, *_) -> None:
            pass

    class Server(http.server.ThreadingHTTPServer):
        daemon_threads = True

        def handle_error(self, *_) -> None:
            pass  # who does not believe us goes away: that is what most of them are for

        def process_request(self, request, client_address) -> None:
            if only in ("cut", "reset"):
                request.recv(65536)  # all of the hello: closed before it came, it is a matter of moments what the other side is told
                if only == "reset":
                    request.setsockopt(socket.SOL_SOCKET, socket.SO_LINGER, struct.pack("ii", 1, 0))
                return request.close()
            super().process_request(request, client_address)

    def context(short: str) -> ssl.SSLContext:
        c = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
        if short in ("weak", "old"):
            c.set_ciphers("DEFAULT:@SECLEVEL=0")
        files = "good" if short == "old" else short
        c.load_cert_chain(folder / f"{files}.chain", folder / f"{files}.key")
        if short == "tls12":
            c.maximum_version = ssl.TLSVersion.TLSv1_2
        if short == "old":
            c.minimum_version, c.maximum_version = ssl.TLSVersion.TLSv1_1, ssl.TLSVersion.TLSv1_1
        return c

    server = Server(("0.0.0.0", 443), Answers)  # nosec B104 - in a network that leads nowhere
    if only == "old":
        server.socket = context("old").wrap_socket(server.socket, server_side=True, do_handshake_on_connect=False)
    elif only is None:
        kept = {name(s): context("a.wild" if s == "a.b.wild" else s) for s in (*GOOD, *BAD)}

        def choose(sock: ssl.SSLObject, wanted: str | None, _) -> None:
            if wanted in kept:
                sock.context = kept[wanted]

        first = context("good")
        first.set_ciphers("DEFAULT:@SECLEVEL=0")
        first.sni_callback = choose
        server.socket = first.wrap_socket(server.socket, server_side=True, do_handshake_on_connect=False)
    threading.Thread(target=lambda: (folder / f"serves-{only or 'all'}").write_text(""), daemon=True).start()
    server.serve_forever()


# ── asking ──


class Online(both.Server):
    """It may ask others: there is nobody here but the names above."""

    trusts = ""

    def start(self) -> None:
        argv, env = self.how
        self.how = [x for x in argv if x != "--offline"], env | {"METADATA_ONLINE": "1", "SSL_CERT_FILE": self.trusts}
        super().start()


def closed() -> list[str]:
    """The ways out of this network."""
    shut = importlib.util.spec_from_file_location("shut", HERE / "shut.py")
    module = importlib.util.module_from_spec(shut)
    shut.loader.exec_module(module)
    return [w for w in module.ways_out() if not w.startswith("interface ")] or module.tried()


def ask(folder: Path, one: str, two: str, work: Path) -> int:
    if found := closed():
        print("the network is OPEN, nothing is started: " + ", ".join(found))
        return 2
    for who in ("all", *OTHER):
        until = time.monotonic() + 60
        while not (folder / f"serves-{who}").exists():
            if time.monotonic() > until:
                print(f"nobody answers for {who}")
                return 2
            time.sleep(0.2)
    source = both.music(work)
    work = work / "tls"
    shutil.rmtree(work / "run", ignore_errors=True)
    (work / "run").mkdir(parents=True)
    Online.trusts = str(folder / "known.pem")
    ports, servers, check = both.free_ports(4), [], tool.check
    try:
        servers += [Online(n, c, work, source, ports[2 * i], ports[2 * i + 1]) for i, (n, c) in enumerate((("one", one), ("two", two)))]
        for s in servers:
            tool.ready(s)
            tool.well(s, "POST", "/api/settings/podcasts", {"on": True})
        albums = [next(iter(tool.ids(s)[0].values())) for s in servers]
        for short, what in {**GOOD, **BAD, **OTHER}.items():
            believed, said = short in GOOD, []
            (folder / "asked.txt").write_text("")
            for s, album in zip(servers, albums, strict=True):
                cover = tool.ask(s, "POST", f"/api/albums/{album}/cover", {"url": f"https://{name(short)}/cover.png", "source": "online"})
                look = tool.ask(s, "POST", "/api/podcasts/look", {"link": f"https://{name(short)}/feed"})
                told = {k: v for k, v in look.json.items() if k != "found"} if isinstance(look.json, dict) else look.body
                error = re.sub(r" \(_ssl\.c:\d+\)", "", cover.json.get("error") or "")  # the line of Python's own C file: another one in each version of it
                said.append(((cover.status, error), (look.status, told)))
                check(f"{s.name}, {short} ({what}): a cover is {'taken' if believed else 'refused'}", (cover.status == 200) == believed, cover.body[:300])
                check(f"{s.name}, {short} ({what}): a podcast is {'found' if believed else 'refused'}", (look.status == 200) == believed, look.body[:300])
            for n, kind in enumerate(("cover", "podcast")):
                check(f"{short} ({what}): both say the same of the {kind}", said[0][n] == said[1][n], f"\n    one {said[0][n]}\n    two {said[1][n]}")
            asked = (folder / "asked.txt").read_text()
            check(
                f"{short} ({what}): " + ("four requests came" if believed else "no request came"),
                asked.count("\n") == (4 if believed else 0) or (short == "plain" and not asked),
                asked,
            )
            print(f"  {short:<15} {'believed' if believed else 'refused '}  {(said[1][0][1] or '')[:190]}", flush=True)
    finally:
        for s in servers:
            s.stop()
            with contextlib.suppress(OSError):
                shutil.copy(s.log, work / f"said-{s.name}.txt")
    print(f"{tool.counted} counted, {tool.differ} differ")
    return 1 if tool.differ else 0


def main() -> int:
    p = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    p.add_argument("what", choices=("make", "serve", "ask"))
    p.add_argument("folder", type=Path)
    p.add_argument("--only", choices=tuple(OTHER))
    p.add_argument("--one")
    p.add_argument("--two")
    p.add_argument("--work", type=Path, default=Path(both.WORK))
    a = p.parse_args()
    sys.stdout.reconfigure(line_buffering=True)
    if a.what == "make":
        make(a.folder.resolve())
    elif a.what == "serve":
        serve(a.folder.resolve(), a.only)
    else:
        return ask(a.folder.resolve(), a.one, a.two, a.work.resolve())
    return 0


if __name__ == "__main__":
    sys.exit(main())
