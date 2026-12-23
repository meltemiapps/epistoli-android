package com.meltemiapps.epistoli.keys

import com.meltemiapps.epistoli.core.*
import com.meltemiapps.epistoli.crypto.PgpPrivateKey
import com.meltemiapps.epistoli.crypto.SealedCrypto
import com.meltemiapps.epistoli.crypto.SealedCryptoException
import com.meltemiapps.epistoli.storage.SecretStore
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import java.io.File

/** Seconds between 1970 and 2001. Backup dates count from 2001 (Swift's default), unlike the wire format's. */
private const val APPLE_EPOCH = 978_307_200.0

/** Everything a backup holds: the identity and the contact list, never messages. In plaintext only in memory. */
class KeyBackupContents(
    val displayName: String, val address: TransportAddress, val mailbox: MailboxId, val privateKey: ByteArray,
    val contacts: List<Contact>, val createdAt: Double,
) {
    constructor(identity: Identity, contacts: List<Contact>, now: Double = nowSeconds()) :
        this(identity.displayName, identity.address, identity.mailbox, identity.privateKey.data, contacts.sortedBy { it.id.upper }, now)

    fun encoded(): ByteArray = json(privateKey, createdAt).toString().toByteArray()

    /** A digest of everything except the private key and the date: equal digests mean the backup is up to date. */
    val stateDigest: String get() = sha256Hex(json(ByteArray(0), APPLE_EPOCH).toString().toByteArray())

    private fun json(privateKey: ByteArray, createdAt: Double): JsonObject = Wire.obj(
        "v" to num(VERSION), "displayName" to str(displayName), "address" to str(address.raw), "mailbox" to str(mailbox.hex),
        "privateKey" to b64(privateKey), "createdAt" to date(createdAt),
        "contacts" to JsonArray(contacts.map { c ->
            Wire.obj(
                "id" to str(c.id.upper), "displayName" to str(c.displayName), "address" to str(c.address.raw), "mailbox" to c.mailbox?.let { str(it.hex) },
                "keyChangedAt" to c.keyChangedAt?.let(::date), "blockedAt" to c.blockedAt?.let(::date),
                "keys" to JsonArray(c.keys.map { k ->
                    Wire.obj("fingerprint" to str(k.fingerprint), "publicKey" to b64(k.publicKey), "source" to str(k.source.wire),
                        "firstSeen" to date(k.firstSeen), "replacedAt" to k.replacedAt?.let(::date))
                }))
        }))

    companion object {
        const val VERSION = 1
        private fun date(seconds: Double) = num(seconds - APPLE_EPOCH)
        private fun JsonObject.date(key: String) = double(key) + APPLE_EPOCH
        private fun JsonObject.optionalDate(key: String) = if (this[key] == null || this[key] is JsonNull) null else date(key)
        private fun JsonObject.array(key: String) = (this[key] as? JsonArray ?: throw WireException(key)).map { it as? JsonObject ?: throw WireException(key) }
        private fun mailbox(hex: String) = MailboxId.of(hex) ?: throw WireException("mailbox")

        fun decode(plaintext: ByteArray): KeyBackupContents = Wire.read(plaintext) { o ->
            KeyBackupContents(
                o.string("displayName"), o.address("address"), mailbox(o.string("mailbox")), o.data("privateKey"),
                o.array("contacts").map { c ->
                    val keys = c.array("keys").map { k ->
                        ContactKey(k.string("fingerprint"), k.data("publicKey"), KeySource.of(k.string("source")) ?: throw WireException("source"),
                            k.date("firstSeen"), k.optionalDate("replacedAt"))
                    }
                    if (keys.isEmpty()) throw WireException("keys")
                    Contact(c.uuid("id"), c.string("displayName"), c.address("address"), keys, c.optionalDate("keyChangedAt"),
                        c.optionalPrimitive("mailbox")?.let(::mailbox), c.optionalDate("blockedAt"))
                },
                o.date("createdAt"),
            )
        }
    }
}

sealed class KeyBackupException(message: String) : Exception(message) {
    /** OpenPGP's authenticated encryption can't tell a wrong passphrase from damage. */
    class WrongPassphraseOrDamaged : KeyBackupException("wrong passphrase or damaged")
    class PassphraseTooShort : KeyBackupException("passphrase too short")
    class UnsupportedVersion(val version: Int) : KeyBackupException("unsupported version $version")
    class Damaged : KeyBackupException("damaged")
    class TooLarge : KeyBackupException("too large")
    class NoBackup : KeyBackupException("no backup")
}

/**
 * The sealed backup file, identical to the iPhone app's: `EPKB`, one byte naming the passphrase rules,
 * then an OpenPGP message (Argon2: 3 passes, 4 lanes, 64 MiB; AEAD).
 */
