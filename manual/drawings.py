"""The guide's drawings: lines only, black on white, in SVG. A window has the places of the web app's screenshots, 1280 x 800."""

import math
import re
from pathlib import Path

PEN = 'stroke="#000" fill="none" stroke-linecap="round" stroke-linejoin="round"'


def svg(box: str, body: str, title: str) -> str:
    return f'<svg viewBox="{box}" role="img" aria-label="{title}">{body}</svg>'


def text(x, y, words, size, bold=False, anchor="start", fill="#000") -> str:
    return f'<text x="{x:.1f}" y="{y:.1f}" font-size="{size:.1f}" font-weight="{700 if bold else 400}" text-anchor="{anchor}" fill="{fill}">{words}</text>'


def mark(x, y, sign) -> str:
    """A number or a letter in a circle."""
    circle = f'<circle cx="{x:.1f}" cy="{y:.1f}" r="11" fill="#fff" stroke="#000" stroke-width="1.3"/>'
    return circle + text(x, y + 4.4, sign, 12.5, True, "middle")


def lead(x1, y1, x2, y2) -> str:
    return f'<path d="M{x1:.1f} {y1:.1f}L{x2:.1f} {y2:.1f}" {PEN} stroke-width=".9"/><circle cx="{x2:.1f}" cy="{y2:.1f}" r="2"/>'


def arrow(x1, y1, x2, y2, both=False) -> str:
    """With a white edge, so that it is seen on other lines."""
    turn = math.degrees(math.atan2(y2 - y1, x2 - x1))
    line = "".join(f'<path d="M{x1:.1f} {y1:.1f}L{x2:.1f} {y2:.1f}" stroke="{ink}" stroke-width="{wide}"/>' for ink, wide in (("#fff", 9), ("#000", 3)))
    heads = [(x2, y2, turn)] + ([(x1, y1, turn + 180)] if both else [])
    return line + "".join(
        f'<path transform="translate({x:.1f} {y:.1f}) rotate({at:.1f})" d="M9 0L-3-6.5V6.5Z" stroke="#fff" stroke-width="1.5" paint-order="stroke"/>'
        for x, y, at in heads
    )


def speaker(x, y, w, h, pen=1.2) -> str:
    middle = x + w / 2
    rings = ((0.25, 0.14, pen), (0.65, 0.31, pen), (0.65, 0.24, pen * 0.6))
    return (
        f'<rect x="{x:.1f}" y="{y:.1f}" width="{w:.1f}" height="{h:.1f}" rx="{w * 0.06:.1f}" fill="#fff" stroke="#000" stroke-width="{pen}"/>'
        + "".join(f'<circle cx="{middle:.1f}" cy="{y + h * a:.1f}" r="{w * b:.1f}" {PEN} stroke-width="{c}"/>' for a, b, c in rings)
        + "".join(f'<circle cx="{middle:.1f}" cy="{y + h * a:.1f}" r="{w * b:.1f}"/>' for a, b in ((0.25, 0.04), (0.65, 0.09)))
    )


def cover(x, y, s, pen=1.0) -> str:
    """The place of a cover: an empty square with its diagonals, no artwork."""
    out = f'<rect x="{x:.1f}" y="{y:.1f}" width="{s:.1f}" height="{s:.1f}" fill="#fff" stroke="#000" stroke-width="{1.2 * pen}"/>'
    return out + f'<path d="M{x:.1f} {y:.1f}l{s:.1f} {s:.1f}M{x + s:.1f} {y:.1f}l{-s:.1f} {s:.1f}" {PEN} stroke-width="{0.5 * pen}"/>'


