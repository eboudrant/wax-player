"""The guide for listening from outside (docs/listen-from-outside.md) uses the words and numbers of the app."""

import re
import unittest
from pathlib import Path

from server import config, door, signin

ROOT = Path(__file__).resolve().parent.parent
GUIDE = (ROOT / "docs" / "listen-from-outside.md").read_text()


class OutsideGuideTest(unittest.TestCase):
    def test_every_way_leads_to_the_port_for_outside(self):
        self.assertEqual(config.OUTSIDE_PORT, 8782)
        targets = re.findall(r"(?:reverse_proxy|proxy_pass|Service\s+URL|service:)\s+`?(?:http://)?([\d.]+:\d+)", GUIDE)
        self.assertEqual(targets, ["192.168.1.20:8782"] * 4)
        self.assertRegex(GUIDE, r"\| Port \| 443 \| \*\*8782\*\* \|")

    def test_the_words_are_those_on_the_screen(self):
        page = (ROOT / "static" / "js" / "outside.js").read_text()
        for word in (
            "Open to the outside",
            "Add yourself",
            "Add a person",
            "Remove",
            "The address for outside",
            "Could not be opened",
            "Signed in now",
            "Address and Google",
            "It closed by itself",
            "An update left it closed",
        ):
            self.assertIn(word, page)
            self.assertIn(word, GUIDE)
        titles = {why: p[0] for why, p in door.PAGES.items()}
        for why in ("", "not_listed", "not_verified", "not_ready", "trouble", "busy"):
            self.assertIn(f"*{titles[why]}*", GUIDE)
        handler = (ROOT / "server" / "handler.py").read_text()
        for said in ("from outside, open Wax Player by the address made for that", "Wax Player does not know this address"):
            self.assertIn(said, handler)
            self.assertIn(f"*{said}*", GUIDE)

    def test_what_it_promises(self):
        self.assertIn(f"used it for {signin.DAYS} days", GUIDE)
        self.assertIn("https://music.example.com/auth/callback", GUIDE)
        for name in ("google-signin.json", "signed-in.json", "admin.json"):
            self.assertIn(f"`{name}`", GUIDE)

    def test_who_opens_it_finds_the_guide(self):
        """The page and the README lead there; the README and the guide say how far it was tried. The guides for an installation speak of home only."""
        self.assertIn("**New, and tried in one way so far:**", GUIDE)
        self.assertIn('id="outside-guide"', (ROOT / "static" / "index.html").read_text())
        self.assertIn("/blob/main/docs/listen-from-outside.md", (ROOT / "static" / "index.html").read_text())
        self.assertIn("tried in one way so far: [read the guide first](docs/listen-from-outside.md)", (ROOT / "README.md").read_text())
        for path in ("docs/install-synology.md", "skills/install-wax-player/SKILL.md", "skills/install-on-synology/SKILL.md", "docker-compose.synology.yml"):
            text = (ROOT / path).read_text()
            self.assertNotIn("listen-from-outside", text, path)
            self.assertNotIn("OUTSIDE", text, path)
        self.assertNotIn("OUTSIDE=1", GUIDE, "the switch opens it")


if __name__ == "__main__":
    unittest.main()
