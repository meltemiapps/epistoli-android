package com.meltemiapps.epistoli

import com.meltemiapps.epistoli.storage.*
import com.meltemiapps.epistoli.drive.*
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.meltemiapps.epistoli.core.*
import com.meltemiapps.epistoli.crypto.PgpPublicKey
import com.meltemiapps.epistoli.crypto.SealedCrypto
import com.meltemiapps.epistoli.keys.*
import com.meltemiapps.epistoli.messaging.*
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID
import java.util.zip.ZipInputStream

@RunWith(AndroidJUnit4::class)
class MessagingTest {
    private fun phones(vararg names: String, friends: Boolean = true, body: (List<Phone>) -> Unit) {
        val root = sharedFolder(); val list = names.map { Phone(it, root) }
        try { if (friends) befriend(*list.toTypedArray()); body(list) } finally { list.forEach { it.close() }; root.deleteRecursively() }
    }
    private fun files(root: File) = File(root, "v1").walkTopDown().filter { it.isFile }.toList()
    private fun attachment(data: ByteArray, name: String = "beach.jpg", source: AttachmentSource = AttachmentSource.PHOTOS) = OutgoingAttachment(data, name, "image/jpeg", source)

    @Test fun textBothWays() = phones("Μαρία", "Νίκος") { (a, b) ->
        val id = a.chat(b)
        a.messenger.send("  Καλησπέρα! Did the photos arrive? ", id)
        assertEquals(1, b.messenger.receive().received)
        assertEquals(id, b.chat(a))
        b.messenger.send("Yes, all of them.", id); assertEquals(1, a.messenger.receive().received)
        val expected = listOf("Καλησπέρα! Did the photos arrive?", "Yes, all of them.")
        assertEquals(expected, a.texts(id)); assertEquals(expected, b.texts(id))
        assertEquals(listOf(1L, 2L), a.messages(id).map { it.lamport })
        assertEquals(listOf(true, false), a.messages(id).map { it.outgoing })
        assertTrue(files(a.root).isEmpty())
        throws<MessagingException> { a.messenger.send(" \n ", id) }
        assertEquals(MessagingError.MESSAGE_TOO_LONG, throws<MessagingException> { a.messenger.send("x".repeat(Envelope.MAX_BYTES), id) }.error)
        assertEquals(2, a.messages(id).size)
    }

    @Test fun theTransportSeesOnlyCiphertext() = phones("Μαρία", "Νίκος") { (a, b) ->
        val id = a.chat(b)
        a.messenger.send("under the blue pot", id); a.messenger.send(attachment("JPEG-BYTES sunset".toByteArray()), id)
        val files = files(a.root); assertEquals(3, files.size)
        for (f in files) for (data in listOf(f.readBytes(), try { Envelope.decode(f.readBytes()).body } catch (_: WireException) { ByteArray(0) })) {
            for (s in listOf("blue pot", "beach.jpg", "JPEG-BYTES", "Μαρία", "Νίκος")) assertFalse(data.contains(s))
            assertTrue(LeakScanner(a.me).find(data).isEmpty())
        }
    }

    @Test fun attachments() = phones("Μαρία", "Νίκος") { (a, b) ->
        val id = a.chat(b)
        val photo = ByteArray(3_000_000) { (it % 251).toByte() }
        a.messenger.send(attachment(photo), id); a.messenger.send(attachment(ByteArray(0), "empty.txt", AttachmentSource.FILES), id)
        assertEquals(2, b.messenger.receive().received)
        val (m1, m2) = b.messages(id); val first = (m1.content as MessageContent.Attachment).info
        assertTrue(first.name == "beach.jpg" && first.size == photo.size.toLong() && first.source == AttachmentSource.PHOTOS)
        assertArrayEquals(photo, b.env.conversations.attachmentData(m1.id)); assertArrayEquals(photo, a.env.conversations.attachmentData(m1.id))
        assertEquals(0, b.env.conversations.attachmentData(m2.id)!!.size)
        assertEquals(MessagingError.ATTACHMENT_TOO_LARGE, throws<MessagingException> { a.messenger.send(attachment(ByteArray(MAX_ATTACHMENT_BYTES + 1)), id) }.error)
    }

    @Test fun theLargestAttachmentArrives() = phones("Μαρία", "Νίκος") { (a, b) ->
        val data = ByteArray(MAX_ATTACHMENT_BYTES).also { java.util.Random(1).nextBytes(it) }
        a.messenger.send(attachment(data), a.chat(b)); assertEquals(1, b.messenger.receive().received)
        assertArrayEquals(data, b.env.conversations.attachmentData(b.messages(b.chat(a))[0].id))
    }

