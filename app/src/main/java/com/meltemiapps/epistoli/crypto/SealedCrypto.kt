package com.meltemiapps.epistoli.crypto

import com.meltemiapps.epistoli.core.toHex
import pgpbridge.Pgpbridge

/** An identity (private) key as binary OpenPGP packets. Stored only wrapped by an Android Keystore key. */
class PgpPrivateKey(val data: ByteArray) {
    override fun toString() = "PgpPrivateKey(…)"
}

/** A contact's (or our own) public key as binary OpenPGP packets. */
class PgpPublicKey private constructor(val data: ByteArray, val fingerprint: Fingerprint) {
    override fun equals(other: Any?) = other is PgpPublicKey && data.contentEquals(other.data)
    override fun hashCode() = data.contentHashCode()

    companion object {
        /** Parses binary public key packets. Throws if they are not a valid key. */
        fun of(data: ByteArray) = PgpPublicKey(data, Fingerprint(call { Pgpbridge.fingerprint(data) }))
    }
}

/** An OpenPGP v4 fingerprint (40 hex digits, lower case). */
@JvmInline
value class Fingerprint private constructor(val hex: String) {
    /** Upper case, in groups of 4 separated by spaces, for showing to people. */
    val grouped: String get() = hex.uppercase(java.util.Locale.ROOT).chunked(4).joinToString(" ")
    override fun toString() = grouped

    companion object { operator fun invoke(hex: String) = Fingerprint(hex.lowercase(java.util.Locale.ROOT)) }
}

sealed class SealedCryptoException(message: String) : Exception(message) {
    /** The signature is missing, from someone else, or the data was tampered with. */
    class SignatureInvalid(m: String) : SealedCryptoException(m)
    /** We are not a recipient, or the message is damaged. */
    class DecryptionFailed(m: String) : SealedCryptoException(m)
    class InvalidKey(m: String) : SealedCryptoException(m)
    /** A wrong passphrase, or the data was changed or damaged. */
    class PassphraseRejected(m: String) : SealedCryptoException(m)
    class Other(m: String) : SealedCryptoException(m)
}

/** Calls a gomobile function, turning its error text into a typed exception. */
private inline fun <T> call(body: () -> T): T = try { body() } catch (e: Exception) {
    val m = e.message ?: "unknown error"
    throw when {
        m.startsWith(Pgpbridge.ErrPrefixSignature) -> SealedCryptoException.SignatureInvalid(m)
        m.startsWith(Pgpbridge.ErrPrefixDecrypt) -> SealedCryptoException.DecryptionFailed(m)
        m.startsWith(Pgpbridge.ErrPrefixKey) -> SealedCryptoException.InvalidKey(m)
        m.startsWith(Pgpbridge.ErrPrefixPassphrase) -> SealedCryptoException.PassphraseRejected(m)
        else -> SealedCryptoException.Other(m)
    }
}

/** OpenPGP operations (GopenPGP v3, Curve25519 keys): the same library and settings as the iPhone app. */
object SealedCrypto {
    val libraryVersion: String get() = Pgpbridge.libraryVersion()

    fun generateIdentity(name: String) = PgpPrivateKey(call { Pgpbridge.generateKey(name) })
    fun publicKey(key: PgpPrivateKey): PgpPublicKey = PgpPublicKey.of(call { Pgpbridge.publicKey(key.data) })

    /** Encrypts to every recipient and signs with the sender's key. Returns a binary OpenPGP message. */
    fun encrypt(plaintext: ByteArray, recipients: List<PgpPublicKey>, signedBy: PgpPrivateKey): ByteArray = call {
        val list = Pgpbridge.newRecipients()
        recipients.forEach { list.add(it.data) }
        Pgpbridge.encryptAndSign(plaintext, list, signedBy.data)
    }

    /** As [encrypt] for one recipient, without naming their key in the message. */
    fun encryptHidden(plaintext: ByteArray, recipient: PgpPublicKey, signedBy: PgpPrivateKey): ByteArray =
        call { Pgpbridge.encryptAndSignHidden(plaintext, recipient.data, signedBy.data) }

    /**
     * Decrypts and requires a valid signature from [sender]. Never returns unverified plaintext.
     * Refuses a message that unpacks to more than [limit] bytes: a small compressed one could fill the memory.
     */
    fun decrypt(ciphertext: ByteArray, key: PgpPrivateKey, sender: PgpPublicKey, limit: Int = DEFAULT_LIMIT): ByteArray =
        (call { Pgpbridge.decryptAndVerifyLimited(ciphertext, key.data, sender.data, limit + PACKETS) } ?: ByteArray(0)).within(limit)

    fun sign(data: ByteArray, key: PgpPrivateKey): ByteArray = call { Pgpbridge.signDetached(data, key.data) }

    /** Throws [SealedCryptoException.SignatureInvalid] unless [signature] is a valid signature over [data] by [signer]. */
    fun verify(data: ByteArray, signature: ByteArray, signer: PgpPublicKey) = call { Pgpbridge.verifyDetached(data, signature, signer.data) }

    /** Imports key packets received from someone else. Rejects private keys and keys that can't encrypt and verify. */
    fun importPublicKey(data: ByteArray): PgpPublicKey = PgpPublicKey.of(call { Pgpbridge.importPublicKey(data) })

    /** Encrypts with a passphrase only: Argon2 (3 passes, 4 lanes, 64 MiB) and AEAD (RFC 9580). */
    fun encrypt(plaintext: ByteArray, passphrase: String): ByteArray = call { Pgpbridge.encryptWithPassphrase(plaintext, passphrase.toByteArray()) }

    fun decrypt(ciphertext: ByteArray, passphrase: String): ByteArray =
        call { Pgpbridge.decryptWithPassphraseLimited(ciphertext, passphrase.toByteArray(), DEFAULT_LIMIT + PACKETS) }.within(DEFAULT_LIMIT)

    private fun ByteArray.within(limit: Int) = also { if (it.size > limit) throw SealedCryptoException.Other("too large") }

    /** Enough for any message, invitation or backup. */
    const val DEFAULT_LIMIT = 1024 * 1024
    /** Room for the signature that is packed together with the data. */
    private const val PACKETS = 64L * 1024
}
