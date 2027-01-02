"""Makes one program of base's JUnit tests, for the base without Java, where there is no JUnit: cases.py <tests> <where to>

Each test class keeps its words. What they use of JUnit and of Java is in `Cases.kt`, a little of each under the same name.
"""
import re
import sys
from pathlib import Path

HERE = Path(__file__).parent
# these are about Java, or about the tests' own tools for Java
LEFT_OUT = {"TestingTest"}
CHANGED = [
    # in this function itself the key would be held until its end
    ("        d[Any()] = 2\n", "        fun another() { d[Any()] = 2 }\n        another()\n"),
    # what Java refuses: `NativeTest.kt` has what becomes of it here
    ("""        for (run in listOf<() -> Any?>({ subprocess.run(sh("true"), user = 1) }, { subprocess.Popen(sh("true"), startNewSession = true) }, { subprocess.run(sh("true"), passFds = listOf(5)) }))
            assertEquals("never without it instead", errno.ENOTSUP, assertThrows(OSError::class.java) { run() }.errno)
""", ""),
    ('assertTrue(sys.executable.endsWith("java"))', 'assertTrue("tests" in sys.executable)'),
    # A function that the compiler has drawn into another one goes by that one's name. What a log needs is asked instead: do file and line lead to the function?
    ("traceback.extractTb(e, limit).map { it.name }", "traceback.extractTb(e, limit).map { written(it) }"),
    ('assertEquals("the thread\'s own beginning is above who caught it", "processRequestThread", said.first())', ""),
    ('assertEquals("fails", inner.name)', 'assertEquals("fails", written(inner))'),
    ('assertEquals("readsWhereAnErrorWas", traceback.extractTb(error.__traceback__, limit = -1).single().name)', 'assertEquals("readsWhereAnErrorWas", written(traceback.extractTb(error.__traceback__, limit = -1).single()))'),
    # without Java there may be more of them
    ("assertThrows(OSError::class.java) { resource.setrlimit(resource.RLIMIT_NOFILE, 1024 to most) }", "resource.setrlimit(resource.RLIMIT_NOFILE, 1024 to most)\n        assertEquals(1024L, resource.getrlimit(resource.RLIMIT_NOFILE).first)"),
    ('javaClass.getResourceAsStream("/re_cases.json")!!.readBytes()', 'Path(os.environ["CASES"]!!).readBytes()'),
]


def functions(text):
    """For each line of a source the function that it stands in, as its name is written there; "" for none."""
    out, open_ = [], []
    for line in text.split("\n"):
        deep = len(line) - len(line.lstrip())
        if line.strip() and line.strip()[0] not in "})":
            open_ = [x for x in open_ if x[0] < deep]
        if m := re.match(r"\s*(?:@\w+(?:\([^)]*\))? )*(?:[a-z]+ )*fun (?:<[^>]*> )?(?:[\w<>?*, ]+\.)?(\w+)\(", line):
            open_.append((deep, m[1]))
        out.append(open_[-1][1] if open_ else "")
    return out


def main(tests, out):
    out.mkdir(parents=True, exist_ok=True)
    for old in out.glob("*.kt"):
        old.unlink()
    rows = []
    # Java's places of what `Cases.kt` has
    plain = re.compile(r"java\.(?:io|nio\.file|lang|util\.concurrent)\.(?=File\b|Files\b|ByteArrayOutputStream|ProcessBuilder|ConcurrentLinkedQueue)")
    for p in sorted((tests / "kotlin/base").glob("*.kt")) + [HERE / "NativeTest.kt"]:
        if p.stem in LEFT_OUT:
            continue
        t = p.read_text()
        for a, b in CHANGED:
            t = t.replace(a, b)
        t = t.replace('java.text.Normalizer.normalize(name, java.text.Normalizer.Form.NFD).filter { Character.getType(it) != Character.NON_SPACING_MARK.toInt() }', 'unicodedata.normalize("NFD", name).filter { unicodedata.category(it.toString()) != "Mn" }')
        t = re.sub(r"^import (org\.junit\.(Test|Before|After|BeforeClass|AfterClass)|java\.\S+)$", "", t, flags=re.M)
        t = re.sub(r"^import org\.junit\.\w+\.\w+$", "", t, flags=re.M)
        if "import java.io.File\n" in p.read_text():
            t = re.sub(r"(?<![.\w])File\b", "JavaFile", t)
        t = plain.sub("", t.replace("java.io.File.createTempFile", "Files.createTempFile").replace("java.io.File", "JavaFile"))
        package = re.search(r"^package (\S+)", t, re.M)[1]
        t = t.replace(f"package {package}\n", f"package {package}\n\nimport kotlin.concurrent.Volatile\nimport testing.*\n", 1)
        (out / p.name).write_text(t)
        classes = re.split(r"^(?=class \w+)", t, flags=re.M)[1:]
        for c in classes:
            name = re.match(r"class (\w+)", c)[1]
            found = {k: re.findall(rf"@{k}\b[^{{=]*?fun (\w+)\(\)", c) for k in ("Test", "Before", "After", "BeforeClass", "AfterClass")}
            if not found["Test"]:
                continue
            steps = [f'"{t}" to {{ x: Any -> (x as {package}.{name}).{t}() }}' for t in found["Test"]]
            call = lambda all_, own: "{ " + "; ".join(f"{package}.{name}.{f}()" if own else f"(it as {package}.{name}).{f}()" for f in all_) + " }"
            rows.append(f'    Cases("{name}", {{ {package}.{name}() }}, {call(found["BeforeClass"], True)}, {call(found["AfterClass"], True)}, {{ it: Any -> {call(found["Before"], False)[2:-2]} }}, {{ it: Any -> {call(found["After"], False)[2:-2]} }},\n        listOf({", ".join(steps)})),')
    places = []
    for p in [*sorted(out.glob("*.kt")), *sorted((HERE.parent / "main/kotlin/base").glob("*.kt"))]:
        names = functions(p.read_text())
        rows_ = " ".join(f"{n + 1}:{x}" for n, x in enumerate(names) if not n or names[n - 1] != x)
        places.append(f'    "{p.name}" to "{rows_}",\n')
    (out / "Places.kt").write_text("package testing\n\n/** For each file, from which line on which function is written there. */\nval PLACES: Map<String, String> = mapOf(\n" + "".join(places) + ")\n")
    (out / "All.kt").write_text("package testing\n\nval ALL: List<Cases> = listOf(\n" + "\n".join(rows) + "\n)\n")
    (out / "Cases.kt").write_text((HERE / "Cases.kt").read_text())


if __name__ == "__main__":
    main(Path(sys.argv[1]), Path(sys.argv[2]))
