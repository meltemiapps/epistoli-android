package com.meltemiapps.epistoli.drive

import com.meltemiapps.epistoli.core.*
import com.meltemiapps.epistoli.messaging.*
import java.io.IOException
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

/** The person's own Google account: Google's number for it, and its address, to ask for the same account again. Kept on this phone only. */
data class DriveAccount(val id: String, val email: String?)

/** MISSING: deleted for good, or it belongs to another account. */
enum class FolderStatus { OWN, TRASHED, MISSING }

/** The few Drive calls the transport needs. [DriveHttp] makes them. */
interface DriveFiles {
    // As the person who is signed in, on files this app made (the drive.file scope).
    fun account(): DriveAccount
    fun createFolder(name: String): DriveRef
    /** Anyone who has the link can read what's inside. It can't be searched for, and nobody else can write. */
    fun shareByLink(folder: DriveRef): DriveRef
    fun status(folder: DriveRef): FolderStatus
    fun untrash(folder: DriveRef)
    fun upload(folder: DriveRef, name: String, data: ByteArray)
    /** Whether our own [folder] holds a file with this name. */
    fun has(folder: DriveRef, name: String): Boolean
    fun ownBefore(before: Double): List<DriveFile>
    fun delete(file: DriveRef)
    // As nobody: with the app's API key, so the folder's owner isn't told who is reading.
    fun list(folder: DriveRef): List<DriveFile>
    /** Null if it's gone. Throws if it's larger than [limit]. */
    fun download(file: DriveRef, limit: Long): ByteArray?
}

/**
 * Messages through each person's own Google Drive (docs/DRIVE_TRANSPORT.md). Everyone writes only to
 * their own Drive and reads their contacts' folders by link. Every file is sealed and signed before it gets here.
 *
 * [peers] are the addresses whose doors to look at: every contact's, their former ones and blocked people's too, since what those send is fetched and dropped,
 * so it doesn't turn up later if they're unblocked. Reading is anonymous, so they can't tell.
 */
