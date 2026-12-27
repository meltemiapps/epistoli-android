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
}

/** The real messenger, keys, stores and web client against a pretend Google Drive that answers web requests (docs/DRIVE_TRANSPORT.md). */
@RunWith(AndroidJUnit4::class)
class DriveMessagingTest {
    private fun phones(vararg names: String, friends: Boolean = true, body: (FakeDriveServer, List<Phone>) -> Unit) {
        val root = sharedFolder(); val server = driveServer(root); val list = names.map { Phone(it, root, server) }
        try { if (friends) befriend(*list.toTypedArray()); body(server, list) } finally { list.forEach { it.close() }; server.close(); root.deleteRecursively() }
    }
    private fun photo(size: Int = 300_000) = OutgoingAttachment(ByteArray(size) { (it * 7).toByte() }, "photo.jpg", "image/jpeg", AttachmentSource.PHOTOS)
    private fun Phone.restart() { env.close(); env = Environment.open(context, options); use(env.identities.load()!!) }
    private fun Phone.move(server: FakeDriveServer, account: String) { env.connect(server.token(account), me, newCode = true); use(env.identities.load()!!) }

    @Test fun messagesPhotosAndGroups() = phones("Eleni", "Alex", "Sofia") { server, (a, b, c) ->
        a.messenger.send("Καλημέρα", a.chat(b))
        assertEquals(1, b.messenger.receive().joined); assertEquals(listOf("Καλημέρα"), b.texts(b.chat(a)))
        b.messenger.send(photo(), b.chat(a))
        assertEquals(1, a.messenger.receive().received); val got = a.messages(a.chat(b)).last(); assertArrayEquals(photo().data, a.env.conversations.attachmentData(got.id))
        assertEquals("someone else's invitation can't be read", 0, c.messenger.receive().received)
        val group = a.messenger.createGroup("Οικογένεια", listOf(a.contact(b), a.contact(c))).id
        a.messenger.send("Hello all", group); b.messenger.receive(); c.messenger.receive()
        c.messenger.send("Hi from Sofia", group); a.messenger.receive(); b.messenger.receive()
        assertEquals(listOf("Hello all", "Hi from Sofia"), b.texts(group)); assertEquals(b.texts(group), a.texts(group))
        for (i in server.files()) { val d = server.data(i); for (t in listOf("Καλημέρα", "Hello all", "Sofia", "photo.jpg", a.me.address.value)) if (t != a.me.address.value || !i.name.endsWith(".json")) assertFalse("${i.name}: $t", d.contains(t)) }
        for (i in server.items.values) assertTrue(i.name, Regex("(c-|door-)?[0-9a-f-]{36}(\\.json|\\.blob|\\.invite)?").matches(i.name))
        // Each account changes only its own files, and others' are read with the app's key alone.
        assertTrue(server.requests.none { it.account == null && it.method != "GET" }); assertTrue(server.requests.any { it.account == null && it.path.startsWith("/drive/v3/files/") })
        for (p in listOf(a, b, c)) { p.restart(); assertEquals(0, p.messenger.receive().received) }
        b.messenger.send("After a restart", b.chat(a)); assertEquals(1, a.messenger.receive().received)
        assertEquals("one folder for each chat and writer, and one door each", 4 + 3, server.items.values.count { it.isFolder })
    }

    @Test fun largestAttachmentAndManyPages() = phones("Eleni", "Alex") { server, (a, b) ->
        a.messenger.send(photo(MAX_ATTACHMENT_BYTES), a.chat(b)); assertEquals(1, b.messenger.receive().received)
        server.pageLimit = 3; repeat(8) { a.messenger.send("n$it", a.chat(b)) }
        assertEquals(8, b.messenger.receive().received); assertEquals(List(8) { "n$it" }, b.texts(b.chat(a)))
    }

