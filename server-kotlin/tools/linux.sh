#!/usr/bin/env bash
# linux.sh STEP   the server and its launcher as program files for Linux, made on Linux (x64) or on a Mac (arm64) from the files of sources.txt
#   fetch    brings these files and the compiler, with the internet, and builds nothing. Every other step is without it
#   libs     OpenSSL, SQLite and zlib as .a files, which go into the program. Made once for each system, and kept
#   server   `libs` where they are not there yet, then the server: $OUT/server
#   build    the same, the launcher, and what proof.sh tries beside them: $OUT/server, $OUT/launcher, $OUT/tests (base's cases), $OUT/launcher-try
#   cases    builds the last of these and runs it: only on the system it is for
#   image    the folder that the image is made of: $OUT/image, from $PROGRAMS/amd64 and /arm64 (each with server and launcher)
# SYSTEM=x64 (as it is) or arm64: one at a time.
# SOURCES          the folder of the files of sources.txt
# WAX_KEPT         a folder that is kept between runs: the sources unpacked, the .a files, what is half done
# KONAN_DATA_DIR   where the compiler has its parts (~/.konan). On Linux `fetch` puts the compiler there too; on a Mac it must be there already
# OUT              where the programs go ($WAX_KEPT/out)
# CORES            how many it may use (all)
set -eo pipefail
HERE=$(cd "$(dirname "$0")" && pwd); K=$(cd "$HERE/.." && pwd); STEP=$1; SYSTEM=${SYSTEM:-x64}
: "${WAX_KEPT:?a folder that is kept, see the head of this file}" "${SOURCES:=$WAX_KEPT/sources}" "${KONAN_DATA_DIR:=$HOME/.konan}" "${OUT:=$WAX_KEPT/out}"
CORES=${CORES:-$(getconf _NPROCESSORS_ONLN)}; export KONAN_DATA_DIR CORES
export SOURCE_DATE_EPOCH=1767225600 ZERO_AR_DATE=1 LC_COLLATE=C # no time of the day in what is built: the same sources give the same bytes
case "$(uname -s)-$(uname -m)" in
  Darwin-arm64) HOST=macos-aarch64; LLVM=llvm-21-aarch64-macos-essentials-97; OURS="" ;;
  Linux-x86_64) HOST=linux-x86_64; LLVM=llvm-21-x86_64-linux-essentials-116; OURS="$LLVM libffi-3.2.1-2-linux-x86-64 lldb-4-linux" ;;
  *) echo "there is no Kotlin/Native compiler for this machine"; exit 1 ;;
esac
COMPILER=kotlin-native-prebuilt-$HOST-2.5.0; export KOTLIN_NATIVE=${KOTLIN_NATIVE:-$KONAN_DATA_DIR/$COMPILER}
EMULATOR=qemu-aarch64-static-5.1.0-linux-2
SSL=openssl-3.5.10; SQL=sqlite-amalgamation-3550000; Z=zlib-1.3.2
case $SYSTEM in
  x64) TRIPLE=x86_64-unknown-linux-gnu; GCC=$TRIPLE-gcc-8.3.0-glibc-2.19-kernel-4.9-2; TARGET=linux_x64; FOR=linux-x86_64 ;;
  arm64) TRIPLE=aarch64-unknown-linux-gnu; GCC=$TRIPLE-gcc-8.3.0-glibc-2.25-kernel-4.9-2; TARGET=linux_arm64; FOR=linux-aarch64 ;;
  *) echo "SYSTEM is x64 or arm64, not $SYSTEM"; exit 2 ;;
esac
D=$KONAN_DATA_DIR/dependencies; BIN=$D/$LLVM/bin; C=$WAX_KEPT/c/$SYSTEM; WORK=$WAX_KEPT/work/$SYSTEM
GROUPS_="c gcc-$SYSTEM"; [ $HOST = linux-x86_64 ] && GROUPS_="$GROUPS_ compiler-linux"

unpacked() { # archive, folder: once
  [ -f "$2/.whole" ] || { python3 -I "$HERE/sources.py" unpack "$SOURCES" "$1" "$2"; touch "$2/.whole"; }
}