def wave(x, y, w, h, played=0.38, bars=56) -> str:
    out = ""
    for i in range(bars):
        t = i / (bars - 1)
        up = h * (0.35 + 0.65 * abs(math.sin(t * 5.2 + 0.6))) * (1 - 0.75 * t**7) * (0.55 + 0.45 * min(1, t * 9))
        out += f'<path d="M{x + w * t:.1f} {y - up:.1f}V{y + up * 0.4:.1f}" stroke="#000" stroke-width="{w / bars * (0.62 if t < played else 0.22):.2f}"/>'
    return out


class Window:
    """A browser's window, `w` wide. What is drawn in it says its places as in the screenshots."""

    def __init__(self, x, y, w, wide=1280, tall=800, frame=True):
        self.x, self.y, self.k = x, y, w / wide
        self.w, self.h = w, tall * self.k
        self.out = ""
        if frame:
            self.out = (
                f'<rect x="{x - 4}" y="{y - 14}" width="{w + 8}" height="{self.h + 18:.1f}" rx="5" fill="#fff" stroke="#000" stroke-width="1.8"/>'
                f'<path d="M{x - 4} {y}H{x + w + 4}" stroke="#000" stroke-width=".8"/>'
                + "".join(f'<circle cx="{x + 4 + i * 8}" cy="{y - 7}" r="2.2" {PEN} stroke-width=".8"/>' for i in range(3))
                + f'<rect x="{x + 32}" y="{y - 11}" width="{w * 0.55:.1f}" height="8" rx="4" {PEN} stroke-width=".7"/>'
            )

    def at(self, a, b) -> tuple[float, float]:
        return self.x + a * self.k, self.y + b * self.k

    def add(self, *parts) -> "Window":
        self.out += "".join(parts)
        return self

    def own(self, a, b, shapes: str, size=1.0) -> "Window":
        x, y = self.at(a, b)
        return self.add(f'<g transform="translate({x:.1f} {y:.1f}) scale({self.k * size:.4f})">{shapes}</g>')

    def say(self, a, b, words, size, bold=False, anchor="start", fill="#000") -> "Window":
        return self.add(text(*self.at(a, b), words, size * self.k, bold, anchor, fill))

    def box(self, a, b, w, h, round_=0, fill="none", pen=2.0) -> "Window":
        return self.own(a, b, f'<rect width="{w}" height="{h}" rx="{round_}" fill="{fill}" stroke="#000" stroke-width="{pen}"/>')

    def line(self, a, b, c, d, pen=1.6) -> "Window":
        (x1, y1), (x2, y2) = self.at(a, b), self.at(c, d)
        return self.add(f'<path d="M{x1:.1f} {y1:.1f}L{x2:.1f} {y2:.1f}" stroke="#000" stroke-width="{max(0.5, pen * self.k):.2f}"/>')

    def art(self, a, b, s) -> "Window":
        return self.add(cover(*self.at(a, b), s * self.k, 0.8))

    def spot(self, a, b, size=1.0) -> "Window":
        x, y = self.at(a, b)
        return self.add(speaker(x, y, 15 * self.k * size, 20 * self.k * size, max(0.5, 2 * self.k)))

    def heart(self, a, b, size=0.5) -> "Window":
        return self.own(
            a, b, f'<path transform="scale({size})" d="M0 20C-10 11-21 3-21-7-21-20-5-21 0-10 5-21 21-20 21-7 21 3 10 11 0 20Z" {PEN} stroke-width="4"/>'
        )

    def play(self, a, b, r, pause=False) -> "Window":
        sign = f'M{-r * 0.2}-{r * 0.32}V{r * 0.32}M{r * 0.2}-{r * 0.32}V{r * 0.32}" stroke="#fff" stroke-width="{r * 0.2}'
        if not pause:
            sign = f'M{-r * 0.24}-{r * 0.34}V{r * 0.34}L{r * 0.38} 0Z" fill="#fff'
        return self.own(a, b, f'<circle r="{r}"/><path d="{sign}"/>')


