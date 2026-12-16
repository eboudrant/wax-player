"""The compose file, the Synology guide, the NAS plan and the install skills give the same project, for the same version."""

import json
import re
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
GUIDE = "docs/install-synology.md"
PLACES = (GUIDE, "docs/nas-deployment.md", "skills/install-wax-player/SKILL.md", "skills/install-on-synology/SKILL.md")


def settings(text: str) -> list[str]:
    """The lines of a compose file, without comments, spacing and order."""
    lines = (re.sub(r"\s+#.*$", "", line).strip() for line in text.splitlines())
    return sorted(x for x in lines if x and not x.startswith("#"))


def project(path: str) -> str:
    found = [b for b in re.findall(r"```yaml\n(.*?)```", (ROOT / path).read_text(), re.S) if "eboudrant/wax-player" in b]
    assert len(found) == 1, f"{path}: {len(found)} projects"
    return found[0]


class InstallDocsTest(unittest.TestCase):
    def test_the_same_project_everywhere(self):
        compose = settings((ROOT / "docker-compose.synology.yml").read_text())
        for path in PLACES:
            self.assertEqual(settings(project(path)), compose, path)

    def test_the_version_is_the_plugins(self):
        version = json.loads((ROOT / ".claude-plugin" / "plugin.json").read_text())["version"]
        self.assertIn(f"image: eboudrant/wax-player:{version}", settings((ROOT / "docker-compose.synology.yml").read_text()))

    def test_the_music_is_read_only(self):
        for path in PLACES:
            self.assertRegex(project(path), r"- /volume1/music:/music:ro\b", path)

    def test_every_skill_says_what_it_is(self):
        skills = sorted((ROOT / "skills").glob("*/SKILL.md"))
        self.assertEqual(len(skills), 2)
        for s in skills:
            head = re.match(r"---\nname: (\S+)\ndescription: (.+)\n---\n", s.read_text())
            self.assertIsNotNone(head, s)
            self.assertEqual(head.group(1), s.parent.name)
            self.assertLessEqual(len(head.group(2)), 1024, "the longest description an agent reads")


if __name__ == "__main__":
    unittest.main()
