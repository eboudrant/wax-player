# The server in Kotlin

Wax Player's server, converted line by line from Python to Kotlin/Native: one program for Linux, without Python or Java.

**No release has it.** Every release, the Docker image and the updates run the Python server, in [`server/`](../server/) beside this folder. To use Wax Player,
see the [README](../README.md) of the repository.

- **It follows the Python server**: `follows.txt` names the commit. One line of Python is one line of Kotlin, wherever the language lets it be.
- **Build and test it**: [BUILD.md](BUILD.md). In short, with Java 21 or newer: `./gradlew assemble`, `./gradlew test --continue`.
  GitHub's check **Kotlin** does both for each pull request that changes this folder or `shared/`.
- **Found a weakness?** In either server: please don't open an issue, [SECURITY.md](../SECURITY.md) says how to report it.

| | |
|---|---|
| `base/` | the parts of Python's standard library that the server uses, in Kotlin: one version over Java, for the tests, and one without it |
| `server/`, `launcher/` | the server and its launcher, each with the Python file it comes from |
| `tools/` | builds the program for Linux, and compares it with the Python server |
| `shared/` | the answers that only this server gives |
| `docker/`, `starter/` | a draft of an image and of an update with the program in it. Nothing uses them |

## Which file is which

| Python | Kotlin |
|---|---|
| `server.py` | `server-kotlin/server/src/main/kotlin/main.kt` |
| `server/x.py`, `server/upnp/x.py` | `server-kotlin/server/src/main/kotlin/server/x.kt`, `.../server/upnp/x.kt` |
| `tests/test_x.py` | `server-kotlin/server/src/test/kotlin/test_x.kt` |
| Python's own library | `server-kotlin/base/src/main/kotlin/base/`: the parts of it that the server uses, under the same names |

`python3 server-kotlin/pairs.py [x ...]` compares each pair: every function, class, constant and test must be there, in the same order, and it tells how many lines each has.

## The rules

1. **Nothing left out, nothing added, nothing improved.** Same order, same blank lines between functions, same comments and docstrings, word for word, same texts, same SQL.
   A line that looks wrong stays wrong here, and is told apart (see Faults). No `TODO`, no stub, no "simplified". But for the features in tools/new.txt, which only this server has.
2. **A module is a lowercase `object`** in a file of its name: `object turns { ... }`, `package server`. So `database.query(...)` reads the same in both. Its functions, classes and constants are inside, in Python's order.
   `import server.turns` is not needed: one package (`upnp` too: `object ssdp` in `package server.upnp`). The module's docstring is the KDoc of the object.
3. **Names**: functions, methods, parameters and variables in camelCase, made by rule alone: `find_folder_image` -> `findFolderImage`, `_rest` -> `_rest`, `_by_hand` -> `_byHand`. Constants and classes as they are: `MAX_PIXELS`, `_NAME`, `DiscogsError`.
   A Kotlin keyword or a name that hides one of Kotlin's gets a `_` at its end (`val in_`). Keys of a dict, column names, headers, file names never change: they are data. Test functions keep their whole name: `@Test fun test_made_changed_and_taken_away() {`.
4. **No visibility words**: a leading `_` says what it says in Python. Tests reach everything.
5. **What may change is `var`**: what has `global` in Python, and each constant that a test replaces. All else `val`, never `const val` (a `const` is copied into other files, and a replaced one would not be seen).
6. **No `java.*`, `javax.*` or `kotlin.io` files in `server-kotlin/server`**, only `base.*` and Kotlin's own library: all that is Java's is in `base`. What is missing there is added there, under Python's name.
   Three things in `base` Python has not under a name, on purpose:
   - `json.dumpb(x, ...)` is `json.dumps(x, ...).encode()` in one step and gives the bytes in pieces: such an answer never stands in memory as a text and as bytes.
   - `r.trueOnes("title", "size")` is `{k: v for k, v in r.items() if v or k in ("title", "size")}`, and makes no text of a row only to see that it is not empty.
   - `connection.dataVersion()` is SQLite's own number for what was committed to one database file (`SQLITE_FCNTL_DATA_VERSION`): what was read from it can be kept as long
     as the number is the same.
   A class that watches what it hands on writes out every method itself, and is never `: X by y`: a method that `X` gets later would go around it.
7. A Python line with `with`, `try` or a long comprehension may need one line more, for a closing brace. A line is up to 160 characters, as in Python. Nothing is packed with `;` to look shorter.

## Types