    @Test fun pgpOffIsSignedButReadable() = phones("Μαρία", "Νίκος") { (a, b) ->
        val id = a.chat(b)
        a.messenger.setPgp(false, id); a.messenger.send("Pay 10 euros", id)
        val bodies = files(a.root).map { Envelope.decode(it.readBytes()).body }
        assertEquals(1, bodies.count { it.contains("Pay 10 euros") }); assertTrue(bodies.none { it.contains("pgpSetting") })
        assertEquals(2, b.messenger.receive().received)
        assertEquals(false, b.env.conversations.conversation(id)!!.pgp); assertEquals(listOf(true, false), b.messages(id).map { it.pgp })
        // Changed on the way: refused.
        a.messenger.send("Pay 10 euros", id)
        val file = files(a.root).single(); val e = Envelope.decode(file.readBytes())
        file.writeBytes(Envelope(e.id, e.from, e.mode, String(e.body).replace("10", "90").toByteArray(), e.signature).encoded())
        assertEquals(1, b.messenger.receive().rejected); assertTrue(b.texts(id).none { "90" in it })
        b.messenger.setPgp(true, id); a.messenger.receive(); assertTrue(a.env.conversations.conversation(id)!!.pgp)
    }

    @Test fun strangersWaitAndDuplicatesAreIgnored() = phones("Maria", "Nikos", friends = false) { (a, b) ->
        a.add(b); val id = a.chat(b); val m = a.messenger.send("Once", id)
        assertEquals(ReceiveReport(waiting = 1), b.messenger.receive()); assertTrue(b.env.conversations.conversations().isEmpty())
        b.add(a)
        val copy = b.loopback().layout.envelope(m.id, b.me.address).readBytes()
        assertEquals(1, b.messenger.receive().received)
        b.loopback().deliver(copy, m.id, id, listOf(b.me.address))
        assertEquals(ReceiveReport(), b.messenger.receive()); assertEquals(listOf("Once"), b.texts(id)); assertTrue(b.loopback().inbox().isEmpty())
    }

    @Test fun aNewKeyIsRefusedUntilAccepted() = phones("Maria", "Nikos") { (a, b) ->
        a.use(a.env.identities.replaceKey(a.me)); val id = a.chat(b)
        a.messenger.send("New phone!", id)
        assertEquals(1, b.messenger.receive().rejected); assertTrue(b.env.conversations.conversations().isEmpty())
        assertEquals(KeyOfferOutcome.KeyChanged(true), b.add(a).second)
        b.messenger.retryRejected(); assertEquals(1, b.messenger.receive().received); assertEquals(listOf("New phone!"), b.texts(id))
    }

    @Test fun orderIsTheSameOnBothPhones() = phones("Maria", "Nikos") { (a, b) ->
        val id = a.chat(b); b.chat(a)
        a.messenger.send("M1", id); b.messenger.send("N1", id); a.messenger.receive(); b.messenger.receive(); a.messenger.send("M2", id); b.messenger.receive()
        assertEquals(a.texts(id), b.texts(id)); assertEquals(listOf(1L, 1L, 2L), b.messages(id).map { it.lamport })
    }

    @Test fun groupsIntroduceMembersButNeverChangeAKey() = phones("Μαρία", "Νίκος", "Ελένη", friends = false) { (a, b, c) ->
        a.add(b, true); a.add(c, true); b.add(a, true); c.add(a, true)
        val g = a.messenger.createGroup("Οικογένεια", listOf(a.contact(b), a.contact(c))).id
        a.messenger.send("Dinner at 8", g); assertEquals(1, b.messenger.receive().received); assertEquals(1, c.messenger.receive().received)
        assertEquals("Οικογένεια", b.env.conversations.conversation(g)!!.title)
        val met = b.contact(c); assertTrue(!met.isVerified && met.displayName == "Ελένη" && b.contact(a).isVerified)
        b.messenger.send("I'll bring bread", g); a.messenger.receive(); c.messenger.receive()
        for (p in listOf(a, b, c)) assertEquals(listOf("Dinner at 8", "I'll bring bread"), p.texts(g))
        // Maria's phone now holds another key for Eleni; a new group with it changes nothing at Nikos's.
        c.use(c.env.identities.replaceKey(c.me)); a.add(c)
        a.messenger.send("Hi", a.messenger.createGroup("Again", listOf(a.contact(b), a.contact(c))).id); b.messenger.receive()
        assertEquals(met, b.contact(c))
        throws<MessagingException> { a.messenger.createGroup("Alone", emptyList()) }
    }

