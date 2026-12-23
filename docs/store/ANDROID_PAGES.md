# Android wording for the privacy, support and terms pages

The live pages speak only of iPhone, iPad and iCloud. Add this before a public Android release. It isn't published yet. The part marked *with Drive* applies only once Google Drive delivery is on.

## Privacy policy: "On Android"

- **What we collect:** nothing, as on iPhone.
- **Your key** is made on your phone and kept there, wrapped by a key in the Android Keystore. Contacts and chats are in an encrypted database. Android's own backups and phone-to-phone transfers leave them out.
- **Key backup:** if you make one, your key and contacts are encrypted with your passphrase and saved to a file you choose, for example in your own Google Drive. Nobody can open it without the passphrase, including us.
- **Camera:** used only to scan a contact's QR code. The picture is processed on the phone and isn't stored or sent.
- *Until Drive is on:* **Chats** stay on your phone. This version sends them nowhere.
- **Photos and files:** only the ones you pick are read. The app has no permission to look at the rest.
- **Deleting:** Settings › Backup › Erase key from this device, or uninstall the app and leave "Keep app data" unticked. Delete the backup in the app or where you saved it.
- *With Drive:* **Chats** are kept in the Google Drive of the person who wrote each message, in folders only this app made. Anyone who has a folder's link can read what's in it, which is encrypted while PGP is on. A chat folder's link is given only inside encrypted invitations. The link of one more folder, which holds only those invitations, is part of your contact code, so anyone who has your code can list them but not read them. Messages are removed from the sender's Drive after 90 days.
- *With Drive:* **What contacts may see:** the owner of a Drive folder. That can include the name, and possibly the email address, of your Google account. (Confirm by testing before publishing this line.)
- *With Drive:* Google's handling of Drive data is covered by Google's own privacy policy.

## Support: "On Android"

- Back up: Settings › Backup › Back up now. Write down the six words, type them back, then choose where to save the file.
- Restore: on the first screen, tap "Restore from a backup file", choose the file and type the words.
- An iPhone backup can't be moved to Android from iCloud, because the iPhone app doesn't save it as a file.
- *Until Drive is on:* this version doesn't deliver messages to other phones.

## Terms

Replace "kept in iCloud" with "kept in the users' own cloud storage".
