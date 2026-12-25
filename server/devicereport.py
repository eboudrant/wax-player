"""
wax-player: a device test's report, for GitHub
The app has no GitHub login. The page opens a form there, filled in (tools/certified-repo/, the files of REPO), and the person sends it.
On GitHub, tools/device_reports.py checks it with the same `check`, and files it once the owner accepted it.

A report holds what FIELDS says and nothing else: the maker, the model, versions and how each step went. Never the device's name, an
address, a UDN, a serial number, nor anything of the library. The words in it come from a device or from anybody who edits the form: only
letters, digits and a few signs pass, so nothing in a report is a link, a mention or a command.
"""

from __future__ import annotations

import json
import re
import unicodedata
import urllib.parse

from server import devicetest

VERSION = 1
REPO = "eboudrant/wax-player-certified"
FORM = f"https://github.com/{REPO}/issues/new"
WORDS = re.compile(r"[\w .,+&'()/-]{0,60}")  # no : @ # < > ` [ ], so no address, mention, tag or code
FIELDS = ("report", "test", "app", "maker", "model", "number", "firmware", "verdict", "steps", "formats", "counts")
FORMATS = ("flac", "mp3", "wav", "aiff")
MAX_BYTES = 4000
SPLIT: set[str] = set()  # keys of names that several products share: their model number is part of the name

_PERSONAL = re.compile(
    r"(?i)uuid:\S*|\b[0-9a-f]{8}-[0-9a-f-]{20,}\b|\b(?:[0-9a-f]{2}[:-]){5}[0-9a-f]{2}\b|\brincon_\w+|\b[0-9a-f]{12,}\b|\b\d{1,3}(?:\.\d{1,3}){3}\b"
)


class ReportError(ValueError):
    pass


def words(value, device_name: str = "") -> str:
    """A name as it may go in a report: no address or id, not the device's own name in brackets ("Kodi (Living room)"), plain signs."""
    text = unicodedata.normalize("NFC", str(value or ""))
    text = _PERSONAL.sub("", text)
    if device_name:
        text = re.sub(rf"\s*(?:\(\s*{re.escape(device_name)}\s*\)|[-:]\s*{re.escape(device_name)}\s*$)", "", text)
    text = re.sub(r"[^\w .,+&'()/-]", " ", text)
    return re.sub(r"\(\s*\)", "", re.sub(r"\s+", " ", text)).strip(" -/,")[:60].strip()


def key(maker: str, model: str, number: str = "") -> str:
    """One model, one key: without case, accents, spaces or signs. Firmware is never part of it."""

    def plain(text: str) -> str:
        text = unicodedata.normalize("NFKD", text).casefold()
        return "-".join(re.findall(r"[^\W_]+", "".join(c for c in text if not unicodedata.combining(c))))

    k = f"{plain(maker)}/{plain(model)}"
    return f"{k}/{plain(number)}" if k in SPLIT and number else k


def make(tested: dict, firmware: str = "", device_name: str = "") -> dict:
    """The report of a test (devicetest.last). `firmware`: typed by the person when the device does not say it."""
    return check(
        {
            "report": VERSION,
            "test": tested.get("test"),
            "app": words(tested.get("app")),
            "maker": words(tested.get("maker"), device_name),
            "model": words(tested.get("model"), device_name),
            "number": words(tested.get("number")),
            "firmware": words(tested.get("firmware") or firmware),
            "verdict": tested.get("verdict"),
            "steps": tested.get("steps"),
            "formats": tested.get("formats"),
            "counts": tested.get("counts"),
        }
    )


def check(report) -> dict:
    """The report, if it is one: known fields and known values only. ReportError otherwise."""
    if not isinstance(report, dict) or set(report) != set(FIELDS):
        raise ReportError("not the fields of a report")
    if report["report"] != VERSION or type(report["test"]) is not int or not 1 <= report["test"] <= 99:
        raise ReportError("another version of the report")
    for name in ("app", "maker", "model", "number", "firmware"):
        if not isinstance(report[name], str) or not WORDS.fullmatch(report[name]) or report[name] != report[name].strip():
            raise ReportError(f"{name}: not plain words")
    if "/" in (key(report["maker"], report["model"])[:1], key(report["maker"], report["model"])[-1:]):
        raise ReportError("no maker or no model")
    steps, formats = report["steps"], report["formats"]
    if not isinstance(steps, dict) or set(steps) != set(devicetest.STEPS) or any(v not in devicetest.VALUES for v in steps.values()):
        raise ReportError("not the steps of the test")
    if not isinstance(formats, list) or any(f not in FORMATS for f in formats) or len(set(formats)) != len(formats):
        raise ReportError("not a list of formats")
    if report["counts"] not in ("seconds", "fractions"):
        raise ReportError("counts: not a known value")
    if report["verdict"] != devicetest.verdict(steps, {"formats": formats}):
        raise ReportError("the verdict does not follow from the steps")
    return {name: report[name] for name in FIELDS}


def text(report: dict) -> str:
    """As sent: one line for each field and for each step, so a person can read it."""

    def lines(values: dict, indent: str) -> str:
        return ",\n".join(f"{indent}{json.dumps(k)}: {of(v, indent)}" for k, v in values.items())

    def of(value, indent: str) -> str:
        return f"{{\n{lines(value, indent + '  ')}\n{indent}}}" if isinstance(value, dict) else json.dumps(value, ensure_ascii=False)

    return of({k: report[k] for k in FIELDS}, "")


def title(report: dict) -> str:
    return f"Device report: {report['maker']} {report['model']}"


def link(report: dict) -> str:
    """GitHub's form, filled in. It says "414" to a link that is too long, without a number: this one is under 2 KB."""
    q = {"template": "device-report.yml", "title": title(report), "report": text(report)}
    return f"{FORM}?{urllib.parse.urlencode(q)}"


def read(body: str) -> dict:
    """The report in an issue made with the form. ReportError when there is none."""
    m = re.search(r"^### Report\s+```(?:json)?\s*\n(.*?)\n```", (body or "").replace("\r\n", "\n"), re.DOTALL | re.MULTILINE)
    if not m or len(m[1].encode()) > MAX_BYTES:
        raise ReportError("no report in it")
    try:
        found = json.loads(m[1])
    except (ValueError, RecursionError):
        raise ReportError("the report is not JSON") from None
    return check(found)


def for_page(udn: str, firmware: str = "") -> dict:
    """What the page shows before anything is sent."""
    from server import renderers

    tested = devicetest.last(udn)
    if not tested:
        raise ReportError("test the device first")
    dev = renderers.get(udn)
    name = dev.name if dev else ""
    report = make(tested, firmware, name)
    return {
        "text": text(report),
        "url": link(report),
        "ask_firmware": not tested.get("firmware"),
        "firmware": report["firmware"],
        "volume_off": report["steps"]["volume"] == "off",
        # a maker's default name is often the model itself, so it stays; the person decides
        "name_in_model": bool(len(name) >= 4 and name.casefold() in report["model"].casefold()),
    }
