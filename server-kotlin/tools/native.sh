#!/usr/bin/env bash
# native.sh PART...   the server without Java, as program files. Nothing is downloaded.
#   interop        what Kotlin calls of C: the system, zlib, SQLite, OpenSSL
#   base           our library, without Java
#   server         the whole server: $OUT/server.kexe
#   launcher       what starts it in the image: $OUT/launcher.kexe
#   tests          base's own cases as a program: $OUT/tests.kexe
#   cases          runs them (run_cases.py)
#   launcher-try   the launcher for its tests (launcher/src/native/try_launcher.py)
# What it must be told:
#   KOTLIN_NATIVE  the folder of the compiler (bin/konanc is in it)
#   OUT            a folder for all that it makes
#   C_LIBS         a folder with include/ and lib/: OpenSSL 3 as .a files, and for Linux one of OpenSSL (linux.sh), SQLite and zlib, made with a glibc no newer than the compiler's
# What it may be told:
#   TARGET         macos_arm64 (as it is), linux_x64, linux_arm64. For Linux KONAN_DATA_DIR/dependencies must have the gcc of that system
#   FAST=1         not made fast: a quick build, to look for mistakes
#   SQLITE_SOURCE  on a Mac: a folder with sqlite3.c and sqlite3.h. SQLite then goes into the program as it does for Linux, instead of the system's own
#   CORES, MEMORY  how many it may use, and how much the compiler may have (2g)
#   MORE           more words for the compiler: "-Xbinary=fixedBlockPageSize=64"
#   BOX            words before each program that `cases` starts: a sandbox
#   EXPECTED       cases that may fail there: "SocketTest.to_a_group ..."
K=$(cd "$(dirname "$0")/.." && pwd)
[ -n "$1" ] || { sed -n '2,21p' "$0"; exit 2; }
for name in KOTLIN_NATIVE OUT C_LIBS; do [ -n "${!name}" ] || { echo "$name is not set: see the head of $0"; exit 2; }; done
case "$K$OUT$C_LIBS" in *" "*) echo "the compiler does not take a folder with a space in its name: $K, $OUT, $C_LIBS"; exit 2 ;; esac
T=${TARGET:-macos_arm64}; O=$OUT; export TMPDIR=$O/tmp/ LC_COLLATE=C
# compilers and linkers write their own names into a program, and these differ between the packages for a Mac and for Linux: the linker takes this one, -Qn is none
export LLD_VERSION="Linker: LLD"
# the files of a folder, always in the same order: the compiler by itself takes them as the disk has them, and the program would be another one on another machine
kt() { find "$@" -name "*.kt" | LC_ALL=C sort; }
# a download would go to an address where nobody is
NO="-Dhttp.proxyHost=127.0.0.1 -Dhttp.proxyPort=9 -Dhttps.proxyHost=127.0.0.1 -Dhttps.proxyPort=9"
export JAVA_OPTS="-Djava.io.tmpdir=$O/tmp -Xmx${MEMORY:-2g} ${CORES:+-XX:ActiveProcessorCount=$CORES} $NO"
mkdir -p "$O/tmp" "$O/cache" "$O/lib"; cd "$O" || exit 1
LIBS=(-l "$O/lib/system.klib" -l "$O/lib/zlib.klib" -l "$O/lib/sqlite.klib" -l "$O/lib/openssl.klib")
# on a Mac the places of an error are in a file beside the program, and who makes it has to find the folder of the output by its real name
MAP="$K=."; case $T in linux*) MAP="$MAP,$O=./out" ;; esac
OPT=(-target "$T" -nowarn -opt-in=kotlinx.cinterop.ExperimentalForeignApi,kotlin.experimental.ExperimentalNativeApi,kotlin.native.runtime.NativeRuntimeApi
  -Xbinary=fixedBlockPageSize=16 # KB: each thread takes one for every size of thing, and there is a thread for each connection (COLLECT_AFTER in threadingNative.kt)
  -Xbinary=genericSafeCasts=true # a text in a list of maps is an error that can be caught; with -opt alone it is memory read as something else
  -Xoverride-konan-properties=airplaneMode=true "-Xklib-relative-path-base=$K" "-Xdebug-prefix-map=$MAP") # no folder of this machine in it: the same source gives the same bytes
