package com.meltemiapps.epistoli.messaging

import com.meltemiapps.epistoli.core.*
import com.meltemiapps.epistoli.storage.SealedDatabase
import com.meltemiapps.epistoli.storage.SealedStorageException
import java.io.ByteArrayOutputStream
import java.util.UUID

/** A chat as this phone sees it. */
data class Conversation(
    val id: ConversationId,
    /** Groups only; a direct chat shows the contact's name. */
    val title: String?,
    /** Everyone except us. */
    val members: List<TransportAddress>,
    /** PGP for the messages we send (on by default). Shared: changing it tells the other members. */
    val pgp: Boolean,
    val lamport: Long,
    val lastActivity: Double,
    val lastMessage: ChatMessage?,
) { val kind get() = id.kind }

data class ChatMessage(
    val id: UUID, val conversation: ConversationId, val sender: TransportAddress, val outgoing: Boolean, val lamport: Long, val sentAt: Double,
    /** Whether this message travelled PGP-encrypted (false: signed, protected in transit only). */
    val pgp: Boolean,
    val content: MessageContent,
) {
    companion object {
        /** The same order on every phone: Lamport counter, then sender, then message ID. */
        val ORDER: Comparator<ChatMessage> = compareBy({ it.lamport }, { it.sender.raw }, { it.id.upper })
    }
}

/** Conversations, messages and attachments, in the SQLCipher database next to the contacts. */
class ConversationStore(private val db: SealedDatabase) {
    /** Every conversation, most recent first, each with its last message. */
    fun conversations(): List<Conversation> = db.write { query("SELECT * FROM conversation ORDER BY lastActivity DESC") { head(it) }.map(::complete) }

    fun conversation(id: ConversationId): Conversation? = db.write { first("SELECT * FROM conversation WHERE id = ?", id.raw) { head(it) }?.let(::complete) }

    /** Messages in display order. */
    fun messages(id: ConversationId): List<ChatMessage> =
        db.query("SELECT * FROM message WHERE conversationId = ?", id.raw) { message(it) }.sortedWith(ChatMessage.ORDER)

    /** Read in pieces: Android hands out at most 2 MB of a row at a time. */
    fun attachmentData(blob: UUID): ByteArray? {
        val size = db.first("SELECT length(data) AS n FROM attachment WHERE id = ?", blob.upper) { it.long("n") } ?: return null
        val out = ByteArrayOutputStream(size.toInt())
        var offset = 1L
        while (offset <= size) {
            out.write(db.first("SELECT substr(data, ?, $CHUNK) AS part FROM attachment WHERE id = ?", offset, blob.upper) { it.blob("part") } ?: return null)
            offset += CHUNK
        }
        return out.toByteArray()
    }

    fun hasMessage(id: UUID): Boolean = db.first("SELECT 1 AS n FROM message WHERE id = ?", id.upper) { true } ?: false

    /** Creates the conversation if it doesn't exist yet. Returns the stored one. */
    fun create(id: ConversationId, title: String?, members: List<TransportAddress>, now: Double): Conversation = db.write {
        if (first("SELECT id FROM conversation WHERE id = ?", id.raw) { true } == null) {
            execute("INSERT INTO conversation (id, title, pgp, lamport, createdAt, lastActivity) VALUES (?, ?, 1, 0, ?, ?)", id.raw, title, now, now)
            for (m in members.toSet()) execute("INSERT INTO conversationMember (conversationId, address) VALUES (?, ?)", id.raw, m.raw)
        }
        conversation(id)!!
    }

    /** Takes the next Lamport counter for a message we're about to send. */
    fun nextLamport(id: ConversationId): Long = db.write {
        val next = Lamport.next(first("SELECT lamport FROM conversation WHERE id = ?", id.raw) { it.long("lamport") } ?: 0)
        execute("UPDATE conversation SET lamport = ? WHERE id = ?", next, id.raw)
        next
    }

    /** Saves a message, merges its Lamport counter and applies a PGP setting change. False for a duplicate. */
    fun insert(m: ChatMessage, attachment: ByteArray? = null, now: Double): Boolean = db.write {
        if (hasMessage(m.id)) return@write false
        val info = (m.content as? MessageContent.Attachment)?.info
        val attachmentId = if (info != null && attachment != null) info.blob.upper else null
        if (attachmentId != null) execute("INSERT OR REPLACE INTO attachment (id, data) VALUES (?, ?)", attachmentId, attachment)
        execute("INSERT INTO message (id, conversationId, sender, outgoing, lamport, sentAt, receivedAt, pgp, content, attachmentId) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
            m.id.upper, m.conversation.raw, m.sender.raw, m.outgoing, m.lamport, m.sentAt, now, m.pgp, Wire.content(m.content).toString(), attachmentId)
        val (local, pgpLamport) = first("SELECT lamport, pgpLamport FROM conversation WHERE id = ?", m.conversation.raw) { it.long("lamport") to it.long("pgpLamport") } ?: (0L to 0L)
        execute("UPDATE conversation SET lamport = ?, lastActivity = ? WHERE id = ?", Lamport.merge(local, m.lamport), now, m.conversation.raw)
        // The latest setting wins, by Lamport counter, so every member ends up with the same one.
        val setting = m.content as? MessageContent.PgpSetting
        if (setting != null && m.lamport >= pgpLamport) {
            execute("UPDATE conversation SET pgp = ?, pgpLamport = ? WHERE id = ?", setting.on, m.lamport, m.conversation.raw)
        }
        true
    }

    fun delete(id: ConversationId) = db.write {
        execute("DELETE FROM attachment WHERE id IN (SELECT attachmentId FROM message WHERE conversationId = ? AND attachmentId IS NOT NULL)", id.raw)
        execute("DELETE FROM conversation WHERE id = ?", id.raw)
    }

    private fun head(r: SealedDatabase.Row) = Conversation(
        ConversationId.of(r.text("id")) ?: throw SealedStorageException("corrupt conversation row"),
        r.textOrNull("title"), emptyList(), r.bool("pgp"), r.long("lamport"), r.double("lastActivity"), null)

    private fun complete(c: Conversation) = c.copy(
        members = db.query("SELECT address FROM conversationMember WHERE conversationId = ? ORDER BY address", c.id.raw) { it.text("address") }.mapNotNull { TransportAddress.of(it) },
        lastMessage = db.query("SELECT * FROM message WHERE conversationId = ? ORDER BY lamport DESC LIMIT 8", c.id.raw) { message(it) }.maxWithOrNull(ChatMessage.ORDER))

    private fun message(r: SealedDatabase.Row): ChatMessage {
        val id = parseUuid(r.text("id"))
        val conversation = ConversationId.of(r.text("conversationId"))
        val sender = TransportAddress.of(r.text("sender"))
        if (id == null || conversation == null || sender == null) throw SealedStorageException("corrupt message row")
        return ChatMessage(id, conversation, sender, r.bool("outgoing"), r.long("lamport"), r.double("sentAt"), r.bool("pgp"),
            Wire.read(r.text("content").toByteArray()) { Wire.content(it) })
    }

    private companion object { const val CHUNK = 1024 * 1024 }
}
