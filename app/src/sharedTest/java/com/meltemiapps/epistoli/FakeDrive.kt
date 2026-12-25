package com.meltemiapps.epistoli

import com.meltemiapps.epistoli.core.ConversationId
import com.meltemiapps.epistoli.core.TransportAddress
import com.meltemiapps.epistoli.drive.*
import java.io.IOException
import java.util.UUID

/** A pretend Google Drive with several people. It enforces the rules the design relies on: only the owner writes, others read only what is shared by link. */
class FakeDrive {
    class Item(val owner: String, val name: String, val parent: String?, val data: ByteArray?, val created: Double, var shared: Boolean = false, var key: String? = null, var trashed: Boolean = false)
    val items = linkedMapOf<String, Item>()
    var clock = 1_000_000.0
    val broken = mutableSetOf<String>()
    var downloads = 0
    /** Google answers 403 for these. */
    val refused = mutableSetOf<String>()
    /** The next uploads are stored, but the answer gets lost. */
    var lostAnswers = 0
    private var next = 0

    fun account(owner: String) = object : DriveFiles {
        private fun mine(ref: DriveRef) = items[ref.id]?.takeIf { it.owner == owner } ?: throw DriveHttp.HttpException(404)
        private fun add(item: Item) = DriveRef("file-${1000 + next++}-id").also { items[it.id] = item }
        private fun readable(ref: DriveRef): Item {
            if (ref.id in broken) throw IOException("unreachable")
            val item = items[ref.id] ?: throw DriveHttp.HttpException(404)
            val folder = item.parent?.let { items[it] } ?: item
            if (!folder.shared || folder.trashed || (item === folder && item.key != ref.key)) throw DriveHttp.HttpException(404)
            return item
        }
        private fun describe(id: String, i: Item) = DriveFile(DriveRef(id), i.name, i.data!!.size.toLong(), i.created)

        override fun account() = DriveAccount("id-$owner", "$owner@example.com")
        override fun createFolder(name: String) = add(Item(owner, name, null, null, clock))
        override fun shareByLink(folder: DriveRef): DriveRef { val i = mine(folder); i.shared = true; i.key = "key${folder.id.filter { it.isDigit() }}"; return folder.copy(key = i.key) }
        override fun status(folder: DriveRef) = items[folder.id]?.takeIf { it.owner == owner }?.let { if (it.trashed) FolderStatus.TRASHED else FolderStatus.OWN } ?: FolderStatus.MISSING
        override fun untrash(folder: DriveRef) { mine(folder).trashed = false }
        override fun upload(folder: DriveRef, name: String, data: ByteArray) { mine(folder); clock += 1; add(Item(owner, name, folder.id, data, clock)); if (lostAnswers > 0) { lostAnswers--; throw IOException("no answer") } }
        override fun has(folder: DriveRef, name: String) = items.values.any { it.owner == owner && it.parent == folder.id && it.name == name }
        override fun ownBefore(before: Double) = items.filter { it.value.owner == owner && it.value.data != null && it.value.created < before }.map { (id, i) -> describe(id, i) }
        override fun delete(file: DriveRef) { mine(file); items -= file.id }
        override fun list(folder: DriveRef): List<DriveFile> { readable(folder); return items.filter { it.value.parent == folder.id }.map { (id, i) -> describe(id, i) } }
        override fun download(file: DriveRef, limit: Long): ByteArray? { downloads++; if (file.id in refused) throw DriveHttp.HttpException(403, "cannotDownloadAbusiveFile"); return readable(file).data!!.also { if (it.size > limit) throw DriveHttp.BadAnswerException("too large") } }
    }
}

/** What the phone remembers about Drive, without a database. StoresTest checks that the real one does the same. */
class MemoryDriveState : DriveState {
    override var account: DriveAccount? = null
    override var tidied = 0.0
    val own = linkedMapOf<ConversationId, DriveRef>(); val invited = mutableSetOf<Pair<ConversationId, TransportAddress>>()
    val joined = linkedMapOf<Pair<DriveRef, TransportAddress>, ConversationId>(); val done = mutableMapOf<Pair<String, UUID>, Boolean>()
    override fun ownFolder(conversation: ConversationId) = own[conversation]
    override fun ownFolders() = own.toList()
    override fun setOwnFolder(conversation: ConversationId, folder: DriveRef) { own[conversation] = folder }
    override fun forgetFolder(conversation: ConversationId) { own -= conversation; invited.removeAll { it.first == conversation } }
    override fun isInvited(conversation: ConversationId, person: TransportAddress) = conversation to person in invited
    override fun setInvited(conversation: ConversationId, person: TransportAddress) { invited += conversation to person }
    override fun forgetOwn() { own.clear(); invited.clear() }
    override fun joined() = joined.keys.toList()
    override fun join(folder: DriveRef, owner: TransportAddress, conversation: ConversationId) { joined[folder to owner] = conversation }
    override fun done(folder: String) = done.keys.filter { it.first == folder }.mapTo(mutableSetOf()) { it.second }
    override fun setDone(folder: String, id: UUID, rejected: Boolean) { done[folder to id] = rejected }
    override fun keepOnly(folder: String, listed: Set<UUID>) { done.keys.removeAll { it.first == folder && it.second !in listed } }
    override fun retryRejected() { done.values.removeAll { it } }
}
