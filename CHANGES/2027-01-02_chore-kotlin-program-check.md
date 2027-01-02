# GitHub builds the Kotlin server as a program, and tries it

## Intent
The check **Kotlin** runs the server over Java. What people would run one day is the program without Java, which another compiler makes: a fault only there was seen by nobody until
somebody built it by hand.

## Design
- The check **Kotlin program** builds it for Linux (x64) with `tools/linux.sh`, when `server-kotlin/` or the check changes, and tries it beside the Python server with the quick
  parts of `tools/proof.sh`, in a network that ends at the machine.
- Its longest part, `pair`, has a machine of its own, **Kotlin program beside Python**. The program is handed on in the run's cache, which nobody can download.
- The compiler and the C sources come from the addresses in `tools/sources.txt`, and each is compared with its sum there before it is opened, also those kept from another run.
- No secret. Nothing is published, and the program is thrown away with the machine; its SHA-256 is in the run's summary.

## Verification
- `tests/test_workflows.py`. The check itself runs on GitHub only.

## Files modified
- `.github/workflows/ci.yml`, `server-kotlin/BUILD.md`
