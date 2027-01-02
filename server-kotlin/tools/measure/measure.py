"""One server of wax-player measured from outside, whatever it is written in, so that two can be compared.

    python3 measure.py <name> <s|m|l> [--slow] [--seconds 5] [--runs 40] [--each 3] [--starts 3] [--cores 0,1] [--env NAME=VALUE] -- <the server's command, without --music --data --port>

s, m, l: 100, 1,300 and 13,000 invented albums. They lie in $WAX_PERF/lib and $WAX_PERF/data (data.py makes them). The data is copied for each run, the
music only read. Result: $WAX_PERF/results/<name>-<size>[-slow].json, and compare.py beside it makes the table. Times in ms. "cpu" is the server's own
processor time for one answer: that one holds also when the machine has other work, and is what a slow NAS feels.
On a Mac the server runs in the sandbox $WAX_LOCK, with a network that ends at this machine; --slow: on its slow cores only. On Linux this tool starts
nothing unless the whole job has no network: a server would look for players at home. There --cores 0,1 keeps the server on two processors and this tool
on the others. Python's own library only.
"""

import argparse, ctypes, gzip, hashlib, http.client, json, multiprocessing, os, re, shutil, signal, socket, subprocess, sys, tempfile, time
from pathlib import Path

P = Path(os.environ.get("WAX_PERF") or sys.exit("WAX_PERF: the folder with lib, data and results"))
LOCK = os.environ.get("WAX_LOCK", "")
MAC = sys.platform == "darwin"
ENV = {"METADATA_ONLINE": "0", "UPDATE_CHECK": "0", "BONJOUR": "0", "OUTSIDE": "0", "RENDERER_HOSTS": "", "RENDERER_FILTER": "nothing-here",
       "SCAN_INTERVAL_MIN": "0", "SCAN_CHECK_MIN": "0", "TZ": "UTC", "LANG": "en_US.UTF-8", "PYTHONDONTWRITEBYTECODE": "1"}


class _Base(ctypes.Structure):
    _fields_ = [("numer", ctypes.c_uint32), ("denom", ctypes.c_uint32)]


LIBC, _base = ctypes.CDLL(None), _Base()
if MAC:
    LIBC.mach_timebase_info(ctypes.byref(_base))
    TICK = _base.numer / _base.denom / 1e9


def closed_in():
    """Ends this tool where a server could reach somebody."""
    if MAC:
        return Path(LOCK).is_file() or sys.exit("WAX_LOCK: the sandbox's rules")
    for where in (("1.1.1.1", 53), ("8.8.8.8", 53)):
        try:
            socket.create_connection(where, timeout=2).close()
        except OSError:
            continue
        sys.exit("this job has a network: no server is started here")


def machine():
    """What the machine was like at this moment: for one that has other work beside this."""
    said = {"at": time.strftime("%H:%M:%S"), "load": [round(x, 2) for x in os.getloadavg()], "processors": os.cpu_count()}
    if MAC:
        said["processor"] = subprocess.run(["sysctl", "-n", "machdep.cpu.brand_string"], capture_output=True, text=True).stdout.strip()
        return said
    about = Path("/proc/cpuinfo").read_text()
    names, speeds = re.findall(r"model name\s*: (.*)", about), [round(float(x)) for x in re.findall(r"cpu MHz\s*: ([\d.]+)", about)]
    said |= {"processor": names[0] if names else "", "MHz now": [min(speeds), max(speeds)] if speeds else [], "kernel": os.uname().release}
    ticks = [int(x) for x in Path("/proc/stat").read_text().split("\n")[0].split()[1:]]
    said |= {"ticks: all, idle, taken by others": [sum(ticks[:8]), ticks[3] + ticks[4], ticks[7]]}
    said["memory free, MB"] = int(re.search(r"MemAvailable:\s+(\d+)", Path("/proc/meminfo").read_text())[1]) // 1024
    t = time.perf_counter()
    for _ in range(40):
        hashlib.sha256(b"x" * 1_000_000).digest()  # the same small work each time: slower than in the other rounds, and the round is worth less
    said["a fixed piece of work, ms"] = round((time.perf_counter() - t) * 1000, 1)
    return said


