# Google Drive transport

**Status: switched on in 1.0.0 (2). Tested against a pretend Google Drive that answers the same web requests and enforces the same rules. Not yet tried with real Google accounts:** see "Untested" at the end.

Messages travel through each person's own Google Drive. There is no server of ours. Envelopes, blobs and invitations are the same as on every other transport (`WIRE_FORMAT.md`): signed always, and encrypted to every member while PGP is on.

Code: `app/src/main/java/com/meltemiapps/epistoli/drive/`. `DriveTransport` implements the same `Transport` interface as the iPhone's CloudKit one. `DriveHttp` makes the web calls with Android's own HTTPS. `DriveSignIn` is the only use of a Google library. `DriveState` is what the phone remembers, in the encrypted database. Tests: `DriveTransportTest`, `DriveHttpTest`, `DriveMessagingTest` and `FlowTest`, the last two over `FakeDriveServer` (`src/hooks`, not in the shipping app).

## The idea

Everyone writes only to their own Drive, and reads their contacts' folders by link.

| What | Where | Who can read it |
|---|---|---|
| **Door**: one folder, `door-<random>`. Holds invitations, `<uuid>.invite` | Own Drive | Anyone who has its link. The link is in "My code" |
| **Chat folder**: one per chat and writer, `c-<random>`. Holds `<uuid>.json` (envelopes) and `<uuid>.blob` (attachments) | Own Drive | Anyone who has its link. The link is only inside sealed invitations |

Folders are shared as `type: anyone`, `role: reader`, `allowFileDiscovery: false`: readable with the link, not searchable, and writable by nobody else.

**Address.** `gdrive:<folder id>` of the door, or `gdrive:<folder id>/<resource key>` when Drive gives the link one. It isn't a Google account address, but anyone who has it can ask Google who owns the folder (below).

## How an invitation reaches the other person

1. Eleni and Alex scan each other's code in person. Each now has the other's key and door.
2. Eleni writes the first message. The app makes a chat folder in her Drive and puts an invitation in **her own** door: `Invitation {v, from, conversation, link}`, signed by her and encrypted to Alex with a hidden recipient, so the file doesn't say who it's for.
3. Alex's app looks at the doors of the people Alex has added. It tries to open each new invitation. The one that opens and carries Eleni's signature gives it the folder's link.
4. Alex's app reads that folder from then on. When Alex answers, the same happens the other way round, with a folder in Alex's Drive.

Both people must have added each other. Someone who isn't a contact can't reach you at all, because your app never looks at their door.

Invitations stay in the door. On iPhone they are deleted after 7 days because they sit in a public database. Here a new phone with a restored key finds its chats again by reading the doors. Messages and attachments are deleted from the sender's Drive after 90 days; phones keep what they have received.

## Scope

**`https://www.googleapis.com/auth/drive.file` only**: files this app made, nothing else in the person's Drive. Google lists it as non-sensitive, needing only basic app verification ([scopes](https://developers.google.com/workspace/drive/api/guides/api-specific-auth)).

The person gives it on Google's own screen, through Google Play services (`AuthorizationClient`). The app gets an access token that lasts an hour, asks Play services for a new one when needed, and never sees a password. It also asks Drive for the account's address (`about.get`), only to ask for the same account again and to show it to its owner in Settings. That address stays on the phone, in the encrypted database.

