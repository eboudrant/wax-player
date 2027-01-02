# The tests of the Kotlin server's base compile for Linux again

**Intent.** `tools/linux.sh build` stopped in base's test program: one test started a program in a way that only Java knows. The server itself was built and is not touched. No check saw it, as
the check "Kotlin program" builds the server only.

**Design.** The one line is written so that both take it. A new check, "Kotlin base without Java", builds that test program and runs it, in a network that ends at the machine. It works only when
`server-kotlin/base`, `server-kotlin/tools` or the checks change, and has ten minutes.

**Verification.** See the pull request: the new check itself. `tests/test_workflows.py`.

**Files modified.** `server-kotlin/base/src/test/kotlin/base/DigestsTest.kt`, `.github/workflows/ci.yml`.
