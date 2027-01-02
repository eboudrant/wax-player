#!/usr/bin/env python3
"""
wax-player: self-hosted music library and UPnP player
Entry point. Run with: python3 server.py [--music DIR] [--data DIR] [--port N] [--offline]

The server is a program of its own, made for this kind of machine. It lies packed beside this file (server/program/), and this file unpacks it, looks
whether it is exactly the one this version was released with, and lets it take its own place: same process, same words behind it.
"""

import contextlib
import hashlib
import lzma
import os
import shutil
import signal
import sys
import tempfile

# Filled in by make.py. machine: (file, its size and SHA-256 when unpacked, the oldest C library (glibc) it runs with). This file is in the release's
# signed list, and so are they.
PROGRAMS = {}
HERE = os.path.dirname(os.path.realpath(__file__))
MEMORY = 32 * 1024 * 1024  # bytes that unpacking may use
MACHINES = {"x86_64": "amd64", "amd64": "amd64", "aarch64": "arm64", "arm64": "arm64"}
SEALS = 0x1 | 0x2 | 0x4 | 0x8  # SEAL, SHRINK, GROW, WRITE: nobody can change it any more, we neither


def stop(why):
    print("\n  Wax Player cannot start: " + why + "\n", file=sys.stderr, flush=True)
    sys.exit(1)


def which():
    """The program for this machine."""
    machine = MACHINES.get(os.uname().machine.lower()) if sys.platform == "linux" and sys.maxsize > 2**32 else None
    if machine not in PROGRAMS:
        stop("this version has no program for this kind of computer (%s). The Docker image has all it needs: see the install guide." % sys.platform)
    *program, needs = PROGRAMS[machine]
    try:
        name, libc = os.confstr("CS_GNU_LIBC_VERSION").split()
        old = name == "glibc" and tuple(int(n) for n in libc.split(".")[:2]) < needs
    except (AttributeError, OSError, ValueError):
        return program  # it does not say: then the program itself does
    if old:
        stop("this version needs a newer image than the one it runs in. Pull the image again, see the install guide.")
    return program


def unpack(name, size, to):
    """Into the open file `to`, never more than `size` bytes."""
    unpacker, left = lzma.LZMADecompressor(format=lzma.FORMAT_XZ, memlimit=MEMORY), size
    with open(os.path.join(HERE, "server", "program", name), "rb") as f:
        while not unpacker.eof:
            packed = f.read(1 << 18) if unpacker.needs_input else b""
            if unpacker.needs_input and not packed:
                raise lzma.LZMAError("it ends too early")
            data = unpacker.decompress(packed, max_length=1 << 20)
            left -= len(data)
            if left < 0:
                raise lzma.LZMAError("it is longer than it should be")
            view = memoryview(data)
            while view:
                view = view[os.write(to, view) :]


def is_it(fd, size, sha256):
    """What is in that open file now, not what was written to it."""
    h, at = hashlib.sha256(), 0
    while data := os.pread(fd, 1 << 20, at):
        h.update(data)
        at += len(data)
    return at == size and h.hexdigest() == sha256


def in_memory(name, size):
    """A file without a name, in memory only, closed for changes."""
    import fcntl

    try:
        fd = os.memfd_create("wax-player", 0x1 | 0x2 | 0x10)  # CLOEXEC, ALLOW_SEALING, EXEC
    except OSError:
        fd = os.memfd_create("wax-player", 0x1 | 0x2)  # a system that does not know EXEC
    try:
        unpack(name, size, fd)
        fcntl.fcntl(fd, 1033, SEALS)  # F_ADD_SEALS
        if fcntl.fcntl(fd, 1034) & SEALS != SEALS:  # F_GET_SEALS
            raise OSError("it cannot be closed for changes")
    except BaseException:
        os.close(fd)
        raise
    return fd


def in_a_folder(name, size):
    """Where the system allows no such file: in a new folder that is ours alone. Nothing of it stays, and nothing that was there is looked at."""
    folder = tempfile.mkdtemp(prefix="wax-player-")
    try:
        path = os.path.join(folder, "server")
        w = os.open(path, os.O_WRONLY | os.O_CREAT | os.O_EXCL | os.O_NOFOLLOW | os.O_CLOEXEC, 0o500)
        try:
            unpack(name, size, w)
        finally:
            os.close(w)  # a file that is open for writing cannot be started
        return os.open(path, os.O_RDONLY | os.O_NOFOLLOW | os.O_CLOEXEC)
    finally:
        shutil.rmtree(folder, ignore_errors=True)


def environment():
    """What the program is told: where its page is, and how to begin again after a restored backup: here, so that it is looked at again."""
    return {**os.environ, "WAX_ROOT": HERE, "WAX_STARTER": "\n".join((sys.executable, os.path.join(HERE, "server.py")))}


def leave(fd):
    """Nothing of ours goes along but the launcher's pipe and what is said; Python's way with two signals neither."""
    pipe = os.environ.get("WAX_LAUNCHER_FD", "")
    keep = {fd, int(pipe)} if pipe.isdigit() else {fd}
    at = 3
    for k in sorted(k for k in keep if k >= 3):
        os.closerange(at, k)
        at = k + 1
    os.closerange(at, max(at, os.sysconf("SC_OPEN_MAX") if os.sysconf("SC_OPEN_MAX") < 1 << 20 else 1 << 20))
    for s in (signal.SIGPIPE, signal.SIGXFSZ):
        signal.signal(s, signal.SIG_DFL)


def main():
    name, size, sha256 = which()
    refused = []
    for way, words in ((in_memory, "in memory"), (in_a_folder, "in a folder of its own")):
        try:
            fd = way(name, size)
        except FileNotFoundError as e:
            stop("a file of this version is missing (%s)." % e.filename)
        except (OSError, AttributeError) as e:
            refused.append("%s: %s" % (words, e))
            continue
        except lzma.LZMAError as e:
            stop("its program is not the one of this version (%s)." % e)
        if not is_it(fd, size, sha256):
            stop("its program is not the one of this version.")
        print("  the program is unpacked " + words, file=sys.stderr, flush=True)
        leave(fd)
        try:
            os.execve(fd, ["wax-player", *sys.argv[1:]], environment())
        except OSError as e:
            refused.append("%s: %s" % (words, e))
            with contextlib.suppress(OSError):
                os.close(fd)
    stop("this system does not let it start its program (%s)." % "; ".join(refused))


if __name__ == "__main__":
    main()
