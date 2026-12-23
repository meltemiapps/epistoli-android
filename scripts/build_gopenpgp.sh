#!/usr/bin/env bash
# build_gopenpgp.sh: build vendor/epistoli-pgp.aar from Bridge/ (GopenPGP v3, MIT) with gomobile's gobind.
#
# Pins: Go (GO_VERSION), every Go module including gobind (Bridge/go.mod + go.sum), the NDK (NDK_VERSION)
# and the Java class-file level. `gomobile bind` itself isn't used: it links through a generated go.mod whose
# `replace` line holds an absolute path, and Go writes that path into the binary. Here gobind's generated
# package is compiled inside the bridge module, so no path of this machine ends up in the library.
#
# The checksum of every file in the AAR is compared with scripts/gopenpgp.lock (one line per build
# host system, because each has its own NDK compiler binaries).
#   scripts/build_gopenpgp.sh            build and check
#   scripts/build_gopenpgp.sh --record   build and record the checksum
set -euo pipefail
source "$(dirname "$0")/env.sh"
GO_VERSION="1.27.4"; GOPENPGP_VERSION="v3.5.2"; NDK_VERSION="29.0.14206865"; MIN_API=28; PLATFORM="android-37.2"
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
OUT="$ROOT/vendor/epistoli-pgp.aar"; LOCK="$ROOT/scripts/gopenpgp.lock"
[[ "$(go env GOVERSION)" == "go$GO_VERSION" ]] || { echo "need Go $GO_VERSION, have $(go env GOVERSION)" >&2; exit 1; }
NDK="$ANDROID_HOME/ndk/$NDK_VERSION"; [[ -d "$NDK" ]] || { echo "NDK $NDK_VERSION missing" >&2; exit 1; }
BIN="$(ls -d "$NDK"/toolchains/llvm/prebuilt/*/bin)"
WORK="$ROOT/build/gopenpgp"; rm -rf "$WORK"; mkdir -p "$WORK" "$ROOT/vendor"
cp -R "$ROOT/Bridge" "$WORK/Bridge"; cd "$WORK/Bridge"
[[ "$(go list -m -f '{{.Version}}' github.com/ProtonMail/gopenpgp/v3)" == "$GOPENPGP_VERSION" ]] || { echo "GopenPGP isn't $GOPENPGP_VERSION" >&2; exit 1; }
go mod verify
go build -o "$WORK/gobind" golang.org/x/mobile/cmd/gobind
CGO_ENABLED=1 GOOS=android GOARCH=arm64 CC="$BIN/aarch64-linux-android$MIN_API-clang" "$WORK/gobind" -lang=go,java -outdir="$WORK/gen" ./pgpbridge
cp -R "$WORK/gen/src/gobind" ./gobind

AAR="$WORK/aar"; mkdir -p "$AAR"
build() { # goarch goarm abi clang-triple
  echo "build_gopenpgp: $3"
  mkdir -p "$AAR/jni/$3"
  # 16 KB alignment for Android 15+ devices with 16 KB memory pages (Google Play requires it).
  CGO_ENABLED=1 GOOS=android GOARCH=$1 GOARM=$2 CC="$BIN/$4$MIN_API-clang" \
    CGO_LDFLAGS="-Wl,-z,max-page-size=16384 -Wl,--build-id=none" \
    go build -trimpath -buildvcs=false -buildmode=c-shared -ldflags="-s -w -buildid=" -o "$WORK/$3.so" ./gobind
  # .comment names the folder Google built the linker in (/Volumes/Android/…): drop it. secret-scan:allow
  "$BIN/llvm-strip" --strip-all --remove-section=.comment "$WORK/$3.so" -o "$AAR/jni/$3/libgojni.so"
}
build arm64 "" arm64-v8a aarch64-linux-android & a=$!
build arm 7 armeabi-v7a armv7a-linux-androideabi & b=$!
build amd64 "" x86_64 x86_64-linux-android & c=$!
wait $a; wait $b; wait $c

mkdir -p "$WORK/classes"
find "$WORK/gen/java" -name '*.java' | LC_ALL=C sort > "$WORK/sources.txt"
javac -Xlint:none -encoding UTF-8 -source 17 -target 17 -g:none -cp "$ANDROID_HOME/platforms/$PLATFORM/android.jar" -d "$WORK/classes" @"$WORK/sources.txt" 2>&1 | grep -v -E '^(Picked up|Note:|warning:|[0-9]+ warning)' || true
[[ -f "$WORK/classes/pgpbridge/Pgpbridge.class" ]] || { echo "javac failed" >&2; exit 1; }
printf '<manifest xmlns:android="http://schemas.android.com/apk/res/android" package="com.meltemiapps.pgpbridge"><uses-sdk android:minSdkVersion="%s"/></manifest>\n' "$MIN_API" > "$AAR/AndroidManifest.xml"
printf -- '-keep class go.** { *; }\n-keep class pgpbridge.** { *; }\n' > "$AAR/proguard.txt"
: > "$AAR/R.txt"
python3 -I - "$WORK/classes" "$AAR" "$OUT" <<'PY'
import pathlib, sys, zipfile
def pack(folder, target):
    with zipfile.ZipFile(target, "w", zipfile.ZIP_DEFLATED, compresslevel=9) as z:
        for p in sorted(q for q in folder.rglob("*") if q.is_file()):
            info = zipfile.ZipInfo(p.relative_to(folder).as_posix(), (1980, 1, 1, 0, 0, 0))
            info.external_attr = 0o644 << 16
            info.compress_type = zipfile.ZIP_DEFLATED
            z.writestr(info, p.read_bytes())
classes, aar, out = map(pathlib.Path, sys.argv[1:])
pack(classes, aar / "classes.jar")
pack(aar, out)
PY
if grep -rlaE '/Users/|/Volumes/|/home/' "$AAR" "$WORK/classes"; then echo "build_gopenpgp: a local path is in the output" >&2; exit 1; fi
sum() { shasum -a 256 "$@" 2>/dev/null || sha256sum "$@"; }
# Over the files themselves (classes unpacked), so zlib versions don't matter.
total="$( { (cd "$AAR" && find . -type f ! -name classes.jar | LC_ALL=C sort | while read -r f; do sum "$f"; done); (cd "$WORK/classes" && find . -type f | LC_ALL=C sort | while read -r f; do sum "$f"; done); } | sum | cut -d' ' -f1)"
host="$(uname -s)"; touch "$LOCK"
echo "build_gopenpgp: $host $total"
if [[ "${1:-}" == "--record" ]]; then
  { grep -v "^$host " "$LOCK" || true; echo "$host $total"; } | LC_ALL=C sort > "$LOCK.tmp"; mv "$LOCK.tmp" "$LOCK"
else
  want="$(awk -v h="$host" '$1==h{print $2}' "$LOCK")"
  [[ "$want" == "$total" ]] || { echo "build_gopenpgp: CHECKSUM MISMATCH: lock has '${want:-nothing}'" >&2; exit 1; }
  echo "build_gopenpgp: checksum matches scripts/gopenpgp.lock"
fi
