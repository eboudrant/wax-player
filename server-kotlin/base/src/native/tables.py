"""Writes unicodeTables.kt and wideTables.kt: what Python knows of letters and of the encodings of East Asia, for the program without Java.

python3 tables.py [folder]      with the Python whose answers are wanted
"""
import sys
import unicodedata
from pathlib import Path

HERE = Path(__file__).parent / "kotlin/base"
ALL = range(0x110000)
KINDS = ["Cn", "Lu", "Ll", "Lt", "Lm", "Lo", "Mn", "Me", "Mc", "Nd", "Nl", "No", "Zs", "Zl", "Zp", "Cc", "Cf", "Co", "Cs", "Pd", "Ps", "Pe", "Pc", "Po", "Sm", "Sc", "Sk", "So", "Pi", "Pf"]
LETTERS = "ABCDEFGHIJKLMNOPQRSTUVWXYZ!#%&"


def b36(n):
    s = ""
    while True:
        n, r = divmod(n, 36)
        s = "0123456789abcdefghijklmnopqrstuvwxyz"[r] + s
        if not n:
            return s


def signed(n):
    return b36(n) if n >= 0 else "-" + b36(-n)


def plain(c):
    """May stand as it is in a source file: seen, by itself, and from left to right."""
    return unicodedata.category(c)[0] in "LNPS" and unicodedata.bidirectional(c) not in ("R", "AL") or c == " "


def kotlin(name, text, doc):
    """A long text in lines of a source file."""
    lines = []
    line = ""
    for c in text:
        o = ord(c)
        x = "\\" + c if c in '"\\$' else c if plain(c) else f"\\u{o:04x}"
        line += x
        if len(line) > 140:
            lines.append(line)
            line = ""
    if line:
        lines.append(line)
    return f"/** {doc} */\ninternal val {name}: Array<String> =\n    arrayOf(\n" + "".join(f'        "{x}",\n' for x in lines) + "    )\n"


def ranges(points):
    """Each as how far from the end of the last one, and how many."""
    out = []
    last = 0
    points = sorted(points)
    i = 0
    while i < len(points):
        j = i
        while j + 1 < len(points) and points[j + 1] == points[j] + 1:
            j += 1
        out.append(f"{b36(points[i] - last)}.{b36(j - i)}")
        last = points[j]
        i = j + 1
    return " ".join(out)


def changes(f):
    """What a function makes of each letter. First runs: from, how many, step, by how much. Then those that become several, or that no run has."""
    one, more = {}, []
    for c in ALL:
        if 0xD800 <= c < 0xE000:
            continue
        x = f(chr(c))
        if x == chr(c):
            continue
        if len(x) == 1:
            one[c] = ord(x) - c
        else:
            more.append(b36(c) + "=" + ".".join(b36(ord(y)) for y in x))
    runs = []
    left = sorted(one)
    done = set()
    for c in left:
        if c in done:
            continue
        best = (1, 1)
        for step in (1, 2):
            n = 1
            while one.get(c + n * step) == one[c] and c + n * step not in done:
                n += 1
            if n > best[0]:
                best = (n, step)
        n, step = best
        done |= {c + i * step for i in range(n)}
        runs.append(f"{b36(c)}.{b36(n)}.{step}.{signed(one[c])}")
    return " ".join(runs), " ".join(more)


