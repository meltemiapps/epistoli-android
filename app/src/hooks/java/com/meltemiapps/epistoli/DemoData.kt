package com.meltemiapps.epistoli

import android.graphics.*
import androidx.core.graphics.createBitmap
import com.meltemiapps.epistoli.core.*
import com.meltemiapps.epistoli.crypto.PgpPublicKey
import com.meltemiapps.epistoli.crypto.SealedCrypto
import com.meltemiapps.epistoli.drive.DriveTransport
import com.meltemiapps.epistoli.keys.Identity
import com.meltemiapps.epistoli.keys.IdentityStore
import com.meltemiapps.epistoli.keys.KeyBackupContents
import com.meltemiapps.epistoli.messaging.ChatMessage
import java.io.ByteArrayOutputStream
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.util.UUID

/** Store screenshots and tests: the iPhone app's fictional people and chats. Every name and message is made up. */
object DemoData {
    const val PASSPHRASE = "harbor velvet candle ripple pebble lantern"
    private class Person(val name: String, val address: TransportAddress, val key: PgpPublicKey)
    private class Line(val from: Person?, val minutesAgo: Int, val text: String?)

    /** Today at 09:41, the time the screenshots show in the status bar. */
    private fun clock() = LocalDate.now().atTime(LocalTime.of(9, 41)).atZone(ZoneId.systemDefault()).toEpochSecond().toDouble()

    const val ACCOUNT = "eleni@example.com"

    fun seed(env: Environment, server: FakeDriveServer, now: Double = clock(), keyChange: Boolean = false) {
        fun ago(minutes: Int) = now - minutes * 60
        val me = env.identities.create("Eleni", env.connect(server.token(ACCOUNT), null, newCode = true)); env.settled()
        fun person(name: String) = Person(name, DriveTransport.createDoor(server.drive("${UUID.randomUUID()}@example.com")), SealedCrypto.publicKey(SealedCrypto.generateIdentity(IdentityStore.KEY_USER_ID)))
        val grandma = person("Γιαγιά Μαρίνα"); val alex = person("Alex"); val nikos = person("Nikos"); val rena = person("Θεία Ρένα"); val sofia = person("Sofia")
        val day = 60 * 24
        listOf(grandma, alex, nikos, rena, sofia).forEachIndexed { i, p ->
            env.contacts.offer(OfferedKey(p.name, p.address, p.key.fingerprint.hex, p.key.data, KeySource.SCANNED_IN_PERSON, MailboxId.random()), me, ago(day * (30 - i)))
        }
        chat(env, me, listOf(nikos), null, now, Line(nikos, 2 * day + 95, "Did the plumber come in the end?"), Line(null, 2 * day + 80, "Yes, all fixed. Τα λέμε το βράδυ!"), Line(nikos, 2 * day + 78, "👍"))
        chat(env, me, listOf(grandma), null, now, Line(grandma, day + 120, "Καλημέρα κορίτσι μου! Πήρες τα φάρμακα από το φαρμακείο;"),
            Line(null, day + 110, "Καλημέρα γιαγιά! Ναι, σου τα φέρνω το απόγευμα."), Line(grandma, day + 100, "Να 'σαι καλά. Σε φιλώ πολύ ❤️"))
        chat(env, me, listOf(grandma, alex, nikos), "Οικογένεια", now, Line(grandma, 300, "Την Κυριακή τραπέζι στο σπίτι, ελάτε όλοι στη μία."),
            Line(nikos, 280, "Εγώ φέρνω το γλυκό 🍰"), Line(null, 270, "Τέλεια! Θα φέρω κρασί."), Line(alex, 75, "I'm back on Saturday, so count me in!"))
        chat(env, me, listOf(alex), null, now, Line(alex, 190, "Morning! The ferry left Piraeus on time."), Line(null, 185, "Καλό ταξίδι! Message me when you get to Naxos."),
            Line(alex, 42, null), Line(alex, 41, "The harbour from the deck. Grandma would love this."), Line(null, 30, "Beautiful 😍 Send it to γιαγιά too!"))
        if (keyChange) person("Nikos").key.let { env.contacts.offer(OfferedKey("Nikos", nikos.address, it.fingerprint.hex, it.data, KeySource.RECEIVED_OTHERWISE), me, ago(60)) }
        val contents = KeyBackupContents(me, env.contacts.all(), ago(20))
        val sealed = env.keyBackup.seal(contents, PASSPHRASE)
        env.backups.save(sealed)
        env.ledger.record(contents, sealed, ago(20))
        env.marker.write()
    }

