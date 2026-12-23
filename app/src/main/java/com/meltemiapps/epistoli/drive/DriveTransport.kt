package com.meltemiapps.epistoli.drive

import com.meltemiapps.epistoli.core.*
import com.meltemiapps.epistoli.messaging.*
import com.meltemiapps.epistoli.storage.SecretStore
import com.meltemiapps.epistoli.storage.KeyWrapper
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.util.UUID

/** A Drive folder or file that anyone with its link can read. Drive asks for [key] too on some links. */
data class DriveRef(val id: String, val key: String? = null) {
    val address: TransportAddress get() = TransportAddress.of(SCHEME, toString()) ?: throw TransportException.InvalidLink()
    override fun toString() = if (key == null) id else "$id/$key"

    companion object {
        const val SCHEME = "gdrive"
        private val pattern = Regex("([A-Za-z0-9_-]{10,80})(?:/([A-Za-z0-9_-]{1,40}))?")
        fun of(text: String): DriveRef? = pattern.matchEntire(text)?.let { m -> DriveRef(m.groupValues[1], m.groupValues[2].ifEmpty { null }) }
        fun of(address: TransportAddress): DriveRef? = if (address.scheme == SCHEME) of(address.value) else null
    }
}

class DriveFile(val ref: DriveRef, val name: String, val size: Long, val created: Double)

/** The few Drive calls the transport needs. [DriveHttp] makes them; tests use a pretend Drive. */
interface DriveFiles {
    // As the person who is signed in, on files this app made (the drive.file scope).
    fun createFolder(name: String): DriveRef
    /** Anyone who has the link can read what's inside. It can't be searched for, and nobody else can write. */
    fun shareByLink(folder: DriveRef): DriveRef
    fun upload(folder: DriveRef, name: String, data: ByteArray)
    fun listOwn(folder: DriveRef): List<DriveFile>
    fun delete(file: DriveRef)
    // As nobody: with the app's API key, so the folder's owner isn't told who is reading.
    fun list(folder: DriveRef): List<DriveFile>
    /** Null if it's gone. Throws if it's larger than [limit]. */
    fun download(file: DriveRef, limit: Long): ByteArray?
}

/** What this phone remembers about Drive, wrapped by the Keystore key: it says who talks to whom. */
class DriveState(private val store: SecretStore, private val wrapper: KeyWrapper) {
    /** Our folder for each conversation. */
    val own = mutableMapOf<String, String>()
    /** Contacts' folders we were invited to, and the conversation each is for. */
    val joined = linkedMapOf<String, String>()
    /** `conversation|address` of everyone who has an invitation in our door. */
    val invited = mutableSetOf<String>()
    val handled = linkedSetOf<String>()
    val rejected = linkedSetOf<String>()
    var tidied = 0.0

    init {
        store.data(ACCOUNT)?.let { wrapped ->
            Wire.read(wrapper.unwrap(wrapped)) { o ->
                fun map(key: String) = (o[key] as JsonObject).mapValues { it.value.jsonPrimitive.content }
                fun list(key: String) = (o[key] as JsonArray).map { it.jsonPrimitive.content }
                own += map("own"); joined += map("joined"); invited += list("invited"); handled += list("handled"); rejected += list("rejected"); tidied = o.double("tidied")
            }
        }
    }

    fun save() {
        fun list(s: Collection<String>) = JsonArray(s.map { str(it) })
        while (handled.size > MAX_REMEMBERED) handled.remove(handled.first())
        store.set(ACCOUNT, wrapper.wrap(Wire.write("own" to JsonObject(own.mapValues { str(it.value) }), "joined" to JsonObject(joined.mapValues { str(it.value) }),
            "invited" to list(invited), "handled" to list(handled), "rejected" to list(rejected), "tidied" to num(tidied))))
    }

    companion object { const val ACCOUNT = "drive.state"; const val MAX_REMEMBERED = 20_000 }
}

/**
 * Messages through each person's own Google Drive (docs/DRIVE_TRANSPORT.md). Not used in this version:
 * it needs a Google sign-in that doesn't exist yet. Everyone writes only to their own Drive and reads
 * their contacts' folders by link. Every file is sealed and signed before it gets here.
 *
 * [peers] are the contacts whose doors to look at: everyone except blocked people.
 */
