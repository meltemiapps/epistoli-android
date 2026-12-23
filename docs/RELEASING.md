# Releasing

1. Raise `epistoli.versionCode` (and `versionName`) in `gradle.properties`. Every upload to Google Play needs a new, higher code. "Welcome back" relies on it too: it tells an update from a new installation by the version code.
2. `scripts/test.sh quick`, then `phone`, `tablet` and `soak`, with one emulator at a time (`scripts/emulator.sh stop` in between).
3. `scripts/release.sh` builds the signed bundle in `build/release/` and checks it.
4. Upload the bundle in Play Console.

**The upload key** is `build/release/upload.jks`, with its passwords in `build/release/signing.properties`. Both are gitignored. Keep a copy of both somewhere safe outside this computer. With Play App Signing, Google holds the key that phones check, so a lost upload key can be replaced through Play Console, but it takes a request.