| Python | Kotlin |
|---|---|
| `int` | `Int`: counts, places in a list, lines of the queue, guests. `Long`: bytes, milliseconds, and **each number of a track, album, episode, podcast or listen**: an episode's is above 100 thousand million. Read with `row.long("id")`, kept in `List<Long>`, `Set<Long>`, `Map<Long, ...>`; never `row["id"] in someSet`: a small number comes out of a row as an `Int`, and `5` is not in a `Set<Long>` |
| `float` | `Double`. Python's `/` gives a float always: `a.toDouble() / b`. `//` and `%` round down: `floorDiv`, `mod` |
| `dict` that is an answer, a row, or JSON | `Dict`, which is `MutableMap<String, Any?>` in Python's order; made with `dictOf("a" to 1)` |
| other `dict`, `list`, `set`, `deque`, `Counter` | `MutableMap`, `MutableList`, `MutableSet` with their types (`mutableMapOf` keeps the order, a `set` too), `deque`, `Counter` of `base` |
| `tuple` | `Pair`, `Triple` and `val (a, b) = ...`; `List` when it is a list in truth; a small `data class` at four and more |
| `None` | `null`. `x is None` -> `x == null` |
| `{**r, "liked": x}` | `r.with("liked" to x)`, `dictOf(*r.pairs, "liked" to x)` |
| a dict, list or field that several threads use without a lock | `sharedMap<K, V>()`, `sharedList<T>()`, `@Volatile var x`. In Python one step on a dict is whole, and another thread sees a new value at once; Kotlin promises neither |
| a dataclass | `data class`, all `var` unless frozen; `dataclasses.replace` -> `copy` |
| `Callable` | a function type |

**Numbers from outside** (JSON, SQLite) come as `Int` when they fit in it, else `Long`, and `Double` when written with a point. Kotlin says `1 == 1L` is false between two `Any?`: compare such values with `eq(a, b)`, which answers as Python does. `row.int("id")`, `row.long("size")`, `row.num("duration")`, `row.str("title")`, `row.flag("liked")`, `row.dict("x")`, `row.list("x")`
fail as Python fails on a wrong type; with `OrNull` they give `null` for what is missing or `null`.

**Large numbers.** Python's whole numbers have no end, ours do:

