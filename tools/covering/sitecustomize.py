"""Python reads this file by itself as it starts, when its folder is in PYTHONPATH: tools/covered.py does that. Each line and each way out of a
branch of the server that runs is written down the first time, at once, so that a server which a test kills has told it too. After the first
time it costs nothing (`DISABLE`)."""

import os
import sys

_ROOT = os.environ.get("WAX_COVERED_ROOT", "")
_TO = os.environ.get("WAX_COVERED_TO", "")


def _begin() -> None:
    mon = sys.monitoring
    to = os.open(os.path.join(_TO, f"{os.getpid()}.txt"), os.O_WRONLY | os.O_CREAT | os.O_APPEND, 0o600)
    ours: dict[str, str] = {}  # a file's whole name: its name in the repository, "" for one that is not the server's

    def name(code) -> str:
        whole = code.co_filename
        if whole not in ours:
            inside = os.path.relpath(whole, _ROOT) if whole.startswith(_ROOT + os.sep) else ""
            ours[whole] = inside if inside == "server.py" or inside.startswith("server" + os.sep) else ""
        return ours[whole]

    def line(code, number):
        if file := name(code):
            os.write(to, f"L\t{file}\t{number}\n".encode())
        return mon.DISABLE

    def branch(code, at, then):
        if file := name(code):
            os.write(to, f"B\t{file}\t{code.co_qualname}\t{code.co_firstlineno}\t{at}\t{then}\n".encode())
        return mon.DISABLE

    mon.use_tool_id(mon.COVERAGE_ID, "covered")
    events = mon.events
    mon.register_callback(mon.COVERAGE_ID, events.LINE, line)
    mon.register_callback(mon.COVERAGE_ID, events.BRANCH_LEFT, branch)
    mon.register_callback(mon.COVERAGE_ID, events.BRANCH_RIGHT, branch)
    mon.set_events(mon.COVERAGE_ID, events.LINE | events.BRANCH_LEFT | events.BRANCH_RIGHT)


if _ROOT and _TO and sys.version_info >= (3, 14):
    _begin()