compiler() { # its parts, from SOURCES where they are not there yet
  mkdir -p "$D"; touch "$D/.extracted"
  if [ $HOST = linux-x86_64 ] && [ "$KOTLIN_NATIVE" = "$KONAN_DATA_DIR/$COMPILER" ]; then unpacked $COMPILER.tar.gz "$KOTLIN_NATIVE"; fi
  local part
  for part in $GCC $OURS; do
    grep -qx "$part" "$D/.extracted" && continue
    unpacked $part.tar.gz "$D/$part"
    [ -z "$(tail -c 1 "$D/.extracted")" ] || echo >> "$D/.extracted"
    echo "$part" >> "$D/.extracted"
  done
  # On Linux the compiler also wants an emulator for arm64, to run tests with. None is run here, so it is only told that it has one: a folder with a file that says so, and nothing is fetched
  if [ $HOST-$SYSTEM = linux-x86_64-arm64 ] && ! grep -qx "$EMULATOR" "$D/.extracted"; then
    mkdir -p "$D/$EMULATOR"; echo "not fetched: nothing is run here" > "$D/$EMULATOR/README"; echo "$EMULATOR" >> "$D/.extracted"
  fi
  [ -x "$KOTLIN_NATIVE/bin/konanc" ] && [ -x "$BIN/clang" ] || { echo "the compiler is not whole: $KOTLIN_NATIVE, $BIN"; exit 1; }
}