def ask(port, path, packed=True, headers=None, timeout=120):
    t = time.perf_counter()
    c = http.client.HTTPConnection("127.0.0.1", port, timeout=timeout)
    c.request("GET", path, headers={**({"Accept-Encoding": "gzip"} if packed else {}), **(headers or {})})
    r = c.getresponse()
    body = r.read()
    c.close()
    return (time.perf_counter() - t) * 1000, r.status, r.headers, body


def at(sorted_ms, part):
    return round(sorted_ms[min(len(sorted_ms) - 1, int(len(sorted_ms) * part))], 2)


def spread(ms):
    s = sorted(ms)
    return {"middle": at(s, 0.5), "95 of 100": at(s, 0.95), "99 of 100": at(s, 0.99), "longest": round(s[-1], 2), "runs": len(s)}


class Server:
    def __init__(self, command, music, data, root, slow, more, cores=""):
        with socket.socket() as s:
            s.bind(("127.0.0.1", 0))
            self.port = s.getsockname()[1]
        self.env = {"PATH": os.environ["PATH"], "HOME": str(root), "TMPDIR": str(root), **ENV, **dict(x.split("=", 1) for x in more)}
        self.log = open(root / "said.txt", "ab")
        before = [*(["taskpolicy", "-c", "background"] if slow else []), "sandbox-exec", "-f", LOCK] if MAC else ["taskset", "-c", cores] if cores else []
        self.args = [*before, *command,
                     "--music", str(music), "--data", str(data), "--port", str(self.port), "--offline"]  # fmt: skip

    def start(self):
        t = time.perf_counter()
        self.p = subprocess.Popen(self.args, env=self.env, stdout=self.log, stderr=self.log, start_new_session=True)
        while True:
            try:
                ask(self.port, "/api/hello", timeout=5)
                return (time.perf_counter() - t) * 1000
            except OSError:
                if self.p.poll() is not None:
                    sys.exit(f"it did not start: see {self.log.name}")
                time.sleep(0.005)

    def ps(self, what):
        return subprocess.run(["ps", "-o", f"{what}=", "-p", str(self.p.pid)], capture_output=True, text=True).stdout.strip()

    def mb(self):
        if not MAC:
            said = Path(f"/proc/{self.p.pid}/status").read_text()
            here, most, swap = (round(int(m[1]) / 1024, 1) if (m := re.search(rf"{n}:\s+(\d+)", said)) else 0.0 for n in ("VmRSS", "VmHWM", "VmSwap"))
            # resident less shared pages: `status` has that by a name of its own only since Linux 4.5
            pages = Path(f"/proc/{self.p.pid}/statm").read_text().split()
            own = round((int(pages[1]) - int(pages[2])) * os.sysconf("SC_PAGESIZE") / 1048576 + swap, 1)
            return {"own": own, "in memory": here, "most ever": most}
        # what macOS counts as the program's own, with what it packed away
        out = subprocess.run(["footprint", str(self.p.pid)], capture_output=True, text=True).stdout
        m = re.search(r"Footprint: ([\d.]+) (KB|MB|GB)", out)
        own = round(float(m[1]) * {"KB": 1 / 1024, "MB": 1, "GB": 1024}[m[2]], 1) if m else None
        peak = re.search(r"phys_footprint_peak: ([\d.]+) (KB|MB|GB)", out)
        most = round(float(peak[1]) * {"KB": 1 / 1024, "MB": 1, "GB": 1024}[peak[2]], 1) if peak else None
        return {"own": own, "in memory": round(int(self.ps("rss") or 0) / 1024, 1), "most ever": most}

    def cpu(self):
        """Seconds of processor so far, to a millionth: `ps` knows only hundredths."""
        if not MAC:
            return time.clock_gettime((~self.p.pid << 3) | 2)  # the process's own clock of processor time, threads that ended counted in
        room = (ctypes.c_uint64 * 64)()
        if LIBC.proc_pid_rusage(self.p.pid, 0, room) != 0:
            return 0.0
        return (room[2] + room[3]) * TICK  # after the program's 16 bytes of id: what it took itself, and the system for it

    def rest(self):
        """Until the scan that a start begins with is over."""
        while (s := json.loads(ask(self.port, "/api/status", False)[3])["scan"])["running"] or not s.get("finished_at"):
            time.sleep(0.1)

    def stop(self):
        if self.p.poll() is None:
            os.killpg(self.p.pid, signal.SIGTERM)
            try:
                self.p.wait(20)
            except subprocess.TimeoutExpired:
                os.killpg(self.p.pid, signal.SIGKILL)


