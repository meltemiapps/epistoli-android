package com.meltemiapps.epistoli

import android.content.Intent
import android.net.Uri
import androidx.core.net.toUri
import com.meltemiapps.epistoli.core.MessageContent
import java.time.Instant
import java.time.temporal.ChronoUnit

/**
 * "Report": a pre-filled email to the support address, opened in the person's own mail app, so they see
 * and can edit everything. No message content is included unless they switch it on.
 */
class ReportEmail(val to: String, val subject: String, val body: String) {
    class Line(val sentAt: Double, val sender: String, val text: String)

    val intent: Intent get() = Intent(Intent.ACTION_SENDTO, uri)
    val uri: Uri get() = "mailto:${Uri.encode(to, "@")}?subject=${Uri.encode(subject)}&body=${Uri.encode(body)}".toUri()

    companion object {
        const val MESSAGE_LIMIT = 20

        fun make(to: String, app: String, contact: String?, fingerprint: String?, chat: String?, messages: List<Line>?, version: String): ReportEmail {
            val lines = mutableListOf("I'd like to report ${contact?.let { "a contact, $it," } ?: "a chat"} in $app.", "", "What happened:", "", "", "---")
            contact?.let { lines += "Contact (as named on my phone): $it" }
            fingerprint?.let { lines += "Their key fingerprint: $it" }
            chat?.let { lines += "Chat: $it" }
            lines += "App: ${Brand.ASCII_NAME} $version for Android"
            if (messages == null) lines += listOf("", "No messages are included.")
            else {
                lines += listOf("", "Messages I chose to include (the last ${minOf(messages.size, MESSAGE_LIMIT)}):")
                messages.takeLast(MESSAGE_LIMIT).mapTo(lines) { "[${Instant.ofEpochSecond(it.sentAt.coerceIn(-1e11, 1e11).toLong()).truncatedTo(ChronoUnit.SECONDS)}] ${it.sender}: ${it.text}" }
            }
            return ReportEmail(to, "Report: ${contact ?: chat ?: "a problem"}", lines.joinToString("\n"))
        }

        fun text(c: MessageContent) = when (c) {
            is MessageContent.Text -> c.text
            is MessageContent.Attachment -> "[attachment: ${c.info.name}]"
            is MessageContent.PgpSetting -> "[PGP turned ${if (c.on) "on" else "off"}]"
        }
    }
}
