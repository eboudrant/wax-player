"""How long a pause or a play takes, one line for each in the server's own log: when it came, how long it waited for the player, when it was
sent, when the device took it, and when the device said that it is so. For "the music stops late": is it the server or the device?
Only in the log: nothing is sent anywhere, and no title is written."""

import contextlib
import threading
import time

GIVE_UP = 15.0  # seconds without the device saying it: the line is written as it is


class PauseTimes:
    """The last pause or play of one player. Each command is on the thread of its request, the polls are on another one: a time counts
    only when it comes from the thread of the command whose line is open."""

    def __init__(self):
        self._lock = threading.Lock()
        self._mine = threading.local()  # .came, .waited: a client's pause or play on this thread; .number: its command
        self._number = 0  # of the open line, 0: none is open
        self._name = self._hour = ""
        self._came = 0.0
        self._steps: list[str] = []
        self._refused = 0

    @contextlib.contextmanager
    def client(self, command: str):
        """Around a client's command, from the moment it came. Only a pause or a play gets a line."""
        self._mine.name = {"pause": "pause", "resume": "play"}.get(command, "")
        self._mine.came, self._mine.waited, self._mine.number = time.monotonic(), 0.0, 0
        try:
            yield
        except Exception:
            with self._lock:
                if self._open():
                    self._write("not done")
            raise
        finally:
            self._mine.name, self._mine.number = "", 0

    def waited(self) -> None:
        """The command has the player now."""
        if getattr(self._mine, "name", ""):
            self._mine.waited = time.monotonic() - self._mine.came

    def command(self, number: int) -> None:
        """A command got its number: the one before is over, and this one gets a line when it is a client's pause or play."""
        with self._lock:
            if self._number and number > self._number:
                self._write("then another command came")
            if self._number or not getattr(self._mine, "name", ""):
                return
            self._number = self._mine.number = number
            self._name, self._came, self._refused = self._mine.name, self._mine.came, 0
            self._hour = time.strftime("%H:%M:%S", time.localtime(time.time() - (time.monotonic() - self._came)))
            self._steps = [f"waited {self._mine.waited:.2f} s for the player"] if self._mine.waited >= 0.01 else []

    def step(self, what: str) -> None:
        """Sent, or taken by the device: only the first time counts."""
        with self._lock:
            if self._open() and not any(s.startswith(f"{what} ") for s in self._steps):
                self._steps.append(f"{what} at {time.monotonic() - self._came:.2f} s")

    def refused(self) -> None:
        with self._lock:
            self._refused += self._open()

    def seen(self, playing: bool, at: float) -> None:
        """The device's answer to a poll: whether it plays, and when it said so. One from before it took the command says nothing."""
        with self._lock:
            if not self._number or not any(s.startswith("taken ") for s in self._steps):
                return
            if playing == (self._name == "play"):
                self._write(f"the device says so at {at - self._came:.2f} s")
            elif at - self._came > GIVE_UP:
                self._write(f"the device does not say so after {GIVE_UP:.0f} s")

    def _open(self) -> bool:
        return self._number > 0 and getattr(self._mine, "number", 0) == self._number

    def _write(self, end: str) -> None:
        self._number = 0
        tries = ["refused once" if self._refused == 1 else f"refused {self._refused} times"] if self._refused else []
        print(f"  {self._hour} {self._name}: {', '.join([*self._steps, *tries, end])}", flush=True)