    @Test fun groupsHoldThirtyTwo() = phones("Maria", "Nikos") { (a, b) ->
        val members = listOf(a.contact(b)) + List(30) { i ->
            val key = SealedCrypto.publicKey(SealedCrypto.generateIdentity("x"))
            a.env.contacts.offer(OfferedKey("P$i", IdentityStore.newLoopbackAddress(), key.fingerprint.hex, key.data, KeySource.RECEIVED_OTHERWISE), a.me).first
        }
        val g = a.messenger.createGroup("All", members).id
        a.messenger.send("Hello, everyone", g); assertEquals(1, b.messenger.receive().received); assertEquals(31, b.env.conversations.conversation(g)!!.members.size)
        val extra = members[1].copy(id = UUID.randomUUID(), address = IdentityStore.newLoopbackAddress())
        assertEquals(MessagingError.GROUP_TOO_LARGE, throws<MessagingException> { a.messenger.createGroup("Too many", members + extra) }.error)
    }

    @Test fun forgedAndHostileMessagesAreRefused() = phones("Maria", "Nikos", "Eleni") { (a, b, c) ->
        val g = a.messenger.createGroup("Maria and Nikos", listOf(a.contact(b))).id
        a.messenger.send("Just us", g); b.messenger.receive()
        fun forge(id: ConversationId, lamport: Long = 5, from: TransportAddress = c.me.address, text: String = "I'm in", edit: (String) -> String = { it }) {
            val p = Payload(UUID.randomUUID(), from, id, null, lamport, nowSeconds(), MessageContent.Text(text))
            val body = SealedCrypto.encrypt(edit(String(p.encoded())).toByteArray(), listOf(b.me.publicKey), c.me.privateKey)
            b.loopback().deliver(Envelope(p.id, c.me.address, Envelope.Mode.PGP, body).encoded(), p.id, id, listOf(b.me.address))
            assertEquals(ReceiveReport(rejected = 1), b.messenger.receive())
        }
        val direct = c.chat(b)
        forge(g)                                                                     // not a member
        forge(ConversationId.direct(a.me.address, b.me.address)!!)                   // someone else's chat
        forge(direct, from = a.me.address)                                           // says it's from someone else
        forge(direct, text = "")
        for (n in listOf("9223372036854775807", "18446744073709551615", "4611686018427387905")) forge(direct, 5) { it.replace("\"lamport\":5", "\"lamport\":$n") }
        assertEquals(listOf("Just us"), b.texts(g))
        // Junk in the mailbox never stops real messages.
        val box = b.loopback().layout.mailbox(b.me.address)
        for (junk in listOf(ByteArray(0), ByteArray(9), "{}".toByteArray(), "[".repeat(9000).toByteArray())) File(box, "${UUID.randomUUID()}.json").writeBytes(junk)
        c.messenger.send("Real", direct); assertEquals(1, b.messenger.receive().received)
    }

    @Test fun blockedContactsAreDroppedSilently() = phones("Μαρία", "Νίκος", "Ελένη") { (a, b, c) ->
        val id = a.chat(b); b.env.contacts.setBlocked(b.contact(a).id, true)
        a.messenger.send("Are you there?", id)
        assertEquals(ReceiveReport(blocked = 1), b.messenger.receive()); assertNull(b.env.conversations.conversation(id)); assertTrue(files(a.root).isEmpty())
        assertEquals(ReceiveReport(), a.messenger.receive())
        b.env.contacts.setBlocked(b.contact(a).id, false); a.messenger.send("Hello again", id); b.messenger.receive(); assertEquals(listOf("Hello again"), b.texts(id))
        val g = a.messenger.createGroup("Οικογένεια", listOf(a.contact(b), a.contact(c))).id
        a.messenger.send("Dinner at 8", g); c.messenger.receive(); b.messenger.receive()
        c.env.contacts.setBlocked(c.contact(b).id, true); b.messenger.send("Bread", g)
        assertEquals(1, c.messenger.receive().blocked); assertEquals(listOf("Dinner at 8"), c.texts(g))
    }