class DriveTransport(
    private val drive: DriveFiles, private val owner: TransportAddress, private val state: DriveState,
    private val peers: () -> List<TransportAddress>, private val now: () -> Double = ::nowSeconds,
) : Transport {
    private val door = DriveRef.of(owner) ?: throw TransportException.UnsupportedAddress(owner.raw)
    /** Items waiting for something else (a contact, an attachment) aren't fetched again each time. */
    private val fetched = java.util.concurrent.ConcurrentHashMap<String, ByteArray>()
    /** Our own folders that were there, and not in the bin, a short while ago. */
    private val seen = java.util.concurrent.ConcurrentHashMap<DriveRef, Double>()
    /** Where the attachments seen in the last look are. */
    private val blobs = java.util.concurrent.ConcurrentHashMap<String, DriveFile>()
    /** One message goes out at a time, so two can't make two folders for the same chat. */
    private val sending = Any()

    /** Whether the door is still there, taking it out of the bin if need be. Throws if the person has to connect again. */
    fun check() { if (!isThere(door)) throw TransportException.DoorGone() }

    private fun isThere(folder: DriveRef): Boolean {
        when (drive.status(folder)) {
            FolderStatus.OWN -> {}
            FolderStatus.TRASHED -> drive.untrash(folder)
            FolderStatus.MISSING -> { seen -= folder; return false }
        }
        seen[folder] = now()
        return true
    }

    /** Nobody could read what goes into a folder in the bin, and Drive doesn't say so: asked before writing, every few minutes. */
    private fun ready(folder: DriveRef) = seen[folder]?.let { now() - it in 0.0..CHECK_SECONDS } == true || isThere(folder)

    /** When the answer got lost, the file may be there all the same: sending it again would make two. */
    private fun put(folder: DriveRef, name: String, data: ByteArray) {
        try { drive.upload(folder, name, data) } catch (e: IOException) {
            if (e is DriveProblem || e is DriveHttp.HttpException && e.status < 500) throw e
            if (!try { drive.has(folder, name) } catch (_: IOException) { false }) throw e
        }
    }

    override fun prepare(conversation: ConversationId, recipients: List<TransportAddress>, mailboxes: Map<TransportAddress, MailboxId>, sealer: InvitationSealer): Unit = synchronized(sending) {
        recipients.forEach { DriveRef.of(it) ?: throw TransportException.UnsupportedAddress(it.raw) }
        val missing = recipients.filter { !state.isInvited(conversation, it) }
        val folder = state.ownFolder(conversation)
            // A random name: it says nothing about who is in the chat.
            ?: drive.shareByLink(drive.createFolder("c-${UUID.randomUUID()}")).also { state.setOwnFolder(conversation, it); seen[it] = now() }
        if (missing.isNotEmpty() && !ready(door)) throw TransportException.DoorGone()
        for (r in missing) {
            val sealed = sealer.seal(r, Invitation(owner, conversation, "${DriveRef.SCHEME}:$folder"))
            try { put(door, "${UUID.randomUUID()}$INVITATION", sealed) } catch (e: DriveHttp.HttpException) { if (e.status == 404) throw TransportException.DoorGone() else throw e }
            state.setInvited(conversation, r)
        }
    }

    private fun upload(conversation: ConversationId, name: String, data: ByteArray): Unit = synchronized(sending) {
        val folder = state.ownFolder(conversation) ?: throw TransportException.FolderGone()
        val gone = !ready(folder) || try { put(folder, name, data); false } catch (e: DriveHttp.HttpException) { if (e.status == 404) true else throw e }
        if (!gone) return
        // With another account every folder would look deleted, so ask about the door first.
        check()
        seen -= folder; state.forgetFolder(conversation)
        throw TransportException.FolderGone()
    }

    override fun deliver(envelope: ByteArray, id: UUID, conversation: ConversationId, recipients: List<TransportAddress>) = upload(conversation, "$id$ENVELOPE", envelope)

    override fun putBlob(data: ByteArray, id: UUID, conversation: ConversationId) = upload(conversation, "$id$BLOB", data)

    override fun blob(id: UUID, route: String?): ByteArray? {
        val file = blobs["$route|$id"] ?: return null   // not there yet: the next look will tell
        val limit = (MAX_ATTACHMENT_BYTES + Messenger.SEALING_ROOM).toLong()
        if (file.size > limit) throw WireException("the attachment is too large")
        return fetch(file.ref, limit)
    }

    /** Google refuses some files for good: those it holds to be harmful, and its own documents. */
    private fun fetch(file: DriveRef, limit: Long): ByteArray? = try { drive.download(file, limit) }
        catch (e: DriveHttp.HttpException) { if (e.status in 400..499) throw WireException("Drive won't give out this file") else throw e }
        catch (_: DriveHttp.BadAnswerException) { throw WireException("not what Drive said it is") }

    override fun inbox(): List<InboxItem> {
        try { tidy() } catch (_: TransportException) { }   // reading needs no account
        blobs.clear()
        val items = mutableListOf<Pair<Double, InboxItem>>()
        val waiting = mutableSetOf<String>()
        fun id(name: String, suffix: String) = name.removeSuffix(suffix).takeIf { it != name && it == Text.lower(it) }?.let { parseUuid(it) }
        fun collect(folder: DriveRef, from: TransportAddress, suffix: String, kind: InboxItem.Kind, limit: Int) {
            // Each person's view of a folder is their own: nobody can spoil what someone else's folder holds by claiming it.
            val files = drive.list(folder); val route = "$suffix $folder $from"; val done = state.done(route); val ids = mutableSetOf<UUID>()
            for (f in files) {
                if (suffix == ENVELOPE) id(f.name, BLOB)?.let { blobs["$route|$it"] = f }
                val id = id(f.name, suffix) ?: continue
                ids += id
                if (id in done) continue
                val key = "$route|$id"
                waiting += key
                items += f.created to InboxItem(id, kind, f.size, route, from) {
                    fetched[key] ?: fetch(f.ref, limit.toLong())?.also { data -> if (fetched.values.sumOf { it.size } + data.size <= CACHE_BYTES) fetched[key] = data }
                }
            }
            // What the sender has cleared away needn't be remembered any more.
            if (files.size < DriveHttp.MAX_LISTED) state.keepOnly(route, ids)
        }
        // One person's folder that is gone, or broken, mustn't stop everyone else's messages.
        var failure: IOException? = null; var unreachable = 0
        fun attempt(body: () -> Unit) {
            if (unreachable >= 2) return   // no connection: don't wait for every folder in turn
            try { body(); unreachable = 0 } catch (e: DriveHttp.HttpException) { if (e.status != 404) failure = e }
            catch (_: DriveHttp.BadAnswerException) { } catch (e: IOException) { failure = e; unreachable++ }
        }
        val people = peers().filter { DriveRef.of(it) != null }.distinct()
        for (p in people) attempt { collect(DriveRef.of(p)!!, p, INVITATION, InboxItem.Kind.INVITATION, Invitation.MAX_BYTES) }
        for ((folder, from) in state.joined()) if (from in people) attempt { collect(folder, from, ENVELOPE, InboxItem.Kind.ENVELOPE, Envelope.MAX_BYTES) }
        failure?.let { if (items.isEmpty()) throw it } ?: fetched.keys.retainAll(waiting)
        return items.sortedWith(compareBy({ it.first }, { it.second.id.toString() })).map { it.second }
    }

    private fun done(item: InboxItem, rejected: Boolean) { fetched -= "${item.route}|${item.id}"; state.setDone(item.route!!, item.id, rejected) }
    override fun remove(item: InboxItem) = done(item, rejected = false)
    override fun reject(item: InboxItem) = done(item, rejected = true)
    override fun retryRejected() = state.retryRejected()

    override fun join(invitation: Invitation) {
        val folder = invitation.link.takeIf { it.startsWith("${DriveRef.SCHEME}:") }?.let { DriveRef.of(it.substringAfter(':')) } ?: throw WireException("link")
        // Not a chat folder: our own, or the door of someone we know.
        if (folder.id == door.id || state.ownFolders().any { it.second.id == folder.id } || peers().any { DriveRef.of(it)?.id == folder.id }) throw WireException("link")
        state.join(folder, invitation.from, invitation.conversation)
    }

    /**
     * Once a day: deletes our own messages that everyone has had [KEEP_SECONDS] to fetch, those from an earlier
     * phone too, and looks after the folders. Invitations stay, so a new phone finds its chats again.
     */
    private fun tidy() {
        if (now() - state.tidied < 24 * 60 * 60) return
        // Clearing up must never stop messages from arriving. What is left over goes another day.
        try {
            // Never a file that isn't one of ours, even if Google should show us one.
            for (f in drive.ownBefore(now() - KEEP_SECONDS)) if (OURS.matches(f.name) && now() - f.created > KEEP_SECONDS) drive.delete(f.ref)
            check()
            // Deleted in Drive: the next message makes a new one and invites everyone again.
            for ((conversation, folder) in state.ownFolders()) if (!isThere(folder)) state.forgetFolder(conversation)
        } catch (_: IOException) { return }
        state.tidied = now()
    }

    companion object {
        const val INVITATION = ".invite"; const val ENVELOPE = ".json"; const val BLOB = ".blob"
        const val KEEP_SECONDS = 90 * 24 * 60 * 60.0
        private const val CHECK_SECONDS = 5 * 60.0
        private const val CACHE_BYTES = 4 * 1024 * 1024
        private val OURS = Regex("[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}\\.(json|blob)")

        /** Makes the door, whose link becomes the person's address. */
        fun createDoor(drive: DriveFiles): TransportAddress = drive.shareByLink(drive.createFolder("door-${UUID.randomUUID()}")).address
    }
}
