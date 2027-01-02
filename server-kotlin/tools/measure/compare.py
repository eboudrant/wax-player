"""python3 compare.py <before>.json [<before>.json ...] -- <after>.json [...]: the middle of the rounds of each, and how many times better the second is."""
import json, statistics, sys

cut = sys.argv.index("--")
sides = [[json.load(open(x)) for x in part] for part in (sys.argv[1:cut], sys.argv[cut + 1 :])]


def get(runs, *way):
    found = []
    for x in runs:
        for k in way:
            x = x.get(k) if isinstance(x, dict) else None
        if isinstance(x, (int, float)):
            found.append(x)
    return (round(statistics.median(found), 2), max(found) - min(found)) if found else None


def row(name, *way, less=True):
    a, b = (get(s, *way) for s in sides)
    if a is None or b is None:
        return
    by = (a[0] / b[0] if less else b[0] / a[0]) if a[0] and b[0] else 0
    print(f"{name:56} {a[0]:10} {b[0]:10} " + (f"{by:7.2f} x{'   WORSE' if by < 0.95 else ''}" if by else ""))


first = sides[0][0]
for s, n in zip(sides, ("before", "after")):
    for x in s:
        print(n, x["command"][-60:], x["size"], "|", x["machine before"], "|", x["machine after"])
print(f"{'':56} {'before':>10} {'after':>10}  better by")
row("start", "start until it answers", "middle")
for k in ("memory at rest", "memory after each question", "memory 10 s after all"):
    row(k + ", MB own", k, "own")
row("the most memory ever, MB", "memory 10 s after all", "most ever")
row("processor at rest, %", "processor at rest, percent")
for n in first["alone"]:
    for k in ("first", "middle", "99 of 100", "cpu"):
        row(f"{n}: {k}", "alone", n, k)
    a, b = ([(x["alone"].get(n) or {}).get(w) for w in ("status", "plain")] for x in (first, sides[1][0]))
    if a != b:
        print("    another answer:", a, b)
for k in first:
    if "clients" in k or "beside" in k:
        row(f"{k}: answers a second", k, "answers a second", less=False)
        row(f"{k}: cpu each", k, "cpu ms each")
        row(f"{k}: a player waited", k, "a player waited at most")
        row(f"{k}: not answered", k, "not answered")
        for n in first[k]["each"]:
            row(f"{k}: {n}, 99 of 100", k, "each", n, "99 of 100")
