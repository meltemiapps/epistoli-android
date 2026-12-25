package com.meltemiapps.epistoli.keys

import com.meltemiapps.epistoli.core.*
import com.meltemiapps.epistoli.crypto.Fingerprint
import com.meltemiapps.epistoli.crypto.PgpPrivateKey
import com.meltemiapps.epistoli.crypto.PgpPublicKey
import com.meltemiapps.epistoli.crypto.SealedCrypto
import com.meltemiapps.epistoli.crypto.SealedCryptoException
import com.meltemiapps.epistoli.storage.KeyWrapper
import com.meltemiapps.epistoli.storage.SecretStore

/** Our own identity: the OpenPGP key pair plus what "My code" shows. */
class Identity(val displayName: String, val address: TransportAddress, val mailbox: MailboxId, val privateKey: PgpPrivateKey, val publicKey: PgpPublicKey) {
    val fingerprint: Fingerprint get() = publicKey.fingerprint
}

class EmptyNameException : Exception("the name is empty")

/**
 * Keeps the identity (private key, name and address) like the database key: wrapped by the Android Keystore key.
 * It is never written to the database, to other files, to logs or into any export. The only copy that
 * can leave the device is the passphrase-encrypted key backup ([KeyBackup]).
 */
class IdentityStore(private val store: SecretStore, private val wrapper: KeyWrapper) {
    /** The stored identity, or null before onboarding. */
    fun load(): Identity? {
        val wrapped = store.data(ACCOUNT) ?: return null
        return Wire.read(wrapper.unwrap(wrapped)) { o ->
            val key = PgpPrivateKey(o.data("privateKey"))
            Identity(o.string("displayName"), o.address("address"), MailboxId.of(o.string("mailbox")) ?: throw WireException("mailbox"), key, SealedCrypto.publicKey(key))
        }
    }

    /** Creates a new key pair. Replaces any existing identity. */
    fun create(displayName: String, address: TransportAddress): Identity =
        save(displayName, address, MailboxId.random(), SealedCrypto.generateIdentity(KEY_USER_ID))

    /** A new key pair for the same name and address: what contacts see when someone gets a new phone without a backup. */
    fun replaceKey(identity: Identity): Identity =
        save(identity.displayName, identity.address, identity.mailbox, SealedCrypto.generateIdentity(KEY_USER_ID))

    /** The same key and name, reached somewhere else. */
    fun move(identity: Identity, address: TransportAddress): Identity = save(identity.displayName, address, identity.mailbox, identity.privateKey)

    /** Stores an identity from a key backup. The fingerprint, mailbox and address stay the same. */
    fun restore(displayName: String, address: TransportAddress, mailbox: MailboxId, privateKey: PgpPrivateKey): Identity =
        save(displayName, address, mailbox, privateKey)

    private fun save(displayName: String, address: TransportAddress, mailbox: MailboxId, privateKey: PgpPrivateKey): Identity {
        val name = displayName.trimmed()
        if (name.isEmpty()) throw EmptyNameException()
        val publicKey = SealedCrypto.publicKey(privateKey)
        // One file, replaced in one step: the key and the name and address it belongs to can't come apart.
        store.set(ACCOUNT, wrapper.wrap(Wire.write("displayName" to str(name), "address" to str(address.raw), "mailbox" to str(mailbox.hex), "privateKey" to b64(privateKey.data))))
        return Identity(name, address, mailbox, privateKey, publicKey)
    }

    companion object {
        const val ACCOUNT = "identity.wrapped"
        /** The OpenPGP user ID of every key: the person's name is only in the contact code, so the key reveals no name. */
        const val KEY_USER_ID = "-"
    }
}

enum class ContactCodeError { NOT_A_CONTACT_CODE, UNSUPPORTED_VERSION, OLDER_VERSION, DAMAGED, INVALID_KEY, FINGERPRINT_MISMATCH }
class ContactCodeException(val error: ContactCodeError) : Exception(error.name)

/** Turns our identity into "My code" text, and scanned or pasted text into a checked key offer. */
object ContactCodec {
    fun code(identity: Identity): String =
        ContactCode(hexToBytes(identity.fingerprint.hex)!!, identity.mailbox, identity.address, identity.displayName, identity.publicKey.data).text()

    /** [source] is SCANNED_IN_PERSON only for the camera; anything pasted is RECEIVED_OTHERWISE. */
    fun read(text: String, source: KeySource): OfferedKey {
        val code = try { ContactCode.fromText(text) } catch (e: ContactCode.DecodingException) {
            throw ContactCodeException(when (e) {
                is ContactCode.DecodingException.NotAContactCode -> ContactCodeError.NOT_A_CONTACT_CODE
                is ContactCode.DecodingException.UnsupportedVersion -> if (e.version < ContactCode.VERSION) ContactCodeError.OLDER_VERSION else ContactCodeError.UNSUPPORTED_VERSION
                else -> ContactCodeError.DAMAGED
            })
        }
        val key = try { SealedCrypto.importPublicKey(code.publicKey) } catch (_: SealedCryptoException) { throw ContactCodeException(ContactCodeError.INVALID_KEY) }
        if (key.fingerprint.hex != code.fingerprint.toHex()) throw ContactCodeException(ContactCodeError.FINGERPRINT_MISMATCH)
        return OfferedKey(code.displayName.trimmed().ifEmpty { "?" }, code.address, key.fingerprint.hex, key.data, source, code.mailbox)
    }
}
