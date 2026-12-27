package com.meltemiapps.epistoli

import com.meltemiapps.epistoli.core.*
import com.meltemiapps.epistoli.messaging.TransportException
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.util.UUID

inline fun <reified T : Throwable> throws(body: () -> Unit): T {
    try { body() } catch (e: Throwable) { if (e is T) return e; throw AssertionError("expected ${T::class.simpleName}, got $e", e) }
    throw AssertionError("expected ${T::class.simpleName}, nothing was thrown")
}

fun address(raw: String) = TransportAddress.of(raw)!!
val MARIA = address("loopback:" + "a".repeat(32))
val NIKOS = address("loopback:" + "b".repeat(32))

class Base45Test {
    @Test fun rfcVectors() {
        for ((plain, encoded) in listOf("AB" to "BB8", "Hello!!" to "%69 VD92EX0", "base-45" to "UJCLQE7W581", "ietf!" to "QED8WEX0")) {
            assertEquals(encoded, Base45.encode(plain.toByteArray()))
            assertEquals(plain, String(Base45.decode(encoded)))
        }
    }

    @Test fun rejectsBadInput() { for (bad in listOf("A", "ab", "GGW", ":::", "é00")) throws<Base45.DecodingException> { Base45.decode(bad) } }

    @Test fun roundTripsAllByteValues() {
        val data = ByteArray(256) { it.toByte() } + byteArrayOf(0, -1, 7)
        assertArrayEquals(data, Base45.decode(Base45.encode(data)))
    }
}

class ContactCodeTest {
    private val mailbox = MailboxId.of("00112233445566778899aabbccddeeff")!!
    private fun sample(name: String = "Μαρία", keyBytes: Int = 500) =
        ContactCode(ByteArray(20) { it.toByte() }, mailbox, address("loopback:ABCDEFGHIJKLMNOPQRSTUVWXYZ"), name, ByteArray(keyBytes) { (it % 251).toByte() })
    private fun assertSame(a: ContactCode, b: ContactCode) = assertArrayEquals(a.binary(), b.binary())

    @Test fun textRoundTrip() {
        val text = sample().text()
        assertTrue(text.startsWith("KEY:") && text.endsWith("."))
        assertSame(sample(), ContactCode.fromText(text))
        assertSame(sample(), ContactCode.fromText("  \n$text\n "))
        assertTrue(text.all { it in "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZ $%*+-./:" })
    }

    @Test fun rejectsTruncatedTrailingAndUnknown() {
        val binary = sample().binary()
        for (n in binary.indices) throws<ContactCode.DecodingException> { ContactCode.fromBinary(binary.copyOf(n)) }
        throws<ContactCode.DecodingException> { ContactCode.fromBinary(binary + 0) }
        for (v in listOf(1, 3)) throws<ContactCode.DecodingException> { ContactCode.fromBinary(binary.clone().also { it[0] = v.toByte() }) }
        for (text in listOf("https://example.com", "KEY:", "KEY:A.", sample().text().dropLast(1))) throws<ContactCode.DecodingException> { ContactCode.fromText(text) }
    }

    @Test fun mailboxTravelsInTheCode() {
        val binary = sample().binary()
        assertEquals(2, binary[0].toInt())
        assertArrayEquals(mailbox.bytes, binary.copyOfRange(21, 37))
    }

    @Test fun mailboxIds() {
        assertNotEquals(MailboxId.random(), MailboxId.random())
        assertNull(MailboxId.of("00112233445566778899AABBCCDDEEFF"))
        assertNull(MailboxId.of("0011"))
    }

    @Test fun longNamesAreCutOnACharacterBoundary() = assertEquals("Ω".repeat(32), ContactCode.fromBinary(sample("Ω".repeat(40)).binary()).displayName)

    @Test fun addresses() {
        assertEquals("loopback" to "abc", address("loopback:abc").let { it.scheme to it.value })
        for (bad in listOf("noscheme", ":abc", "loopback:", "loop back:x")) assertNull(bad, TransportAddress.of(bad))
    }
}

class ContactRulesTest {
    private val me = address("loopback:me")
    private val maria = address("loopback:maria")
    private fun offer(fp: String, scanned: Boolean, at: TransportAddress = maria, mailbox: MailboxId? = null) =
        OfferedKey("Maria", at, fp, fp.toByteArray(), if (scanned) KeySource.SCANNED_IN_PERSON else KeySource.RECEIVED_OTHERWISE, mailbox)
    private fun apply(o: OfferedKey, to: Contact?, sameKey: Contact? = null, at: Double = 1000.0) = ContactRules.apply(o, to, sameKey, "ffff", me, at)

