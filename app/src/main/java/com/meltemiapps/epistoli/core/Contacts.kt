package com.meltemiapps.epistoli.core

import java.util.UUID

/** How we got a key. */
enum class KeySource(val wire: String) {
    /** Scanned with the camera from the person's own phone, in person. */
    SCANNED_IN_PERSON("scannedInPerson"),
    /** Pasted, or received any other way. */
    RECEIVED_OTHERWISE("receivedOtherwise");
    companion object { fun of(wire: String) = entries.firstOrNull { it.wire == wire } }
}

/** One key a contact has used. */
data class ContactKey(
    val fingerprint: String, val publicKey: ByteArray, val source: KeySource, val firstSeen: Double,
    /** When a newer key replaced this one; null for the current key. */
    val replacedAt: Double? = null,
) {
    override fun equals(other: Any?) = other is ContactKey && fingerprint == other.fingerprint && publicKey.contentEquals(other.publicKey) &&
        source == other.source && firstSeen == other.firstSeen && replacedAt == other.replacedAt
    override fun hashCode() = fingerprint.hashCode()
}

data class Contact(
    val id: UUID = UUID.randomUUID(),
    val displayName: String,
    /** Identifies the person across key changes. */
    val address: TransportAddress,
    /** Oldest first, never empty; the last is current. */
    val keys: List<ContactKey>,
    /** Set when the key changed and the new one hasn't been scanned in person. Only a camera scan clears it. */
    val keyChangedAt: Double? = null,
    /** From their code; null for group members we were introduced to. */
    val mailbox: MailboxId? = null,
    val blockedAt: Double? = null,
) {
    init { require(keys.isNotEmpty()) { "a contact needs a key" } }
    val currentKey get() = keys.last()
    val isBlocked get() = blockedAt != null
    val isVerified get() = currentKey.source == KeySource.SCANNED_IN_PERSON && keyChangedAt == null
    val needsKeyChangeWarning get() = keyChangedAt != null
}

/** A key offered for a contact, already checked against its fingerprint. */
data class OfferedKey(
    val displayName: String, val address: TransportAddress, val fingerprint: String, val publicKey: ByteArray,
    val source: KeySource, val mailbox: MailboxId? = null,
) {
    override fun equals(other: Any?) = other is OfferedKey && fingerprint == other.fingerprint && address == other.address && source == other.source
    override fun hashCode() = fingerprint.hashCode()
}

sealed interface KeyOfferOutcome {
    data object Added : KeyOfferOutcome
    data object Unchanged : KeyOfferOutcome
    /** Same key, now scanned in person. */
    data object Verified : KeyOfferOutcome
    /** A different key for a known contact. [warning] is false only when it was scanned in person. */
    data class KeyChanged(val warning: Boolean) : KeyOfferOutcome
    /** The same person and key, now reached at another address (another Google account, for example). */
    data class Moved(val from: TransportAddress) : KeyOfferOutcome
}

sealed class KeyOfferException(message: String) : Exception(message) {
    class OwnCode : KeyOfferException("own code")
    class KeyBelongsToAnotherContact(val name: String) : KeyOfferException("key belongs to another contact")
    /** The code has [name]'s key but a new address, and wasn't scanned in person. */
    class NewAddressNeedsScan(val name: String) : KeyOfferException("new address, not scanned in person")
}

object ContactRules {
    /**
     * Decides what an offered key does to the contact list. Pure: the caller saves the result.
     *
     * [direct]: the person gave us this code themselves, rather than a group introducing its members. Only then
     * can a known key get a new address: a code's address isn't signed, so for a contact whose key was checked
     * in person, the new one must be scanned in person too.
     */
    fun apply(
        offer: OfferedKey, existing: Contact?, contactWithSameKey: Contact?,
        ownFingerprint: String, ownAddress: TransportAddress, now: Double, direct: Boolean = false,
    ): Pair<Contact, KeyOfferOutcome> {
        if (offer.fingerprint.equals(ownFingerprint, ignoreCase = true) || offer.address == ownAddress) throw KeyOfferException.OwnCode()
        if (contactWithSameKey != null && contactWithSameKey.address != offer.address) {
            if (!direct || existing != null) throw KeyOfferException.KeyBelongsToAnotherContact(contactWithSameKey.displayName)
            val scanned = offer.source == KeySource.SCANNED_IN_PERSON
            if (contactWithSameKey.isVerified && !scanned) throw KeyOfferException.NewAddressNeedsScan(contactWithSameKey.displayName)
            val keys = if (scanned) contactWithSameKey.keys.dropLast(1) + contactWithSameKey.currentKey.copy(source = KeySource.SCANNED_IN_PERSON) else contactWithSameKey.keys
            return contactWithSameKey.copy(address = offer.address, mailbox = offer.mailbox ?: contactWithSameKey.mailbox, keys = keys,
                keyChangedAt = if (scanned) null else contactWithSameKey.keyChangedAt) to KeyOfferOutcome.Moved(contactWithSameKey.address)
        }
        val newKey = ContactKey(offer.fingerprint, offer.publicKey, offer.source, now)
        if (existing == null) {
            return Contact(displayName = offer.displayName, address = offer.address, keys = listOf(newKey), mailbox = offer.mailbox) to KeyOfferOutcome.Added
        }
        // A code always carries the current mailbox ID; a group introduction never clears it.
        val contact = existing.copy(mailbox = offer.mailbox ?: existing.mailbox)
        if (contact.currentKey.fingerprint == offer.fingerprint) {
            if (offer.source == KeySource.SCANNED_IN_PERSON && (!contact.isVerified || contact.needsKeyChangeWarning)) {
                val keys = contact.keys.dropLast(1) + contact.currentKey.copy(source = KeySource.SCANNED_IN_PERSON)
                return contact.copy(keys = keys, keyChangedAt = null) to KeyOfferOutcome.Verified
            }
            return contact to KeyOfferOutcome.Unchanged
        }
        val warning = offer.source != KeySource.SCANNED_IN_PERSON
        val keys = contact.keys.dropLast(1) + contact.currentKey.copy(replacedAt = now) + newKey
        return contact.copy(keys = keys, keyChangedAt = if (warning) now else null) to KeyOfferOutcome.KeyChanged(warning)
    }
}