    @Test fun blockedPeoplesMessagesNeverTurnUp() = phones("Eleni", "Alex") { _, (a, b) ->
        b.env.contacts.setBlocked(b.contact(a).id, true); a.messenger.send("While blocked", a.chat(b)); b.messenger.receive(); assertEquals(null, b.env.conversations.conversation(b.chat(a))?.lastMessage)
        b.messenger.receive(); b.env.contacts.setBlocked(b.contact(a).id, false); assertEquals(0, b.messenger.receive().received)
        a.messenger.send("After", a.chat(b)); b.messenger.receive(); assertEquals(listOf("After"), b.texts(b.chat(a)))
    }

    @Test fun deletedChatFolderIsMadeAgain() = phones("Eleni", "Alex") { server, (a, b) ->
        a.messenger.send("One", a.chat(b)); b.messenger.receive()
        server.of(a.account).filter { it.name.startsWith("c-") }.forEach(server::deleteForGood)
        a.messenger.send("Two", a.chat(b)); b.messenger.receive(); assertEquals(listOf("One", "Two"), b.texts(b.chat(a)))
        server.items.values.first { it.owner == a.account && it.name.startsWith("door-") }.let(server::deleteForGood)
        throws<TransportException.DoorGone> { (a.env.transport(a.me) as DriveTransport).check() }
    }

    @Test fun lostAccessStopsSendingButNotReceiving() = phones("Eleni", "Alex") { server, (a, b) ->
        a.messenger.send("One", a.chat(b)); b.messenger.receive(); b.messenger.send("Two", b.chat(a))
        server.granted -= a.account; server.expireTokens(); server.token(b.account); server.granted += b.account
        a.restart(); throws<TransportException.AccountUnavailable> { a.messenger.send("Three", a.chat(b)) }; assertEquals(1, a.messenger.receive().received)
        assertEquals("nothing half sent is kept", listOf("One", "Two"), a.texts(a.chat(b)))
        // Connected again with the same account: same address. With another one: refused unless a new code is wanted.
        assertEquals(a.me.address, a.env.connect(server.token(a.account), a.me, newCode = false)); a.messenger.send("Three", a.chat(b)); assertEquals(1, b.messenger.receive().received)
        throws<Environment.OtherAccountException> { a.env.connect(server.token("other@example.com"), a.me, newCode = false) }
        a.messenger.send("Still the first account", a.chat(b)); assertTrue(server.of("other@example.com").isEmpty())
    }

    @Test fun tokensThatRunOutAreRenewed() = phones("Eleni", "Alex") { server, (a, b) ->
        a.messenger.send("One", a.chat(b)); server.expireTokens(); a.messenger.send("Two", a.chat(b)); server.slowDowns = 1; a.messenger.send("Three", a.chat(b)); b.messenger.receive()
        assertEquals(listOf("One", "Two", "Three"), b.texts(b.chat(a)))
    }

    @Test fun problemsWithTheAccount() = phones("Eleni", "Alex") { server, (a, b) ->
        server.full += a.account; assertEquals(DriveProblem.Kind.FULL, throws<DriveProblem> { a.messenger.send("One", a.chat(b)) }.kind); server.full -= a.account
        server.noSharing += "school@example.com"; Phone(null, a.root, server).use { p ->
            assertEquals(DriveProblem.Kind.SHARING_FORBIDDEN, throws<DriveProblem> { p.env.connect(server.token("school@example.com"), null, newCode = true) }.kind)
        }
        assertTrue("nothing is left behind", server.of("school@example.com").isEmpty())
        server.offline = true; throws<java.io.IOException> { a.messenger.send("One", a.chat(b)) }; throws<java.io.IOException> { b.messenger.receive() }; server.offline = false
        a.messenger.send("One", a.chat(b)); assertEquals(1, b.messenger.receive().received)
    }

