package com.meltemiapps.epistoli

import com.meltemiapps.epistoli.core.*
import com.meltemiapps.epistoli.keys.Identity
import com.meltemiapps.epistoli.keys.IdentityStore
import com.meltemiapps.epistoli.messaging.*
import java.io.File
import java.util.UUID

fun IdentityStore.Companion.newLoopbackAddress() = TransportAddress.of("loopback", MailboxId.random().hex)!!
/** An identity whose messages go through a folder on this device. Version 1.0.0 (1) gave everyone such an address. */
fun IdentityStore.create(name: String): Identity = create(name, IdentityStore.newLoopbackAddress())
fun loopbackDelivery(root: File) = Environment.OtherDelivery({ IdentityStore.newLoopbackAddress() }) { LoopbackTransport(root, it.address) }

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
