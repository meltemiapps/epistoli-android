package com.meltemiapps.epistoli.keys

import com.meltemiapps.epistoli.core.*
import com.meltemiapps.epistoli.storage.SealedDatabase
import com.meltemiapps.epistoli.storage.SealedStorageException
import java.util.UUID

/** Contacts and their key history, in the SQLCipher database. Public keys only. */
class ContactStore(private val db: SealedDatabase) {
    /** Every contact, by name. */
    fun all(): List<Contact> = db.write {
        val keys = query("SELECT * FROM contactKey ORDER BY id") { it.text("contactId") to key(it) }.groupBy({ it.first }, { it.second })
        query("SELECT * FROM contact ORDER BY displayName COLLATE NOCASE, createdAt") { contact(it, keys[it.text("id")].orEmpty()) }
    }

    fun contact(id: UUID): Contact? = all().firstOrNull { it.id == id }

    /** Applies a scanned or pasted key (see [ContactRules]) and saves the result, atomically. */
    fun offer(offer: OfferedKey, me: Identity, now: Double = nowSeconds(), direct: Boolean = false): Pair<Contact, KeyOfferOutcome> = db.write {
        val all = all()
        val existing = all.firstOrNull { it.address == offer.address }
        val sameKey = all.firstOrNull { it.currentKey.fingerprint == offer.fingerprint }
        val result = ContactRules.apply(offer, existing, sameKey, me.fingerprint.hex, me.address, now, direct)
        save(result.first, isNew = result.second == KeyOfferOutcome.Added, now = now)
        result
    }

    fun rename(id: UUID, name: String) {
        val trimmed = name.trimmed()
        if (trimmed.isNotEmpty()) db.execute("UPDATE contact SET displayName = ? WHERE id = ?", trimmed, id.upper)
    }

    /** Blocks or unblocks a contact. Blocking keeps their key and history. */
    fun setBlocked(id: UUID, blocked: Boolean, now: Double = nowSeconds()) =
        db.execute("UPDATE contact SET blockedAt = ? WHERE id = ?", if (blocked) now else null, id.upper)

    /** Replaces every contact, atomically: used to restore a key backup. */
    fun replaceAll(contacts: List<Contact>, now: Double = nowSeconds()) = db.write {
        execute("DELETE FROM contact")
        contacts.forEach { save(it, isNew = true, now = now) }
    }

    fun delete(id: UUID) = db.execute("DELETE FROM contact WHERE id = ?", id.upper)

    private fun save(c: Contact, isNew: Boolean, now: Double) {
        if (isNew) {
            db.execute("INSERT INTO contact (id, displayName, address, keyChangedAt, createdAt, mailbox, blockedAt) VALUES (?, ?, ?, ?, ?, ?, ?)",
                c.id.upper, c.displayName, c.address.raw, c.keyChangedAt, now, c.mailbox?.hex, c.blockedAt)
        } else {
            // The person may have renamed the contact; a code's name never overwrites it.
            db.execute("UPDATE contact SET address = ?, keyChangedAt = ?, mailbox = ? WHERE id = ?", c.address.raw, c.keyChangedAt, c.mailbox?.hex, c.id.upper)
        }
        db.execute("DELETE FROM contactKey WHERE contactId = ?", c.id.upper)
        for (k in c.keys) {
            db.execute("INSERT INTO contactKey (contactId, fingerprint, publicKey, source, firstSeen, replacedAt) VALUES (?, ?, ?, ?, ?, ?)",
                c.id.upper, k.fingerprint, k.publicKey, k.source.wire, k.firstSeen, k.replacedAt)
        }
    }

    private fun key(r: SealedDatabase.Row) = ContactKey(r.text("fingerprint"), r.blob("publicKey"),
        KeySource.of(r.text("source")) ?: KeySource.RECEIVED_OTHERWISE, r.double("firstSeen"), r.doubleOrNull("replacedAt"))

    private fun contact(r: SealedDatabase.Row, keys: List<ContactKey>): Contact {
        val id = parseUuid(r.text("id"))
        val address = TransportAddress.of(r.text("address"))
        if (id == null || address == null || keys.isEmpty()) throw SealedStorageException("corrupt contact row")
        return Contact(id, r.text("displayName"), address, keys, r.doubleOrNull("keyChangedAt"), r.textOrNull("mailbox")?.let { MailboxId.of(it) }, r.doubleOrNull("blockedAt"))
    }
}