    /** Another Google account: a new code. The chats go on, on both phones, once each has the other's address. */
    @Test fun movingToAnotherAccountKeepsTheChats() = phones("Eleni", "Alex", "Sofia") { server, (a, b, c) ->
        a.messenger.send("Before", a.chat(b)); b.messenger.receive(); b.messenger.send("Yes", b.chat(a)); a.messenger.receive()
        val group = a.messenger.createGroup("Family", listOf(a.contact(b), a.contact(c))).id; a.messenger.send("All", group); b.messenger.receive(); c.messenger.receive()
        val old = a.me; a.move(server, "new@example.com")
        assertTrue(a.me.address != old.address && a.me.fingerprint == old.fingerprint && a.me.mailbox == old.mailbox); a.restart()
        assertEquals(listOf("Before", "Yes"), a.texts(a.chat(b))); assertTrue(a.env.conversations.conversations().all { it.owner == a.me.address }); assertTrue(a.messages(a.chat(b)).first().sender == a.me.address)
        a.messenger.send("Too early", a.chat(b)); assertEquals("not known by the new address yet", 0, b.messenger.receive().received)
        val offer = ContactCodec.read(a.code(), KeySource.SCANNED_IN_PERSON); throws<KeyOfferException.NewAddressNeedsScan> { b.env.accept(ContactCodec.read(a.code(), KeySource.RECEIVED_OTHERWISE), b.me) }
        for (p in listOf(b, c)) assertEquals(KeyOfferOutcome.Moved(old.address), p.env.accept(offer, p.me).second)
        b.messenger.receive(); assertEquals(listOf("Before", "Yes", "Too early"), b.texts(b.chat(a))); assertEquals(a.chat(b), b.chat(a)); assertEquals(2, b.env.conversations.conversations().size)
        b.messenger.send("Welcome", b.chat(a)); a.messenger.receive(); assertEquals("Welcome", a.texts(a.chat(b)).last())
        a.messenger.send("Group too", group); assertEquals(1, b.messenger.receive().received); c.messenger.receive(); assertEquals(listOf("All", "Group too"), c.texts(group))
        c.messenger.send("Fine", group); a.messenger.receive(); assertEquals("Fine", a.texts(group).last())
    }

    /** Written before the other person knew the new address, or before this phone had fetched it: neither is lost. */
    @Test fun messagesAroundAMoveArrive() = phones("Eleni", "Alex", "Sofia") { server, (a, b, c) ->
        val group = a.messenger.createGroup("Family", listOf(a.contact(b), a.contact(c))).id; a.messenger.send("All", group); a.messenger.send("One", a.chat(b)); b.messenger.receive(); c.messenger.receive()
        a.messenger.send("Not fetched yet", a.chat(b)); a.messenger.send("Group, not fetched yet", group)
        val before = b.chat(a); val oldContact = b.contact(a)
        a.move(server, "new@example.com")
        b.messenger.send("To the old address", before); b.messenger.send(photo(), before); c.messenger.send("Group to the old address", group)
        assertEquals(3, a.messenger.receive().received); assertEquals(1, a.env.conversations.conversations().count { it.kind == ConversationKind.DIRECT && it.members == listOf(b.me.address) })
        // Written at the same time, so either may stand first, but in the same order on both phones.
        val order = a.texts(a.chat(b)); assertEquals(setOf("One", "Not fetched yet", "To the old address"), order.toSet())
        // A new group that names the old address, too.
        val other = b.messenger.createGroup("Trip", listOf(oldContact, b.contact(c))).id; b.messenger.send("Boat at 9", other); a.messenger.receive(); assertEquals(listOf("Boat at 9"), a.texts(other))
        assertEquals(setOf(b.me.address, c.me.address), a.env.conversations.conversation(other)!!.members.toSet())
        b.env.accept(ContactCodec.read(a.code(), KeySource.SCANNED_IN_PERSON), b.me); b.restart(); b.messenger.receive()
        assertEquals(order, b.texts(b.chat(a))); assertEquals(a.texts(group), b.texts(group)); assertEquals(3, b.texts(group).size)
        // And a second move, back and forth in one account.
        val second = b.chat(a); a.move(server, "new@example.com"); b.messenger.send("Two addresses ago", second); assertEquals(1, a.messenger.receive().received)
    }

