package com.meltemiapps.epistoli

/** Brand strings. Each is set once: in gradle.properties, or (the Greek name) in res/values/brand.xml. */
object Brand {
    const val ASCII_NAME = BuildConfig.ASCII_NAME
    const val SUPPORT_EMAIL = BuildConfig.SUPPORT_EMAIL
    const val TERMS_URL = BuildConfig.TERMS_URL
    const val VERSION = "${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})"
}

/** What Google and contacts can find out. The same facts as in the privacy policy and docs/DRIVE_TRANSPORT.md. */
object DriveCopy {
    const val WHO_AND_WHEN = "Google can see who you message and when, as Apple can on iPhone. It can't read your messages, photos or files while PGP is on."
    const val CONTACTS = "Anyone who has your code, or is in a group with you, can find out the name, photo and email address of your Google account."
    const val PGP_OFF = "Google can read new messages, photos and files in this chat, and so can anyone who gets hold of the chat's link."
}

object PrivacyCopy {
    val text = listOf(
        "PGP for new chats: on. You can switch it off per chat.",
        "Your messages wait in your own Google Drive and travel over TLS. We have no server and receive nothing.",
        DriveCopy.WHO_AND_WHEN,
        "With PGP off, Google can read that chat.",
        DriveCopy.CONTACTS,
        "No analytics, ads or tracking.",
        "A key backup, if you make one, goes only to the file you choose, locked with your passphrase.",
    ).joinToString(" ")
}
