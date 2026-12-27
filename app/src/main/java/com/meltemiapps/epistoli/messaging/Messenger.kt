package com.meltemiapps.epistoli.messaging

import android.database.SQLException
import android.database.sqlite.SQLiteConstraintException
import com.meltemiapps.epistoli.core.*
import com.meltemiapps.epistoli.crypto.PgpPublicKey
import com.meltemiapps.epistoli.crypto.SealedCrypto
import com.meltemiapps.epistoli.crypto.SealedCryptoException
import com.meltemiapps.epistoli.keys.ContactStore
import com.meltemiapps.epistoli.keys.Identity
import java.io.IOException
import java.util.UUID

class OutgoingAttachment(val data: ByteArray, val name: String, val mime: String, val source: AttachmentSource)

enum class MessagingError { EMPTY_MESSAGE, UNKNOWN_CONVERSATION, NO_RECIPIENTS, GROUP_TOO_LARGE, ATTACHMENT_TOO_LARGE, MESSAGE_TOO_LONG, OLD_IDENTITY }
class MessagingException(val error: MessagingError) : Exception(error.name)

/** What one pass over the mailbox did. */
data class ReceiveReport(
    val received: Int = 0,
    /** Failed their checks (bad signature, wrong key, damaged): set aside. */
    val rejected: Int = 0,
    /** From someone who isn't a contact yet, or whose attachment hasn't arrived: tried again next time. */
    val waiting: Int = 0,
    val joined: Int = 0,
    /** From blocked contacts: dropped. */
    val blocked: Int = 0,
)

/**
 * Sends and receives messages for our identity (docs/WIRE_FORMAT.md), with the iPhone app's rules.
 *
 * Every envelope is signed with our identity key. With PGP on (the default) it is also encrypted to
 * every recipient, so the transport only sees ciphertext. With PGP off it is signed but readable by
 * the provider, as the chat's banner says.
 */