    /** Stopped at any point around a move, nothing is lost: not on the next start, and not when a new code is asked for again. */
    @Test fun aMoveStoppedAnywhereLosesNothing() = phones("Eleni", "Alex") { server, (a, b) ->
        a.messenger.send("Before", a.chat(b)); val state = a.env.drive.state; val account = state.account!!
        // The door in use is still noted down as unused.
        state.setSpareDoor(account, DriveRef.of(a.me.address)); a.move(server, a.account); assertEquals(listOf("Before"), a.texts(a.chat(b)))
        a.env.conversations.replaceAddress(a.me.address, a.me.address); assertEquals(listOf("Before"), a.texts(a.chat(b)))
        a.env.drive.state.setSpareDoor(account, DriveRef.of(a.me.address)); a.restart(); assertNull(a.env.drive.state.spareDoor(account))
        // Stopped after the chats moved: the account has moved with them.
        val new = server.token("new@example.com"); a.env.connect(new, a.me, newCode = true); assertEquals("new@example.com", a.env.drive.state.account!!.email); a.restart()
        assertEquals(a.me.address, a.env.connect(new, a.me, newCode = false)); (a.env.transport(a.me) as DriveTransport).check(); assertEquals(listOf("Before"), a.texts(a.chat(b)))
    }

    /** What one contact puts in their folder never holds up anybody else's messages. */
    @Test fun oneBadFileDoesNotStopTheRest() = phones("Eleni", "Alex", "Sofia") { server, (a, b, c) ->
        server.created = 1_000.0; a.messenger.send(photo(), a.chat(b)); server.created = null
        server.refused += server.items.entries.first { it.value.name.endsWith(".blob") }.key
        c.messenger.send("Hello", c.chat(b)); val r = b.messenger.receive(); assertEquals(1, r.received); assertEquals(1, r.rejected); assertEquals(listOf("Hello"), b.texts(b.chat(c)))
        // Hundreds of files a little too large to be messages: refused by their size, one at a time.
        val folder = a.env.drive.state.ownFolders().single().second; val big = ByteArray(Envelope.MAX_BYTES + 1); val drive = server.drive(a.account); repeat(40) { drive.upload(folder, "${UUID.randomUUID()}.json", big) }
        c.messenger.send("Still here", c.chat(b)); val before = server.requests.count { it.account == null && it.path.startsWith("/drive/v3/files/") }; val again = b.messenger.receive(); assertEquals(1, again.received); assertEquals(40, again.rejected)
        assertTrue("not fetched", server.requests.count { it.account == null && it.path.startsWith("/drive/v3/files/") } - before <= 1)
    }

    /** IDs are readable in a folder. Someone who takes another person's for a message of their own mustn't hide it. */
    @Test fun aCopiedIdDoesNotHideAMessage() = phones("Eleni", "Alex", "Sofia") { server, (a, b, c) ->
        val group = a.messenger.createGroup("Family", listOf(a.contact(b), a.contact(c))).id; val hers = a.messenger.send("From Eleni", group); c.messenger.receive(); c.messenger.send("First", group); b.messenger.receive()
        val real = a.messenger.send("Real", group); val body = Payload(real.id, c.me.address, group, GroupInfo("Family", emptyList()), 50, nowSeconds(), MessageContent.Text("Copied")).encoded()
        val sealed = Envelope(real.id, c.me.address, Envelope.Mode.PGP, com.meltemiapps.epistoli.crypto.SealedCrypto.encrypt(body, listOf(b.me.publicKey), c.me.privateKey)).encoded()
        server.created = 1_000.0; server.drive(c.account).upload(c.env.drive.state.ownFolders().single().second, "${real.id}.json", sealed); server.created = null
        assertEquals(2, b.messenger.receive().received); assertEquals(setOf("From Eleni", "First", "Copied", "Real"), b.texts(group).toSet()); assertTrue(b.messages(group).any { it.id == hers.id })
        b.restart(); assertEquals(0, b.messenger.receive().received)
    }

    /** The connection broke after Drive had the message: it's there once, on both phones. */
    @Test fun aLostAnswerMakesNoSecondMessage() = phones("Eleni", "Alex") { server, (a, b) ->
        a.messenger.send("One", a.chat(b)); server.lostAnswers = 1; a.messenger.send("Two", a.chat(b)); b.messenger.receive()
        assertEquals(listOf("One", "Two"), a.texts(a.chat(b))); assertEquals(listOf("One", "Two"), b.texts(b.chat(a)))
    }

