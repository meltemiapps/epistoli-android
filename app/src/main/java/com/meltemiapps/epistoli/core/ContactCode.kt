package com.meltemiapps.epistoli.core

import java.io.ByteArrayOutputStream
import java.security.SecureRandom

/** Base45 (RFC 9285): exactly the QR alphanumeric set, so codes use the denser alphanumeric mode. */
object Base45 {
    private const val ALPHABET = "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZ $%*+-./:"
    class DecodingException(message: String) : Exception(message)

    fun encode(data: ByteArray): String {
        val out = StringBuilder(data.size / 2 * 3 + 2)
        var i = 0
        while (i + 1 < data.size) {
            var n = (data[i].toInt() and 0xFF) * 256 + (data[i + 1].toInt() and 0xFF)
            repeat(3) { out.append(ALPHABET[n % 45]); n /= 45 }
            i += 2
        }
        if (i < data.size) {
            val n = data[i].toInt() and 0xFF
            out.append(ALPHABET[n % 45]).append(ALPHABET[n / 45])
        }
        return out.toString()
    }

    fun decode(text: String): ByteArray {
        if (text.length % 3 == 1) throw DecodingException("invalid length")
        val digits = IntArray(text.length) {
            val v = ALPHABET.indexOf(text[it])
            if (v < 0) throw DecodingException("invalid character")
            v
        }
        val out = ByteArrayOutputStream(text.length / 3 * 2 + 1)
        var i = 0
        while (i + 2 < digits.size) {
            val n = digits[i] + digits[i + 1] * 45 + digits[i + 2] * 45 * 45
            if (n > 0xFFFF) throw DecodingException("value out of range")
            out.write(n shr 8); out.write(n and 0xFF)
            i += 3
        }
        if (i < digits.size) {
            val n = digits[i] + digits[i + 1] * 45
            if (n > 0xFF) throw DecodingException("value out of range")
            out.write(n)
        }
        return out.toByteArray()
    }
}

/** A random 128-bit mailbox ID (docs/CONTACT_CODE.md), as 32 lowercase hex digits. Travels only inside the contact code. */
@JvmInline
value class MailboxId private constructor(val hex: String) {
    val bytes: ByteArray get() = hexToBytes(hex)!!
    override fun toString() = hex

    companion object {
        const val BYTE_COUNT = 16
        private val pattern = Regex("[0-9a-f]{32}")
        fun of(hex: String): MailboxId? = if (pattern.matches(hex)) MailboxId(hex) else null
        fun of(bytes: ByteArray): MailboxId? = if (bytes.size == BYTE_COUNT) MailboxId(bytes.toHex()) else null
        fun random(): MailboxId = MailboxId(ByteArray(BYTE_COUNT).also { SecureRandom().nextBytes(it) }.toHex())
    }
}

/** Where a person's messages are delivered: `scheme:value` (`loopback:`, `icloud:`, `gdrive:`). */
@JvmInline
value class TransportAddress private constructor(val raw: String) : Comparable<TransportAddress> {
    val scheme: String get() = raw.substringBefore(':')
    val value: String get() = raw.substringAfter(':')
    override fun compareTo(other: TransportAddress) = raw.compareTo(other.raw)
    override fun toString() = raw

    companion object {
        fun of(raw: String): TransportAddress? {
            val colon = raw.indexOf(':')
            if (colon <= 0 || colon == raw.length - 1 || raw.length > ContactCode.MAX_ADDRESS_BYTES) return null
            if (raw.any { it.code <= 0x20 || it.code >= 0x7F }) return null
            return TransportAddress(raw)
        }
        fun of(scheme: String, value: String) = of("$scheme:$value")
    }
}

/**
 * The contents of a "My code" QR code, version 2: what someone needs to add you as a contact.
 * It holds a public key, never a private key. Format: docs/CONTACT_CODE.md, the same as on iPhone.
 */
class ContactCode(
    val fingerprint: ByteArray,
    val mailbox: MailboxId,
    val address: TransportAddress,
    val displayName: String,
    val publicKey: ByteArray,
) {
    sealed class DecodingException(message: String) : Exception(message) {
        class NotAContactCode : DecodingException("not a contact code")
        class UnsupportedVersion(val version: Int) : DecodingException("version $version")
        class Malformed : DecodingException("malformed")
        class TooLong : DecodingException("too long")
    }

    /** version | fingerprint (20) | mailbox (16) | address length, address | name length, name | key length (2, big-endian), key. */
    fun binary(): ByteArray {
        val address = this.address.raw.toByteArray()
        val name = Text.truncatedToBytes(displayName, MAX_NAME_BYTES).toByteArray()
        if (fingerprint.size != 20) throw DecodingException.Malformed()
        if (address.size > MAX_ADDRESS_BYTES || publicKey.size > MAX_PUBLIC_KEY_BYTES) throw DecodingException.TooLong()
        return ByteArrayOutputStream().apply {
            write(VERSION); write(fingerprint); write(mailbox.bytes)
            write(address.size); write(address)
            write(name.size); write(name)
            write(publicKey.size shr 8); write(publicKey.size and 0xFF); write(publicKey)
        }.toByteArray()
    }

    /** `KEY:` + Base45(binary) + `.` */
    fun text(): String = PREFIX + Base45.encode(binary()) + TERMINATOR

    private class Reader(val bytes: ByteArray) {
        var index = 0
        fun byte(): Int { if (index >= bytes.size) throw DecodingException.Malformed(); return bytes[index++].toInt() and 0xFF }
        fun take(n: Int): ByteArray {
            if (index + n > bytes.size) throw DecodingException.Malformed()
            return bytes.copyOfRange(index, index + n).also { index += n }
        }
    }

    companion object {
        const val VERSION = 2
        const val PREFIX = "KEY:"
        const val TERMINATOR = '.'
        const val MAX_NAME_BYTES = 64
        const val MAX_ADDRESS_BYTES = 128
        const val MAX_PUBLIC_KEY_BYTES = 4096

        fun fromBinary(data: ByteArray): ContactCode {
            val r = Reader(data)
            val version = r.byte()
            if (version != VERSION) throw DecodingException.UnsupportedVersion(version)
            val fingerprint = r.take(20)
            val mailbox = MailboxId.of(r.take(MailboxId.BYTE_COUNT))!!
            val addressLength = r.byte()
            if (addressLength > MAX_ADDRESS_BYTES) throw DecodingException.TooLong()
            val address = strictUtf8(r.take(addressLength))?.let { TransportAddress.of(it) } ?: throw DecodingException.Malformed()
            val nameLength = r.byte()
            if (nameLength > MAX_NAME_BYTES) throw DecodingException.TooLong()
            val name = strictUtf8(r.take(nameLength)) ?: throw DecodingException.Malformed()
            val keyLength = (r.byte() shl 8) or r.byte()
            if (keyLength == 0 || keyLength > MAX_PUBLIC_KEY_BYTES) throw DecodingException.Malformed()
            val key = r.take(keyLength)
            if (r.index != data.size) throw DecodingException.Malformed()
            return ContactCode(fingerprint, mailbox, address, name, key)
        }

        /** Parses a scanned or pasted code. Whitespace and line breaks around it are ignored. */
        fun fromText(text: String): ContactCode {
            val s = text.trimmed()
            if (!s.startsWith(PREFIX) || s.last() != TERMINATOR) throw DecodingException.NotAContactCode()
            val data = try { Base45.decode(s.substring(PREFIX.length, s.length - 1)) } catch (_: Base45.DecodingException) { throw DecodingException.Malformed() }
            return fromBinary(data)
        }
    }
}