    /** One message with a huge counter must not leave a chat that nobody can answer in. */
    @Test fun aHugeCounterCannotKillAChat() = phones("Maria", "Nikos") { (a, b) ->
        val id = a.chat(b); b.chat(a)
        fun send(lamport: Long): ReceiveReport {
            val p = Payload(UUID.randomUUID(), a.me.address, id, null, lamport, nowSeconds(), MessageContent.Text("n $lamport"))
            b.loopback().deliver(Envelope(p.id, a.me.address, Envelope.Mode.PGP, SealedCrypto.encrypt(p.encoded(), listOf(b.me.publicKey), a.me.privateKey)).encoded(), p.id, id, listOf(b.me.address))
            return b.messenger.receive()
        }
        for (n in listOf(Lamport.MAX, Lamport.MAX - 1, Lamport.MAX_JUMP + 1)) assertEquals(ReceiveReport(rejected = 1), send(n))
        assertEquals(1, send(Lamport.MAX_JUMP).received)
        b.messenger.send("Still here", id); assertEquals(1, a.messenger.receive().rejected)   // Maria's own chat never saw the jump
        assertEquals(1, send(Lamport.MAX_JUMP + 5).received); assertEquals(3, b.messages(id).size)
    }

    /** Two senders may pick the same blob ID, by accident or on purpose: neither can touch the other's file. */
    @Test fun attachmentsCannotReplaceEachOther() = phones("Maria", "Nikos", "Eleni") { (a, b, c) ->
        val blob = UUID.randomUUID()
        fun send(from: Phone, text: String) {
            val id = from.chat(b); val sealed = SealedCrypto.encrypt(text.toByteArray(), listOf(b.me.publicKey), from.me.privateKey)
            b.loopback().putBlob(sealed, blob, id)
            val p = Payload(UUID.randomUUID(), from.me.address, id, null, 1, nowSeconds(), MessageContent.Attachment(AttachmentInfo(blob, "a.txt", "text/plain", text.length.toLong(), AttachmentSource.FILES, sha256Hex(sealed))))
            b.loopback().deliver(Envelope(p.id, from.me.address, Envelope.Mode.PGP, SealedCrypto.encrypt(p.encoded(), listOf(b.me.publicKey), from.me.privateKey)).encoded(), p.id, id, listOf(b.me.address))
            assertEquals(1, b.messenger.receive().received)
        }
        send(a, "from Maria"); send(c, "from Eleni")
        for ((who, text) in listOf(a to "from Maria", c to "from Eleni")) assertEquals(text, String(b.env.conversations.attachmentData(b.messages(b.chat(who)).single().id)!!))
        b.env.conversations.delete(b.chat(c)); assertEquals("from Maria", String(b.env.conversations.attachmentData(b.messages(b.chat(a)).single().id)!!))
    }

    @Test fun strangeDatesAndNamesAreRefused() = phones("Maria", "Nikos") { (a, b) ->
        val id = a.chat(b); val info = AttachmentInfo(UUID.randomUUID(), "n", "m", 1, AttachmentSource.FILES, "00")
        fun send(content: MessageContent = MessageContent.Text("x"), edit: (String) -> String) {
            val p = Payload(UUID.randomUUID(), a.me.address, id, null, 1, 5.0, content)
            b.loopback().deliver(Envelope(p.id, a.me.address, Envelope.Mode.PGP, SealedCrypto.encrypt(edit(String(p.encoded())).toByteArray(), listOf(b.me.publicKey), a.me.privateKey)).encoded(), p.id, id, listOf(b.me.address))
            assertEquals(ReceiveReport(rejected = 1), b.messenger.receive())
        }
        for (date in listOf("NaN", "1e999", "-1", "1e300", "Infinity")) send { it.replace("\"sentAt\":5.0", "\"sentAt\":$date").also { j -> assertTrue(date in j) } }
        send(MessageContent.Attachment(info.copy(name = "x".repeat(9000)))) { it }; send(MessageContent.Attachment(info.copy(mime = "x".repeat(2000)))) { it }
        assertTrue(b.env.conversations.conversations().all { b.messages(it.id).isEmpty() })
    }

    @Test fun aDamagedRowDoesNotStopTheRest() = phones("Maria", "Nikos") { (a, b) ->
        val id = a.chat(b); a.messenger.send("Good", id); val bad = a.messenger.send("Bad", id)
        a.env.damage(bad.id)
        assertEquals(listOf("Good"), a.texts(id)); assertEquals("Good", (a.env.conversations.conversations().single().lastMessage!!.content as MessageContent.Text).text)
    }

