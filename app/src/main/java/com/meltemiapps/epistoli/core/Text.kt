package com.meltemiapps.epistoli.core

import java.text.BreakIterator
import java.text.Normalizer
import java.util.Locale

/** Text rules that must match the iPhone app's (Foundation's) exactly. */
object Text {
    /** `CharacterSet.whitespacesAndNewlines`, read from Foundation. It includes U+0085 and U+200B, which Kotlin's `isWhitespace` doesn't. */
    fun isWhitespaceOrNewline(c: Char): Boolean = when (c.code) {
        in 0x09..0x0D, 0x20, 0x85, 0xA0, 0x1680, in 0x2000..0x200B, 0x2028, 0x2029, 0x202F, 0x205F, 0x3000 -> true
        else -> false
    }

    fun nfc(s: String): String = Normalizer.normalize(s, Normalizer.Form.NFC)

    fun lower(s: String): String = s.lowercase(Locale.ROOT)

    /** The characters people see (grapheme clusters), as Swift counts them. */
    fun characters(s: String): List<String> {
        val it = BreakIterator.getCharacterInstance(Locale.ROOT)
        it.setText(s)
        val out = ArrayList<String>()
        var start = it.first()
        var end = it.next()
        while (end != BreakIterator.DONE) {
            out.add(s.substring(start, end))
            start = end
            end = it.next()
        }
        return out
    }

    fun prefix(s: String, count: Int): String = if (s.length <= count) s else characters(s).take(count).joinToString("")

    /** Cuts a string to at most [limit] UTF-8 bytes without splitting a character. */
    fun truncatedToBytes(s: String, limit: Int): String {
        val out = StringBuilder()
        var used = 0
        for (ch in characters(s)) {
            val n = ch.toByteArray().size
            if (used + n > limit) break
            out.append(ch)
            used += n
        }
        return out.toString()
    }
}

/** Foundation's `trimmingCharacters(in: .whitespacesAndNewlines)`. */
fun String.trimmed(): String = trim { Text.isWhitespaceOrNewline(it) }

fun ByteArray.toHex(): String {
    val out = StringBuilder(size * 2)
    for (b in this) { out.append(HEX[(b.toInt() shr 4) and 15]); out.append(HEX[b.toInt() and 15]) }
    return out.toString()
}

private const val HEX = "0123456789abcdef"

fun hexToBytes(hex: String): ByteArray? {
    if (hex.length % 2 != 0) return null
    return ByteArray(hex.length / 2) {
        val hi = Character.digit(hex[it * 2], 16)
        val lo = Character.digit(hex[it * 2 + 1], 16)
        if (hi < 0 || lo < 0) return null
        (hi * 16 + lo).toByte()
    }
}

fun sha256Hex(data: ByteArray): String = java.security.MessageDigest.getInstance("SHA-256").digest(data).toHex()

/** Seconds since 1970, as every date is kept (the wire format's own unit). */
fun nowSeconds(): Double = System.currentTimeMillis() / 1000.0

/** Decodes UTF-8 and refuses invalid bytes. */
fun strictUtf8(bytes: ByteArray): String? = try {
    Charsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(bytes)).toString()
} catch (_: java.nio.charset.CharacterCodingException) { null }
