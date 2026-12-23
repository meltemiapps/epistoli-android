#!/usr/bin/env bash
# Checks both ways that iPhone and Android understand each other, using the iPhone app's own code.
#   scripts/interop.sh ios       the iOS code writes interop/ios.zip (Android's tests read it)
#   scripts/interop.sh write     Android's code writes interop/android.zip (debug build and tests installed on the emulator)
#   scripts/interop.sh android   the iOS code reads interop/android.zip (written by Android's tests)
# Needs a Mac with Xcode and the iPhone repo next to this one. That repo is copied, never changed.
set -euo pipefail
. "$(dirname "$0")/env.sh"
if [ "$1" = write ]; then
  adb="$ANDROID_HOME/platform-tools/adb"; app=com.meltemiapps.epistoli; new="$(mktemp -d "$TMPDIR/interop.XXXXXX")"
  "$adb" shell am instrument -w -e class $app.InteropTest#writesForTheIphone -e interop write $app.debug.test/androidx.test.runner.AndroidJUnitRunner | grep "^OK"
  "$adb" exec-out run-as $app.debug tar -C files/interop -cf - android | tar -C "$new" -xf -
  # The files hold test names in the clear, which the privacy test would rightly report.
  "$adb" shell run-as $app.debug rm -r files/interop
  (cd "$new" && zip -qrX android.zip android && mv android.zip "$EPI_ROOT/interop/android.zip"); rm -r "$new"; exit 0
fi
work="$EPI_CACHE/interop"; ios="$(dirname "$EPI_ROOT")/epistoli-ios"
mkdir -p "$work/repo" "$work/io" "$work/tmp"
rsync -a --delete --exclude .build "$ios/Packages" "$ios/Vendor" "$work/repo/"
cp "$EPI_ROOT/interop/InteropTests.swift" "$work/repo/Packages/Messaging/Tests/MessagingTests/"
rm -rf "$work/io/android"; [ "$1" = android ] && unzip -q "$EPI_ROOT/interop/android.zip" -d "$work/io"
export EPISTOLI_INTEROP="$work/io" TMPDIR="$work/tmp/" CLANG_MODULE_CACHE_PATH="$work/modules"
unset JAVA_TOOL_OPTIONS
filter=InteropTests/writeForAndroid; [ "$1" = android ] && filter=InteropTests/readFromAndroid
swift test --package-path "$work/repo/Packages/Messaging" --scratch-path "$work/build" --cache-path "$work/cache" --filter "$filter"
if [ "$1" = ios ]; then (cd "$work/io" && rm -f "$EPI_ROOT/interop/ios.zip" && zip -qrX "$EPI_ROOT/interop/ios.zip" ios); fi
