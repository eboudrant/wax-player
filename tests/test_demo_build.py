"""Demo site build (demo/build.py): the real UI plus the loader, the service worker and the fake API."""

import importlib.util
import re
import tempfile
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent


def load_build():
    spec = importlib.util.spec_from_file_location("demo_build", ROOT / "demo" / "build.py")
    mod = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(mod)
    return mod


class DemoBuildTest(unittest.TestCase):
    def test_site_has_the_app_the_loader_and_the_worker(self):
        with tempfile.TemporaryDirectory() as tmp:
            out = load_build().build(Path(tmp) / "site")
            for name in (
                "index.html",
                "app.html",
                "sw.js",
                "fake-data.js",
                "fake-api.js",
                "demo-data.js",
                "catalog.js",
                "demo-banner.js",
                ".nojekyll",
                "static/js/player.js",
                "design/index.html",
                "static/lab/index.html",
            ):
                self.assertTrue((out / name).is_file(), name)
            app = (out / "app.html").read_text()
            self.assertIn("navigator.serviceWorker.controller", app.split("</head>")[0], "app.html sends visitors without the worker to the loader")
            self.assertIn('<script src="demo-banner.js"></script>', app)
            self.assertIn("/static/js/init.js", app, "the UI itself is unchanged")
            self.assertIn("register('sw.js')", (out / "index.html").read_text())

    def test_the_showcase_runs_without_the_server(self):
        """The lab is served from the site's folder on GitHub Pages: no path from the site's root, and the design/ link reaches it."""
        with tempfile.TemporaryDirectory() as tmp:
            out = load_build().build(Path(tmp) / "site")
            self.assertIn('url=../static/lab/"', (out / "design" / "index.html").read_text())
            for page in sorted((out / "static" / "lab").glob("*.html")):
                local = [ref for ref in re.findall(r'(?:src|href)="([^"#:]+)"', page.read_text()) if not ref.startswith("http") and "${" not in ref]
                self.assertEqual([r for r in local if r.startswith("/")], [], f"{page.name}: relative paths only")
                for ref in local:
                    self.assertTrue((page.parent / ref).resolve().exists(), f"{page.name}: {ref}")


if __name__ == "__main__":
    unittest.main()
