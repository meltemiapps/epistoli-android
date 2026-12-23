#!/usr/bin/env bash
# Every automated check, on one emulator at a time:
#   test.sh quick                     Go, unit tests, lint, brand and secret checks (no emulator)
#   test.sh phone | tablet            installs the debug build and runs every test on that emulator
#   test.sh soak [minutes]            the demo build (made like the release), 15 minutes unless told otherwise
set -euo pipefail
. "$(dirname "$0")/env.sh"
cd "$EPI_ROOT"; adb="${ANDROID_HOME:-}/platform-tools/adb"; id=com.meltemiapps.epistoli
run() { # test package, class or package filter, extra arguments
  local out="$EPI_CACHE/tmp/test-$1.log"; "$adb" shell am instrument -w -r "${@:2}" "$1/androidx.test.runner.AndroidJUnitRunner" > "$out"
  grep -E '^(OK|FAILURES|Tests run)|shortMsg' "$out"; grep -q '^OK' "$out"
}
case "${1:-}" in
  quick)
    (cd Bridge && go test ./...)
    ./gradlew --console=plain :app:testDebugUnitTest :app:lintRelease
    scripts/brand_check.sh; scripts/secret_scan.sh ;;
  phone|tablet)
    ./gradlew --console=plain -q :app:assembleDebug :app:assembleDebugAndroidTest
    scripts/emulator.sh start "$1"
    "$adb" install -r -t app/build/outputs/apk/debug/app-debug.apk; "$adb" install -r -t app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
    run $id.debug.test ;;
  soak)
    ./gradlew --console=plain -q :app:assembleDemo :soaktest:assembleDemo
    "$adb" install -r -t app/build/outputs/apk/demo/app-demo.apk; "$adb" install -r -t soaktest/build/outputs/apk/demo/soaktest-demo.apk
    mkdir -p build/soak; status=0
    run $id.soak -e class $id.soak.SoakTest -e minutes "${2:-15}" || status=1
    "$adb" exec-out run-as $id.soak cat files/soak.csv > build/soak/soak.csv; tail -4 build/soak/soak.csv; exit $status ;;
  *) sed -n '2,6p' "$0"; exit 2 ;;
esac