SKIP = '<path transform="scale({} 1)" d="M-13-14V14L10 0Z"/><path transform="scale({} 1)" d="M13-14V14" stroke="#000" stroke-width="4"/>'
SHUFFLE = f'<path d="M-15-9h5C0-9 0 9 10 9h5M-15 9h5C0 9 0-9 10-9h5M11-13l5 4-5 4M11 5l5 4-5 4" {PEN} stroke-width="3"/>'
REPEAT = f'<path d="M-15 1v-3q0-7 7-7h19M15-1v3q0 7-7 7h-19M7-14l5 5-5 5M-7 4l-5 5 5 5" {PEN} stroke-width="3"/>'
LIST = f'<path d="M0 0h17M0 10h17M0 20h10M22 22V0l8-2v6l-8 2" {PEN} stroke-width="3"/><circle cx="18" cy="23" r="5"/>'
FULL = f'<path d="M-9-4V-9H-4M4-9H9V-4M9 4V9H4M-4 9H-9V4" {PEN} stroke-width="2.4"/>'
HAT = f'<path d="M-10-1H10M-6-1L-4-9H4L6-1" {PEN} stroke-width="2.4"/><circle cx="-5" cy="6" r="3.4" {PEN} stroke-width="2.2"/><circle cx="5" cy="6" r="3.4" {PEN} stroke-width="2.2"/>'  # noqa: E501
DOTS = '<circle cx="-7" r="2.2"/><circle r="2.2"/><circle cx="7" r="2.2"/>'
METER = f'<rect x="-9" y="-7" width="18" height="14" rx="3" {PEN} stroke-width="2.2"/><path d="M0 4L5-3" stroke="#000" stroke-width="2.2"/>'
LOUD = '<path d="M-8-4h4l6-5v18l-6-5h-4z"/>'


def top(s: Window) -> Window:
    s.own(64, 28, '<g transform="scale(.034) translate(-512 -512)"><circle cx="512" cy="512" r="500"/></g>').say(90, 36, "Wax Player", 24, True)
    for a, words in ((724, "Library"), (791, "Stats"), (853, "Settings")):
        s.say(a, 33, words, 15, a == 724, "middle")
    s.own(928, 28, FULL).own(973, 28, HAT).spot(1006, 18).say(1026, 33, "Living Room", 14, True).own(1212, 28, DOTS)
    return s.line(0, 56, 1280, 56)


def bar(s: Window) -> Window:
    """What plays, at the bottom."""
    s.box(0, 736, 1280, 64, fill="#fff").art(16, 744, 48).heart(89, 767, 0.42).say(114, 764, "The Long Way Round", 14, True).say(
        114, 782, "The Quiet Harbour", 12
    )
    s.add(wave(*s.at(368, 768), 400 * s.k, 36 * s.k, 0.38, 60))
    s.own(836, 768, SHUFFLE, 0.6).own(880, 768, SKIP.format(-0.6, -0.6), 0.75).play(926, 768, 22, pause=True).own(972, 768, SKIP.format(0.6, 0.6), 0.75)
    s.own(1016, 768, REPEAT, 0.6).own(1060, 768, '<path d="M2-2L9-9M4-9H9V-4M-2 2L-9 9M-4 9H-9V4" fill="none" stroke="#000" stroke-width="2.4"/>').own(
        1093, 760, LIST, 0.66
    )
    return s.own(1146, 768, LOUD, 0.8).line(1160, 768, 1262, 768, 3).line(1160, 768, 1225, 768, 9)


