package com.meltemiapps.epistoli.messaging

import com.meltemiapps.epistoli.core.*
import java.io.File
import java.util.UUID

/** Something waiting to be processed: an envelope, or an invitation to join a conversation. */
class InboxItem(val id: UUID, val kind: Kind, val data: ByteArray,
    /** Where it came from, opaque to the messenger. Blobs a message names are fetched from the same place. */
    val route: String? = null) {
    enum class Kind { ENVELOPE, INVITATION }
}

fun interface InvitationSealer { fun seal(recipient: TransportAddress, invitation: Invitation): ByteArray }

/**
 * Moves sealed envelopes and blobs between phones. It never sees plaintext when PGP is on. The same
 * interface as on iPhone: CloudKit there, [NoTransport] here for now, Google Drive
 * on both later (docs/DRIVE_TRANSPORT.md), and [LoopbackTransport] in tests. Calls may block and are never made on the main thread.
 */
interface Transport {
    /** Makes sure every recipient can receive messages in the conversation, inviting new ones. */
    fun prepare(conversation: ConversationId, recipients: List<TransportAddress>, mailboxes: Map<TransportAddress, MailboxId>, sealer: InvitationSealer)
    /** Delivers one envelope (already encrypted to all of [recipients]). */
    fun deliver(envelope: ByteArray, id: UUID, conversation: ConversationId, recipients: List<TransportAddress>)
    fun putBlob(data: ByteArray, id: UUID, conversation: ConversationId)
    /** Null if the blob hasn't arrived (yet). */
    fun blob(id: UUID, route: String?): ByteArray?
    /** Fetches anything new and returns everything waiting, oldest first. */
    fun inbox(): List<InboxItem>
    /** Done with an item: processed, or a duplicate. */
    fun remove(item: InboxItem)
    /** Sets aside an item that failed its checks. [retryRejected] puts them back. */
    fun reject(item: InboxItem)
    fun retryRejected()
    /** Joins a conversation. Called only after the invitation was decrypted and its signature verified as a contact's. */
    fun join(invitation: Invitation)
}

sealed class TransportException(message: String) : Exception(message) {
    class UnsupportedAddress(address: String) : TransportException("unsupported address $address")
    /** The transport's account isn't available (Drive: not connected). */
    class AccountUnavailable : TransportException("account unavailable")
    class InvalidLink : TransportException("invalid link")
}

/** The loopback folder's layout (docs/WIRE_FORMAT.md): the same on iPhone, so test data can be shared. */
class LoopbackLayout(root: File) {
    val base = File(root, "v1")
    val temporary = File(base, "tmp")
    val blobs = File(base, "blobs")

    fun mailbox(address: TransportAddress): File {
        if (!isLoopback(address)) throw TransportException.UnsupportedAddress(address.raw)
        return File(File(base, "mailboxes"), address.value)
    }
    fun envelope(id: UUID, address: TransportAddress) = File(mailbox(address), "$id.json")
    fun blob(id: UUID) = File(blobs, id.toString())

    companion object {
        private val value = Regex("[0-9a-f]{32}")
        fun isLoopback(a: TransportAddress) = a.scheme == "loopback" && value.matches(a.value)
        fun envelopeId(fileName: String): UUID? {
            val stem = fileName.removeSuffix(".json")
            return if (stem == fileName || stem != Text.lower(stem)) null else parseUuid(stem)
        }
    }
}

/**
 * This version delivers nothing: messages stay in the encrypted database, as every chat says. No copy is
 * kept anywhere else, which matters for a chat with PGP off, whose messages would be readable in it.
 */
class NoTransport : Transport {
    override fun prepare(conversation: ConversationId, recipients: List<TransportAddress>, mailboxes: Map<TransportAddress, MailboxId>, sealer: InvitationSealer) {}
    override fun deliver(envelope: ByteArray, id: UUID, conversation: ConversationId, recipients: List<TransportAddress>) {}
    override fun putBlob(data: ByteArray, id: UUID, conversation: ConversationId) {}
    override fun blob(id: UUID, route: String?): ByteArray? = null
    override fun inbox(): List<InboxItem> = emptyList()
    override fun remove(item: InboxItem) {}
    override fun reject(item: InboxItem) {}
    override fun retryRejected() {}
    override fun join(invitation: Invitation) {}
}

/** A folder on this device. For development and tests: two apps on one shared folder can message each other. */
class LoopbackTransport(root: File, val owner: TransportAddress) : Transport {
    val layout = LoopbackLayout(root)
    private val mailbox get() = layout.mailbox(owner)
    private val rejected get() = File(mailbox, "rejected")

    override fun prepare(conversation: ConversationId, recipients: List<TransportAddress>, mailboxes: Map<TransportAddress, MailboxId>, sealer: InvitationSealer) {
        recipients.forEach { layout.mailbox(it) }
    }

    override fun deliver(envelope: ByteArray, id: UUID, conversation: ConversationId, recipients: List<TransportAddress>) =
        recipients.forEach { write(envelope, layout.envelope(id, it)) }

    override fun putBlob(data: ByteArray, id: UUID, conversation: ConversationId) = write(data, layout.blob(id))

    override fun blob(id: UUID, route: String?): ByteArray? = layout.blob(id).let { if (it.exists()) it.readBytes() else null }

    override fun inbox(): List<InboxItem> = mailbox.listFiles().orEmpty()
        .mapNotNull { f -> LoopbackLayout.envelopeId(f.name)?.let { Triple(it, f, f.lastModified()) } }
        .sortedWith(compareBy({ it.third }, { it.second.name }))
        // Too large to be an envelope: refused without reading it all.
        .map { (id, f, _) -> InboxItem(id, InboxItem.Kind.ENVELOPE, if (f.length() > Envelope.MAX_BYTES) ByteArray(Envelope.MAX_BYTES + 1) else f.readBytes()) }

    override fun remove(item: InboxItem) { layout.envelope(item.id, owner).delete() }

    override fun reject(item: InboxItem) {
        rejected.mkdirs()
        layout.envelope(item.id, owner).renameTo(File(rejected, "${item.id}.json"))
    }

    override fun retryRejected() {
        for (f in rejected.listFiles().orEmpty()) {
            if (LoopbackLayout.envelopeId(f.name) == null) continue
            val target = File(mailbox, f.name)
            if (target.exists()) f.delete() else f.renameTo(target)
        }
    }

    override fun join(invitation: Invitation) {}

    /** Written under a temporary name and then renamed, so a reader never sees half a file. */
    private fun write(data: ByteArray, target: File) {
        layout.temporary.mkdirs()
        target.parentFile!!.mkdirs()
        val scratch = File(layout.temporary, UUID.randomUUID().toString())
        try {
            scratch.writeBytes(data)
            if (!scratch.renameTo(target)) throw java.io.IOException("couldn't deliver")
        } finally { scratch.delete() }
    }
}
