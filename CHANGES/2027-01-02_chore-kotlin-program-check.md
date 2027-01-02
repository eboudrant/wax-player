# GitHub builds the Kotlin server as a program, and tries it

## Intent
The check **Kotlin** runs the server over Java. What people would run one day is the program without Java, which another compiler makes: a fault only there was seen by nobody until
somebody built it by hand.

## Design
- The check **Kotlin program** builds it for Linux (x64) with `tools/linux.sh`, when `server-kotlin/` or the check changes.
- **Kotlin program beside Python** then tries it with the quick parts of `tools/proof.sh`, in a network that ends at the machine. The longest, `pair`, is shared out to six
  machines: the first has the raw requests, the other five (`SHARE=2/6` and on) every fifth of the made-up paths each, together all of them, each once. It begins when both servers have looked for players. The program is handed on in the run's cache, and its SHA-256 is compared before it starts.
- The compiler and the C sources come from the addresses in `tools/sources.txt`, and each is compared with its sum there before it is opened. They are not kept: they are here in 20 seconds.
- A browser that comes back is "not answering" until its player asks it again, and each server's player asks in its own moment. So when one
  of them alone says that for `/api/browser/select`, and status and headers are the same, `raw.py` asks once more after half a second. It tells how often: "asked once more: 1".
- A pull request ends within 15 minutes: `tests/test_workflows.py` adds up the time limits of jobs that wait for each other.
- No secret. Nothing is published; the program's SHA-256 is in the run's summary.

## Verification
- `tests/test_workflows.py`. The check itself runs on GitHub only.

## Files modified
- `.github/workflows/ci.yml`, `server-kotlin/BUILD.md`, `server-kotlin/tools/` (`pair.py`, `paths.py`, `proof.py`, `proof.sh`, `raw.py`), `tests/test_workflows.py`
