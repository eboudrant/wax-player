"""
wax-player: Google Drive as a backup destination (server/backup.py makes the zip, this module sends it).

Connecting: the owner creates a Google API client of type "TVs and Limited Input devices" (a public project cannot
ship one) and pastes its id and secret in Settings > Backup; then the OAuth device flow: wax-player shows a code, the
owner enters it at google.com/device on any phone or computer, wax-player polls for the tokens. The NAS needs no browser.

Scope: drive.file only (and openid email, to show the account): wax-player sees the files it created, nothing else of
the Drive. Backups go to a "wax-player backups" folder it creates.

The client secret and tokens are kept in data/google-drive.json (mode 0600), never sent to the page, and never in a
backup (a restored backup must not bring back another account's tokens). Standard library only (urllib).
"""

from __future__ import annotations

import base64
import json
import os
import threading
import time
import urllib.error
import urllib.parse
import urllib.request
from pathlib import Path

from server import config, fetching

# the Google endpoints, moved to a fake server in tests
OAUTH = "https://oauth2.googleapis.com"
DRIVE = "https://www.googleapis.com/drive/v3"
UPLOAD = "https://www.googleapis.com/upload/drive/v3"
SCOPE = "https://www.googleapis.com/auth/drive.file openid email"
FOLDER_NAME = "wax-player backups"
FOLDER_MIME = "application/vnd.google-apps.folder"
DEVICE_GRANT = "urn:ietf:params:oauth:grant-type:device_code"

UNREADABLE = (
    "the connection to Google Drive cannot be read (google-drive.json in the data folder), and nothing was changed: try again. "
    "If it stays so, remove that file and connect again"
)

_lock = threading.Lock()
_pending: dict = {}  # the device flow in progress: user_code, verification_url, expires, error
_poll_thread: threading.Thread | None = None


class DriveError(Exception):
    def __init__(self, message: str, status: int = 502):
        super().__init__(message)
        self.status = status


# ── stored credentials ───────────────────────────────────


def _file() -> Path:
    return config.DATA_DIR / "google-drive.json"


def _load(to_change: bool = False) -> dict:
    """{} when there is none, or to show something, when it cannot be read. `to_change`: what cannot be read is not taken for empty, or it would
    be written over, and the connection with it."""
    try:
        d = json.loads(_file().read_text())
        if not isinstance(d, dict):
            raise ValueError("no object")
        return d
    except FileNotFoundError:
        return {}
    except (OSError, ValueError):
        if to_change:
            raise DriveError(UNREADABLE, 503) from None
        return {}


def _save(d: dict) -> None:
    f = _file()
    tmp = f.with_suffix(".tmp")
    fd = os.open(tmp, os.O_WRONLY | os.O_CREAT | os.O_TRUNC, 0o600)
    with os.fdopen(fd, "w") as out:
        json.dump(d, out, indent=2)
        out.flush()
        os.fsync(out.fileno())
    os.replace(tmp, f)


def set_client(client_id: str, client_secret: str) -> None:
    client_id, client_secret = client_id.strip(), client_secret.strip()
    if not client_id.endswith(".apps.googleusercontent.com") or not client_secret:
        raise ValueError("paste the client ID (it ends with .apps.googleusercontent.com) and its secret")
    with _lock:
        d = _load(to_change=True)
        if d.get("client_id") != client_id:  # another client: its tokens are not ours
            d = {}
            _pending.clear()  # nor is the code that Google gave it
        d.update(client_id=client_id, client_secret=client_secret)
        _save(d)


def state(at_home: bool = True) -> dict:
    """What the page may see: never a secret or a token. The account and the code to type only at home."""
    d = _load()
    if not at_home:
        return {"configured": bool(d.get("client_id") and d.get("client_secret")), "client_id": "", "connected": connected(), "account": "", "pending": None}
    p = dict(_pending)
    if p and p.get("expires", 0) < time.time() and not p.get("error"):
        p = {"error": "the code expired: connect again"}
    return {
        "configured": bool(d.get("client_id") and d.get("client_secret")),
        "client_id": d.get("client_id", ""),
        "connected": bool(d.get("refresh_token")),
        "account": d.get("email", ""),
        "pending": {k: p[k] for k in ("user_code", "verification_url", "expires", "error") if k in p} if p else None,
    }


def connected() -> bool:
    return bool(_load().get("refresh_token"))


# ── HTTP ─────────────────────────────────────────────────


def _request(method: str, url: str, data: bytes | None = None, headers: dict | None = None, timeout: float = 60, **into) -> tuple[int, bytes, dict]:
    """`into`: most and to, as in fetching.ask."""
    req = urllib.request.Request(url, data=data, method=method, headers={"User-Agent": f"wax-player/{config.VERSION}", **(headers or {})})
    try:
        status, h, body = fetching.ask(req, timeout=timeout, follow=False, **into)  # what opens the Drive goes to Google only
        return status, body, dict(h)
    except urllib.error.HTTPError as e:
        return e.code, e.body, dict(e.headers or {})
    except fetching.TooLong:
        raise DriveError("Google Drive sent more than it should") from None
    except (OSError, ValueError) as e:  # not reached, or cut part way
        raise DriveError(f"Google Drive could not be reached: {getattr(e, 'reason', e)}") from e