    /** An attachment whose folder disappears between the file and its message goes to the new folder with it. */
    @Test fun anAttachmentFollowsItsMessage() = phones("Eleni", "Alex") { server, (a, b) ->
        a.messenger.send("One", a.chat(b)); server.of(a.account).filter { it.name.startsWith("c-") }.forEach(server::deleteForGood)
        a.messenger.send(photo(), a.chat(b)); assertEquals(1, b.messenger.receive().received)
    }

    /** Version 1.0.0 (1) gave everyone an address that led nowhere. */
    @Test fun fromTheFirstVersion() = phones("Alex") { server, (b) ->
        Phone(null, b.root, server).use { a ->
            a.use(a.env.identities.create("Eleni", IdentityStore.newLoopbackAddress().also { assertTrue(DriveRef.of(it) == null) }).also { assertTrue(a.env.needsDrive(it)) }.let { a.env.move0(it, server.token(a.account)); a.env.identities.load()!! })
            assertFalse(a.env.needsDrive(a.me)); befriend(a, b); a.messenger.send("Hello", a.chat(b)); assertEquals(1, b.messenger.receive().received)
        }
    }
    private fun Environment.move0(me: Identity, token: String) { connect(token, me, newCode = true); settled() }

    /** The app was stopped after the chats had the new address and before the key did. */
    @Test fun anInterruptedMoveIsFinished() = phones("Eleni", "Alex") { server, (a, b) ->
        a.messenger.send("Before", a.chat(b)); val door = DriveTransport.createDoor(server.drive("new@example.com")); val old = a.me.address
        a.env.conversations.replaceAddress(old, door); a.env.contacts.addFormer(old, door, null); a.env.drive.state.moving = door
        a.restart(); assertEquals(door, a.me.address); assertNull(a.env.drive.state.moving); assertEquals(listOf("Before"), a.texts(a.chat(b)))
    }

    @Test fun aNewPhoneWithTheBackupFindsTheChats() = phones("Eleni", "Alex") { server, (a, b) ->
        a.messenger.send("One", a.chat(b)); b.messenger.receive()
        Phone(null, a.root, server).use { n ->
            n.use(n.env.restore(b.contents())); assertTrue(n.env.needsDrive(n.me)); assertEquals(b.me.address, n.env.connect(server.token(b.account), n.me, newCode = false))
            assertFalse(n.env.needsDrive(n.me)); assertEquals(1, n.messenger.receive().received); n.messenger.send("Two", n.chat(a)); assertEquals(1, a.messenger.receive().received)
        }
    }

    /** What the phone remembers about Drive is in the encrypted database and says nothing in the clear. */
    @Test fun rememberedThings() = phones("Eleni", "Alex") { _, (a, b) ->
        a.messenger.send("One", a.chat(b)); b.messenger.receive(); val s = b.env.drive.state; val folder = s.joined().single(); val id = UUID.randomUUID(); val other = UUID.randomUUID()
        assertEquals(a.me.address, folder.second); s.setDone("x", id, rejected = true); s.setDone("x", other, rejected = false); assertEquals(setOf(id, other), s.done("x")); s.retryRejected(); assertEquals(setOf(other), s.done("x"))
        s.keepOnly("x", emptySet()); assertTrue(s.done("x").isEmpty()); s.tidied = 5.5; assertEquals(5.5, s.tidied, 0.0); assertEquals(a.account, a.env.drive.state.account!!.email)
        a.env.drive.state.forgetOwn(); assertTrue(a.env.drive.state.ownFolders().isEmpty()); s.clear(); assertTrue(s.joined().isEmpty() && s.account == null)
        a.env.close(); val all = context.noBackupFilesDir.walkTopDown().filter { it.isFile && a.options.name in it.path && a.root.path !in it.path }.toList(); assertTrue(all.isNotEmpty())
        for (f in all) for (t in listOf(a.account, b.me.address.value.substringBefore('/'))) assertFalse(f.path, f.readBytes().contains(t)); a.env = Environment.open(context, a.options)
    }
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