class DriveTransport(
    private val drive: DriveFiles, private val owner: TransportAddress, private val state: DriveState,
    private val peers: () -> List<TransportAddress>, private val now: () -> Double = ::nowSeconds,
) : Transport {
    private val door = DriveRef.of(owner) ?: throw TransportException.UnsupportedAddress(owner.raw)
    /** Items waiting for something else (a contact, an attachment) aren't fetched again each time. */
    private val fetched = mutableMapOf<String, ByteArray>()

    override fun prepare(conversation: ConversationId, recipients: List<TransportAddress>, mailboxes: Map<TransportAddress, MailboxId>, sealer: InvitationSealer) {
        recipients.forEach { DriveRef.of(it) ?: throw TransportException.UnsupportedAddress(it.raw) }
        val folder = folder(conversation)
        for (r in recipients) {
            if ("$conversation|$r" in state.invited) continue
            drive.upload(door, "${UUID.randomUUID()}$INVITATION", sealer.seal(r, Invitation(owner, conversation, "${DriveRef.SCHEME}:$folder")))
            state.invited += "$conversation|$r"
            state.save()
        }
    }

    private fun folder(conversation: ConversationId): DriveRef = state.own[conversation.raw]?.let { DriveRef.of(it) }
        // A random name: it says nothing about who is in the chat.
        ?: drive.shareByLink(drive.createFolder("c-${UUID.randomUUID()}")).also { state.own[conversation.raw] = it.toString(); state.save() }

    override fun deliver(envelope: ByteArray, id: UUID, conversation: ConversationId, recipients: List<TransportAddress>) = drive.upload(folder(conversation), "$id$ENVELOPE", envelope)

    override fun putBlob(data: ByteArray, id: UUID, conversation: ConversationId) = drive.upload(folder(conversation), "$id$BLOB", data)

    override fun blob(id: UUID, route: String?): ByteArray? {
        val folder = route?.let { DriveRef.of(it) } ?: return null
        val file = drive.list(folder).firstOrNull { it.name == "$id$BLOB" } ?: return null
        val limit = (MAX_ATTACHMENT_BYTES + Messenger.SEALING_ROOM).toLong()
        if (file.size > limit) throw WireException("the attachment is too large")
        return drive.download(file.ref, limit)
    }

    override fun inbox(): List<InboxItem> {
        tidy()
        val items = mutableListOf<Pair<Double, InboxItem>>()
        fun collect(folder: DriveRef, suffix: String, kind: InboxItem.Kind, limit: Int) {
            for (f in drive.list(folder)) {
                val id = f.name.removeSuffix(suffix).takeIf { it != f.name && it == Text.lower(it) }?.let { parseUuid(it) } ?: continue
                val key = "$folder|$id"
                if (key in state.handled || key in state.rejected) continue
                // Too large: refused without fetching it.
                val data = if (f.size > limit) ByteArray(limit + 1) else fetched[key] ?: drive.download(f.ref, limit.toLong())?.also { fetched[key] = it } ?: continue
                items += f.created to InboxItem(id, kind, data, folder.toString())
            }
        }
        // One person's folder that is gone, or broken, mustn't stop everyone else's messages.
        var failure: Exception? = null
        fun attempt(body: () -> Unit) = try { body() } catch (e: java.io.IOException) { failure = e }
        val doors = peers().mapNotNull { DriveRef.of(it) }.distinct()
        doors.forEach { attempt { collect(it, INVITATION, InboxItem.Kind.INVITATION, Invitation.MAX_BYTES) } }
        val folders = state.joined.keys.mapNotNull { DriveRef.of(it) }
        folders.forEach { attempt { collect(it, ENVELOPE, InboxItem.Kind.ENVELOPE, Envelope.MAX_BYTES) } }
        failure?.let { if (items.isEmpty()) throw it }
        return items.sortedWith(compareBy({ it.first }, { it.second.id.toString() })).map { it.second }
    }

    private fun key(item: InboxItem) = "${item.route}|${item.id}"
    override fun remove(item: InboxItem) { fetched -= key(item); state.handled += key(item); state.save() }
    override fun reject(item: InboxItem) { fetched -= key(item); state.rejected += key(item); state.save() }
    override fun retryRejected() { if (state.rejected.isNotEmpty()) { state.rejected.clear(); state.save() } }

    override fun join(invitation: Invitation) {
        val folder = invitation.link.takeIf { it.startsWith("${DriveRef.SCHEME}:") }?.let { DriveRef.of(it.substringAfter(':')) } ?: throw WireException("link")
        state.joined[folder.toString()] = invitation.conversation.raw
        state.save()
    }

    /** Once a day, deletes our own messages that everyone has had [KEEP_SECONDS] to fetch. Invitations stay, so a new phone finds its chats again. */
    private fun tidy() {
        if (now() - state.tidied < 24 * 60 * 60) return
        for ((conversation, value) in state.own.toMap()) {
            val folder = DriveRef.of(value) ?: continue
            // Clearing up must never stop messages from arriving. What is left over goes another day.
            try { for (f in drive.listOwn(folder)) if (now() - f.created > KEEP_SECONDS) drive.delete(f.ref) }
            catch (e: DriveHttp.HttpException) { if (e.status == 404) forget(conversation) } catch (_: java.io.IOException) { }
        }
        state.tidied = now()
        state.save()
    }

    /** The person deleted our folder in Drive: the next message makes a new one and invites everyone again. */
    private fun forget(conversation: String) { state.own -= conversation; state.invited.removeAll { it.startsWith("$conversation|") } }

    companion object {
        const val INVITATION = ".invite"; const val ENVELOPE = ".json"; const val BLOB = ".blob"
        const val KEEP_SECONDS = 90 * 24 * 60 * 60.0

        /** Onboarding: makes the door, whose link becomes the person's address. */
        fun createDoor(drive: DriveFiles): TransportAddress = drive.shareByLink(drive.createFolder("door-${UUID.randomUUID()}")).address
    }
}
