"""The app's theme (Settings > Appearance): one for the whole app, on every page and every device.

The themes are wax-design's: the default, Warm (static/wax-design/tokens.css), and one file per other theme in
static/wax-design/themes/ (static/wax-design/theme.js lists their names for the page). The choice is kept in
data/settings.json.
"""

from server import config, renderers

DEFAULT = "warm"
THEMES_DIR = config.STATIC_DIR / "wax-design" / "themes"


def themes() -> tuple[str, ...]:
    return (DEFAULT, *sorted(p.stem for p in THEMES_DIR.glob("*.css")))


def theme() -> str:
    s = renderers.load_settings()
    saved = s.get("theme")
    if saved in themes():
        return saved
    # Before themes were global, Blue glow was a look of the meters, chosen per device: a device that had it gives
    # it to the whole app, once
    meters = s.get("meters", {})
    if saved is None and isinstance(meters, dict) and "blue-glow" in themes():
        if any(isinstance(m, dict) and m.get("theme") == "blue" for m in meters.values()):
            return set_theme("blue-glow")
    return DEFAULT


def set_theme(name: str) -> str:
    if name not in themes():
        raise ValueError(f"theme must be one of {', '.join(themes())}")
    renderers.save_settings(theme=name)
    return name