    /** After restoring another key, the chats written with the old one can be read but not written in. */
    @Test fun chatsOfAnOldIdentityAreReadOnly() = phones("Maria", "Nikos", "Eleni") { (a, b, c) ->
        val id = a.chat(b); a.messenger.send("Before", id); val group = a.messenger.createGroup("G", listOf(a.contact(b))).id
        a.use(a.env.restore(KeyBackupContents(c.me, listOf(a.contact(b)))))
        for (chat in listOf(id, group)) assertEquals(MessagingError.OLD_IDENTITY, throws<MessagingException> { a.messenger.send("After", chat) }.error)
        assertEquals(listOf("Before"), a.texts(id)); assertNotEquals(id, a.chat(b)); a.messenger.send("New chat", a.chat(b))
    }

    /** The real messenger, keys and stores over the Drive transport and a pretend Google Drive (docs/DRIVE_TRANSPORT.md). */
    @Test fun overGoogleDrive() {
        val drive = FakeDrive()
        val people = listOf("Eleni", "Alex", "Sofia").map { Phone(null) to drive.account(it).let { d -> d to DriveTransport.createDoor(d) } }
        try {
            for ((p, account) in people) {
                p.use(p.env.identities.create("P", account.second))
                val state = DriveState(driveStore(p), PlainWrapper)
                p.messenger = Messenger(p.me, p.env.contacts, p.env.conversations, DriveTransport(account.first, p.me.address, state, { p.env.contacts.all().filter { !it.isBlocked }.map { it.address } }, { drive.clock }))
            }
            val (a, b, c) = people.map { it.first }
            befriend(a, b, c)
            a.messenger.send("Καλημέρα", a.chat(b))
            assertEquals(1, b.messenger.receive().joined); assertEquals(listOf("Καλημέρα"), b.texts(b.chat(a)))
            b.messenger.send(OutgoingAttachment(ByteArray(300_000) { (it * 7).toByte() }, "photo.jpg", "image/jpeg", AttachmentSource.PHOTOS), b.chat(a))
            assertEquals(1, a.messenger.receive().received); assertEquals(2, a.messages(a.chat(b)).size)
            assertEquals("someone else's invitation can't be read", 0, c.messenger.receive().received)
            val group = a.messenger.createGroup("Οικογένεια", listOf(a.contact(b), a.contact(c))).id
            a.messenger.send("Hello all", group); b.messenger.receive(); c.messenger.receive()
            c.messenger.send("Hi from Sofia", group); a.messenger.receive(); b.messenger.receive()
            assertEquals(listOf("Hello all", "Hi from Sofia"), b.texts(group)); assertEquals(b.texts(group), a.texts(group))
            for (i in drive.items.values) i.data?.let { d -> for (t in listOf("Καλημέρα", "Hello all", "Sofia", "photo.jpg")) assertFalse(d.contains(t)) }
            b.env.contacts.setBlocked(b.contact(a).id, true); a.messenger.send("Blocked", a.chat(b)); b.messenger.receive()
            assertFalse("Blocked" in b.texts(b.chat(a)))
        } finally { people.forEach { it.first.close() } }
    }

    private fun driveStore(p: Phone) = FileSecretStore(File(p.root, "drive-${p.me.fingerprint.hex}"))
    private object PlainWrapper : KeyWrapper { override fun wrap(secret: ByteArray) = secret; override fun unwrap(wrapped: ByteArray) = wrapped }
}

/** Real data made by the iPhone app's own code, and the same made here for it to read (scripts/interop.sh). */
@RunWith(AndroidJUnit4::class)
class InteropTest {
    private fun lines(p: Phone, id: ConversationId) = p.messages(id).map { m ->
        "${m.sender}|${m.lamport}|${m.pgp}|" + when (val c = m.content) {
            is MessageContent.Text -> c.text
            is MessageContent.Attachment -> "${c.info.name}:${c.info.size}:${c.info.source.wire}:${c.info.blobSha256}"
            is MessageContent.PgpSetting -> "pgp=${c.on}"
        }
    }
    private val photo = ByteArray(200_000) { (it % 251).toByte() }