def _form(url: str, fields: dict, wait: float = 60) -> tuple[int, dict]:
    status, body, _ = _request("POST", url, urllib.parse.urlencode(fields).encode(), {"Content-Type": "application/x-www-form-urlencoded"}, wait)
    try:
        return status, json.loads(body or b"{}")
    except ValueError:
        return status, {}


def _email(id_token: str) -> str:
    """The account's address from the id_token's payload (received straight from Google over TLS: shown, not trusted)."""
    try:
        part = id_token.split(".")[1]
        return str(json.loads(base64.urlsafe_b64decode(part + "=" * (-len(part) % 4))).get("email", ""))
    except (IndexError, ValueError):
        return ""


# ── the device flow ──────────────────────────────────────


def start_connect() -> dict:
    """Ask Google for a code to show; a thread polls for the tokens until it is entered, refused or expired."""
    global _poll_thread
    d = _load(to_change=True)
    if not d.get("client_id"):
        raise DriveError("add the Google API client first", 409)
    status, r = _form(f"{OAUTH}/device/code", {"client_id": d["client_id"], "scope": SCOPE})
    if status != 200 or "device_code" not in r:
        raise DriveError(f"Google refused: {r.get('error_description') or r.get('error') or status}", 502)
    with _lock:
        if _load(to_change=True).get("client_id") != d["client_id"]:
            raise DriveError("the Google API client was changed meanwhile: connect again", 409)
        _pending.clear()
        _pending.update(
            user_code=r["user_code"],
            verification_url=r.get("verification_url") or r.get("verification_uri") or "https://www.google.com/device",
            expires=time.time() + int(r.get("expires_in", 1800)),
            device_code=r["device_code"],
            interval=max(1, int(r.get("interval", 5))),
        )
    _poll_thread = threading.Thread(target=_poll, args=(r["device_code"],), name="gdrive-connect", daemon=True)  # one for each code: it ends with it
    _poll_thread.start()
    return state()


def _poll(code: str) -> None:
    while True:
        with _lock:
            p = dict(_pending)
            if p.get("device_code") != code or p.get("error"):
                return  # a new code was asked for meanwhile, or none is wanted any more
            if time.time() > p["expires"]:
                _pending.update(error="the code expired: connect again")
                return
        time.sleep(p["interval"])
        with _lock:
            if _pending.get("device_code") != code:
                return
        try:
            done = poll_once()
        except DriveError:
            continue  # not reached this time: the code is good until it expires
        except OSError as e:
            with _lock:
                if _pending.get("device_code") == code:
                    _pending.update(error=f"the sign-in could not be saved: {e}")
            return
        if done:
            return


def poll_once() -> bool:
    """One token request of the device flow; True once connected (or given up: see state()['pending']['error'])."""
    global changes
    d = _load(to_change=True)  # before Google is asked: its one answer must find its place
    with _lock:
        p = dict(_pending)
    if not p.get("device_code"):
        return True
    status, r = _form(
        f"{OAUTH}/token",
        {"client_id": d.get("client_id", ""), "client_secret": d.get("client_secret", ""), "device_code": p["device_code"], "grant_type": DEVICE_GRANT},
    )
    with _lock:
        wanted = _pending.get("device_code") == p["device_code"]  # not disconnected, no other client and no newer code while Google answered
        if wanted and status == 200 and r.get("refresh_token"):
            try:
                d = _load(to_change=True)  # the same client may have been given a new secret meanwhile
            except DriveError:
                pass  # as it was read above: Google gives this answer once
            d.update(
                refresh_token=r["refresh_token"],
                access_token=r.get("access_token", ""),
                expires=time.time() + int(r.get("expires_in", 3600)) - 60,
                email=_email(r.get("id_token", "")),
                folder_id="",
            )
            _save(d)
            _pending.clear()
            changes += 1
            return True
        err = r.get("error", "")
        if wanted and err == "authorization_pending":
            return False
        if wanted and err == "slow_down":
            _pending["interval"] = p["interval"] + 5
            return False
        if wanted:
            _pending.update(
                error={"access_denied": "access was refused on the Google page", "expired_token": "the code expired: connect again"}.get(
                    err, f"Google: {err or status}"
                )
            )
            return True
    _revoke(r.get("refresh_token"))
    return True


changes = 0  # how often it was connected or disconnected: what was asked before is of another connection


def disconnect() -> None:
    """Forget the tokens (and tell Google to revoke them; the backups stay on the Drive)."""
    global changes
    with _lock:
        d = _load(to_change=True)
        token = d.get("refresh_token")
        for k in ("refresh_token", "access_token", "expires", "email", "folder_id"):
            d.pop(k, None)
        _save(d)
        _pending.clear()
        changes += 1
    _revoke(token)