SPEED=(-g); case $T in linux*) SPEED+=(-Xbinary=sourceInfoType=libbacktrace) ;; esac # the places of an error, for the log
if [ -n "$FAST" ]; then SPEED+=("-Xauto-cache-dir=$O/cache"); else SPEED+=(-opt); fi
kn() { nice -n 10 "$KOTLIN_NATIVE/bin/konanc" "${OPT[@]}" "$@" 2>&1 | grep -v '^warning' | sed "s#file://##"; return "${PIPESTATUS[0]}"; }
program() { local name=$1 main=$2; shift 2; kn "${SPEED[@]}" $MORE -e "$main" -o "$O/$name" "$@" "${LIBS[@]}" -l "$O/lib/base.klib"; }

own_sqlite() { # for a Mac, once
  local c=$O/c; mkdir -p "$c/include" "$c/lib"
  if [ "$c/lib/libsqlite3.a" -nt "$SQLITE_SOURCE/sqlite3.c" ] && [ "$c/lib/libsqlite3.a" -nt "$K/tools/sqlite.flags" ]; then return; fi
  cp "$SQLITE_SOURCE/sqlite3.h" "$c/include/"
  nice -n 10 xcrun clang -O2 -arch arm64 -mmacosx-version-min=12.0 $(cat "$K/tools/sqlite.flags") -c "$SQLITE_SOURCE/sqlite3.c" -o "$O/tmp/sqlite3.o" &&
    rm -f "$c/lib/libsqlite3.a" && xcrun ar qcs "$c/lib/libsqlite3.a" "$O/tmp/sqlite3.o"
}

interop() {
  local n a A X def from
  for n in system zlib sqlite openssl; do
    X=(-compiler-option -Qn) A="" from=$C_LIBS def=$K/base/src/native/cinterop/$n.def; [ $n = zlib ] && X+=(-no-default-libs)
    # on a Mac zlib is the system's, and SQLite when there is no SQLITE_SOURCE; for Linux all three go into the program
    case $T-$n in
      linux*-openssl) A=libopenssl.a ;; # both in one (linux.sh)
      *-openssl) A="libssl.a libcrypto.a" ;;
      linux*-sqlite) A=libsqlite3.a ;;
      linux*-zlib) A=libz.a ;;
      macos*-sqlite) if [ -n "$SQLITE_SOURCE" ]; then own_sqlite || return 1; A=libsqlite3.a from=$O/c def=$O/tmp/sqlite.def; grep -v '^linkerOpts' "$K/base/src/native/cinterop/sqlite.def" > "$def"; fi ;;
    esac
    if [ -n "$A" ]; then X+=(-compiler-option "-I$from/include" -libraryPath "$from/lib"); for a in $A; do X+=(-staticLibrary "$a"); done; fi
    nice -n 10 "$KOTLIN_NATIVE/bin/cinterop" -target "$T" -def "$def" -o "$O/lib/$n" "${X[@]}" > "$O/tmp/$n.txt" 2>&1 ||
      { grep -v '^ *-' "$O/tmp/$n.txt"; echo "error: $n"; return 1; }
  done
}

cases() { python3 -I "$K/tools/run_cases.py" "$O/tests.kexe" --box "$BOX" --expected $EXPECTED; }

for part in "$@"; do
  case $part in
    interop) interop ;;
    base) kn -produce library -module-name base -o "$O/lib/base" $(kt "$K/base/src/main/kotlin/base" | grep -v 'Java\.kt$') $(kt "$K/base/src/native/kotlin/base") "${LIBS[@]}" ;;
    server) program server server.main $(kt "${SERVER:-$K/server/src/main/kotlin}") ;;
    launcher) program launcher launcher.main $(kt "$K/launcher/src/main/kotlin") ;;
    launcher-try) program launcher-try tried.main $(kt "$K/launcher/src/main/kotlin") "$K/launcher/src/native/Try.kt" ;;
    tests) python3 "$K/base/src/native/cases.py" "$K/base/src/test" "$O/cases" && program tests testing.main $(kt "$O/cases") -friend-modules "$O/lib/base.klib" ;;
    cases) cases ;;
    *) echo "no such part: $part"; exit 2 ;;
  esac || exit 1
done