- A number from outside (a request, a page's report, a device's answer, a stranger's file, a header) that is limited or compared after it is never an error for being too large: `nearInt(x)` and `nearLong(x)` of `base` give the nearest that fits, where Python has `int(x)`.
- `int(x)` beyond an `Int` is a `ValueError`. `long(x)` beyond a `Long` is an `OverflowError`, as when Python gives such a number to SQLite: a request about it is answered with 404.
- `round(x)`, `math.ceil` and `math.floor` give a `Long`; `.toInt()` only where it is surely small. Also Long: seconds since 1970 (an `Int` ends in 2038), and sums and products that a number from outside goes into.

**True and false**: `if name:` is `if (name.isNotEmpty())`, `if (n != 0)`, `if (x != null)`, by its type. Only for an `Any?`: `truthy(x)`. `a or b` -> `a or { b }` of `base`, which gives `a` back when it is true in Python's sense.

## The language

| Python | Kotlin |
|---|---|
| `with lock:` | `lock.hold {`. `return` inside leaves the function, as in Python (`inline`) |
| `with contextlib.suppress(OSError):` | `suppress<OSError> {` |
| `@contextlib.contextmanager def use(x):` with `yield` | `inline fun <T> use(x: String, block: () -> T): T {` with `block()` in its place |
| a class with `__enter__`, `__exit__` | it has `enter()` and `exit(error)`, `with_(it) { }` |
| `except (A, B) as e:` | `catch (e: Exception) { if (e !is A && e !is B) throw e`: one line |
| several `except`, one of them with a tuple | one `catch (e: Throwable) { if (e is A \|\| e is B) { ... } else if (e is C) { ... } else throw e }`: what one `catch` throws on, the next does not see |
| `except BaseException:`; `except Exception:` where anything may come | `catch (e: Throwable) {`; the same with `if (e is BaseException) throw e` first |
| `except RuntimeError:` | name what is meant: `NoThread`, `RecursionError`. `RuntimeError` is the JVM's `RuntimeException` here, the parent of `TypeError`, `KeyError`, `IndexError` and most others, and would hide them |
| `raise X("...") from None` | `throw X("...")` |
| `OSError`, `ValueError`, `KeyError`, `TypeError`, `IndexError` | the same names in `base`. What Java throws for these is one of them |
| a function in a function | the same, `fun` in `fun` |
| a generator | `sequence { yield(x) }`. When its `finally` matters, as it is given up half way: a class of its own, and it is told (see Faults) |
| `f"{x:.1f}"` | `"${f(x, ".1f")}"`. A `Double` in a text always through `s(x)`: Kotlin writes `1.0E10`, Python `10000000000.0` |
| `s[1:-1]`, `l[:8]` | `s.cut(1, -1)`, `l.cut(0, 8)`, as forgiving as Python's |
| `s.split()`, `s.strip(" .")`, `s.partition(":")`, `s.casefold()` | the same names in `base`: Kotlin's `split`, `trim`, `lowercase` differ |
| `re.fullmatch(r"...", s)` | `re.fullmatch("""...""", s)`: `base` takes Python's way to write it. `m[1]`, `m.group(2)` give a `String?` |
| `sorted(x, key=...)`, `max(x, key=...)`, `sum`, `any`, `all`, `zip`, `enumerate` | `sortedBy { }`, `sortedWith(compareBy(...))` of `base`, which ask for each key once, as Python does; Kotlin's own, `maxByOrNull`, `sumOf`, `any`, `all`, `zip`, `withIndex` |
| `database.query(sql, (a, b))` | `database.query(sql, a, b)` |
| `self` | nothing, or `this` |
| `import` inside a function, against a circle | nothing: the objects are made when first used. At the top of an object nothing may ask another object that asks back |
| `class X(Base)` with class attributes that a subclass changes | `open val` |
| `threading.Thread(target=f, args=(a,), daemon=True)` | `threading.Thread(target = { f(a) }, daemon = true)` |

## What `base` does beneath

Nothing here changes what a line of the server says. It is good to know when something is slow, or when `base` is changed.

- **A row stays what SQLite gave**: numbers, and the bytes of its texts, at most 128 rows together (`rows.kt`). `r["title"]` makes a new `String` each time: in a loop that
  asks for it often, keep it in a `val`. `r.long("id")`, `truthy` by `r.trueOnes(...)` and `json.dumpb` make none. Who keeps one row for long keeps those that came with it.
- **A dict of a row, and one of `dictOf("a" to 1)`, has no table of its own**: all with the same names share one. Above 64 names, or 64 values put in, it becomes a map of its own.
- **`Fields.remove` (`d.pop("x")`) keeps the removed value**, on purpose: who reads at that moment finds what was there. It stays in memory as long as the dict does: before a large
  value is removed from something that stays, set it to `null` first.
- **128 statements are kept** for each connection, as Python keeps them. Each is reset and lets go of its values as soon as its rows are read, which is at once.
- **The library's one connection is used under `database._lock` only** (`only = _lock` where it is made). The tests look at each use, and so does a server with
  `WAX_CHECK_LOCK=1`, as both.py starts it: an error names the place. Otherwise nobody looks.
- **Patterns are kept** by their text, 512 in `base` itself: one may stand where it is used.
- **A long answer is written in pieces** of 64 KB, each by the same `write`.
- **Each connection has a thread of its own** (without Java: one of the system's). Every thread takes a page of memory for each size of thing that it makes, some 22 of them, and
  they stay behind when it ends. Kotlin's collector does not count them: 3,300 questions took 900 MB. So the pages are small (`fixedBlockPageSize=16`, in KB, in tools/native.sh),
  and after 32 ended threads a round of the collector is asked for (COLLECT_AFTER in threadingNative.kt). Who changes one of the two looks at tools/memory.py on Linux
  before and after: a Mac shows less of it. Tried and worse: no pages (`pagedAllocator=false`: 7 to 9 times the processor time with 30 at once), a highest heap without a pause
  (`maxHeapBytes`), a second round shortly after the first. After something large, a scan for one, the server says `gc.tidyUpSoon()`: two rounds, a second later.
- **The head of a request is read in one go** when each line is a header like any other (`plain` in http.kt says what that is). Every other head goes the long way, through
  `email.messageFromString`, and there only it is decided what it means.
- **The head of an answer waits for its body** and goes out with it in one call, when the answer says how long it is and is no file that can be asked for in parts. The bytes are
  Python's. Whoever writes past `wfile` has to flush it first.
- **An error that is thrown is dear without Java**: 20 us on a Mac, and each `finally` or `use` on its way throws it once more. `exists()`, `isFile()` and `isDir()` ask without one.

## The tests

- JUnit 4, each file a pair of Python's, each class and each test under its name: `class TurnsTest : TestCase() {`, `setUp`, `tearDown`, `addCleanup`, `subTest`, `assertEqual(a, b)` and the others are in `base` (its `testing` part), and compare as Python does (`1 == 1.0`, maps and lists by what is in them).
- `with mock.patch.object(metadata, "http_json", fake):` -> `patch(metadata, "httpJson", fake) {`. It replaces any function of any object or class, or the value of a `var`, until the block ends. `returnValue = 5`, `sideEffect = OSError("no")`, `sideEffect = listOf(1, 2)` as in Python. `patch(time, "time", returnValue = 5.0) {`.
- `mock.Mock()` -> `Mock()`, with `calls`, `assertCalledOnceWith(...)`.
- Each test class runs in a Java of its own, as each file has a Python of its own: what a module remembers does not reach the next one.
- A test of the Python code itself (its syntax tree, its imports, `tools/`) is a pair too, if it says something about the server: it then looks at the Kotlin files. If it is about a Python tool only, it is named in `server-kotlin/not-converted.txt` with the reason.

## Faults

A fault of the Python server is not fixed here alone: it is fixed in Python first, and the fix is converted. But for the features in tools/new.txt, which only this server has. For a weakness, [SECURITY.md](../SECURITY.md).

## Licence

Wax Player's own code is under the MIT licence (../LICENSE). `base` and its testFixtures are derived from parts of Python 3.14's standard library: base/LICENSE-PYTHON.txt. The Unicode tables are made from Unicode data: tools/licenses/unicode-3.0.txt. The Gradle wrapper is under the Apache License 2.0.
