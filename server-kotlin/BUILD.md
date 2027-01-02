# Building the server in Kotlin

Needs Java 21 or newer. The Python server (with `static/`, `shared/`, `tests/`) lies one folder above this one. The tests also use `python3` (3.14, with
aiohttp: `pip install -r requirements.txt` in the folder above), `ffmpeg`, `ffprobe` and `openssl`.

| | |
|---|---|
| build | `./gradlew assemble` |
| test | `./gradlew test --continue` |
| the program for Linux | `tools/linux.sh`, see below |

**test**: each test class in a Java of its own with a new `DATA_DIR`, its network kept to this machine (macOS: `sandbox-exec`; Linux: `unshare`,
where the system allows it without rights; the first line says which), ended after 240 s. `-PtestForks=8`: how many at a time.
`-Ptests="test_turns ReTest"`: only classes with these words in their names. `-Pword=x`: only their tests with this word. `-Ppart=2/4`: the
second of four parts, as GitHub's checks do it. `-Pcoverage`: which
lines and branches of each server file ran, as a table and in `build/reports/coverage.json`, with the fields of the Python server's
`tools/covered.py` and under its file names. Results: `*/build/test-results/eachClass/`.

**On GitHub** the check **Kotlin** (`.github/workflows/ci.yml`) compiles everything and runs these tests on four machines, a quarter each, in about 5 minutes. What the tests
said is kept with a run that failed. The check **Kotlin program** builds the program for Linux (x64) when this folder changes, and tries it beside the Python server: the parts
`start` and `nolog` of `tools/proof.sh`, with `pair` shared out to six machines (`SHARE=2/6`). The others, and arm64, are run by hand.

**Without a network**: `./gradlew fetch` once with the internet, then `./gradlew test --offline`.

## The program for Linux

On Linux (x86_64), or on a Mac (Apple silicon) that has the Kotlin/Native compiler already. `SYSTEM=arm64` makes the one for arm64.

```bash
export WAX_KEPT=<a folder that is kept>
tools/linux.sh fetch                  # with the internet: the C sources and the compiler, each checked by tools/sources.txt
tools/linux.sh build                  # without it: server, launcher and base's tests, in $WAX_KEPT/out
tools/proof.sh "$WAX_KEPT/out/server" # on Linux: compares the program with the Python server, in a network that ends at this machine
```

`tools/linux.sh` and `tools/proof.sh` without words say what else they do. The same sources give the same bytes on every machine. `tools/third-party` writes the
notices that have to go with the program. To compare the speed with Python's: `tools/measure/rounds.sh`, on a Linux machine without a network.
