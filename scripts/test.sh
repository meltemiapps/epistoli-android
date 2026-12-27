#!/usr/bin/env bash
# Every automated check, on one emulator at a time:
#   test.sh quick                     Go, unit tests, lint, brand and secret checks (no emulator)
#   test.sh phone | tablet            installs the debug build and runs every test on that emulator, the camera's too
#   test.sh soak [minutes]            the demo build (made like the release), 15 minutes unless told otherwise
#   test.sh release <bundletool.jar>  installs the app from the signed bundle on the running emulator and uses it
set -euo pipefail
. "$(dirname "$0")/env.sh"
cd "$EPI_ROOT"; adb="${ANDROID_HOME:-}/platform-tools/adb"; id=com.meltemiapps.epistoli
run() { # tests that may be skipped (or -), test package, extra arguments
  local out="$EPI_CACHE/tmp/test-$2.log"; "$adb" shell am instrument -w -r "${@:3}" "$2/androidx.test.runner.AndroidJUnitRunner" > "$out"
  grep -E '^(OK|FAILURES|Tests run)|shortMsg' "$out" || true; grep -q '^OK' "$out" || { grep -a -A3 -E '^[0-9]+\) ' "$out" | cut -c1-400; return 1; }
  # A skipped test still says OK: only the ones named here may be.
  local skipped; skipped="$(awk -F= '/INSTRUMENTATION_STATUS: test=/{t=$2} /INSTRUMENTATION_STATUS_CODE: -[34]/{print t}' "$out" | tr -d '\r' | sort -u | grep -v -x -E "$1" || true)"
  [ -z "$skipped" ] || { echo "skipped, but shouldn't be: $skipped" >&2; return 1; }
}
install() { "$adb" install -r -t app/build/outputs/apk/debug/app-debug.apk; "$adb" install -r -t app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk; }
case "${1:-}" in
  quick)
    (cd Bridge && go test ./...)
    ./gradlew --console=plain :app:testDebugUnitTest :app:lintRelease
    scripts/brand_check.sh; scripts/secret_scan.sh ;;
  phone|tablet)
    ./gradlew --console=plain -q :app:assembleDebug :app:assembleDebugAndroidTest
    scripts/emulator.sh start "$1"; install; status=0
    # Both are run separately: the camera below, the other by interop.sh.
    run 'scansWithTheCamera|writesForTheIphone' $id.debug.test || status=1
    # Again with a picture of a contact's code in front of the camera. Only the software renderer shows such a picture.
    scripts/emulator.sh stop
    EMULATOR_EXTRA="-gpu swiftshader -camera-back imagefile:$EPI_ROOT/scripts/camera/qr.jpg" scripts/emulator.sh start "$1"; sleep 25
    "$adb" shell pm revoke $id.debug android.permission.CAMERA || true
    run - $id.debug.test -e class "$id.SystemTest#scansWithTheCamera" -e camera qr || status=1
    scripts/emulator.sh stop; exit $status ;;
  soak)
    ./gradlew --console=plain -q :app:assembleDemo :soaktest:assembleDemo
    "$adb" install -r -t app/build/outputs/apk/demo/app-demo.apk; "$adb" install -r -t soaktest/build/outputs/apk/demo/soaktest-demo.apk
    mkdir -p build/soak; status=0
    run - $id.soak -e class $id.soak.SoakTest -e minutes "${2:-15}" || status=1
    "$adb" exec-out run-as $id.soak cat files/soak.csv > build/soak/soak.csv; tail -4 build/soak/soak.csv; exit $status ;;
  release)
    ./gradlew --console=plain -q :soaktest:assembleDemo
    work="$(mktemp -d "$EPI_CACHE/tmp/release.XXXXXX")"; trap 'rm -rf "$work"' EXIT
    prop() { sed -n "s/^$1=//p" keys/signing.properties; }
    (umask 077; printf %s "$(prop storePassword)" > "$work/store"; printf %s "$(prop keyPassword)" > "$work/key")
    aapt2="$(ls -d "$ANDROID_HOME"/build-tools/*/aapt2 | tail -1)"
    "$JAVA_HOME/bin/java" -jar "$2" build-apks --mode=universal --bundle="$(ls build/release/*.aab | tail -1)" --output="$work/app.apks" --aapt2="$aapt2" \
      --ks=keys/upload.jks --ks-key-alias="$(prop keyAlias)" --ks-pass="file:$work/store" --key-pass="file:$work/key"
    unzip -q "$work/app.apks" universal.apk -d "$work"
    "$adb" install -r "$work/universal.apk"; "$adb" install -r -t soaktest/build/outputs/apk/demo/soaktest-demo.apk
    run - $id.soak -e class $id.soak.ReleaseTest -e app $id ;;
  *) sed -n '2,7p' "$0"; exit 2 ;;
esac
