"""Each picture of the page says what it is to a screen reader, or that it is there for the eye only (alt=""): without either its file name is read out."""

import re
import unittest
from pathlib import Path

STATIC = Path(__file__).resolve().parent.parent / "static"


class Pictures(unittest.TestCase):
    def test_each_says_something_or_nothing(self):
        silent = []
        for path in [*STATIC.glob("*.html"), *(STATIC / "js").glob("*.js")]:
            text = path.read_text(encoding="utf-8")
            for m in re.finditer(r"<img\b(?!/)", text):
                if not re.search(r"\balt=", text[m.start() : m.start() + 400].split(">")[0]):
                    silent.append(f"{path.name}:{text.count(chr(10), 0, m.start()) + 1}")
        self.assertEqual(silent, [])


if __name__ == "__main__":
    unittest.main()
