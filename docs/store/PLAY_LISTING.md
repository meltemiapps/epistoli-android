# Google Play listing: Epistoli 1.0.0

British English. `scripts/listing_check.py` counts the characters.

> **Don't publish 1.0.0 (1) to everyone.** It can't deliver messages to another phone, and the texts below say it can. Use it for internal testing. Publish once Google Drive delivery is on (`docs/DRIVE_TRANSPORT.md`).

## Texts

| Field | Text | Limit |
|---|---|---|
| App name | Epistoli: Family Messenger | 30 |
| Short description | Encrypted family chats. No accounts to create, no ads, no tracking. | 80 |

The home-screen name is **Επιστολή**.

### Full description (4,000)

<!-- description:start -->
Epistoli (Επιστολή, "letter" in Greek) is a private messenger for families and close friends.

There's no Epistoli account, and we never ask for a phone number or email address. You add someone by scanning the QR code on their phone, in person. That way you both know the key you've saved really belongs to the person in front of you.

PRIVATE BY DESIGN
• Messages, photos and files are encrypted end to end with OpenPGP before they leave your phone.
• Your key is made on your phone and protected by the Android Keystore.
• Chats are delivered through your own Google Drive. We don't run servers, and we can't read your messages.
• No analytics, advertising or tracking. We collect no data.

MADE FOR FAMILIES
• One-to-one chats and family groups of up to 32 people.
• Share photos and files up to 25 MB.
• Each contact shows whether you've checked their key in person.
• If someone's key changes, Epistoli warns you before you write to them.
• Greek and English work side by side, in names and messages alike.

KEEP YOUR KEY SAFE
• Back up your key and contacts with six words that you write down.
• The backup is encrypted on your phone and saved to a file you choose. Nobody can open it without your words, not even us.
• On a new phone, restore with the same six words. Your family sees no key change.

IN YOUR CONTROL
• Block anyone in one tap. Their messages are quietly dropped.
• Report a problem from any chat or contact. A pre-filled email opens in your own mail app, and you see everything before you send it.
• Erase your key from the phone whenever you like.

Epistoli needs Android 9 or later and a Google account for Google Drive. Everyone you chat with needs Epistoli on their own Android phone or tablet.

Epistoli is open source: https://github.com/meltemiapps/epistoli-android
<!-- description:end -->

## Category, price, addresses

| Field | Value |
|---|---|
| App or game | App |
| Category | **Communication** (not Social: Google's extra child-safety declarations are for Social and Dating apps and for anonymous or random chat) |
| Price | Free. No in-app purchases |
| Contains ads | No |
| Email | support@meltemiapps.co.uk |
| Website | https://meltemiapps.github.io/epistoli-ios/ |
| Privacy policy | https://meltemiapps.github.io/epistoli-ios/privacy.html |
| Support | https://meltemiapps.github.io/epistoli-ios/support.html |
| Terms | https://meltemiapps.github.io/epistoli-ios/terms.html |

All four pages are live (checked 23 December 2026), but they describe only iPhone and iCloud. Add the Android wording in `ANDROID_PAGES.md` before any public release.

## Countries

All **except France and China mainland**, as on iPhone:

- **France**: the app ships its own OpenPGP encryption (GopenPGP) and would need an ANSSI declaration.
- **China mainland**: it would need its own encryption and app filings.

## Data safety

| Question | Answer |
|---|---|
| Does your app collect or share any of the required user data types? | **No** |

Why this is right for **1.0.0 (1)**: nothing leaves the phone. The only network address in the app is the Terms page, which opens in the browser.

Why it should still be right **with Drive on**: Google says end-to-end encrypted data that only the sender and recipient can read needn't be declared, and a transfer the person starts themselves isn't "sharing" ([Data safety](https://support.google.com/googleplay/android-developer/answer/10787469)). Two things to settle then:

- A chat with **PGP off** isn't end-to-end encrypted. Its messages, photos and files would have to be declared, or PGP made compulsory on Android.
- If Google's sign-in library is added, check what that library itself collects.

Then the form asks about account creation: **my app doesn't let people create an account**.

Reports go through the person's own mail app, sent by them.

## Content rating (IARC questionnaire)

Category: **Social networking, forums, blogs and UGC sharing**, or "All other app types" if the form doesn't offer it. The form changes: read each question before answering.

| Question | Answer |
|---|---|
| Violence, fear, sexuality, gambling, language, controlled substances, crude humour in the app itself | No to all |
| Can users interact or exchange content? | **Yes** |
| Can users block other users? | Yes |
| Can users report other users or content? | Yes, by email from any chat or contact |
| Is the chat moderated? | No. It's end-to-end encrypted |
| Are interactions limited to invited friends? | **No**, to be exact: you add people by scanning or pasting their code, and a group also introduces its members to each other, so someone can meet a person they didn't invite. There is no search, no directory and no way for a stranger to write first |
| Does it share the user's location with other users? | No |
| Can users buy digital goods? | No |
| Is it a web browser, a search engine, a news or an educational app? | No |

## App content declarations

| Declaration | Answer |
|---|---|
| Ads | No |
| App access | All of the app can be used without a login. In the note for the reviewer: "To add a contact, scan or paste the code of a second phone. Version 1.0.0 doesn't deliver messages to the other phone yet; every chat says so." |
| Target audience | 13 and over. Choosing younger groups brings in Google's Families rules |
| News, health, financial features, government | None |
| Advertising ID | Not used. The permission isn't in the app |
| Encryption (US export laws) | The app uses standard published encryption and is open source. Read the statement and accept it yourself |

## Graphics

| | Size | File |
|---|---|---|
| Icon | 512 × 512 | `graphics/icon-512.png` |
| Feature graphic | 1024 × 500 | `graphics/feature-1024x500.png` |
| Phone | 1080 × 1920 | `screenshots/phone/01` to `05` |
| Tablet, 7 and 10 inch | 1600 × 2560 | `screenshots/tablet/01` to `05` |

All show made-up people (demo build). The other pictures in those folders show every remaining screen and aren't for the store.

## What applies before release

Read on Google's own pages in December 2026. Your account's type isn't known here.

| Rule | For Epistoli |
|---|---|
| **Personal account made after 13 November 2023**: a closed test with at least 12 testers for 14 days in a row before production ([testing](https://support.google.com/googleplay/android-developer/answer/14151465)) | Check the account type and date in Play Console. The page speaks only of personal accounts. Internal testing is open to all accounts |
| **Target Android 16 (API 36) or higher** ([target](https://developer.android.com/google/play/requirements/target-sdk)) | Met: 37 |
| **16 KB memory pages** ([page sizes](https://developer.android.com/guide/practices/page-sizes)) | Met: checked in every library in the bundle, and tested on a 16 KB emulator |
| **User content**: terms before use, reporting and blocking in the app ([UGC](https://support.google.com/googleplay/android-developer/answer/9876937)) | Met: the Terms line is on every first-run screen; block and report are in every chat and contact |
| **Developer verification** in some countries now, everywhere in 2027 ([verification](https://developer.android.com/developer-verification)) | Check the status in Play Console |