Contacts' folders are read with the app's API key and no account. The key is limited to this app, so every request with it also carries the app's package name and signing certificate (`X-Android-Package`, `X-Android-Cert`), read from the installed app: Google Play's copy has another certificate than one signed here. Google says an API key can read files shared with "Anyone on the Internet with this link" ([credentials](https://developers.google.com/workspace/guides/create-credentials)). The person's token is never sent for someone else's folder (tested).

## What each contact can see about the other

| About you | Your contacts | A stranger |
|---|---|---|
| Your name, key and door link | Yes, from your code | Only if someone passes your code on |
| **Your Google account's name, photo and email address** | **Yes, with some technical skill.** Every Drive file has an owner. Checked on 25 December 2026 with a public sample file of Google's own: reading it with this app's key and no account gave the owner's name, photo and email address. The app never asks for a contact's, and says in several places that they can be found | **Yes, with the door link**, so from your code |
| How many invitations are in your door, and when they were made | Yes, not who they're for | With the door link, the same |
| Times and sizes of your messages in a chat | Yes, for chats they're in | No: the link is only in sealed invitations |
| Message text, names, attachments | Chats they're in | No |
| That you've read their folder, or when | No. Reading is anonymous, though Google sees it | No |

Anyone in a chat could pass the folder's link on. The reader would get ciphertext, times and sizes. If PGP is off for the chat they would get the text too, and the "PGP off" warning says so.

In a group, everyone gets everyone's code, so the same goes for members you haven't met. Someone who doesn't want their usual account found can make a separate Google account for this app.

**What Google sees.** Google can see who talks to whom and when, as Apple can on iPhone: which account owns which folders, file times and sizes, and the IP addresses that read them. With PGP on it can't read messages, names or attachments. With PGP off it can read that chat.

## Why not something else

| Option | Why not |
|---|---|
| Share folders with the other person's Google account | Shows both account addresses to each other, and Google records the relationship. Under `drive.file` the reader also has to pick each file in Google's file picker |
| One shared folder both write to | The same exposure, or a folder anyone with the link can write to |
| `drive.appdata` | Hidden from everyone else, so it can't carry messages |
| `drive.readonly` or `drive` | Lets the app read the person's whole Drive. Google lists both as restricted |
| Our own server to pass on invitations | There is no developer server |

## Limits to know about

- **No instant alerts.** Google can only notify a server, and there isn't one. The app looks when it is open: every 10 seconds while something happens, then less often, down to once a minute.
- **Shared quota.** All phones share the project's Drive quota. Each look costs one call per contact and per chat folder. Check the quota page in the Cloud console before a wide release.
- **The API key can be taken out of the app.** Google restricts it to the Drive API and to this app's package and certificate. It opens nothing that isn't already readable by link.
- **Link sharing can be off.** Work, school and children's accounts may forbid it. The app says so when connecting, and removes the folder it had made.
- **Storage** counts against the sender's own Drive.
- **Restoring a key** needs the same Google account, since the code points to a folder in it. With another account, the person is offered a new code.

## Changing address

Another Google account means a new door, so a new address. The same goes for people who set up 1.0.0 (1), whose `loopback:` address led nowhere. Key, contacts and chats stay. One-to-one chats get a new ID, since it is made from both addresses.

The contact scans the new code. A known key with a new address counts as the same person, with these limits, because the address in a code isn't signed:

- If the contact's key was checked in person, the new code must be scanned in person too. A pasted one is refused.
- A group's member list never moves a contact.
- If the new address already belongs to another contact, it is refused.

**Messages in between.** The phone remembers its own former addresses and its contacts'. A message that carries one still belongs in the same chat if it is signed with that person's key, so what a contact writes before scanning the new code arrives, and so does what they had written before moving. Only the other direction waits: what the person who moved sends reaches a contact once that contact has scanned the new code.

**The old account.** The app can't tidy a Drive it is no longer connected to. What was sent from there stays, readable by link, until the person deletes it there. The app says so before the change.

An iPhone still refuses such a code ("already in use"). It can't reach a `gdrive:` address in any case (`IOS_DRIVE_PLAN.md`).

## When something is missing

| What | What happens |
|---|---|
| Access was taken away at Google, or ran out | Receiving goes on, since it needs no account. Sending says to connect again |
| A chat folder was deleted | The next message makes a new one and invites everyone again |
| A folder is in Drive's bin | It is taken out again. The app looks before writing, at most every five minutes |
| The answer to an upload got lost | The app looks whether the file is there before it says that sending failed |
| The door was deleted for good | The app says the code no longer works, and offers a new one |
| Drive is full, sharing is forbidden, no connection | The message goes back into the text field, with the reason |

## What a hostile contact can't do

Anyone can put anything in their own folder. So:

- Files are fetched one at a time, when it's their turn, and refused by size first. A file that can't be fetched, or that Google won't give out, affects only that message.
- A folder is remembered with the person who named it. Naming someone else's folder doesn't take it over, and links to a door or to one's own folders are refused.
- Each contact can have 60 chat folders looked at, and three for one chat: the newest.
- A message that reuses the ID of another person's message is kept beside it, under an ID made from the sender and that ID.

## Untested

Only real accounts can show these:

1. Google's sign-in screen and `play-services-auth` answering for this app's package and certificate, silent renewal, and `setAccount` picking the same account.
2. Whether an account's own privacy settings change what a reader with only the API key sees of its owner. One public file of Google's showed name, photo and email address; nobody's real chat folder has been looked at.
3. That an API key can list a link-shared folder and download from it as Google's pages suggest, resource keys included.
4. Google's real error answers, limits and delays: how soon a new file shows up in a listing.
5. Phones without Google Play services: the app says it needs them. Seen only as an error code, not on such a phone.