    private fun chat(env: Environment, me: Identity, people: List<Person>, title: String?, now: Double, vararg lines: Line) {
        val id = if (people.size == 1) ConversationId.direct(me.address, people[0].address)!! else ConversationId.newGroup()
        env.conversations.create(id, me.address, title, people.map { it.address }, now - lines[0].minutesAgo * 60 - 60)
        lines.forEachIndexed { i, l ->
            val at = now - l.minutesAgo * 60
            val photo = if (l.text == null) harbour() else null
            val content = if (photo != null) MessageContent.Attachment(AttachmentInfo(UUID.randomUUID(), "Naxos harbour.jpg", "image/jpeg", photo.size.toLong(), AttachmentSource.PHOTOS, sha256Hex(photo)))
                else MessageContent.Text(l.text!!)
            env.conversations.insert(ChatMessage(UUID.randomUUID(), id, l.from?.address ?: me.address, l.from == null, i + 1L, at, true, content), photo, at)
        }
    }

    /** A drawn harbour scene (no real photo). */
    fun harbour(): ByteArray {
        val bitmap = createBitmap(1600, 1200)
        val c = Canvas(bitmap)
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        fun rgb(r: Double, g: Double, b: Double) = Color.rgb((r * 255).toInt(), (g * 255).toInt(), (b * 255).toInt())
        fun gradient(top: Int, bottom: Int, y0: Float, y1: Float) { p.shader = LinearGradient(0f, y0, 0f, y1, top, bottom, Shader.TileMode.CLAMP); c.drawRect(0f, y0, 1600f, y1, p); p.shader = null }
        fun rect(x: Int, y: Int, w: Int, h: Int, color: Int) { p.color = color; c.drawRect(x.toFloat(), y.toFloat(), (x + w).toFloat(), (y + h).toFloat(), p) }
        fun oval(x: Int, y: Int, w: Int, h: Int, color: Int) { p.color = color; c.drawOval(x.toFloat(), y.toFloat(), (x + w).toFloat(), (y + h).toFloat(), p) }
        gradient(rgb(.42, .71, .93), rgb(.86, .93, .98), 0f, 700f)
        gradient(rgb(.12, .53, .80), rgb(.04, .18, .31), 700f, 1200f)
        oval(1220, 120, 150, 150, rgb(1.0, .96, .82))
        oval(80, 610, 560, 180, rgb(.78, .70, .56))
        val marble = rgb(.97, .96, .92)
        rect(250, 420, 46, 250, marble); rect(424, 420, 46, 250, marble); rect(230, 392, 260, 46, marble)
        oval(820, 470, 980, 520, rgb(.70, .62, .48))
        for ((x, y, w, h) in listOf(listOf(930, 560, 120, 110), listOf(1070, 520, 140, 150), listOf(1230, 560, 110, 110), listOf(1360, 600, 150, 100), listOf(1000, 650, 130, 80), listOf(1170, 640, 160, 90), listOf(1520, 640, 120, 80))) {
            rect(x, y, w, h, Color.WHITE); rect(x + w / 2 - 12, y + h - 42, 24, 42, rgb(.12, .45, .85))
        }
        p.color = Color.WHITE
        c.drawPath(Path().apply { moveTo(700f, 900f); lineTo(900f, 900f); lineTo(860f, 950f); lineTo(740f, 950f); close() }, p)
        rect(740, 885, 120, 15, rgb(.85, .30, .20))
        return ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.JPEG, 85, it) }.toByteArray()
    }
}