def library(x, y, w) -> Window:
    s = top(Window(x, y, w))
    for a, words in ((56, "Albums"), (121, "Playlists"), (192, "Artists"), (254, "Genres"), (317, "Labels"), (377, "Tags"), (427, "Folders"), (491, "Tracks")):
        s.say(a, 119, words, 13.5, a == 56)
    s.line(56, 129, 101, 129, 5).say(56, 163, "Search tracks, albums, artists, folders...", 15).line(56, 177, 1026, 177)
    s.own(1046, 158, f'<path d="M-6-7H6M-6 0H2M-6 7H-2" {PEN} stroke-width="2.4"/>').say(1070, 163, "Recent", 13, True).own(1166, 158, SHUFFLE, 0.55)
    s.own(1208, 158, f'<path d="M-8-8H8V8H-8ZM-8-3H8M-8 3H8M-3-8V8M3-8V8" {PEN} stroke-width="1.8"/>')
    s.box(56, 191, 74, 27, 13).say(93, 209, "Liked", 12.5, anchor="middle").box(137, 191, 84, 27, 13).say(179, 209, "late night", 12.5, anchor="middle")
    s.box(228, 191, 100, 27, 13).say(278, 209, "own on vinyl", 12.5, anchor="middle")
    names = (
        ("Paper Lanterns", "The Quiet Harbour"),
        ("Night Ferry", "Mara Lindqvist"),
        ("Marzipan Weather", "The Ottoline Ferns"),
        ("Copper Skies", "Otto Brandt Trio"),
        ("Low Tide Radio", "Sunday Circuits"),
    )
    for i, (title, artist) in enumerate(names):
        a = 56 + i * 238
        s.art(a, 258, 214).say(a, 498, title, 15, True).say(a, 519, artist, 12.5).own(
            a + 190, 448, '<circle r="15" fill="#fff" stroke="#000" stroke-width="2"/><path d="M-4-6V6L7 0Z"/>'
        )
        s.add(
            f'<svg x="{s.at(a, 0)[0]:.1f}" y="{s.at(0, 592)[1]:.1f}" width="{214 * s.k:.1f}" height="{143 * s.k:.1f}" overflow="hidden">{cover(0, 0, 214 * s.k, 0.8)}</svg>'  # noqa: E501
        )
    return bar(s)


def dial(s: Window, a, b, w) -> None:
    h = w * 0.64
    s.box(a, b, w, h, 6)
    marks = "".join(
        f'<path transform="rotate({-50 + i * 12.5} {w / 2} {h * 1.05})" d="M{w / 2} {h * 0.22}v{9 if i % 2 == 0 else 5}" stroke="#000" stroke-width="2"/>'
        for i in range(9)
    )
    s.own(
        a,
        b,
        f'<path d="M{w * 0.17} {h * 0.53}Q{w / 2} {h * 0.02} {w * 0.83} {h * 0.53}" {PEN} stroke-width="2.4"/>{marks}<path d="M{w / 2} {h * 0.97}L{w * 0.44} {h * 0.24}" stroke="#000" stroke-width="3"/>',  # noqa: E501
    )
    s.say(a + w / 2, b + h * 0.72, "VU", 22, True, "middle")


def playing(x, y, w, frame=True) -> Window:
    s = Window(x, y, w, frame=frame)
    s.own(40, 36, f'<path d="M-9-4L0 5 9-4" {PEN} stroke-width="3"/>').own(
        92, 36, f'<circle r="10" {PEN} stroke-width="2.4"/><path d="M0-1V5M0-5V-4" {PEN} stroke-width="2.6"/>'
    )
    s.spot(588, 26).say(610, 41, "Living Room", 14, True).own(860, 36, LOUD).line(884, 36, 996, 36, 3).line(884, 36, 954, 36, 9).say(
        1030, 42, "32", 16, True, "middle"
    )
    s.own(1082, 36, METER).own(1134, 36, FULL).own(1178, 27, LIST, 0.72).own(1238, 36, DOTS)
    s.art(58, 130, 454).say(570, 168, "The Long Way Round", 44, True).say(570, 208, "The Quiet Harbour", 24).say(570, 240, "Paper Lanterns", 17)
    dial(s, 574, 270, 312)
    dial(s, 904, 270, 312)
    s.heart(586, 540, 0.66).own(674, 541, SHUFFLE, 0.85).own(774, 541, SKIP.format(-1, -1), 0.9).play(896, 541, 43, pause=True).own(
        1018, 541, SKIP.format(1, 1), 0.9
    ).own(1118, 541, REPEAT, 0.85)
    return s.add(wave(*s.at(58, 682), 1164 * s.k, 84 * s.k, 0.38, 110)).say(58, 740, "1:23", 15).say(1222, 740, "3:41", 15, anchor="end")


