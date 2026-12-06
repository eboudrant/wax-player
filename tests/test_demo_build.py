"""Demo site build (demo/build.py): the real UI plus the loader, the service worker and the fake API."""

import importlib.util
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
            ):
                self.assertTrue((out / name).is_file(), name)
            app = (out / "app.html").read_text()
            self.assertIn("navigator.serviceWorker.controller", app.split("</head>")[0], "app.html sends visitors without the worker to the loader")
            self.assertIn('<script src="demo-banner.js"></script>', app)
            self.assertIn("/static/js/init.js", app, "the UI itself is unchanged")
            self.assertIn("register('sw.js')", (out / "index.html").read_text())


if __name__ == "__main__":
    unittest.main()