    @Test fun scannedIsVerifiedPastedIsNot() {
        assertTrue(apply(offer("aaaa", true), null).first.isVerified)
        val pasted = apply(offer("aaaa", false), null)
        assertEquals(KeyOfferOutcome.Added, pasted.second)
        assertFalse(pasted.first.isVerified || pasted.first.needsKeyChangeWarning)
    }

    @Test fun codesSetTheMailboxAndIntroductionsNeverClearIt() {
        val first = MailboxId.random(); val second = MailboxId.random()
        val added = apply(offer("aaaa", true, mailbox = first), null).first
        assertEquals(first, apply(offer("aaaa", false), added).first.mailbox)
        assertEquals(second, apply(offer("bbbb", false, mailbox = second), added).first.mailbox)
    }

    @Test fun rescanningVerifiesAndPastingNeverDowngrades() {
        val pasted = apply(offer("aaaa", false), null).first
        val scanned = apply(offer("aaaa", true), pasted, at = 2000.0)
        assertEquals(KeyOfferOutcome.Verified, scanned.second)
        assertEquals(1000.0, scanned.first.currentKey.firstSeen, 0.0)
        val again = apply(offer("aaaa", false), scanned.first)
        assertTrue(again.second == KeyOfferOutcome.Unchanged && again.first.isVerified)
    }

    @Test fun aPastedKeyChangeWarnsUntilACameraScan() {
        val verified = apply(offer("aaaa", true), null).first
        var r = apply(offer("bbbb", false), verified, at = 2000.0)
        assertEquals(KeyOfferOutcome.KeyChanged(true), r.second)
        assertEquals(verified.id, r.first.id)
        assertEquals(2000.0, r.first.keys[0].replacedAt!!, 0.0)
        assertTrue(!r.first.isVerified && r.first.needsKeyChangeWarning)
        r = apply(offer("bbbb", false), r.first)
        assertTrue(r.second == KeyOfferOutcome.Unchanged && r.first.needsKeyChangeWarning)
        // Pasting the old, once-verified key back is another change, not a restore.
        r = apply(offer("aaaa", false), r.first)
        assertTrue(r.second == KeyOfferOutcome.KeyChanged(true) && !r.first.isVerified && r.first.needsKeyChangeWarning)
        assertEquals(listOf("aaaa", "bbbb", "aaaa"), r.first.keys.map { it.fingerprint })
        r = apply(offer("aaaa", true), r.first)
        assertTrue(r.second == KeyOfferOutcome.Verified && r.first.isVerified && !r.first.needsKeyChangeWarning)
    }

    @Test fun aScanOfAnotherKeyNeedsNoWarning() {
        val changed = apply(offer("bbbb", false), apply(offer("aaaa", true), null).first).first
        val r = apply(offer("cccc", true), changed)
        assertTrue(r.second == KeyOfferOutcome.KeyChanged(false) && r.first.isVerified)
        assertFalse(changed.copy(keys = listOf(ContactKey("aaaa", ByteArray(0), KeySource.SCANNED_IN_PERSON, 1.0))).isVerified)
    }

    @Test fun refusesOwnCodeAndKeysOfOthers() {
        throws<KeyOfferException.OwnCode> { apply(offer("FFFF", true), null) }
        throws<KeyOfferException.OwnCode> { apply(offer("aaaa", true, at = me), null) }
        val nikos = Contact(displayName = "Nikos", address = address("loopback:nikos"), keys = listOf(ContactKey("aaaa", ByteArray(0), KeySource.SCANNED_IN_PERSON, 1.0)))
        assertEquals("Nikos", throws<KeyOfferException.KeyBelongsToAnotherContact> { apply(offer("aaaa", true), null, nikos) }.name)
    }

    /** Someone who changed Google account: the same key, a new address. */
    @Test fun aKnownKeyMayMoveOnlyWhenGivenDirectly() {
        fun nikos(source: KeySource) = Contact(displayName = "Νίκος", address = address("gdrive:old-1234567"), keys = listOf(ContactKey("aaaa", ByteArray(0), source, 1.0)))
        fun move(c: Contact, inPerson: Boolean, direct: Boolean = true, at: Contact? = null) = ContactRules.apply(offer("aaaa", inPerson), at, c, "ffff", me, 5.0, direct)
        val verified = nikos(KeySource.SCANNED_IN_PERSON); val pasted = nikos(KeySource.RECEIVED_OTHERWISE)
        val (moved, how) = move(verified, true); assertEquals(KeyOfferOutcome.Moved(verified.address), how)
        assertTrue(moved.id == verified.id && moved.displayName == "Νίκος" && moved.address == maria && moved.isVerified)
        assertTrue(move(pasted, true).first.isVerified); assertFalse(move(pasted, false).first.isVerified)
        assertEquals("Νίκος", throws<KeyOfferException.NewAddressNeedsScan> { move(verified, false) }.name)
        throws<KeyOfferException.KeyBelongsToAnotherContact> { move(verified, true, direct = false) }
        throws<KeyOfferException.KeyBelongsToAnotherContact> { move(verified, true, at = apply(offer("bbbb", true), null).first) }
    }
}