class Messenger(
    val identity: Identity, private val contacts: ContactStore, private val store: ConversationStore, private val transport: Transport,
    private val now: () -> Double = ::nowSeconds,
) {
    private class Recipient(val address: TransportAddress, val key: PgpPublicKey)

    /** The one-to-one chat with [contact], created (PGP on) if it doesn't exist yet. */
    fun directConversation(contact: Contact): Conversation {
        val id = ConversationId.direct(identity.address, contact.address) ?: throw MessagingException(MessagingError.NO_RECIPIENTS)
        return store.create(id, identity.address, null, listOf(contact.address), now())
    }

    /** A new group with us and [members]. The others see it when the first message arrives. */
    fun createGroup(title: String, members: List<Contact>): Conversation {
        val addresses = members.map { it.address }.toSet() - identity.address
        if (addresses.isEmpty()) throw MessagingException(MessagingError.NO_RECIPIENTS)
        if (addresses.size + 1 > MAX_GROUP_MEMBERS) throw MessagingException(MessagingError.GROUP_TOO_LARGE)
        val name = groupTitle(title)
        if (name.isEmpty()) throw MessagingException(MessagingError.EMPTY_MESSAGE)
        return store.create(ConversationId.newGroup(), identity.address, name, addresses.toList(), now())
    }

    fun send(text: String, id: ConversationId): ChatMessage {
        val trimmed = text.trimmed()
        if (trimmed.isEmpty()) throw MessagingException(MessagingError.EMPTY_MESSAGE)
        return send(MessageContent.Text(trimmed), id)
    }

    /** Encrypts the attachment on this phone (PGP on), stores it as a blob and sends a message naming it. */
    fun send(attachment: OutgoingAttachment, id: ConversationId): ChatMessage {
        if (attachment.data.size > MAX_ATTACHMENT_BYTES) throw MessagingException(MessagingError.ATTACHMENT_TOO_LARGE)
        val conversation = conversation(id)
        val recipients = recipients(conversation)
        val blobId = UUID.randomUUID()
        val blob = if (conversation.pgp) SealedCrypto.encrypt(attachment.data, recipients.map { it.key }, identity.privateKey) else attachment.data
        val info = AttachmentInfo(blobId, Text.prefix(attachment.name, 200).ifEmpty { "attachment" }, attachment.mime,
            attachment.data.size.toLong(), attachment.source, sha256Hex(blob))
        return send(MessageContent.Attachment(info), id, attachment.data) { transport.putBlob(blob, blobId, id) }
    }

    /** Turns PGP on or off for the chat and tells the other members. The notice itself is always encrypted. */
    fun setPgp(on: Boolean, id: ConversationId): ChatMessage = send(MessageContent.PgpSetting(on), id)

    private fun send(content: MessageContent, id: ConversationId, attachmentData: ByteArray? = null, first: () -> Unit = {}): ChatMessage {
        val conversation = conversation(id)
        val recipients = recipients(conversation)
        val pgp = content is MessageContent.PgpSetting || conversation.pgp
        val message = ChatMessage(UUID.randomUUID(), id, identity.address, true, store.nextLamport(id), now(), pgp, content)
        val body = Payload(message.id, identity.address, id, groupInfo(conversation), message.lamport, message.sentAt, content).encoded()
        val envelope = (if (pgp) Envelope(message.id, identity.address, Envelope.Mode.PGP, SealedCrypto.encrypt(body, recipients.map { it.key }, identity.privateKey))
            else Envelope(message.id, identity.address, Envelope.Mode.SIGNED, body, SealedCrypto.sign(body, identity.privateKey))).encoded()
        // Receivers refuse anything larger, so say so here instead of losing it there.
        if (envelope.size > Envelope.MAX_BYTES) throw MessagingException(MessagingError.MESSAGE_TOO_LONG)
        delivering(id, recipients) { first(); transport.deliver(envelope, message.id, id, recipients.map { it.address }) }
        store.insert(message, attachmentData, now())
        return message
    }

    private fun delivering(id: ConversationId, recipients: List<Recipient>, action: () -> Unit) {
        prepare(id, recipients)
        // Someone deleted the chat's folder: a new one, with new invitations, and the attachment goes there too.
        try { action() } catch (_: TransportException.FolderGone) { prepare(id, recipients); action() }
    }

    private fun prepare(id: ConversationId, recipients: List<Recipient>) {
        val keys = recipients.associate { it.address to it.key }
        val mailboxes = contacts.all().mapNotNull { c -> c.mailbox?.let { c.address to it } }.toMap()
        // Sealed to that one recipient and signed, always, even in a chat with PGP off. Nothing outside says who it's from.
        transport.prepare(id, recipients.map { it.address }, mailboxes) { address, invitation ->
            val key = keys[address]
            if (key == null || invitation.from != identity.address) throw MessagingException(MessagingError.NO_RECIPIENTS)
            SealedCrypto.encryptHidden(invitation.encoded(), key, identity.privateKey)
        }
    }

    private fun conversation(id: ConversationId) = store.conversation(id) ?: throw MessagingException(MessagingError.UNKNOWN_CONVERSATION)

    /** Members we can encrypt to: those who are contacts, with their current key. */
    private fun recipients(conversation: Conversation): List<Recipient> {
        // The others know this chat under the address we had before: they'd refuse anything we send.
        if (conversation.owner != identity.address) throw MessagingException(MessagingError.OLD_IDENTITY)
        val byAddress = contacts.all().associateBy { it.address }
        val list = conversation.members.mapNotNull { a -> byAddress[a]?.let { Recipient(a, PgpPublicKey.of(it.currentKey.publicKey)) } }
        if (list.isEmpty()) throw MessagingException(MessagingError.NO_RECIPIENTS)
        return list
    }

    private fun groupInfo(conversation: Conversation): GroupInfo? {
        if (conversation.kind != ConversationKind.GROUP) return null
        val byAddress = contacts.all().associateBy { it.address }
        val others = conversation.members.mapNotNull { a -> byAddress[a]?.let { GroupMember(a, it.displayName, it.currentKey.publicKey) } }
        return GroupInfo(conversation.title.orEmpty(), listOf(GroupMember(identity.address, identity.displayName, identity.publicKey.data)) + others)
    }

    // Receiving

    private enum class Outcome { RECEIVED, JOINED, DUPLICATE, REJECTED, WAITING, BLOCKED }

    /** One pass over our mailbox. Safe to call often; envelopes already processed are skipped. */
    fun receive(): ReceiveReport {
        val first = receivePass()
        if (first.joined == 0) return first
        // Joining a conversation makes its messages fetchable: fetch them now, not on the next pass.
        val more = receivePass()
        return ReceiveReport(first.received + more.received, first.rejected + more.rejected, more.waiting, first.joined + more.joined, first.blocked + more.blocked)
    }

    private fun receivePass(): ReceiveReport {
        var r = ReceiveReport(); var failure: IOException? = null; var failures = 0
        // Nothing is lost when a message can't be saved, on a full disk for example: the next pass tries again.
        fun <T> saving(body: () -> T): T = try { body() } catch (e: SQLException) { throw IOException("couldn't save a message", e) }
        for (item in saving { transport.inbox() }) {
            // No connection: don't wait for every item in turn.
            if (failures >= 3) break
            val outcome = try {
                if (item.kind == InboxItem.Kind.INVITATION) processInvitation(item) else process(item)
            } catch (_: WireException) { Outcome.REJECTED } catch (_: SealedCryptoException) { Outcome.REJECTED }
            catch (_: SQLiteConstraintException) { Outcome.REJECTED }
            catch (e: SQLException) { throw IOException("couldn't save a message", e) }
            // Only this item: one that can't be fetched mustn't hold up everyone else's.
            catch (e: IOException) { failure = e; failures++; r = r.copy(waiting = r.waiting + 1); continue }
            failures = 0
            saving { when (outcome) {
                Outcome.RECEIVED -> { r = r.copy(received = r.received + 1); transport.remove(item) }
                Outcome.JOINED -> { r = r.copy(joined = r.joined + 1); transport.remove(item) }
                Outcome.DUPLICATE -> transport.remove(item)
                Outcome.BLOCKED -> { r = r.copy(blocked = r.blocked + 1); transport.remove(item) }
                Outcome.REJECTED -> { r = r.copy(rejected = r.rejected + 1); transport.reject(item) }
                Outcome.WAITING -> r = r.copy(waiting = r.waiting + 1)
            } }
        }
        // What did arrive counts, and has to be shown.
        if (failure != null && r.received == 0 && r.joined == 0) throw failure
        return r
    }

    /** Puts rejected envelopes back for another try, after a contact's new key is accepted. */
    fun retryRejected() = transport.retryRejected()

    /**
     * It names no sender on the outside. If the transport knows whose place it was in, only that contact's key is
     * tried, and an invitation we can't open is for someone else: set aside. Otherwise every contact's is, and it waits.
     */
    private fun processInvitation(item: InboxItem): Outcome {
        if (item.size > Invitation.MAX_BYTES) return Outcome.REJECTED
        val data = item.read() ?: return Outcome.WAITING
        if (data.size > Invitation.MAX_BYTES) return Outcome.REJECTED
        val all = contacts.all(); val book = AddressBook(all)
        val (sender, body) = all.filter { item.from == null || it.address == book.current(item.from) }.firstNotNullOfOrNull { c ->
            try { c to SealedCrypto.decrypt(data, identity.privateKey, PgpPublicKey.of(c.currentKey.publicKey)) } catch (_: SealedCryptoException) { null }
        } ?: return if (item.from == null) Outcome.WAITING else Outcome.REJECTED
        val invitation = Invitation.decode(body)
        if (invitation.v != Invitation.VERSION || book.current(invitation.from) != sender.address) return Outcome.REJECTED
        if (invitation.conversation.kind == ConversationKind.DIRECT &&
            book.current(invitation.conversation)?.directMembers?.toSet() != setOf(identity.address, sender.address)) return Outcome.REJECTED
        // From someone blocked too: each message is then dropped as it comes, and theirs still arrive once they're unblocked.
        transport.join(invitation)
        return if (sender.isBlocked) Outcome.BLOCKED else Outcome.JOINED
    }

    private fun process(item: InboxItem): Outcome {
        if (item.size > Envelope.MAX_BYTES) return Outcome.REJECTED
        val envelope = Envelope.decode(item.read() ?: return Outcome.WAITING)
        if (envelope.id != item.id) return Outcome.REJECTED
        val all = contacts.all(); val book = AddressBook(all)
        val from = book.current(envelope.from)
        // Everyone's folder holds only their own.
        if (item.from != null && book.current(item.from) != from) return Outcome.REJECTED
        // Only people we've added can message us. Anyone else's envelope waits until we add them.
        val sender = all.firstOrNull { it.address == from } ?: return Outcome.WAITING
        if (sender.isBlocked) return Outcome.BLOCKED
        // A message's ID is its sender's choice. Someone who uses another person's must not hide that person's message.
        val id = envelope.id.takeIf { i -> store.sender(i).let { it == null || it == from } } ?: UUID.nameUUIDFromBytes("${sender.id} ${envelope.id}".toByteArray())
        if (store.hasMessage(id)) return Outcome.DUPLICATE
        val senderKey = PgpPublicKey.of(sender.currentKey.publicKey)
        val pgp = envelope.mode == Envelope.Mode.PGP
        val body = if (pgp) SealedCrypto.decrypt(envelope.body, identity.privateKey, senderKey)
            else envelope.body.also { SealedCrypto.verify(it, envelope.signature!!, senderKey) }
        val written = Payload.decode(body)
        if (written.v != Payload.VERSION || written.id != envelope.id || written.from != envelope.from) return Outcome.REJECTED
        val payload = book.current(written) ?: return Outcome.REJECTED
        if (!Lamport.accepts(store.conversation(payload.conversation)?.lamport ?: 0, payload.lamport)) return Outcome.REJECTED
        if (!accept(payload, sender, all)) return Outcome.REJECTED

        var attachmentData: ByteArray? = null
        when (val content = payload.content) {
            is MessageContent.Text -> if (content.text.isEmpty()) return Outcome.REJECTED
            is MessageContent.PgpSetting -> {}
            is MessageContent.Attachment -> {
                if (content.info.size > MAX_ATTACHMENT_BYTES) return Outcome.REJECTED
                val blob = transport.blob(content.info.blob, item.route) ?: return Outcome.WAITING
                if (blob.size > MAX_ATTACHMENT_BYTES + SEALING_ROOM || sha256Hex(blob) != content.info.blobSha256) return Outcome.REJECTED
                val data = if (pgp) SealedCrypto.decrypt(blob, identity.privateKey, senderKey, MAX_ATTACHMENT_BYTES) else blob
                if (data.size.toLong() != content.info.size) return Outcome.REJECTED
                attachmentData = data
            }
        }
        val message = ChatMessage(id, payload.conversation, sender.address, false, payload.lamport, payload.sentAt, pgp, payload.content)
        return if (store.insert(message, attachmentData, now())) Outcome.RECEIVED else Outcome.DUPLICATE
    }

    /**
     * Everyone's present address. After someone (perhaps we) changes address, messages written before the others know
     * carry the old one. The signature has been checked with that same person's key, so they belong in the same chat.
     */
    private inner class AddressBook(all: List<Contact>) {
        private val present = all.mapTo(mutableSetOf(identity.address)) { it.address }
        private val byId = all.associate { it.id to it.address }
        private val former = contacts.formerAddresses()
        fun current(a: TransportAddress): TransportAddress = if (a in present || a !in former) a else former[a].let { if (it == null) identity.address else byId[it] ?: a }
        fun current(id: ConversationId): ConversationId? = if (id.kind == ConversationKind.GROUP) id else id.directMembers.map(::current).let { (a, b) -> ConversationId.direct(a, b) }
        fun current(p: Payload): Payload? = current(p.conversation)?.let { c -> p.copy(from = current(p.from), conversation = c, group = p.group?.let { g -> g.copy(members = g.members.map { it.copy(address = current(it.address)) }) }) }
    }

    /** Checks the message belongs in its conversation and creates the conversation on first sight. */
    private fun accept(payload: Payload, sender: Contact, all: List<Contact>): Boolean {
        val id = payload.conversation
        if (id.kind == ConversationKind.DIRECT) {
            if (payload.group != null || id.directMembers.toSet() != setOf(identity.address, sender.address)) return false
            store.create(id, identity.address, null, listOf(sender.address), now())
            return true
        }
        // Membership is fixed when the group is created; later lists are ignored.
        store.conversation(id)?.let { return sender.address in it.members }
        val group = payload.group ?: return false
        val addresses = group.members.map { it.address }
        if (addresses.toSet().size != addresses.size || addresses.size > MAX_GROUP_MEMBERS ||
            identity.address !in addresses || sender.address !in addresses) return false
        introduce(group.members, all.map { it.address }.toSet())
        store.create(id, identity.address, groupTitle(group.title).ifEmpty { "Group" }, addresses.filter { it != identity.address }, now())
        return true
    }

    /** Adds group members we haven't met as Unverified contacts. A group can never change a contact's key. */
    private fun introduce(members: List<GroupMember>, known: Set<TransportAddress>) {
        for (m in members) {
            if (m.address == identity.address || m.address in known) continue
            try {
                val key = SealedCrypto.importPublicKey(m.publicKey)
                val name = Text.prefix(m.name.trimmed(), ContactCode.MAX_NAME_BYTES).ifEmpty { "Group member" }
                contacts.offer(OfferedKey(name, m.address, key.fingerprint.hex, key.data, KeySource.RECEIVED_OTHERWISE), identity, now())
            } catch (_: SealedCryptoException) { } catch (_: KeyOfferException) { }
        }
    }

    private fun groupTitle(title: String) = Text.prefix(title.trimmed(), MAX_TITLE_LENGTH)

    companion object {
        const val MAX_TITLE_LENGTH = 64
        /** What encryption and a signature may add to an attachment. */
        const val SEALING_ROOM = 1024 * 1024
    }
}
