package com.meltemiapps.epistoli.messaging

import com.meltemiapps.epistoli.core.*
import java.util.UUID

/** Something waiting to be processed: an envelope, or an invitation to join a conversation. Its bytes are fetched only when it's its turn. */
class InboxItem(val id: UUID, val kind: Kind,
    /** What the transport says. It may be wrong. */
    val size: Long,
    /** Where it came from, opaque to the messenger. Blobs a message names are fetched from the same place. */
    val route: String? = null,
    /** Whose place that is, when the transport knows. Only a hint to save work: what counts is the signature. */
    val from: TransportAddress? = null,
    private val fetch: () -> ByteArray?) {
    constructor(id: UUID, kind: Kind, data: ByteArray) : this(id, kind, data.size.toLong(), fetch = { data })
    /** Null if it's gone. Throws [WireException] if it can never be read, and IOException if it can't be now. */
    fun read(): ByteArray? = fetch()
    enum class Kind { ENVELOPE, INVITATION }
}

fun interface InvitationSealer { fun seal(recipient: TransportAddress, invitation: Invitation): ByteArray }

/**
 * Moves sealed envelopes and blobs between phones. It never sees plaintext when PGP is on. The same
 * interface as on iPhone: CloudKit there, Google Drive here (docs/DRIVE_TRANSPORT.md), and a folder on the
 * device in some tests. Calls may block and are never made on the main thread.
 */
interface Transport {
    /** Makes sure every recipient can receive messages in the conversation, inviting new ones. */
    fun prepare(conversation: ConversationId, recipients: List<TransportAddress>, mailboxes: Map<TransportAddress, MailboxId>, sealer: InvitationSealer)
    /** Delivers one envelope (already encrypted to all of [recipients]). */
    fun deliver(envelope: ByteArray, id: UUID, conversation: ConversationId, recipients: List<TransportAddress>)
    fun putBlob(data: ByteArray, id: UUID, conversation: ConversationId)
    /** Null if the blob hasn't arrived (yet). Throws as [InboxItem.read] does. */
    fun blob(id: UUID, route: String?): ByteArray?
    /** Looks for anything new and returns everything waiting, oldest first. */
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
    /** Our folder for this chat is gone. It's forgotten: preparing the chat again makes a new one. */
    class FolderGone : TransportException("the chat's folder is gone")
    /** The folder our own code points to is gone, or belongs to another account. Contacts can't be invited any more. */
    class DoorGone : TransportException("the invitations folder is gone")
}
