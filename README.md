# Επιστολή (Epistoli) for Android

An open-source, serverless family messenger for Android phones and tablets. The iPhone and iPad app is [epistoli-ios](https://github.com/meltemiapps/epistoli-ios).

Messages travel through each person's own Google Drive: [docs/DRIVE_TRANSPORT.md](docs/DRIVE_TRANSPORT.md).

> **What Google can see.** Google can see who talks to whom and when, as Apple can on iPhone. It can't read messages, photos or files while PGP is on, which it is unless someone turns it off for a chat. With PGP off, Google can read that chat. Anyone who has your code, or is in a group with you, can find out the name, photo and email address of your Google account.

> **Not yet tried with real Google accounts.** The tests use a pretend Google Drive that enforces the same rules.

- Kotlin and Jetpack Compose. Android 9 or later.
- OpenPGP end-to-end encryption, on by default, with the same library (GopenPGP) and the same formats as the iPhone app.
- Google's access is limited to files the app itself made (`drive.file`), asked for through Google's sign-in library, the only part that isn't free software.
- No analytics, crash reporting, ads, tracking or developer server. Two permissions: internet, and the camera for scanning QR codes.

## What works with the iPhone app

| | |
|---|---|
| Key backup files | Each app restores the other's |
| "My code" (QR, version 2) | Each app reads the other's |
| Messages, attachments, groups, invitations | Each app decrypts and verifies the other's |
| Sending a message between an iPhone and an Android phone | **Not yet.** Android uses Google Drive and the iPhone uses iCloud: [docs/IOS_DRIVE_PLAN.md](docs/IOS_DRIVE_PLAN.md) |

The first three are tested with files written by each app's own code (`interop/`, `scripts/interop.sh`).

## Building

Needs JDK 21, Go 1.27.4, and the Android SDK with platform 37.2 and NDK 29.0.14206865.

```sh
. scripts/env.sh               # keeps every cache beside the project, in ../.android-epistoli
scripts/build_gopenpgp.sh      # builds GopenPGP reproducibly and checks it against scripts/gopenpgp.lock
./gradlew :app:assembleDebug
scripts/test.sh quick          # then: phone, tablet, soak
```

Contacts' Drive folders are read with an API key. Put yours in `drive.properties` at the top of the project, as `DRIVE_API_KEY=…`. It is ignored by git, and `scripts/release.sh` stops without it. Everything else, tests included, builds without one. Google also needs an OAuth client for your own package name and signing certificate.

`vendor/` is generated and not committed. Brand strings live only in `gradle.properties` and `res/values/brand.xml`.

| Folder | |
|---|---|
| `app/` | The app. `src/hooks` holds demo data, the pretend Google Drive and strict mode, left out of release builds |
| `Bridge/` | The small Go layer over GopenPGP: the iPhone app's, plus hidden recipients and a limit on unpacked size |
| `interop/` | Files each app wrote for the other to read |
| `soaktest/` | Soak test and screenshots, run from outside the app |
| `docs/` | Formats, transport design, store texts |

CI runs the Go tests, unit tests, lint and a release build with its checks. The tests that need a phone run locally with `scripts/test.sh`.

## Licence

GPL-3.0-only, with an additional permission under section 7. See `LICENSE`.

**Exception for Google's sign-in library.** Meltemi Apps, the copyright holder, allows Epistoli for Android to be linked or combined with Google Play services' `play-services-auth` and the `com.google.android.gms` libraries it depends on, and the result to be distributed. Those libraries aren't free software (Android Software Development Kit License). The full wording is at the end of `LICENSE`. It covers no other library.

Third-party components and their licences are in `docs/THIRD_PARTY_NOTICES.md`.

Επιστολή™ and Epistoli™ are trademarks of Meltemi Apps. The GPL covers the code, not the name.
