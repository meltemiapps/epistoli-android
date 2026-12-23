#!/usr/bin/env bash
# Builds the signed bundle for Google Play and checks it: build/release/epistoli-<version>-<code>.aab
# Needs build/release/signing.properties and the upload key (never committed; see docs/RELEASING.md).
set -euo pipefail
. "$(dirname "$0")/env.sh"
cd "$EPI_ROOT"
[[ -f build/release/signing.properties ]] || { echo "release: build/release/signing.properties is missing" >&2; exit 1; }
prop() { sed -n "s/^epistoli\.$1=//p" gradle.properties; }
out="build/release/epistoli-$(prop versionName)-$(prop versionCode).aab"
./gradlew --console=plain -q :app:bundleRelease
cp app/build/outputs/bundle/release/app-release.aab "$out"
"$JAVA_HOME/bin/jarsigner" -verify "$out" | grep -q 'jar verified' || { echo "release: the bundle isn't signed" >&2; exit 1; }
scripts/check_bundle.sh "$out"
cp app/build/outputs/mapping/release/mapping.txt "build/release/mapping-$(prop versionCode).txt"
shasum -a 256 "$out"
