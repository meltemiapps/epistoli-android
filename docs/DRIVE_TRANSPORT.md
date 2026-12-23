# Google Drive transport

**Status: designed, built and tested against a pretend Drive. Not switched on.** Version 1.0.0 uses the loopback transport, so messages stay on the phone. Turning Drive on needs a Google Cloud project and a sign-in step (below). Nothing here has been tried against the real Google Drive yet.

Messages travel through each person's own Google Drive. There is no server of ours. Envelopes, blobs and invitations are the same as on every other transport (`WIRE_FORMAT.md`): signed always, and encrypted to every member while PGP is on.

Code: `app/src/main/java/com/meltemiapps/epistoli/drive/`. `DriveTransport` implements the same `Transport` interface as the loopback transport and the iPhone's CloudKit one. `DriveHttp` makes the web calls with Android's own HTTPS and no Google library. Tests: `DriveTransportTest`, `DriveHttpTest` and `MessagingTest.overGoogleDrive`.

## The idea

Everyone writes only to their own Drive, and reads their contacts' folders by link.

| What | Where | Who can read it |
|---|---|---|
| **Door**: one folder, `door-<random>`. Holds invitations, `<uuid>.invite` | Own Drive | Anyone who has its link. The link is in "My code" |
| **Chat folder**: one per chat and writer, `c-<random>`. Holds `<uuid>.json` (envelopes) and `<uuid>.blob` (attachments) | Own Drive | Anyone who has its link. The link is only inside sealed invitations |

Folders are shared as `type: anyone`, `role: reader`, `allowFileDiscovery: false`: readable with the link, not searchable, and writable by nobody else.

**Address.** `gdrive:<folder id>` of the door, or `gdrive:<folder id>/<resource key>` when Drive gives the link one. It isn't a Google account address and can't be turned into one by itself.

## How an invitation reaches the other person

1. Eleni and Alex scan each other's code in person. Each now has the other's key and door.
2. Eleni writes the first message. The app makes a chat folder in her Drive and puts an invitation in **her own** door: `Invitation {v, from, conversation, link}`, signed by her and encrypted to Alex with a hidden recipient, so the file doesn't say who it's for.
3. Alex's app looks at the doors of the people Alex has added. It tries to open each new invitation. The one that opens and carries Eleni's signature gives it the folder's link.
4. Alex's app reads that folder from then on. When Alex answers, the same happens the other way round, with a folder in Alex's Drive.

Both people must have added each other. Someone who isn't a contact can't reach you at all, because your app never looks at their door.

Invitations stay in the door. On iPhone they are deleted after 7 days because they sit in a public database. Here a new phone with a restored key finds its chats again by reading the doors. Messages and attachments are deleted from the sender's Drive after 90 days; phones keep what they have received.

## Scope

**`https://www.googleapis.com/auth/drive.file` only**: files this app made, nothing else in the person's Drive. Google lists it as non-sensitive, needing only basic app verification ([scopes](https://developers.google.com/workspace/drive/api/guides/api-specific-auth)).

Contacts' folders are read with the app's API key and no account. Google says an API key can read files shared with "Anyone on the Internet with this link" ([credentials](https://developers.google.com/workspace/guides/create-credentials)). The person's token is never sent for someone else's folder (tested).

## What each contact can see about the other

| About you | Your contacts | A stranger |
|---|---|---|
| Your name, key and door link | Yes, from your code | Only if someone passes your code on |
| **Your Google account's name, photo or email address** | **Possibly.** Drive files carry an owner. Google says the email address may be left out when the owner hasn't made it visible to the requester ([User](https://developers.google.com/workspace/drive/api/reference/rest/v3/User)), but doesn't say what an API-key reader of a link-shared folder gets. **Must be tested before release**; until then, assume a contact with technical skill can find it. The app never asks for it or shows it | With the door link, the same |
| How many invitations are in your door, and when they were made | Yes, not who they're for | With the door link, the same |
| Times and sizes of your messages in a chat | Yes, for chats they're in | No: the link is only in sealed invitations |
| Message text, names, attachments | Chats they're in | No |
| That you've read their folder, or when | No. Reading is anonymous, though Google sees it | No |

Anyone in a chat could pass the folder's link on. The reader would get ciphertext, times and sizes. If PGP is off for the chat they would get the text too, so the "PGP off" warning must say so before Drive is switched on.

**What Google sees:** which account owns which folders, file times and sizes, and the IP addresses that read them. From that it could work out who talks to whom. With PGP on it can't read messages, names or attachments.

## Why not something else

| Option | Why not |
|---|---|
| Share folders with the other person's Google account | Shows both account addresses to each other, and Google records the relationship. Under `drive.file` the reader also has to pick each file in Google's file picker |
| One shared folder both write to | The same exposure, or a folder anyone with the link can write to |
| `drive.appdata` | Hidden from everyone else, so it can't carry messages |
| `drive.readonly` or `drive` | Lets the app read the person's whole Drive. Google lists both as restricted |
| Our own server to pass on invitations | There is no developer server |

## Limits to know about

- **No instant alerts.** Google can only notify a server, and there isn't one. The app looks when it is open.
- **Shared quota.** All phones share the project's Drive quota. Each look costs one call per contact and per chat folder. Check the quota page in the Cloud console before a wide release.
- **The API key can be taken out of the app.** Restrict it to the Drive API and to this app's package and signing certificate; `DriveHttp` sends both (`X-Android-Package`, `X-Android-Cert`) when it is given them. It opens nothing that isn't already readable by link.
- **Link sharing can be off.** A work or school account may forbid it. Onboarding must then say so.
- **Storage** counts against the sender's own Drive.
- **Changing Google account** means a new door, so a new address. Contacts must scan the new code.

## Left to do before switching it on

1. The Google Cloud project, OAuth client and API key (`build/MORNING.md` has the steps).
2. Sign-in. Google no longer supports custom URI schemes on Android and points to its own library ([native apps](https://developers.google.com/identity/protocols/oauth2/native-app)). That library is proprietary, so shipping it in a GPL-3.0 app needs a decision: as the only copyright holder, Meltemi Apps can add a linking exception.
3. Try it on real accounts, starting with what an API-key reader can see of the owner.
4. An address change for people who set up version 1.0.0 with a `loopback:` address (`IOS_DRIVE_PLAN.md`, point 3, has the same problem).
5. Update the texts that say messages stay on the phone, the privacy policy, the Data safety answers and the "PGP off" warning.