def points(draw: Window, marks, box, title) -> str:
    """Numbers around a window, each with a line to its place: (number, where it stands, its place in the window)."""
    lines = circles = ""
    for sign, (x, y), place in marks:
        a, b = draw.at(*place)
        far = math.hypot(a - x, b - y)
        lines += lead(x + (a - x) * 11 / far, y + (b - y) * 11 / far, a, b)
        circles += mark(x, y, sign)
    return svg(box, draw.out + lines + circles, title)


def shelves() -> str:
    marks = [
        (1, (226, 12), (790, 20)), (2, (254, 12), (928, 16)), (3, (282, 12), (973, 14)), (4, (314, 12), (1050, 18)), (5, (360, 12), (1212, 20)), (6, (14, 74), (52, 114)),  # noqa: E501
        (7, (14, 100), (52, 158)), (8, (398, 92), (1222, 158)), (9, (14, 126), (52, 205)), (10, (14, 168), (52, 360)), (11, (70, 286), (170, 788)), (12, (150, 286), (480, 788)),  # noqa: E501
        (13, (254, 286), (926, 794)), (14, (302, 286), (1080, 786)), (15, (354, 286), (1215, 780)),
    ]  # fmt: skip
    return points(library(36, 44, 340), marks, "0 0 412 300", "The library in a browser, with a number at each control")


def screen() -> str:
    marks = [
        (1, (46, 12), (40, 26)), (2, (74, 12), (92, 24)), (3, (206, 12), (640, 26)), (4, (276, 12), (940, 26)), (5, (318, 12), (1082, 26)), (6, (342, 12), (1134, 24)),  # noqa: E501
        (7, (366, 12), (1186, 24)), (8, (390, 12), (1242, 30)), (9, (14, 130), (62, 340)), (10, (398, 92), (1060, 158)), (11, (398, 140), (1216, 370)), (12, (398, 188), (1140, 541)),  # noqa: E501
        (13, (206, 286), (640, 724)),
    ]  # fmt: skip
    return points(playing(36, 44, 340), marks, "0 0 412 300", "Now Playing in a browser, with a number at each control")


def machine(x, y) -> str:
    """A NAS."""
    out = f'<rect x="{x}" y="{y}" width="74" height="62" rx="5" fill="#fff" stroke="#000" stroke-width="1.8"/>'
    out += "".join(
        f'<rect x="{x + 8 + i * 15}" y="{y + 9}" width="12" height="38" rx="1.5" {PEN} stroke-width="1.1"/><path d="M{x + 14 + i * 15} {y + 14}v8" stroke="#000"/>'  # noqa: E501
        for i in range(4)
    )
    return out + "".join(f'<circle cx="{x + 12 + i * 6}" cy="{y + 55}" r="1.6"/>' for i in range(3))


def laptop(x, y, inside="") -> str:
    return f'<rect x="{x}" y="{y}" width="86" height="54" rx="4" fill="#fff" stroke="#000" stroke-width="1.8"/><path d="M{x - 8} {y + 62}H{x + 94}L{x + 88} {y + 54}H{x - 2}Z" fill="#fff" stroke="#000" stroke-width="1.6"/>{inside}'  # noqa: E501


def handset(x, y, w=30) -> str:
    return f'<rect x="{x}" y="{y}" width="{w}" height="{w * 1.9:.0f}" rx="5" fill="#fff" stroke="#000" stroke-width="1.8"/><path d="M{x + w * 0.35:.1f} {y + w * 1.72:.1f}h{w * 0.3:.1f}" stroke="#000" stroke-width="1.6"/>'  # noqa: E501


