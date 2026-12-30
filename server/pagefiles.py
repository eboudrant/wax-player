"""The page's own files (scripts and styles) say in their address what is in them: /static/js/player.js?v=<of its content>. A browser keeps such a
file for a year and does not ask about it again. The page itself (index.html) is asked for at every visit, and a file that changed has another
address in it, so a new version is seen at once. A file asked for without that, or with an older one, is asked about each time, as before.

Not from the version's number: a checkout has none, and a file that is the same in the next version is not fetched again."""

import hashlib
import re
from pathlib import Path

from server import config

_ADDRESS = re.compile(r'((?:src|href)="/static/)(?!vendor/)([\w./-]+\.(?:js|css))"')  # vendor/: their names say their version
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


def page() -> str:
    """index.html, with the address of each of its files as it is now."""

    def with_version(m: re.Match) -> str:
        v = version(config.STATIC_DIR / m[2])
        return f'{m[1]}{m[2]}?v={v}"' if v else m[0]

    return _ADDRESS.sub(with_version, (config.STATIC_DIR / "index.html").read_text(encoding="utf-8"))
