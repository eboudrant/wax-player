"""The app's theme (Settings > Appearance): each profile's own, on every page and every device where it is chosen. A profile that
chose none has the first profile's (server/profiles.py `setting`).

The themes are wax-design's, one file per theme in static/wax-design/themes/ (tokens.css holds the roles they start
from) (static/wax-design/theme.js lists their names for the page). The choice is kept in data/settings.json, with the
look of the meters for a theme that has two (Graphite: dark or light, styles.css --wx-meter-choice), and with how much of
the cover's colour the player takes (static/js/cover-colors.js).
"""

from server import config, profiles, renderers

DEFAULT = "black-hifi"  # when nothing is written down: nobody who has the app sees another theme after an update
FIRST = "wax"  # what a new installation begins with
RENAMED = {"warm": DEFAULT, "ember": DEFAULT, "silver-face": "silver-hifi", "black-face": "black-hifi"}  # gone, or named anew
METER_LOOKS = ("dark", "light")  # the first is the one a theme starts with
COVER_COLORS = ("slight", "off", "more")  # the first is the one a profile starts with
NO_COVER_COLOR = ("wax",)  # themes in black and white: "off" until a level is chosen
THEMES_DIR = config.STATIC_DIR / "wax-design" / "themes"


def themes() -> tuple[str, ...]:
    return tuple(sorted(p.stem for p in THEMES_DIR.glob("*.css")))


def theme() -> str:
    """The theme of the request's profile."""
    who = profiles.current()
    if who != profiles.MAIN:
        own = profiles.setting("theme", who)
        own = RENAMED.get(own, own)
        if own in themes():
            return own
        with profiles.use(profiles.MAIN):
            return theme()
    s = renderers.load_settings()
    saved = s.get("theme")
    if saved in themes():
        return saved
    if saved in RENAMED:
        return set_theme(RENAMED[saved])  # the page shows the same look, or the one that took its place
    # Before themes were global, Blue glow was a look of the meters, chosen per device: a device that had it gives
    # it to the whole app, once
    meters = s.get("meters", {})
    if saved is None and isinstance(meters, dict) and "blue-glow" in themes():
        if any(isinstance(m, dict) and m.get("theme") == "blue" for m in meters.values()):
            return set_theme("blue-glow")
    return DEFAULT


def at_start() -> None:
    """Before the databases are opened: a new installation begins with FIRST; one that has data keeps the theme it shows,
    written down when it never chose one."""
    settings = renderers.SETTINGS_FILE
    if not settings.exists() and settings.with_name(f"{settings.name}.bak").exists():
        return  # lost, but for the copy beside it: a save now would take its place
    new = not any(f.exists() for f in (config.DATA_DIR / "user.db", config.DATA_DIR / "library.db", settings))
    if not new and renderers.load_settings().get("theme") is not None:
        return
    with profiles.use(profiles.MAIN):
        try:
            set_theme(FIRST if new else theme())
        except OSError as e:
            print(f"  the theme could not be written down: {e}", flush=True)


def set_theme(name: str) -> str:
    if name not in themes():
        raise ValueError(f"theme must be one of {', '.join(themes())}")
    profiles.keep("theme", name, profiles.current())
    return name


def meters() -> str:
    """The meters' look, for a theme that has two: kept whatever the theme, so it is there when the theme comes back."""
    saved = profiles.setting("meter_look", profiles.current()) or profiles.setting("meter_look", profiles.MAIN)
    return saved if saved in METER_LOOKS else METER_LOOKS[0]


def set_meters(look: str) -> str:
    if look not in METER_LOOKS:
        raise ValueError(f"meters must be one of {', '.join(METER_LOOKS)}")
    profiles.keep("meter_look", look, profiles.current())
    return look


def cover_colors() -> str:
    """How much of the cover's colour the player and the Now Playing screen take."""
    saved = profiles.setting("cover_colors", profiles.current()) or profiles.setting("cover_colors", profiles.MAIN)
    if saved in COVER_COLORS:
        return saved
    return "off" if theme() in NO_COVER_COLOR else COVER_COLORS[0]


def set_cover_colors(level: str) -> str:
    if level not in COVER_COLORS:
        raise ValueError(f"cover_colors must be one of {', '.join(sorted(COVER_COLORS))}")
    profiles.keep("cover_colors", level, profiles.current())
    return level


def choose(body: dict) -> dict:
    """POST /api/settings/theme: the theme, the meters' look, the cover's colours, or several; nothing is saved unless all are good."""
    if "meters" in body and str(body["meters"]) not in METER_LOOKS:
        raise ValueError(f"meters must be one of {', '.join(METER_LOOKS)}")
    if "cover_colors" in body and str(body["cover_colors"]) not in COVER_COLORS:
        raise ValueError(f"cover_colors must be one of {', '.join(sorted(COVER_COLORS))}")
    if ("theme" in body or not body.keys() & {"meters", "cover_colors"}) and str(body.get("theme", "")) not in themes():
        raise ValueError(f"theme must be one of {', '.join(themes())}")
    if "meters" in body:
        set_meters(str(body["meters"]))
    if "cover_colors" in body:
        set_cover_colors(str(body["cover_colors"]))
    if "theme" in body:
        set_theme(str(body["theme"]))
    return {"theme": theme(), "meters": meters(), "cover_colors": cover_colors()}