class KeyBackup(private val passphrases: Passphrase) {
    /** Takes about a second on purpose; call it off the main thread. */
    fun seal(contents: KeyBackupContents, passphrase: String, normalization: Passphrase.Normalization = Passphrase.Normalization.CURRENT): ByteArray {
        val phrase = passphrases.normalized(passphrase, normalization)
        if (Text.characters(phrase).size < Passphrase.MINIMUM_LENGTH) throw KeyBackupException.PassphraseTooShort()
        val json = contents.encoded()
        // Padded with spaces, which JSON allows, so the size says little about the number of contacts.
        val plaintext = json.copyOf((json.size / PADDING + 1) * PADDING).also { it.fill(0x20, json.size) }
        val message = SealedCrypto.encrypt(plaintext, phrase)
        val sealed = if (normalization == Passphrase.Normalization.LEGACY) message else MAGIC + byteArrayOf(normalization.raw.toByte()) + message
        if (sealed.size > MAX_BYTES) throw KeyBackupException.TooLarge()
        return sealed
    }

    private fun message(sealed: ByteArray): ByteArray {
        if (sealed.size < MAGIC.size || !sealed.copyOf(MAGIC.size).contentEquals(MAGIC)) return sealed   // iPhone builds 2 and 3
        if (sealed.size <= MAGIC.size + 1) throw KeyBackupException.Damaged()
        val raw = sealed[MAGIC.size].toInt() and 0xFF
        if (raw > Passphrase.Normalization.CURRENT.raw) throw KeyBackupException.UnsupportedVersion(raw)
        if (raw == Passphrase.Normalization.LEGACY.raw) throw KeyBackupException.Damaged()
        return sealed.copyOfRange(MAGIC.size + 1, sealed.size)
    }

    /** Decrypts and checks a backup. Tries the passphrase in the current form, then the legacy one. */
    fun open(sealed: ByteArray, passphrase: String): KeyBackupContents {
        if (sealed.size > MAX_BYTES) throw KeyBackupException.TooLarge()
        val message = message(sealed)
        val forms = linkedSetOf(passphrases.normalized(passphrase, Passphrase.Normalization.V1), passphrases.normalized(passphrase, Passphrase.Normalization.LEGACY))
        val plaintext = forms.firstNotNullOfOrNull { form ->
            try { SealedCrypto.decrypt(message, form) } catch (_: SealedCryptoException) { null }
        } ?: throw KeyBackupException.WrongPassphraseOrDamaged()
        try {
            val version = Wire.read(plaintext) { it.int("v") }
            if (version != KeyBackupContents.VERSION) throw KeyBackupException.UnsupportedVersion(version)
            val contents = KeyBackupContents.decode(plaintext)
            SealedCrypto.publicKey(PgpPrivateKey(contents.privateKey))
            return contents
        } catch (_: WireException) { throw KeyBackupException.Damaged() } catch (_: SealedCryptoException) { throw KeyBackupException.Damaged() }
    }

    companion object {
        const val MAX_BYTES = 900 * 1024
        const val PADDING = 4096
        val MAGIC = "EPKB".toByteArray()

        /** Restores a backup on this phone: same key, mailbox and address; the contact list replaces any here. */
        fun restore(contents: KeyBackupContents, identities: IdentityStore, contacts: ContactStore): Identity {
            val identity = identities.restore(contents.displayName, contents.address, contents.mailbox, PgpPrivateKey(contents.privateKey))
            contacts.replaceAll(contents.contacts)
            return identity
        }
    }
}

/** Where the sealed backup lives. Calls may block. */
interface KeyBackupStore {
    fun fetch(): ByteArray?
    fun save(sealed: ByteArray)
    fun delete()
}

/** A backup in a folder, as the iPhone app's simulator builds keep it. For tests and demo data. */
class FolderKeyBackupStore(folder: File) : KeyBackupStore {
    val file = File(folder, "KeyBackup.pgp")
    override fun fetch(): ByteArray? = if (file.exists()) file.readBytes() else null
    override fun save(sealed: ByteArray) {
        file.parentFile!!.mkdirs()
        val scratch = File(file.path + ".tmp")
        scratch.writeBytes(sealed)
        if (!scratch.renameTo(file)) throw java.io.IOException("couldn't save the backup")
    }
    override fun delete() { file.delete() }
}

/** What this phone knows about its backup: when it was made and a digest of what it held (public information only). */
class KeyBackupLedger(private val store: SecretStore) {
    sealed interface Status {
        data object None : Status
        data class UpToDate(val date: Double) : Status
        /** Contacts or keys changed after the last backup. */
        data class OutOfDate(val date: Double) : Status
    }

    fun record(contents: KeyBackupContents, date: Double = nowSeconds()) =
        store.set(ACCOUNT, Wire.write("date" to num(date), "digest" to str(contents.stateDigest)))

    fun clear() = store.delete(ACCOUNT)

    fun status(current: KeyBackupContents): Status {
        val data = store.data(ACCOUNT) ?: return Status.None
        return try {
            Wire.read(data) { o -> if (o.string("digest") == current.stateDigest) Status.UpToDate(o.double("date")) else Status.OutOfDate(o.double("date")) }
        } catch (_: WireException) { Status.None }
    }

    companion object { const val ACCOUNT = "key-backup.state" }
}
