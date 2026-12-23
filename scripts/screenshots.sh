#!/usr/bin/env bash
# Store screenshots and one picture of every other screen, from the running emulator:
#   screenshots.sh phone|tablet [application id] [chats|settings|otherStarts]   (one part only)
set -euo pipefail
. "$(dirname "$0")/env.sh"
adb="$ANDROID_HOME/platform-tools/adb"; kind="$1"; app="${2:-com.meltemiapps.epistoli.demo}"; tests=com.meltemiapps.epistoli.soak
out="$EPI_ROOT/build/shots/$kind"; part="${3:+#$3}"; [ -n "$part" ] || rm -rf "$out"; mkdir -p "$out"
finish() { "$adb" shell am broadcast -a com.android.systemui.demo -e command exit >/dev/null; "$adb" shell wm size reset; "$adb" shell wm density reset; "$adb" shell settings put system time_12_24 12; }
trap finish EXIT
# The store takes phone pictures of 9:16.
[ "$kind" = phone ] && { "$adb" shell wm size 1080x1920; "$adb" shell wm density 400; }
"$adb" shell settings put global sysui_demo_allowed 1; "$adb" shell settings put system time_12_24 24
"$adb" shell cmd locale set-app-locales "$app" --locales en-GB
demo() { "$adb" shell am broadcast -a com.android.systemui.demo -e command "$@" >/dev/null; }
demo enter; demo clock -e hhmm 0941; demo battery -e level 100 -e plugged false; demo network -e wifi show -e level 4 -e fully true; demo network -e mobile hide; demo notifications -e visible false
"$adb" shell run-as $tests rm -rf files/shots
"$adb" shell am instrument -w -e class $tests.ScreenshotTest$part -e app "$app" $tests/androidx.test.runner.AndroidJUnitRunner | tee "$EPI_CACHE/tmp/shots.log" | head -12
"$adb" exec-out run-as $tests tar -C files/shots -cf - . | tar -C "$out" -xf -
ls "$out" | wc -l; grep -q "^OK" "$EPI_CACHE/tmp/shots.log"
