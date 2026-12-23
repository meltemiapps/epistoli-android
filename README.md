# Επιστολή (Epistoli) for Android

An open-source, serverless family messenger for Android phones and tablets. The iPhone and iPad app is [epistoli-ios](https://github.com/meltemiapps/epistoli-ios).

> **Version 1.0.0 doesn't deliver messages to other phones yet.** Keys, contacts, chats, groups, attachments and backups all work, but messages stay on the phone. Delivery through each person's own Google Drive is designed and built, and waits for its sign-in: [docs/DRIVE_TRANSPORT.md](docs/DRIVE_TRANSPORT.md).

- Kotlin and Jetpack Compose. Android 9 or later.
- OpenPGP end-to-end encryption, on by default, with the same library (GopenPGP) and the same formats as the iPhone app.
- No analytics, crash reporting, ads, tracking or developer server. Two permissions: internet, and the camera for scanning QR codes.

## What works with the iPhone app

| | |
|---|---|
| Key backup files | Each app restores the other's |
| "My code" (QR, version 2) | Each app reads the other's |
| Messages, attachments, groups, invitations | Each app decrypts and verifies the other's |
| Sending a message between an iPhone and an Android phone | **Not yet.** They need a delivery service both can use: [docs/IOS_DRIVE_PLAN.md](docs/IOS_DRIVE_PLAN.md) |

The first three are tested with files written by each app's own code (`interop/`, `scripts/interop.sh`).

## Building

Needs JDK 21, Go 1.27.4, and the Android SDK with platform 37.2 and NDK 29.0.14206865.

```sh
. scripts/env.sh               # keeps every cache beside the project, in ../.android-epistoli
scripts/build_gopenpgp.sh      # builds GopenPGP reproducibly and checks it against scripts/gopenpgp.lock
./gradlew :app:assembleDebug
scripts/test.sh quick          # then: phone, tablet, soak
```

`vendor/` is generated and not committed. Brand strings live only in `gradle.properties` and `res/values/brand.xml`.

| Folder | |
|---|---|
| `app/` | The app. `src/hooks` holds demo data and strict mode, left out of release builds |
| `Bridge/` | The small Go layer over GopenPGP: the iPhone app's, plus hidden recipients and a limit on unpacked size |
| `interop/` | Files each app wrote for the other to read |
| `soaktest/` | Soak test and screenshots, run from outside the app |
| `docs/` | Formats, transport design, store texts |

CI runs the Go tests, unit tests, lint and a release build with its checks. The tests that need a phone run locally with `scripts/test.sh`.

## Licence

GPL-3.0-only. See `LICENSE`. Third-party components and their licences are in `docs/THIRD_PARTY_NOTICES.md`.

Επιστολή™ and Epistoli™ are trademarks of Meltemi Apps. The GPL covers the code, not the name.
