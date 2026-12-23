package com.meltemiapps.epistoli

/** Brand strings. Each is set once: in gradle.properties, or (the Greek name) in res/values/brand.xml. */
object Brand {
    const val ASCII_NAME = BuildConfig.ASCII_NAME
    const val SUPPORT_EMAIL = BuildConfig.SUPPORT_EMAIL
    const val TERMS_URL = BuildConfig.TERMS_URL
    const val VERSION = "${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})"
}

/** Features the screens may only mention once they ship, so nothing promises what this build can't do. */
object Features {
    /** Messages travel through the people's own Google Drive (docs/DRIVE_TRANSPORT.md). Off: they stay on this phone. */
    const val GOOGLE_DRIVE = false
}

/** Shown in every chat until messages can be delivered. */
const val NOT_DELIVERED = "Not delivered yet: this version keeps messages on this device. Nobody else receives them."

object PrivacyCopy {
    fun text(googleDrive: Boolean = Features.GOOGLE_DRIVE): String = listOf(
        "PGP for new chats: on. You can switch it off per chat.",
        if (googleDrive) "Every message also travels over TLS." else "",
        "No accounts, analytics, ads or tracking.",
        if (googleDrive) "Nothing leaves your phone except to the people you message, through your own Google Drive."
        else "This version keeps messages on this phone: sending to other phones comes with Google Drive in a later version.",
        "A key backup, if you make one, goes only to the file you choose, locked with your passphrase.",
    ).filter { it.isNotEmpty() }.joinToString(" ")
}