def unicode_tables():
    out = [
        "/** What Python " + ".".join(map(str, sys.version_info[:2])) + " knows of Unicode " + unicodedata.unidata_version + ". Made by `tables.py`: not to be changed by hand. Numbers are written with 36 digits. */",
        "package base\n",
    ]
    runs, last, at = [], None, 0
    for c in ALL:
        k = unicodedata.category(chr(c))
        if k != last:
            runs.append((c - at, k))
            at, last = c, k
    out.append(kotlin("KIND_RUNS", "".join(b36(d) + LETTERS[KINDS.index(k)] for d, k in runs), "Where another kind begins, counted from the one before, and which: a letter for its place among `KIND_NAMES`."))
    out.append("internal val KIND_NAMES = arrayOf(" + ", ".join(f'"{k}"' for k in KINDS) + ")\n")
    for name, f, doc in (("LOWER", str.lower, "small"), ("UPPER", str.upper, "large"), ("FOLD", str.casefold, "the same for all")):
        a, b = changes(f)
        out.append(kotlin(name + "_RUNS", a, f"What becomes {doc}: from, how many, one or every second, by how much."))
        out.append(kotlin(name + "_MORE", b, "And what becomes several, or none of the above."))
    cased = {c for c in ALL if not 0xD800 <= c < 0xE000 and (chr(c) + "Σ").lower()[-1] == "ς"}
    ignored = {c for c in ALL if not 0xD800 <= c < 0xE000 and ("A" + chr(c) + "Σ").lower()[-1] == "ς"} - cased
    out.append(kotlin("CASED", ranges(cased), "Large and small letters, for the sigma at the end of a word: from the one before, and how many more."))
    out.append(kotlin("IGNORED", ranges(ignored), "What does not count there."))
    classes = {}
    for c in ALL:
        if n := unicodedata.combining(chr(c)):
            classes.setdefault(n, []).append(c)
    out.append(kotlin("MARKS", ";".join(f"{b36(n)}:{ranges(x)}" for n, x in sorted(classes.items())), "The combining class of each mark."))
    canon, compat = [], []
    at = [0, 0]
    for c in ALL:
        if d := unicodedata.decomposition(chr(c)):
            same = "<" not in d
            (canon if same else compat).append(b36(c - at[not same]) + "=" + ".".join(b36(int(x, 16)) for x in d.split() if x[0] != "<"))
            at[not same] = c
    out.append(kotlin("APART", " ".join(canon), "What a character is made of, one step."))
    out.append(kotlin("APART_ALIKE", " ".join(compat), "The same for what only looks alike: NFKC and NFKD."))
    alone = [c for c in ALL if (d := unicodedata.decomposition(chr(c))) and "<" not in d and " " in d and unicodedata.normalize("NFC", "".join(chr(int(x, 16)) for x in d.split())) != chr(c)]
    out.append(kotlin("NOT_TOGETHER", ranges(alone), "Those that NFC does not put together again."))
    (HERE / "unicodeTables.kt").write_text("\n".join(out), encoding="utf-8")


def decoded(b, codec):
    try:
        x = b.decode(codec)
    except UnicodeDecodeError:
        return None
    return x


def table_of(codec, single):
    """Of two bytes each: how far from 8100, and the character."""
    table = {}
    for a in range(0x81, 256):
        if single[a] is None:
            for b in range(256):
                x = decoded(bytes([a, b]), codec)
                if x is not None and not (codec == "cp932" and 0xF0 <= a <= 0xF9):  # a row of its own for everybody: counted, not written down
                    assert len(x) == 1 and ord(x) < 0x10000, (codec, a, b, x)
                    table[(a - 0x81) * 256 + b] = x
    return table


def numbers(text, keys):
    return "".join(text.get(n, "\ufffe") for n in keys)