def questions(port):
    albums = json.loads(ask(port, "/api/albums", False)[3])
    album = albums[len(albums) // 2]
    track = json.loads(ask(port, f"/api/albums/{album['id']}", False)[3])["tracks"][0]["id"]
    art = next(a["art_hash"] for a in albums if a["art_hash"])
    q = {
        "hello": "/api/hello", "status": "/api/status", "player": "/api/player", "albums": "/api/albums", "album": f"/api/albums/{album['id']}",
        "catalog": "/api/catalog", "tracks, first": "/api/tracks", "tracks, far down": f"/api/tracks?offset={len(albums) * 12 - 400}",
        "tracks, page 2": "/api/tracks?offset=200", "tracks by title": "/api/tracks?sort=title", "tracks by title, page 2": "/api/tracks?sort=title&offset=200",
        "search, a word": "/api/search?q=sil", "search, a letter": "/api/search?q=a", "search, nothing": "/api/search?q=zzzqqq",
        "history": "/api/history", "library statistics": "/api/stats/library", "listening, all time": "/api/stats/listening",
        "stats": "/api/stats", "duplicates": "/api/library/duplicates", "waveform": f"/api/tracks/{track}/waveform",
        "cover 300": f"/art/{art}-300.jpg", "page": "/", "a script": "/static/js/playlists.js",
    }  # fmt: skip
    return q, f"/media/{track}"


def worker(port, paths, until, n, out):
    """One client, over and over: each answer as long as it took."""
    took, i = [], n
    while time.time() < until:
        name, path = paths[i % len(paths)]
        i += 1
        try:
            ms, status, _, _ = ask(port, path)
            took.append((name, ms, status))
        except OSError as e:
            took.append((name, -1.0, type(e).__name__))
    out.put(took)


def listener(port, path, until, out):
    """One player: reads 200 KB a second of a file, again and again, and says how long it ever waited for a piece."""
    waits = []
    while time.time() < until:
        c = http.client.HTTPConnection("127.0.0.1", port, timeout=60)
        c.request("GET", path)
        r = c.getresponse()
        while time.time() < until:
            t = time.perf_counter()
            piece = r.read(20_000)
            waits.append((time.perf_counter() - t) * 1000)
            if not piece:
                break
            time.sleep(0.1)
        c.close()
    out.put(waits)


def together(server, paths, clients, seconds, media):
    out, heard, until = multiprocessing.Queue(), multiprocessing.Queue(), time.time() + seconds
    before = server.cpu()
    jobs = [multiprocessing.Process(target=worker, args=(server.port, paths, until, n * 7, out)) for n in range(clients)]
    jobs.append(multiprocessing.Process(target=listener, args=(server.port, media, until, heard)))
    for j in jobs:
        j.start()
    took, waits = [x for _ in range(clients) for x in out.get()], heard.get()
    for j in jobs:
        j.join()
    good = [x for x in took if x[2] == 200]
    return {
        "answers a second": round(len(good) / seconds, 1), "not answered": len(took) - len(good), "cpu ms each": round((server.cpu() - before) * 1000 / max(1, len(good)), 2),
        "each": {n: spread([ms for name, ms, _ in good if name == n]) for n in dict(paths) if any(name == n for name, _, _ in good)},
        "a player waited at most": round(max(waits, default=0), 1), "memory": server.mb(),
    }  # fmt: skip


def main():
    own = sys.argv[1 : sys.argv.index("--")]
    command = sys.argv[sys.argv.index("--") + 1 :]
    a = argparse.ArgumentParser()
    a.add_argument("name")
    a.add_argument("size", choices="sml")
    a.add_argument("--slow", action="store_true")
    a.add_argument("--seconds", type=float, default=5)
    a.add_argument("--runs", type=int, default=40)
    a.add_argument("--each", type=float, default=3, help="seconds at most for one question alone")
    a.add_argument("--starts", type=int, default=3)
    a.add_argument("--env", action="append", default=[], metavar="NAME=VALUE")
    a.add_argument("--cores", default="")
    o = a.parse_args(own)
    closed_in()
    if o.cores and not MAC:
        others = os.sched_getaffinity(0) - {int(x) for x in o.cores.split(",")}
        os.sched_setaffinity(0, others or os.sched_getaffinity(0))
    said = {"command": " ".join(command), "size": o.size, "slow": o.slow, "cores": o.cores, "machine before": machine()}
    with tempfile.TemporaryDirectory(dir=P, prefix="run-") as root:
        root = Path(root)
        subprocess.run(["cp", *(["-cRp"] if MAC else ["-a", "--reflink=auto"]), P / "data" / f"perf-{o.size}", root / "data"], check=True)  # a clone: no room taken
        s = Server(command, P / "lib" / o.size, root / "data", root, o.slow, o.env, o.cores)
        try:
            starts = []
            for _ in range(o.starts):
                starts.append(s.start())
                s.rest()
                s.stop()
            said["start until it answers"] = spread(starts)
            s.start()
            s.rest()
            time.sleep(3)
            said["memory at rest"] = s.mb()
            t, c = time.time(), s.cpu()
            time.sleep(10)
            said["processor at rest, percent"] = round((s.cpu() - c) / (time.time() - t) * 100, 2)
            q, media = questions(s.port)
            said["alone"] = {}
            for name, path in q.items():
                first = ask(s.port, path)
                took, c, end = [], s.cpu(), time.time() + o.each
                while len(took) < o.runs and (time.time() < end or len(took) < 7):
                    took.append(ask(s.port, path)[0])
                cpu = (s.cpu() - c) * 1000 / len(took)
                plain = gzip.decompress(first[3]) if first[2].get("Content-Encoding") == "gzip" else first[3]
                said["alone"][name] = {**spread(took), "first": round(first[0], 2), "cpu": round(cpu, 3), "status": first[1], "wire": len(first[3]),
                                       "plain": len(plain), "sum": hashlib.sha256(plain).hexdigest()[:12]}  # fmt: skip
            said["memory after each question"] = s.mb()
            small = [(n, q[n]) for n in ("hello", "player", "album", "status", "cover 300")]
            usual = [(n, q[n]) for n in ("player", "album", "cover 300", "search, a word", "player", "cover 300", "history", "albums")]
            for n in (1, 4, 16):
                said[f"small ones, {n} clients"] = together(s, small, n, o.seconds, media)
            said["a usual mix, 8 clients"] = together(s, usual, 8, o.seconds, media)
            said["a small one beside the catalog"] = together(s, [("catalog", q["catalog"]), *[("player", q["player"])] * 20], 3, o.seconds, media)
            time.sleep(10)
            said["memory 10 s after all"] = s.mb()
        finally:
            s.stop()
        said["machine after"] = machine()
    (P / "results").mkdir(exist_ok=True)
    to = P / "results" / f"{o.name}-{o.size}{'-slow' if o.slow else ''}.json"
    to.write_text(json.dumps(said, indent=1))
    print(to)


if __name__ == "__main__":
    main()
