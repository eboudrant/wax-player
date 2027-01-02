# The Kotlin program is the same file on every machine

## Intent
GitHub built the Kotlin server for Linux (x64) as another file than our own machines: 08796c35… in place of 308173ce…, from the same sources. A release can only be compared
with what was tested when the same sources give the same bytes.

## Design
OpenSSL went into the program as two files, `libcrypto.a` and `libssl.a`. The Kotlin compiler lists the folder they are in, and takes them as the disk names them. That order
differs from disk to disk, so the two parts of OpenSSL changed places. The code is the same in both files.
`tools/linux.sh` now joins the two into one, `libopenssl.a`: with one file there is no order. SQLite and zlib are one file each already.

What it is not, each tried on GitHub: the folders' names, the environment, the version of Java or of Ubuntu, the processor.

## Changes
- `linux.sh` joins the two files, `native.sh` takes the one, `third-party` knows it.
- The program's sum changes once with this. A build for macOS takes the two files as before; it is not given out.

## Verification
On GitHub, each build on a disk of its own, made so that it lists its files in another order (the seed of ext4), or in memory:

| | Two files of OpenSSL, as before | One file |
|---|---|---|
| x64, seed 1 | 08796c35… | 7660ecf8… |
| x64, seed 2 | 308173ce… | 7660ecf8… |
| x64, seed 3 | 08796c35… | 7660ecf8… (Ubuntu 26.04) |
| x64, seed 4, and a disk without that index | 08796c35… | not built |
| x64, in memory | 308173ce… | 7660ecf8… |
| arm64, seeds 1 and 2, in memory | not built | 55f54b17… each time |

The processors differed too. The sums are of the sources on that day, not of this branch's last commit. Not done: the same build on a Mac, and the program with the one file
beside the Python server.

## Files modified
- `server-kotlin/tools/linux.sh`, `server-kotlin/tools/native.sh`, `server-kotlin/tools/third-party`