def _revoke(token: str | None) -> None:
    """(no lock held) Google is told that it is not wanted any more."""
    if token:
        try:
            _form(f"{OAUTH}/revoke", {"token": token})
        except DriveError:
            pass  # forgotten here anyway


# ── the Drive API ────────────────────────────────────────


def _token(wait: float = 60) -> str:
    with _lock:
        d = _load(to_change=True)
        if not d.get("refresh_token"):
            raise DriveError("Google Drive is not connected", 409)
        if d.get("access_token") and d.get("expires", 0) > time.time():
            return d["access_token"]
        status, r = _form(
            f"{OAUTH}/token",
            {"client_id": d["client_id"], "client_secret": d["client_secret"], "refresh_token": d["refresh_token"], "grant_type": "refresh_token"},
            wait,
        )
        if status != 200 or not r.get("access_token"):
            if r.get("error") == "invalid_grant":  # revoked on the account's side, or a test app's token past 7 days
                raise DriveError("Google Drive access was revoked or has expired: connect again", 401)
            raise DriveError(f"Google Drive: {r.get('error_description') or r.get('error') or status}")
        d.update(access_token=r["access_token"], expires=time.time() + int(r.get("expires_in", 3600)) - 60)
        _save(d)
        return d["access_token"]


def _api(method: str, url: str, data: bytes | None = None, headers: dict | None = None, ok=(200,), wait: float = 300, **into) -> tuple[bytes, dict]:
    status, body, h = _request(method, url, data, {"Authorization": f"Bearer {_token(min(wait, 60))}", **(headers or {})}, timeout=wait, **into)
    if status not in ok:
        try:
            msg = json.loads(body).get("error", {}).get("message", "")
        except (ValueError, AttributeError):
            msg = ""
        raise DriveError(f"Google Drive: {msg or f'error {status}'}")
    return body, h


def _folder(check: bool = False, wait: float = 300) -> str:
    """The id of the "wax-player backups" folder, made the first time (drive.file: only a folder wax-player made is found).
    check: the one known is still there and not in the Drive's trash, where what goes in is deleted with it."""
    fid = _load().get("folder_id")
    if fid and check:
        seen = json.loads(_api("GET", f"{DRIVE}/files/{urllib.parse.quote(fid)}?fields=id,trashed", ok=(200, 404))[0] or b"{}")
        if not seen.get("id") or seen.get("trashed"):
            fid = ""
    if fid:
        return fid
    q = urllib.parse.urlencode({"q": f"name = '{FOLDER_NAME}' and mimeType = '{FOLDER_MIME}' and trashed = false", "fields": "files(id)"})
    found = json.loads(_api("GET", f"{DRIVE}/files?{q}", wait=wait)[0]).get("files", [])
    if found:
        fid = found[0]["id"]
    else:
        body = json.dumps({"name": FOLDER_NAME, "mimeType": FOLDER_MIME}).encode()
        fid = json.loads(_api("POST", f"{DRIVE}/files?fields=id", body, {"Content-Type": "application/json"}, wait=wait)[0])["id"]
    with _lock:
        d = _load(to_change=True)
        d["folder_id"] = fid
        _save(d)
    return fid


def upload(path: Path) -> dict:
    """A resumable upload in one PUT (no size limit like a multipart one's 5 MB)."""
    meta = json.dumps({"name": path.name, "parents": [_folder(check=True)]}).encode()
    _, h = _api(
        "POST",
        f"{UPLOAD}/files?uploadType=resumable",
        meta,
        {"Content-Type": "application/json; charset=UTF-8", "X-Upload-Content-Type": "application/zip"},
    )
    location = h.get("Location") or h.get("location")
    if not location:
        raise DriveError("Google Drive did not start the upload")
    body, _ = _api("PUT", location, path.read_bytes(), {"Content-Type": "application/zip"}, ok=(200, 201))
    return json.loads(body)


def list_backups(wait: float = 300) -> list[dict]:
    q = urllib.parse.urlencode(
        {
            "q": f"'{_folder(wait=wait)}' in parents and trashed = false and name contains 'wax-player-'",
            "fields": "files(id,name,size,createdTime)",
            "orderBy": "name desc",
            "pageSize": 1000,
        }
    )
    files = json.loads(_api("GET", f"{DRIVE}/files?{q}", wait=wait)[0]).get("files", [])
    return [f for f in files if f.get("name", "").endswith(".zip")]


def delete(file_id: str) -> None:
    _api("DELETE", f"{DRIVE}/files/{urllib.parse.quote(file_id)}", ok=(200, 204, 404))


LARGEST = 4_000_000_000  # bytes of a backup: one with the library and its covers can be large


def download(file_id: str, dest: Path, size: int = LARGEST) -> Path:
    """`size`: as the list says it."""
    with dest.open("wb") as out:
        _api("GET", f"{DRIVE}/files/{urllib.parse.quote(file_id)}?alt=media", most=min(size, LARGEST), to=out)
    return dest
