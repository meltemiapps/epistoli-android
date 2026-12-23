#!/usr/bin/env bash
# The two test devices, one at a time: emulator.sh start phone|tablet | stop
# Everything (image, data, temporary files) stays in the project's cache on the SSD.
set -euo pipefail
. "$(dirname "$0")/env.sh"
image="system-images;android-37.2;google_apis_ps16k;arm64-v8a"
pidfile="$EPI_CACHE/emulator.pid"
adb="$ANDROID_HOME/platform-tools/adb"
running() { [ -f "$pidfile" ] && kill -0 "$(cat "$pidfile")" 2>/dev/null; }
case "${1:-}" in
  start)
    running && { echo "an emulator is already running: stop it first" >&2; exit 1; }
    case "${2:-}" in
      phone)  name=epistoli_phone;  width=1080; height=2400; density=420; ram=3072 ;;
      tablet) name=epistoli_tablet; width=1600; height=2560; density=320; ram=3072 ;;
      *) echo "phone or tablet" >&2; exit 2 ;;
    esac
    config="$ANDROID_AVD_HOME/$name.avd/config.ini"
    if [ ! -f "$config" ]; then
      mkdir -p "$ANDROID_AVD_HOME"
      echo no | "$ANDROID_HOME/cmdline-tools/latest/bin/avdmanager" --silent create avd -n "$name" -k "$image" -p "$ANDROID_AVD_HOME/$name.avd"
      cat >> "$config" <<INI
hw.lcd.width=$width
hw.lcd.height=$height
hw.lcd.density=$density
hw.ramSize=$ram
hw.keyboard=yes
hw.camera.back=virtualscene
hw.gpu.enabled=yes
hw.gpu.mode=auto
disk.dataPartition.size=6G
INI
    fi
    mkdir -p "$ANDROID_TMP"
    nohup "$ANDROID_HOME/emulator/emulator" -avd "$name" -port "$EPI_EMULATOR_PORT" -no-window -no-audio -no-boot-anim -no-snapshot -no-metrics ${EMULATOR_EXTRA:-} > "$EPI_CACHE/tmp/emulator.log" 2>&1 &
    echo $! > "$pidfile"
    for _ in $(seq 180); do
      [ "$("$adb" shell getprop sys.boot_completed 2>/dev/null | tr -d '\r')" = 1 ] && {
        # The computer's keyboard is attached, so the on-screen one stays out of the tests' way.
        "$adb" shell settings put secure show_ime_with_hard_keyboard 0
        echo "$name is ready"; exit 0; }
      running || { tail -20 "$EPI_CACHE/tmp/emulator.log" >&2; exit 1; }
      sleep 1
    done
    echo "$name didn't start in 3 minutes" >&2; exit 1 ;;
  stop)
    if running; then
      pid=$(cat "$pidfile"); "$adb" emu kill >/dev/null 2>&1 || kill "$pid"
      for _ in $(seq 60); do kill -0 "$pid" 2>/dev/null || break; sleep 1; done
      kill -0 "$pid" 2>/dev/null && { echo "the emulator (process $pid) is still running" >&2; exit 1; }
    fi
    rm -f "$pidfile"
    "$adb" kill-server >/dev/null 2>&1 || true; echo stopped ;;
  *) echo "start phone|tablet, or stop" >&2; exit 2 ;;
esac