def wide_tables():
    out = ["/** The encodings of East Asia, as Python " + ".".join(map(str, sys.version_info[:2])) + " has them. Made by `tables.py`: not to be changed by hand. */", "package base\n"]
    tables = {}
    for codec, like in (("cp932", None), ("shift_jis", "cp932"), ("euc_jp", None), ("euc_kr", None), ("gbk", None), ("gb2312", "gbk"), ("gb18030", "gbk"), ("big5", None)):
        name = codec.upper().replace("_", "")
        single = [decoded(bytes([b]), codec) for b in range(256)]
        ones = " ".join(f"{b36(b)}={b36(ord(x))}" for b, x in enumerate(single) if x is not None and (ord(x) != b or b > 127))
        table = tables[codec] = table_of(codec, single)
        if like:
            was = tables[like]
            out.append(kotlin(name + "_NOT", ranges([n for n in was if n not in table]), f"What {like} has and this has not."))
            out.append(kotlin(name + "_TOO", " ".join(f"{b36(n)}={b36(ord(x))}" for n, x in sorted(table.items()) if was.get(n) != x), "And what is another one here."))
            two = f"{like.upper()}, {name}_NOT, {name}_TOO"
        else:
            low, high = min(n % 256 for n in table), max(n % 256 for n in table)
            first, last = min(table) // 256, max(table) // 256
            out.append(kotlin(name + "_TWO", squeezed(numbers(table, [a * 256 + b for a in range(first, last + 1) for b in range(low, high + 1)])), "Of two bytes, row by row."))
            two = f"Rows({name}_TWO, {first}, {low}, {high})"
        three = {}
        if codec == "euc_jp":
            for a in range(0xA1, 0xFF):
                for b in range(0xA1, 0xFF):
                    x = decoded(bytes([0x8F, a, b]), codec)
                    if x is not None:
                        three[(a - 0x81) * 256 + b] = x
            out.append(kotlin(name + "_THREE", squeezed(numbers(three, [a * 256 + b for a in range(0x20, 0x7E) for b in range(0xA1, 0xFF)])), "After an 8f."))
        # where going back by the first place in the tables is not what Python does
        back = {}
        for b, x in enumerate(single):
            if x is not None:
                back.setdefault(x, bytes([b]))
        for n, x in sorted(table.items()):
            back.setdefault(x, bytes([n // 256 + 0x81, n % 256]))
        for n, x in sorted(three.items()):
            back.setdefault(x, bytes([0x8F, n // 256 + 0x81, n % 256]))
        odd = []
        for c in range(0x10000):
            if 0xD800 <= c < 0xE000 or codec == "cp932" and 0xE000 <= c < 0xE758:
                continue
            try:
                b = chr(c).encode(codec)
            except UnicodeEncodeError:
                b = b""
            if b != back.get(chr(c), b"") and not (chr(c) not in back and (codec == "gb18030" and len(b) == 4 or codec == "euc_kr" and len(b) == 8)):
                odd.append(f"{b36(c)}={b.hex()}")
        out.append(f"/** `{codec}` */\ninternal val {name} = Wide(\"{codec}\", \"{ones}\", {two}, {f'Rows({name}_THREE, 32, 161, 254)' if three else 'null'}, \"{' '.join(odd)}\")\n")
    # the characters of four bytes: numbered from 81308130 up, those of the first 65 thousand that no two bytes have
    runs = []
    last = None
    for c in range(0x80, 0x10000):
        if 0xD800 <= c < 0xE000:
            continue
        b = chr(c).encode("gb18030")
        if len(b) != 4:
            last = None
            continue
        n = (((b[0] - 0x81) * 10 + b[1] - 0x30) * 126 + b[2] - 0x81) * 10 + b[3] - 0x30
        if last is None or n - c != last:
            runs.append([c, n, 0])
            last = n - c
        runs[-1][2] += 1
    out.append(kotlin("GB_FOUR", " ".join(f"{b36(c)}.{b36(n)}.{b36(m)}" for c, n, m in runs), "Of four bytes: the first character of each row, its number, and how many follow each other."))
    (HERE / "wideTables.kt").write_text("\n".join(out), encoding="utf-8")


def squeezed(text):
    """Many of nothing in a row: U+FFFF, after which comes how many."""
    out = []
    i = 0
    while i < len(text):
        j = i
        while j < len(text) and text[j] == "\ufffe":
            j += 1
        if j - i > 2:
            out.append("\uffff" + chr(j - i))
            i = j
        else:
            out.append(text[i])
            i += 1
    return "".join(out)


if __name__ == "__main__":
    if len(sys.argv) > 1:
        HERE = Path(sys.argv[1])
    unicode_tables()
    wide_tables()
