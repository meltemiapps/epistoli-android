#!/usr/bin/env bash
# Builds the signed bundle for Google Play and checks it: build/release/epistoli-<version>-<code>.aab
# Needs keys/signing.properties and keys/upload.jks (never committed; see docs/RELEASING.md).
set -euo pipefail
. "$(dirname "$0")/env.sh"
cd "$EPI_ROOT"
[[ -f keys/signing.properties && -f keys/upload.jks ]] || { echo "release: keys/signing.properties or keys/upload.jks is missing" >&2; exit 1; }
grep -q '^DRIVE_API_KEY=.' drive.properties 2>/dev/null || { echo "release: drive.properties has no DRIVE_API_KEY, so no messages could be read" >&2; exit 1; }
prop() { sed -n "s/^epistoli\.$1=//p" gradle.properties; }
out="build/release/epistoli-$(prop versionName)-$(prop versionCode).aab"
mkdir -p build/release
./gradlew --console=plain -q :app:bundleRelease
cp app/build/outputs/bundle/release/app-release.aab "$out"
"$JAVA_HOME/bin/jarsigner" -verify "$out" | grep -q 'jar verified' || { echo "release: the bundle isn't signed" >&2; exit 1; }
scripts/check_bundle.sh "$out"
scripts/check_bundle.sh --drive-key "$out"
cp app/build/outputs/mapping/release/mapping.txt "build/release/mapping-$(prop versionCode).txt"
shasum -a 256 "$out"
"$JAVA_HOME/bin/keytool" -printcert -jarfile "$out" 2>/dev/null | grep -E 'SHA1:'
