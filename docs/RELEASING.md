# Releasing

1. Raise `epistoli.versionCode` (and `versionName`) in `gradle.properties`. Every upload to Google Play needs a new, higher code. "Welcome back" relies on it too: it tells an update from a new installation by the version code.
2. `scripts/test.sh quick`, then `phone`, `tablet` and `soak`, with one emulator at a time (`scripts/emulator.sh stop` in between).
3. `scripts/release.sh` builds the signed bundle in `build/release/` and checks it.
4. Upload the bundle in Play Console.

**The Google Drive key** is in `drive.properties` at the top of the project (gitignored; `DRIVE_API_KEY=…`). `scripts/release.sh` stops without it. Google accepts sign-in and the key only from registered copies of the app. Phones that install from Google Play have a copy signed by **Google's app signing key**, so in Google Cloud both certificates must be registered, the upload key's and the app signing key's (Play Console, App integrity), each as an Android OAuth client and in the API key's list of Android apps.

**The upload key** is `keys/upload.jks`, with its passwords in `keys/signing.properties`. Both are gitignored, and outside `build/`, so `./gradlew clean` or deleting `build/` leaves them alone. `git clean -x` would delete them. Keep a copy of both somewhere safe outside this computer. With Play App Signing, Google holds the key that phones check, so a lost upload key can be replaced through Play Console, but it takes a request. A new upload key has a new certificate: register its SHA-1 in Google Cloud in place of the old one (above).
