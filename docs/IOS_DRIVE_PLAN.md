# What iOS 1.1 must add so iPhone and Android can message each other

Today the two apps already understand each other's **formats**: contact codes, messages, attachments, groups, invitations and key backups, tested in both directions with files made by each app's own code. What they don't share is a **way to deliver**: the iPhone uses iCloud (CloudKit), which Android can't use. Both can use Google Drive.

Nothing in the iOS repository was changed for this plan.

## 1. The Drive transport

Add a `DriveTransport` beside `CloudKitTransport`, behind the existing `Transport` protocol. Follow `DRIVE_TRANSPORT.md` exactly: door and chat folders, file names, link format, limits, API key for reading, token only for one's own files. Port `DriveTransportTest` and `DriveHttpTest`.

## 2. Google sign-in on iPhone

- An iOS OAuth client in the **same** Google Cloud project, with only the `drive.file` scope.
- The system sign-in sheet (`ASWebAuthenticationSession`) with PKCE works without Google's library.
- Keep the refresh token in the Keychain, this device only.
- Ask only when someone adds an Android contact. A family with only iPhones never needs a Google account.

## 3. One person, two addresses

This is the hard part. A contact code holds **one** address, and an iPhone user's is `icloud:…`. An Android phone can't reach that, so the iPhone user also needs a `gdrive:` address. If the same key turns up under a second address, iOS refuses it ("this key belongs to another contact"). Android 1.0.0 (2) takes a new address in place of the old one, only from the person's own code, and for a contact checked in person only by scanning (`DRIVE_TRANSPORT.md`, "Changing address"). Neither keeps two addresses.

Proposal: **contact code version 3**, which holds a list of addresses. Everything else stays as in version 2.

- A contact has one key and one or more addresses. A new address is accepted only from a code scanned in person, or from a message signed by the contact's current key.
- The conversation ID of a one-to-one chat is made from both addresses, so it must not change when an address is added. Keep using each person's **first** address in it.
- `from` in envelopes and payloads stays the first address too.
- Both apps must read version 3 before either one shows it. Version 2 apps say "made by a newer version" when they scan one.
- Backups keep `address` as the first one and add an optional list. Check how iOS 1.0 treats an unknown field before relying on it.

## 4. Mixed groups

A group can have members on iCloud and on Drive. The messenger already makes one envelope for everyone. The app must hand it to each transport that has members: CloudKit for those with only `icloud:`, Drive for those with `gdrive:`. A member reached by both gets a duplicate, which both apps already skip.

Someone with only `icloud:` can't reach someone with only `gdrive:`. The app should say so when the group is made.

## 5. A fix for iOS 1.0 to make first

Found by reading the code, **not reproduced**: the iPhone app stores a message's counter with `Int64(message.lamport)`. `lamport` is a `UInt64`, and I found no upper limit on what is accepted. A contact who sends a value above `Int64.max` would then crash the app, and since the message stays in the inbox, possibly at every start. Only someone already added as a contact could do it.

A fixed maximum isn't enough. Someone could send the highest accepted value, and every reply would then be one above it: refused by everyone, so the chat is dead. Android therefore refuses a counter that is above 2^62 **or more than 2^32 ahead of the chat's own** (tested). iOS should do both. Until it does, an iPhone in such a chat can jump further than Android accepts, and Android then refuses its messages in that chat.

Three smaller ones, also found by reading and fixed on Android:

- An attachment is stored under the ID its sender chose, and a second one with the same ID replaces it (`INSERT OR REPLACE`). A contact who learns an ID, for example in a group, could swap someone else's file. Android stores it under the message's ID.
- Nothing limits how far a compressed OpenPGP message may unpack, so a small one could fill the memory. Android's bridge has `DecryptAndVerifyLimited` for this.
- `sentAt` can be any number. Android accepts dates from 1970 to 9999.

## 6. Texts and store pages

Privacy policy, App Privacy answers, support page and review notes all say iCloud only. They must also describe Google Drive, for people who switch it on.

## Order of work

1. The counter fix.
2. Contact code version 3 and several addresses per contact, on both apps, with shared test files.
3. Android: Drive tried on real accounts (sign-in and transport are built).
4. iOS: sign-in and Drive transport.
5. Mixed one-to-one chats, then mixed groups.
6. Texts, store answers, release of both.