    @Test fun readsWhatTheIphoneWrote() {
        val folder = sharedFolder()
        ZipInputStream(androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().context.assets.open("ios.zip")).use { zip ->
            generateSequence { zip.nextEntry }.forEach { e -> File(folder, e.name).let { if (e.isDirectory) it.mkdirs() else { it.parentFile!!.mkdirs(); it.writeBytes(zip.readBytes()) } } }
        }
        val from = File(folder, "ios"); val m = Json.parseToJsonElement(File(from, "manifest.json").readText()).jsonObject
        fun s(k: String) = m.getValue(k).jsonPrimitive.content
        fun list(k: String) = m.getValue(k).jsonArray.map { it.jsonPrimitive.content }
        Phone(null, File(from, "loopback")).use { p ->
            p.use(KeyBackup.restore(p.env.keyBackup.open(File(from, "backup.epkb").readBytes(), "Harbor-Velvet  candle ripple pebble LANTERN"), p.env.identities, p.env.contacts))
            assertEquals(s("receiverFingerprint"), p.me.fingerprint.hex); assertEquals(s("receiverName"), p.me.displayName)
            // This phone makes the very same code from the restored key.
            assertEquals(s("receiverCode"), p.code())
            val sender = ContactCodec.read(s("senderCode"), KeySource.SCANNED_IN_PERSON)
            assertEquals(s("senderName"), sender.displayName); assertTrue(p.env.contacts.all().single { it.address == sender.address }.isVerified)
            assertEquals(ReceiveReport(received = list("direct").size + list("group").size), p.messenger.receive())
            val direct = ConversationId.of(s("directID"))!!; val group = ConversationId.of(s("groupID"))!!
            assertEquals(list("direct"), lines(p, direct)); assertEquals(list("group"), lines(p, group))
            assertEquals(s("groupTitle"), p.env.conversations.conversation(group)!!.title); assertFalse(p.env.conversations.conversation(direct)!!.pgp)
            assertArrayEquals(photo, p.env.conversations.attachmentData(p.messages(direct).first { it.content is MessageContent.Attachment }.id))
            val invitation = Invitation.decode(SealedCrypto.decrypt(decodeBase64(s("invitation")), p.me.privateKey, PgpPublicKey.of(sender.publicKey)))
            assertEquals(s("invitationLink"), invitation.link)
        }
        folder.deleteRecursively()
    }

    /** Run by scripts/interop.sh, which hands the result to the iPhone app's code. */
    @Test fun writesForTheIphone() {
        assumeTrue(androidx.test.platform.app.InstrumentationRegistry.getArguments().getString("interop") == "write")
        val out = File(context.filesDir, "interop/android").apply { deleteRecursively(); mkdirs() }; val root = File(out, "loopback")
        val passphrase = DemoData.PASSPHRASE
        Phone("Μαρία", root).use { a -> Phone("Νίκος \"N\" O'Neil 👨‍👩‍👧", root).use { b -> Phone("Ελένη", root).use { c ->
            a.add(b, true); a.add(c); b.add(a, true)
            File(out, "backup.epkb").writeBytes(b.env.keyBackup.seal(b.contents(), passphrase))
            val d = a.chat(b)
            a.messenger.send("Καλημέρα! \"Quotes\" \\ / \u2028 👋🏽\nδεύτερη γραμμή", d)
            a.messenger.send(OutgoingAttachment(photo, "Φωτογραφία.jpg", "image/jpeg", AttachmentSource.PHOTOS), d)
            a.messenger.setPgp(false, d); a.messenger.send("Signed, not encrypted: ναι", d)
            val g = a.messenger.createGroup("Οικογένεια", listOf(a.contact(b), a.contact(c))).id
            a.messenger.send("Dinner at 8", g)
            val link = "https://example.com/share/0abc?x=1&y=2"
            File(out, "manifest.json").writeBytes(Wire.write("passphrase" to str(passphrase), "senderCode" to str(a.code()), "receiverCode" to str(b.code()), "directID" to str(d.raw), "groupID" to str(g.raw),
                "groupTitle" to str("Οικογένεια"), "invitationLink" to str(link), "invitation" to b64(SealedCrypto.encryptHidden(Invitation(a.me.address, d, link).encoded(), b.me.publicKey, a.me.privateKey)),
                "direct" to JsonArray(lines(a, d).map(::str)), "group" to JsonArray(lines(a, g).map(::str)), "receiverFingerprint" to str(b.me.fingerprint.hex), "senderName" to str(a.me.displayName), "receiverName" to str(b.me.displayName)))
        } } }
        File(root, "v1/tmp").deleteRecursively(); root.listFiles { f -> f.name.startsWith("backup-") }?.forEach { it.deleteRecursively() }
    }
}
