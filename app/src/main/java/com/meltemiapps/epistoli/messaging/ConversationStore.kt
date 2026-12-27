package com.meltemiapps.epistoli.messaging

import com.meltemiapps.epistoli.core.*
import com.meltemiapps.epistoli.storage.SealedDatabase
import java.io.ByteArrayOutputStream
import java.util.UUID

/** A chat as this phone sees it. */
data class Conversation(
    val id: ConversationId,
    /** Our own address in this chat. After restoring a different key it isn't ours any more, and the chat can only be read. */
    val owner: TransportAddress,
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
    fun conversations(): List<Conversation> = db.write { query("SELECT * FROM conversation ORDER BY lastActivity DESC") { head(it) }.filterNotNull().map(::complete) }

    fun conversation(id: ConversationId): Conversation? = db.write { first("SELECT * FROM conversation WHERE id = ?", id.raw) { head(it) }?.let(::complete) }

    /** Messages in display order. */
    fun messages(id: ConversationId): List<ChatMessage> =
        db.query("SELECT * FROM message WHERE conversationId = ?", id.raw) { message(it) }.filterNotNull().sortedWith(ChatMessage.ORDER)

    /** Read in pieces: Android hands out at most 2 MB of a row at a time. */
    fun attachmentData(message: UUID): ByteArray? {
        val size = db.first("SELECT length(data) AS n FROM attachment WHERE id = ?", message.upper) { it.long("n") } ?: return null
        val out = ByteArrayOutputStream(size.toInt())
        var offset = 1L
        while (offset <= size) {
            out.write(db.first("SELECT substr(data, ?, $CHUNK) AS part FROM attachment WHERE id = ?", offset, message.upper) { it.blob("part") } ?: return null)
            offset += CHUNK
        }
        return out.toByteArray()
    }

    fun sender(id: UUID): TransportAddress? = db.first("SELECT sender FROM message WHERE id = ?", id.upper) { it.text("sender") }?.let { TransportAddress.of(it) }

    fun hasMessage(id: UUID): Boolean = db.first("SELECT 1 AS n FROM message WHERE id = ?", id.upper) { true } ?: false

    /** Creates the conversation if it doesn't exist yet. Returns the stored one. */
    fun create(id: ConversationId, owner: TransportAddress, title: String?, members: List<TransportAddress>, now: Double): Conversation = db.write {
        if (first("SELECT id FROM conversation WHERE id = ?", id.raw) { true } == null) {
            execute("INSERT INTO conversation (id, owner, title, pgp, lamport, createdAt, lastActivity) VALUES (?, ?, ?, 1, 0, ?, ?)", id.raw, owner.raw, title, now, now)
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
        val attachmentId = if (m.content is MessageContent.Attachment && attachment != null) m.id.upper else null
        if (attachmentId != null) execute("INSERT INTO attachment (id, data) VALUES (?, ?)", attachmentId, attachment)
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

    /**
     * Someone (perhaps us) is reached at another address now: their chats go on there. A one-to-one chat's ID is made
     * from both addresses, so it gets a new one, the same on both phones once each has the other's new code.
     */
    fun replaceAddress(old: TransportAddress, new: TransportAddress): Unit = db.write {
        if (old == new) return@write
        for (raw in query("SELECT id FROM conversation") { it.text("id") }) {
            val id = ConversationId.of(raw) ?: continue
            if (old !in id.directMembers) continue
            val moved = ConversationId.direct(id.directMembers.first { it != old }, new) ?: continue
            // A chat may have been started there already: then the two become one.
            execute("""INSERT INTO conversation (id, owner, title, pgp, pgpLamport, lamport, createdAt, lastActivity)
                SELECT ?, owner, title, pgp, pgpLamport, lamport, createdAt, lastActivity FROM conversation WHERE id = ?
                ON CONFLICT(id) DO UPDATE SET lamport = max(lamport, excluded.lamport), createdAt = min(createdAt, excluded.createdAt), lastActivity = max(lastActivity, excluded.lastActivity),
                pgp = CASE WHEN excluded.pgpLamport > pgpLamport THEN excluded.pgp ELSE pgp END, pgpLamport = max(pgpLamport, excluded.pgpLamport)""", moved.raw, raw)
            execute("UPDATE OR IGNORE conversationMember SET conversationId = ? WHERE conversationId = ?", moved.raw, raw)
            execute("UPDATE message SET conversationId = ? WHERE conversationId = ?", moved.raw, raw)
            execute("DELETE FROM conversation WHERE id = ?", raw)
        }
        execute("UPDATE conversation SET owner = ? WHERE owner = ?", new.raw, old.raw)
        execute("UPDATE OR REPLACE conversationMember SET address = ? WHERE address = ?", new.raw, old.raw)
        execute("UPDATE message SET sender = ? WHERE sender = ?", new.raw, old.raw)
    }

    fun delete(id: ConversationId) = db.write {
        execute("DELETE FROM attachment WHERE id IN (SELECT attachmentId FROM message WHERE conversationId = ? AND attachmentId IS NOT NULL)", id.raw)
        execute("DELETE FROM conversation WHERE id = ?", id.raw)
    }

    // A row that can't be read is left out: it mustn't stop the app from opening everything else.
    private fun head(r: SealedDatabase.Row): Conversation? = Conversation(
        ConversationId.of(r.text("id")) ?: return null, TransportAddress.of(r.text("owner")) ?: return null,
        r.textOrNull("title"), emptyList(), r.bool("pgp"), r.long("lamport"), r.double("lastActivity"), null)

    private fun complete(c: Conversation) = c.copy(
        members = db.query("SELECT address FROM conversationMember WHERE conversationId = ? ORDER BY address", c.id.raw) { it.text("address") }.mapNotNull { TransportAddress.of(it) },
        lastMessage = db.query("SELECT * FROM message WHERE conversationId = ? ORDER BY lamport DESC LIMIT 8", c.id.raw) { message(it) }.filterNotNull().maxWithOrNull(ChatMessage.ORDER))

    private fun message(r: SealedDatabase.Row): ChatMessage? {
        val content = try { Wire.read(r.text("content").toByteArray()) { Wire.content(it) } } catch (_: WireException) { return null }
        return ChatMessage(parseUuid(r.text("id")) ?: return null, ConversationId.of(r.text("conversationId")) ?: return null, TransportAddress.of(r.text("sender")) ?: return null,
            r.bool("outgoing"), r.long("lamport"), r.double("sentAt"), r.bool("pgp"), content)
    }

    private companion object { const val CHUNK = 1024 * 1024 }
}