libs() {
  local stamp; stamp=$(cat "$HERE/sources.txt" "$HERE/sqlite.flags" "$0" | cksum)
  [ "$(cat "$C/.made" 2>/dev/null)" = "$stamp" ] && { sums; return; }
  echo "the C libraries for $SYSTEM"
  unpacked $SSL.tar.gz "$WAX_KEPT/src/$SSL"; unpacked $SQL.zip "$WAX_KEPT/src/$SQL"; unpacked $Z.tar.gz "$WAX_KEPT/src/$Z"
  local src=$WAX_KEPT/src w=$WORK/c f
  # OpenSSL writes down what it was compiled with: a name that is the same on every machine
  local cc=cc-$SYSTEM
  # what nobody calls is left out of the program at its end. -Qn: the compiler does not write its own name into each part, which differs from machine to machine
  local how="-O2 -Qn -fPIC -ffunction-sections -fdata-sections -fno-strict-aliasing"
  rm -rf "$C" "$w"; mkdir -p "$C/include" "$C/lib" "$w/openssl" "$w/sqlite" "$w/zlib" "$w/bin"
  printf '#!/bin/sh\nexec "%s" --target=%s --sysroot="%s" --gcc-toolchain="%s" "$@"\n' "$BIN/clang" $TRIPLE "$D/$GCC/$TRIPLE/sysroot" "$D/$GCC" > "$w/bin/$cc"
  printf '#!/bin/sh\nexec "%s" "$@"\n' "$BIN/llvm-ar" > "$w/bin/ar-$SYSTEM"; chmod 755 "$w"/bin/*; local PATH=$w/bin:$PATH
  # OpenSSL: TLS 1.2 and 1.3, certificates, sums and signatures. No command, no engines, no parts that are loaded later, no old ciphers, no other protocols
  cd "$w/openssl"
  CFLAGS="$how" nice -n 10 perl "$src/$SSL/Configure" $FOR --prefix=/usr --libdir=lib --openssldir=/etc/ssl \
    no-filenames no-shared no-apps no-tests no-docs no-demos no-module no-dso no-engine no-legacy no-autoload-config no-ui-console no-async \
    no-tls1 no-tls1_1 no-dtls no-quic no-comp no-srp no-psk no-srtp no-nextprotoneg no-ssl-trace \
    no-cms no-cmp no-ts no-ct no-ocsp no-http no-rfc3779 \
    no-aria no-bf no-camellia no-cast no-des no-dsa no-gost no-idea no-md4 no-mdc2 no-rc2 no-rc4 no-rmd160 no-seed no-siv no-sm2 no-sm3 no-sm4 no-whirlpool \
    no-scrypt no-argon2 no-ec2m no-tls-deprecated-ec no-ml-dsa no-slh-dsa \
    CC=$cc AR=ar-$SYSTEM RANLIB=true > configure.txt 2>&1 || { tail -30 configure.txt; exit 1; }
  { nice -n 10 make -s -j"$CORES" build_generated && nice -n 10 make -s -j"$CORES" libcrypto.a libssl.a; } > make.txt 2>&1 ||
    { grep -iE "error|cannot" make.txt | head -20 || true; tail -5 make.txt; exit 1; }
  # one file of the two: the Kotlin compiler takes the files of a library as the disk lists them, and with two of them that order, and so the program, is
  # another one from machine to machine
  "$BIN/llvm-ar" qcsL "$C/lib/libopenssl.a" libcrypto.a libssl.a; cp -R "$src/$SSL/include/openssl" "$C/include/"; cp include/openssl/*.h "$C/include/openssl/"; rm -f "$C"/include/openssl/*.in
  # SQLite: the search (fts5), the maths in a question, many "?" in one. What is deleted is written over, as in Debian's
  cd "$w/sqlite"
  local flags; flags=$(cat "$HERE/sqlite.flags"); [ -n "$flags" ] || { echo "sqlite.flags is empty"; exit 1; }
  nice -n 10 $cc $how $flags -DHAVE_FDATASYNC=1 -c "$src/$SQL/sqlite3.c" -o sqlite3.o
  "$BIN/llvm-ar" qcs "$C/lib/libsqlite3.a" sqlite3.o; cp "$src/$SQL/sqlite3.h" "$C/include/"
  # zlib, without its files that open files
  cd "$w/zlib"
  for f in adler32 compress crc32 deflate infback inffast inflate inftrees trees uncompr zutil; do nice -n 10 $cc $how -DHAVE_UNISTD_H -c "$src/$Z/$f.c" -o $f.o; done
  "$BIN/llvm-ar" qcs "$C/lib/libz.a" ./*.o; cp "$src/$Z/zlib.h" "$src/$Z/zconf.h" "$C/include/"
  cd "$HERE"; echo "$stamp" > "$C/.made"; "$BIN/clang" --version | head -1; sums
}

# one line with the bytes and the SHA-256 of each program that was asked for and of the C libraries in it: two machines compare them
sums() {
  python3 -I - "$SYSTEM" "${@/#/$OUT/}" "$C"/lib/*.a <<'PY'
import hashlib, json, pathlib, struct, sys
files = {p.name: p.read_bytes() for p in map(pathlib.Path, sys.argv[2:])}
print("JSON", json.dumps({"system": sys.argv[1], "files": {n: [len(b), hashlib.sha256(b).hexdigest()] for n, b in sorted(files.items())}}))
for n in ("server", "launcher"):  # each section of the ELF file, to find the place when two machines differ
    d = files.get(n, b"")
    if d[:4] != b"\x7fELF":
        continue
    at, size, count, names = struct.unpack_from("<Q", d, 40) + struct.unpack_from("<HHH", d, 58)
    heads = [struct.unpack_from("<IIQQQQIIQQ", d, at + i * size) for i in range(count)]
    for h in heads[1:]:
        word = d[heads[names][4] + h[0] :].split(b"\0", 1)[0].decode()
        print("SECTION", n, word, h[4], h[5], "-" if h[1] == 8 else hashlib.sha256(d[h[4] : h[4] + h[5]]).hexdigest()[:16])
PY
}
native() { TARGET=$TARGET C_LIBS=$C OUT=$WORK "$HERE/native.sh" "$@"; }

programs() { # name...
  native interop base "$@"
  mkdir -p "$OUT"; local p; for p in "$@"; do cp "$WORK/$p.kexe" "$OUT/$p"; python3 -I "$HERE/same_file.py" "$OUT/$p"; done; # the same file on every machine
  ls -l "$OUT"; sums "$@"
}

case $STEP in
  fetch)
    python3 -I "$HERE/sources.py" fetch "$SOURCES" $GROUPS_
    compiler ;;
  libs)
    python3 -I "$HERE/sources.py" check "$SOURCES" $GROUPS_; compiler; libs ;;
  server | build)
    "$HERE/linux.sh" libs
    if [ "$STEP" = server ]; then programs server; else programs server launcher tests launcher-try; fi ;;
  cases)
    [ "$HOST-$SYSTEM" = linux-x86_64-x64 ] || { echo "the cases for $SYSTEM run on Linux with such a machine"; exit 1; }
    "$HERE/linux.sh" libs; native interop base tests cases ;;
  image)
    : "${PROGRAMS:?the folder with amd64 and arm64}"; I=$OUT/image; R=$K/..; rm -rf "$I"; mkdir -p "$I/server" "$I/program" "$I/launcher/program"
    for a in amd64 arm64; do if [ -f "$PROGRAMS/$a/server" ]; then cp "$PROGRAMS/$a/server" "$I/program/$a"; cp "$PROGRAMS/$a/launcher" "$I/launcher/program/$a"; fi; done
    cp -R "$R/static" "$I/static"; cp -R "$R/server/releases" "$I/server/releases"; cp "$R"/server/*.json "$I/server/"
    # the texts of what is inside the programs goes where they go: it needs SOURCES (`fetch`), and ends the step when one is missing
    python3.14 -I "$HERE/third-party" "$I/static/THIRD-PARTY.txt"
    cp "$K/docker/runtime.json" "$R"/launcher/release-key*.pub "$I/launcher/"; cp "$K/docker/Dockerfile.kotlin" "$K/docker/docker-entrypoint.sh" "$I/"
    chmod 755 "$I"/program/* "$I"/launcher/program/* "$I/docker-entrypoint.sh"
    echo "docker build -f $I/Dockerfile.kotlin $I" ;;
  *) sed -n '2,17p' "$0"; exit 2 ;;
esac