def hifi(x, y) -> str:
    out = (
        speaker(x, y, 30, 62, 1.5)
        + speaker(x + 104, y, 30, 62, 1.5)
        + f'<rect x="{x + 36}" y="{y + 36}" width="62" height="26" rx="2" fill="#fff" stroke="#000" stroke-width="1.6"/>'
    )
    return out + f'<circle cx="{x + 84}" cy="{y + 49}" r="7" {PEN} stroke-width="1.3"/><rect x="{x + 42}" y="{y + 43}" width="28" height="11"/>'


def small(k, x, y, window: Window) -> str:
    return f'<svg x="{x}" y="{y}" width="{1280 * k:.1f}" height="{800 * k:.1f}" overflow="hidden">{window.out}</svg>'


def network() -> str:
    out = machine(22, 30) + text(59, 108, "Server", 9.5, True, "middle") + text(59, 120, "your music files", 8.5, anchor="middle")
    out += hifi(246, 30) + text(313, 108, "Network player", 9.5, True, "middle") + arrow(112, 60, 232, 60) + text(172, 50, "music, 8780", 9, anchor="middle")
    out += (
        laptop(70, 152, small(0.0609, 74, 156, playing(0, 0, 78, False)))
        + handset(184, 152, 32)
        + text(113, 232, "Browser", 9.5, True, "middle")
        + text(200, 232, "Phone", 9.5, True, "middle")
    )
    out += (
        arrow(122, 146, 100, 100, True)
        + arrow(194, 146, 116, 86, True)
        + text(170, 112, "8780", 9, True, "middle")
        + text(236, 180, "The browser is the remote control.", 9)
        + text(236, 193, "It can play the music itself, too.", 9)
    )
    return svg("10 20 392 222", out, "The server sends the music to the network player; a browser controls it")


def doors() -> str:
    out = '<path d="M150 12H396V126H150Z" fill="none" stroke="#000" stroke-width="1.4" stroke-dasharray="5 3"/>' + text(160, 26, "Your home", 9.5, True)
    out += machine(270, 42) + text(307, 118, "Server", 9.5, True, "middle") + handset(20, 40, 30) + text(35, 110, "Away", 9.5, True, "middle")
    out += (
        '<rect x="168" y="46" width="52" height="36" rx="3" fill="#fff" stroke="#000" stroke-width="1.6"/>'
        + text(194, 62, "Proxy or", 8, anchor="middle")
        + text(194, 73, "tunnel", 8, anchor="middle")
    )
    out += arrow(58, 64, 160, 64) + text(104, 54, "https", 9, True, "middle") + arrow(224, 64, 264, 64) + text(244, 54, "8782", 9, True, "middle")
    out += f'<path d="M58 92H112" stroke="#000" stroke-width="3"/><path d="M118 84L134 100M134 84L118 100" {PEN} stroke-width="3"/>' + text(
        84, 86, "8780", 9, True, "middle"
    )
    return svg("8 4 396 128", out, "From outside, the way leads through a proxy to port 8782 and never to port 8780")


# One gesture each, 120 x 76: what is touched, a hand, and where it goes.


def logo() -> str:
    """The logo as its artist drew it, from static/icon.svg, without the white behind it. Once in the guide, as its clip has a name."""
    drawn = (Path(__file__).resolve().parent.parent / "static" / "icon.svg").read_text(encoding="utf-8")
    inner = re.search(r'<svg x="[^>]*>(.*?)</svg>', drawn, flags=re.S)[1].replace("\n", "")
    return f'<svg class="logo" viewBox="0 0 1024 1024" aria-hidden="true">{inner}</svg>'


DRAWINGS = {
    "network": network,
    "library": shelves,
    "playing": screen,
    "doors": doors,
}

# One for the page that begins a chapter
