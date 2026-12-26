"""How long a pause or a play takes, one line for each in the server's own log: when it came, how long it waited for the player, when it was
sent, when the device took it, and when the device said that it is so. For "the music stops late": is it the server or the device?
Only in the log: nothing is sent anywhere, and no title is written."""

import threading
import time

GIVE_UP = 15.0  # seconds without the device saying it: the line is written as it is


def _play(action: str) -> str:
    return "play" if action == "resume" else action


class PauseTimes:
    """The last pause or play of one player. Its commands and its poll are on different threads."""

    def __init__(self):
        self._lock = threading.Lock()
        self._action = ""  # "": none is open
        self._came = 0.0
        self._steps: list[str] = []
        self._refused = 0

    def came(self, action: str, at: float, waited: float) -> None:
        with self._lock:
            self._write("then another command came")
            self._action, self._came, self._refused = _play(action), at, 0
            self._steps = [f"waited {waited:.2f} s for the player"] if waited >= 0.01 else []

    def step(self, what: str, action: str) -> None:
        """Sent, or taken by the device: only the first time counts. One of the other command, still under way, is not this one's."""
        with self._lock:
            if self._action == _play(action) and not any(s.startswith(f"{what} ") for s in self._steps):
                self._steps.append(f"{what} at {time.monotonic() - self._came:.2f} s")

    def refused(self, action: str) -> None:
        with self._lock:
            self._refused += self._action == _play(action)

    def failed(self, action: str) -> None:
        with self._lock:
            if self._action == _play(action):
                self._write("not done")

    def seen(self, playing: bool, at: float) -> None:
        """The device's answer to a poll: whether it plays, and when it said so. One from before it took the command says nothing."""
        with self._lock:
            if not any(s.startswith("taken ") for s in self._steps):
                return
            if playing == (self._action == "play"):
                self._write(f"the device says so at {at - self._came:.2f} s")
            elif at - self._came > GIVE_UP:
                self._write(f"the device does not say so after {GIVE_UP:.0f} s")

    def _write(self, end: str) -> None:
        if not self._action:
            return
        name = self._action
        tries = [f"refused {self._refused} times"] if self._refused else []
        self._action = ""
        print(f"  {time.strftime('%H:%M:%S')} {name}: {', '.join([*self._steps, *tries, end])}", flush=True)
