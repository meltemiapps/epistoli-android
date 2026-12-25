package com.meltemiapps.epistoli.drive

import com.meltemiapps.epistoli.core.ConversationId
import com.meltemiapps.epistoli.core.TransportAddress
import com.meltemiapps.epistoli.core.parseUuid
import com.meltemiapps.epistoli.core.upper
import com.meltemiapps.epistoli.storage.SealedDatabase
import java.util.UUID

/** What this phone remembers about Drive. It says who talks to whom, so it's kept in the encrypted database. */
interface DriveState {
    /** The Google account this phone uses; null until it's connected. */
    var account: DriveAccount?
    /** When old files were last cleared away. */
    var tidied: Double

    /** Our own folder for each conversation. */
    fun ownFolder(conversation: ConversationId): DriveRef?
    fun ownFolders(): List<Pair<ConversationId, DriveRef>>
    fun setOwnFolder(conversation: ConversationId, folder: DriveRef)
    /** The folder is gone, and with it the use of its invitations. */
    fun forgetFolder(conversation: ConversationId)
    /** Whether our door holds an invitation to our folder for this person. */
    fun isInvited(conversation: ConversationId, person: TransportAddress): Boolean
    fun setInvited(conversation: ConversationId, person: TransportAddress)
    /** Another account or another door: everything we made ourselves starts again. What others shared with us stays. */
    fun forgetOwn()

    /** Contacts' folders we were invited to, and whose each is. */
    fun joined(): List<Pair<DriveRef, TransportAddress>>
    /** Only the newest few are kept for each owner: every one costs a request at each look. */
    fun join(folder: DriveRef, owner: TransportAddress, conversation: ConversationId)

    /** Items in someone's folder that are dealt with, or set aside. */
    fun done(folder: String): Set<UUID>
    fun setDone(folder: String, id: UUID, rejected: Boolean)
    fun keepOnly(folder: String, listed: Set<UUID>)
    fun retryRejected()
}

/** Tables: [SealedDatabase]. */
class StoredDriveState(private val db: SealedDatabase) : DriveState {
    private fun value(name: String) = db.first("SELECT value FROM driveValue WHERE name = ?", name) { it.text("value") }
    private fun set(name: String, value: String?) = if (value == null) db.execute("DELETE FROM driveValue WHERE name = ?", name)
        else db.execute("INSERT OR REPLACE INTO driveValue (name, value) VALUES (?, ?)", name, value)

    override var account: DriveAccount?
        get() = value("account")?.let { DriveAccount(it, value("email")) }
        set(v) = db.write { set("account", v?.id); set("email", v?.email) }
    override var tidied: Double
        get() = value("tidied")?.toDoubleOrNull() ?: 0.0
        set(v) = set("tidied", v.toString())

    /** A door that was made for [account] but that no identity uses yet, so a second try doesn't make another. */
    fun spareDoor(account: DriveAccount): DriveRef? = value("spareDoor")?.takeIf { it.substringBefore(' ') == account.id }?.let { DriveRef.of(it.substringAfter(' ')) }
    fun setSpareDoor(account: DriveAccount, door: DriveRef?) = set("spareDoor", door?.let { "${account.id} $it" })

    /** Our new address, from the moment the chats use it until the identity does too (Environment.move). */
    var moving: TransportAddress?
        get() = value("moving")?.let { TransportAddress.of(it) }
        set(v) = set("moving", v?.raw)

    override fun ownFolder(conversation: ConversationId) = db.first("SELECT folder FROM driveOwn WHERE conversation = ?", conversation.raw) { it.text("folder") }?.let { DriveRef.of(it) }
    override fun ownFolders() = db.query("SELECT * FROM driveOwn") { ConversationId.of(it.text("conversation")) to DriveRef.of(it.text("folder")) }.mapNotNull { (c, f) -> if (c == null || f == null) null else c to f }
    override fun setOwnFolder(conversation: ConversationId, folder: DriveRef) = db.execute("INSERT OR REPLACE INTO driveOwn (conversation, folder) VALUES (?, ?)", conversation.raw, folder.toString())
    override fun forgetFolder(conversation: ConversationId) = db.write { execute("DELETE FROM driveOwn WHERE conversation = ?", conversation.raw); execute("DELETE FROM driveInvited WHERE conversation = ?", conversation.raw) }
    override fun isInvited(conversation: ConversationId, person: TransportAddress) = db.first("SELECT 1 AS n FROM driveInvited WHERE conversation = ? AND person = ?", conversation.raw, person.raw) { true } ?: false
    override fun setInvited(conversation: ConversationId, person: TransportAddress) = db.execute("INSERT OR IGNORE INTO driveInvited (conversation, person) VALUES (?, ?)", conversation.raw, person.raw)
    override fun forgetOwn() = db.write { execute("DELETE FROM driveOwn"); execute("DELETE FROM driveInvited") }

    override fun joined() = db.query("SELECT * FROM driveJoined ORDER BY rowid") { DriveRef.of(it.text("folder")) to TransportAddress.of(it.text("owner")) }.mapNotNull { (f, o) -> if (f == null || o == null) null else f to o }
    override fun join(folder: DriveRef, owner: TransportAddress, conversation: ConversationId) = db.write {
        execute("INSERT OR REPLACE INTO driveJoined (folder, owner, conversation) VALUES (?, ?, ?)", folder.toString(), owner.raw, conversation.raw)
        execute("DELETE FROM driveJoined WHERE owner = ?1 AND conversation = ?2 AND rowid NOT IN (SELECT rowid FROM driveJoined WHERE owner = ?1 AND conversation = ?2 ORDER BY rowid DESC LIMIT $FOLDERS_PER_CHAT)", owner.raw, conversation.raw)
        execute("DELETE FROM driveJoined WHERE owner = ?1 AND rowid NOT IN (SELECT rowid FROM driveJoined WHERE owner = ?1 ORDER BY rowid DESC LIMIT $FOLDERS_PER_OWNER)", owner.raw)
    }

    override fun done(folder: String) = db.query("SELECT id FROM driveDone WHERE folder = ?", folder) { parseUuid(it.text("id")) }.filterNotNullTo(mutableSetOf())
    override fun setDone(folder: String, id: UUID, rejected: Boolean) = db.execute("INSERT OR REPLACE INTO driveDone (folder, id, rejected) VALUES (?, ?, ?)", folder, id.upper, rejected)
    override fun keepOnly(folder: String, listed: Set<UUID>) { val gone = done(folder) - listed; if (gone.isNotEmpty()) db.write { gone.forEach { execute("DELETE FROM driveDone WHERE folder = ? AND id = ?", folder, it.upper) } } }
    override fun retryRejected() = db.execute("DELETE FROM driveDone WHERE rejected = 1")

    companion object { const val FOLDERS_PER_CHAT = 3; const val FOLDERS_PER_OWNER = 60 }

    /** Another person's key is on this phone now. */
    fun clear() = db.write { for (t in listOf("driveValue", "driveOwn", "driveInvited", "driveJoined", "driveDone")) execute("DELETE FROM $t") }
}
