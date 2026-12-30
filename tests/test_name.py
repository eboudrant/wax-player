"""People read "Wax Player"; "wax-player" is for programs: the repository, the image, files, commands, what a machine asks for."""

import ast
import re
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
# the name as a word among others: not in a path, an address, a file's name or by itself. The rest of a sentence may stand in another piece of an f-string
IN_WORDS = re.compile(r"(?:^|[\s(\"'])wax-player(?:'s)?(?: [a-z]|[.,:;!?)](?:\s|$))|[a-z,:;] wax-player(?:$|[\s.,'])")
FOR_PROGRAMS = {
    "wax-player backups",  # the folder in the owner's Drive
    "wax-player on ",  # the service's name in the network
    "wax-player home 1", "wax-player prove 1",  # what is signed between a device and its server
}  # fmt: skip


def sentences(source: str) -> list[tuple[int, str]]:
    """The strings of a module, without its descriptions, and those that name the program in words."""
    tree = ast.parse(source)
    about = {id(n.value) for n in ast.walk(tree) if isinstance(n, ast.Expr)}
    strings = (n for n in ast.walk(tree) if isinstance(n, ast.Constant) and isinstance(n.value, str) and id(n) not in about)
    return [(n.lineno, n.value) for n in strings if n.value not in FOR_PROGRAMS and IN_WORDS.search(n.value)]


class NameTest(unittest.TestCase):
    def test_messages_say_wax_player(self):
        found = [f"{f.relative_to(ROOT)}:{line}: {text}" for f in [ROOT / "server.py", *sorted((ROOT / "server").rglob("*.py"))]
                 for line, text in sentences(f.read_text(encoding="utf-8"))]  # fmt: skip
        self.assertEqual(found, [])

    def test_what_is_a_sentence(self):
        for bad in ('e("not a wax-player backup")', 'f"{n}: wax-player starts again"', 'e("wax-player was updated")',
                    'e("the signature is not wax-player\'s.")',
                    'e("open wax-player")', 'f"open wax-player {where}"'):  # fmt: skip
            self.assertTrue(sentences(bad), bad)
        for fine in ('"wax-player"', '"wax-player-backup-"', '"a full path (/volume1/backup/wax-player, /backups)"', '"https://github.com/eboudrant/wax-player"',
                     '"wax-player/0.1"', 'f"wax-player {v}"', '"""About wax-player and more."""'):  # fmt: skip
            self.assertEqual(sentences(fine), [], fine)


if __name__ == "__main__":
    unittest.main()
