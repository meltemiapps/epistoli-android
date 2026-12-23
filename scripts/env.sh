# Source this before every command. It keeps all caches, SDK files, emulator images and temporary
# files next to the project, so on the same disk. If that is an external disk and it isn't there, it waits;
# nothing falls back to the internal disk.
# On CI (GitHub-hosted runners) EPISTOLI_CI=1 leaves the runner's own locations alone.
if [ -z "${EPISTOLI_CI:-}" ]; then
  DEV="${EPISTOLI_DEV:-$(cd "$(dirname "${BASH_SOURCE[0]:-$0}")/../.." && pwd)}"
  _vol="$(printf '%s' "$DEV" | cut -d/ -f1-3)"
  _n=0
  until case "$_vol" in /Volumes/*) mount | grep -q " on $_vol ";; esac; do
    _n=$((_n+1)); [ $_n -gt 120 ] && { echo "SSD not mounted at $_vol after an hour" >&2; exit 75; }
    echo "SSD not mounted; waiting 30 s ($_n)" >&2; sleep 30
  done
  export EPI_ROOT="$DEV/epistoli-android" EPI_CACHE="$DEV/.android-epistoli"
  export JAVA_HOME="${JAVA_HOME_21:-/opt/homebrew/opt/openjdk@21}"
  export ANDROID_HOME="$EPI_CACHE/sdk"; export ANDROID_SDK_ROOT="$ANDROID_HOME"
  export ANDROID_USER_HOME="$EPI_CACHE/android-user" ANDROID_EMULATOR_HOME="$EPI_CACHE/android-user"
  # Its own emulator port and adb server, so other projects' emulators are never touched.
  export EPI_EMULATOR_PORT=5570; export ANDROID_SERIAL="emulator-$EPI_EMULATOR_PORT" ANDROID_ADB_SERVER_PORT=5147
  export ANDROID_AVD_HOME="$EPI_CACHE/avd" ANDROID_TMP="$EPI_CACHE/tmp/emulator"
  export GRADLE_USER_HOME="$EPI_CACHE/gradle"
  export GOPATH="$EPI_CACHE/go" GOCACHE="$EPI_CACHE/go-build" GOMODCACHE="$EPI_CACHE/go/pkg/mod"
  export GOENV=off GOTELEMETRY=off GOTOOLCHAIN=local
  export TMPDIR="$EPI_CACHE/tmp/" XDG_CACHE_HOME="$EPI_CACHE/xdg" XDG_CONFIG_HOME_ANDROID="$EPI_CACHE/xdg-config"
  export JAVA_TOOL_OPTIONS="-Duser.home=$EPI_CACHE/home -Djava.io.tmpdir=$EPI_CACHE/tmp"
  export PATH="$JAVA_HOME/bin:$ANDROID_HOME/platform-tools:$ANDROID_HOME/emulator:$ANDROID_HOME/cmdline-tools/latest/bin:$GOPATH/bin:$PATH"
  mkdir -p "$ANDROID_HOME" "$ANDROID_USER_HOME" "$ANDROID_AVD_HOME" "$ANDROID_TMP" "$GRADLE_USER_HOME" \
    "$GOPATH" "$GOCACHE" "$TMPDIR" "$XDG_CACHE_HOME" "$EPI_CACHE/home"
else
  export EPI_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]:-$0}")/.." && pwd)" EPI_CACHE="${RUNNER_TEMP:-/tmp}"
fi