class WireFormatTest {
    private val direct = ConversationId.direct(MARIA, NIKOS)!!
    private fun payload(c: MessageContent) = Payload(UUID.randomUUID(), MARIA, direct, null, 4, 1_764_150_000.0, c)

    @Test fun conversationIds() {
        assertEquals(direct, ConversationId.direct(NIKOS, MARIA))
        assertEquals(setOf(MARIA, NIKOS), direct.directMembers.toSet())
        assertEquals(direct, ConversationId.of(direct.raw))
        assertNull(ConversationId.direct(MARIA, MARIA))
        for (bad in listOf("d:$NIKOS $MARIA", "d:$MARIA", "x:1", "g:not-a-uuid")) assertNull(bad, ConversationId.of(bad))
        val g = ConversationId.newGroup()
        assertTrue(g.kind == ConversationKind.GROUP && ConversationId.of(g.raw) == g)
    }

    @Test fun payloads() {
        val info = AttachmentInfo(UUID.randomUUID(), "beach.jpg", "image/jpeg", 2_400_000, AttachmentSource.PHOTOS, "0".repeat(64))
        for (c in listOf(MessageContent.Text("Καλησπέρα! \"/\\\u2028"), MessageContent.Attachment(info), MessageContent.PgpSetting(false))) payload(c).let { assertEquals(it, Payload.decode(it.encoded())) }
        val group = payload(MessageContent.Text("Hi")).copy(conversation = ConversationId.newGroup(), group = GroupInfo("Οικογένεια", listOf(GroupMember(MARIA, "Μαρία", byteArrayOf(1, 2, 3)))))
        assertEquals(group, Payload.decode(group.encoded()))
    }

    @Test fun badPayloadsAreRejected() {
        val json = String(payload(MessageContent.Text("x")).encoded())
        fun bad(from: String, to: String) { assertTrue(from, from in json); throws<WireException> { Payload.decode(json.replace(from, to).toByteArray()) } }
        bad("\"type\":\"text\"", "\"type\":\"voice\"")
        bad("\"lamport\":4", "\"lamport\":-1")
        assertTrue(Lamport.accepts(0, Lamport.MAX_JUMP) && Lamport.accepts(9, 1) && !Lamport.accepts(0, Lamport.MAX_JUMP + 1) && !Lamport.accepts(Lamport.MAX, Lamport.MAX + 1))
        bad("\"lamport\":4", "\"lamport\":18446744073709551615")   // would overflow the stored counter
        bad("\"lamport\":4", "\"lamport\":9223372036854775807")
        for (junk in listOf("", "[]", "{", "null", "{}", "[".repeat(5000))) throws<WireException> { Payload.decode(junk.toByteArray()) }
    }

    @Test fun envelopes() {
        val pgp = Envelope(UUID.randomUUID(), MARIA, Envelope.Mode.PGP, byteArrayOf(9, 9))
        assertEquals(pgp.id, Envelope.decode(pgp.encoded()).id)
        // Signed mode needs a signature; PGP mode must not carry one.
        throws<WireException> { Envelope.decode(Envelope(UUID.randomUUID(), MARIA, Envelope.Mode.SIGNED, byteArrayOf(1)).encoded()) }
        throws<WireException> { Envelope.decode(Envelope(UUID.randomUUID(), MARIA, Envelope.Mode.PGP, byteArrayOf(1), byteArrayOf(2)).encoded()) }
        throws<WireException> { Envelope.decode(String(pgp.encoded()).replace("\"v\":1", "\"v\":2").toByteArray()) }
        throws<WireException> { Envelope.decode(ByteArray(Envelope.MAX_BYTES + 1)) }
    }

    @Test fun invitations() { Invitation(MARIA, direct, "https://example.com/x?a=1").let { assertEquals(it, Invitation.decode(it.encoded())) } }

    @Test fun attachmentDetail() = assertEquals("420 KB · from iCloud Drive", AttachmentInfo(UUID.randomUUID(), "r.pdf", "application/pdf", 420_000, AttachmentSource.ICLOUD_DRIVE, "").detail)

    @Test fun loopbackPathsCannotEscape() {
        val layout = LoopbackLayout(File("/loop"))
        assertEquals("/loop/v1/mailboxes/" + "a".repeat(32), layout.mailbox(MARIA).path)
        for (raw in listOf("loopback:../../etc", "loopback:" + "A".repeat(32), "loopback:abc", "icloud:" + "a".repeat(32))) throws<TransportException> { layout.mailbox(address(raw)) }
    }
}
