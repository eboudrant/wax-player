# The proof knows the file of the memory chart, and a player that has not looked yet

**Intent.** The whole proof of the Kotlin server was red twice without a fault of the server: the data folder has a new file, `memory.txt`, and a browser that was just chosen was said to be connected by
one server and not yet by the other.

**Design.** `tools/new.txt` takes a third kind of line, `file`: a file of the data folder that only Kotlin keeps, by its whole name. It is red when Python has one of that name. The answer to
`POST /api/browser/select` is made before or after the player's first look at the browser: when only that differs, both are asked once more, and when it stays so it is red. Asked alone, 60 and 25 times
each, each server gives both answers, and about as often as the other.

**Verification.** `tools/test_new_features.py`: each of the two, and that other differences stay red.

**Files modified.** `server-kotlin/both.py`, `server-kotlin/tools/`: `new.txt`, `new_features.py`, `raw.py`, `test_new_features.py`.
