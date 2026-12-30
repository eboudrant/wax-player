"""The page's own files (scripts and styles) say in their address what is in them: /static/js/player.js?v=<of its content>. A browser keeps such a
file for a year and does not ask about it again. The page itself (index.html) is asked for at every visit, and a file that changed has another
address in it, so a new version is seen at once. A file asked for without that, or with an older one, is asked about each time, as before.

A release makes the page once, as it starts: its files do not change while it runs, and nobody waits at a visit for a look at each of them on a disk
that slept. A checkout looks each time.

Not from the version's number: a checkout has none, and a file that is the same in the next version is not fetched again."""

import hashlib
import re
import threading
from pathlib import Path

from server import config

_ADDRESS = re.compile(r'((?:src|href)="/static/)(?!vendor/)([\w./-]+\.(?:js|css))"')  # vendor/: their names say their version
STYLE = '<link rel="stylesheet" href="/static/page-style.css">'  # Tailwind's CSS, ready made (tools/page_style.js)
_making = threading.Lock()
_made: dict[Path, str] = {}  # the folder of the page's files -> the page, of a release
_known: dict[Path, tuple[tuple[int, int], str]] = {}  # a file -> its date and size, and what is in it


def content(data: bytes) -> str:
    """What is in a file, in 12 letters."""
    return hashlib.sha256(data).hexdigest()[:12]


def version(path: Path) -> str:
    """`content` of this file as it is now. "": it cannot be read."""
    try:
        st = path.stat()
        looks = (st.st_mtime_ns, st.st_size)
        known = _known.get(path)
        if not known or known[0] != looks:
            known = _known[path] = (looks, content(path.read_bytes()))
        return known[1]
    except OSError:
        return ""


def start() -> None:
    """The page of a release, made before somebody asks for it."""
    if config.VERSION != "dev":
        threading.Thread(target=_ahead, name="page-files", daemon=True).start()


def _ahead() -> None:
    try:
        page()
    except OSError as e:  # who asks for the page is told
        print(f"  the page could not be read: {e}")


def page() -> str:
    """index.html, with the address of each of its files."""
    if config.VERSION == "dev":
        return _make()
    with _making:  # somebody who comes while it is made waits for the rest of it only
        if config.STATIC_DIR not in _made:
            _made[config.STATIC_DIR] = _make()
        return _made[config.STATIC_DIR]


def may(outside: bool = False) -> dict[str, str]:
    """The header that goes with the page: the browser runs our own files and no other script, also none that somebody got into the page as text.
    What a button does is no script but words that static/js/acts.js reads. All forms are the page's own business: none is ever sent.
    Tailwind's own script needs more, so not on a developer's computer; at the port for outside always."""
    if config.STYLE_SCRIPT and not outside:
        return {}
    return {
        "Content-Security-Policy": "script-src 'self'; object-src 'none'; base-uri 'none'; form-action 'none'" + ("; frame-ancestors 'none'" if outside else "")
    }


def _style_by_script(html: str) -> str:
    """The page with Tailwind's own script instead of the ready file, for whoever works on it: `STYLE_SCRIPT=1`."""
    script = next((config.STATIC_DIR / "vendor").glob("tailwind-*.js")).name
    return html.replace(
        STYLE,
        f'<script src="/static/vendor/{script}"></script>\n  <script src="/static/wax-design/tailwind-preset.js"></script>\n'
        "  <script>tailwind.config = { darkMode: 'class', presets: [window.waxTailwindPreset] };</script>",
    )


def _make() -> str:
    def with_version(m: re.Match) -> str:
        v = version(config.STATIC_DIR / m[2])
        return f'{m[1]}{m[2]}?v={v}"' if v else m[0]

    html = (config.STATIC_DIR / "index.html").read_text(encoding="utf-8")
    return _ADDRESS.sub(with_version, _style_by_script(html) if config.STYLE_SCRIPT else html)
