package com.meltemiapps.epistoli.keys

import com.meltemiapps.epistoli.core.Text
import com.meltemiapps.epistoli.core.trimmed
import java.security.SecureRandom

/**
 * Backup passphrases: at least 12 characters, or 6 words from the EFF large wordlist (7,776 words,
 * about 77.5 bits). Never stored. The rules are the iPhone app's: the same typing must open the
 * same backup on both.
 */
class Passphrase(wordlist: String) {
    /** How typed text becomes the passphrase the key is derived from. Named in the backup's header. */
    enum class Normalization(val raw: Int) {
        /** iPhone 1.0.0 (2) and (3): trimmed and composed (NFC). */
        LEGACY(0),
        /** Six EFF words: lower case, NFC, split on whitespace, hyphens and dashes, joined with single
         *  spaces. Free text: NFC, trimmed, smart quotes and dashes made ASCII; never lower-cased. */
        V1(1);
        companion object { val CURRENT = V1; fun of(raw: Int) = entries.firstOrNull { it.raw == raw } }
    }

    val words: List<String> = wordlist.split('\n').filter { it.isNotEmpty() }
    private val wordSet = words.toHashSet()
    private val hyphenated = words.filter { '-' in it }

    fun normalized(passphrase: String, normalization: Normalization = Normalization.CURRENT): String = when (normalization) {
        Normalization.LEGACY -> Text.nfc(passphrase.trimmed())
        Normalization.V1 -> sixWords(passphrase)?.joinToString(" ") ?: asciiPunctuation(Text.nfc(passphrase).trimmed())
    }

    /** Length as people count it: characters, not bytes. */
    fun length(passphrase: String) = Text.characters(normalized(passphrase)).size
    fun isAcceptable(passphrase: String) = length(passphrase) >= MINIMUM_LENGTH
    fun matches(typed: String, chosen: String) = normalized(typed) == normalized(chosen)
    fun isWordPassphrase(passphrase: String) = sixWords(passphrase) != null

    /** The four hyphenated list words become two parts, so they match however they're typed. */
    private fun parts(passphrase: String): List<String> {
        val out = ArrayList<String>()
        val current = StringBuilder()
        for (c in Text.lower(Text.nfc(passphrase))) {
            if (isSeparator(c)) { if (current.isNotEmpty()) { out.add(current.toString()); current.clear() } } else current.append(c)
        }
        if (current.isNotEmpty()) out.add(current.toString())
        return out
    }

    private fun sixWords(passphrase: String): List<String>? {
        val parts = parts(passphrase)
        if (parts.size !in WORD_COUNT..2 * WORD_COUNT) return null
        return if (WORD_COUNT in wordCounts(parts, 0)) parts else null
    }

    /** Every number of list words the parts can be read as (a hyphenated word takes two parts). */
    private fun wordCounts(parts: List<String>, from: Int): Set<Int> {
        if (from == parts.size) return setOf(0)
        val counts = HashSet<Int>()
        if (parts[from] in wordSet) wordCounts(parts, from + 1).mapTo(counts) { it + 1 }
        if (from + 1 < parts.size && "${parts[from]}-${parts[from + 1]}" in wordSet) wordCounts(parts, from + 2).mapTo(counts) { it + 1 }
        return counts
    }

    /** The 1-based positions of typed words that aren't in the list; empty for text that doesn't look like words. */
    fun unrecognizedWords(typed: String): List<Int> {
        val text = Text.lower(Text.nfc(typed))
        if (text.any { !isSeparator(it) && it !in 'a'..'z' }) return emptyList()
        val parts = parts(text)
        if (parts.size < 2) return emptyList()
        val typedWords = ArrayList<String>()
        var i = 0
        while (i < parts.size) {
            val joined = if (i + 1 < parts.size) "${parts[i]}-${parts[i + 1]}" else null
            if (joined != null && (joined in wordSet || (i + 2 == parts.size && hyphenated.any { it.startsWith(joined) }))) { typedWords.add(joined); i += 2 }
            else { typedWords.add(parts[i]); i += 1 }
        }
        val last = text.last()
        val typingLast = !Text.isWhitespaceOrNewline(last)
        val prefix = typedWords.last() + if (last == '-') "-" else ""
        val finished = if (typingLast && typedWords.last() !in wordSet) typedWords.dropLast(1) else typedWords
        if (finished.isEmpty() || finished.count { it in wordSet } * 2 < finished.size) return emptyList()
        return typedWords.indices.filter { index ->
            typedWords[index] !in wordSet && !(typingLast && index == typedWords.size - 1 && words.any { it.startsWith(prefix) })
        }.map { it + 1 }
    }

    /** Six random words, chosen with the system's secure random generator. */
    fun generate(): String {
        check(words.size == 7776) { "wordlist missing" }
        val random = SecureRandom()
        return List(WORD_COUNT) { words[random.nextInt(words.size)] }.joinToString(" ")
    }

    companion object {
        const val MINIMUM_LENGTH = 12
        const val WORD_COUNT = 6

        private fun isSeparator(c: Char) = Text.isWhitespaceOrNewline(c) || c == '-' || c in '\u2010'..'\u2015' || c == '\u2212'

        fun asciiPunctuation(text: String): String = buildString {
            for (c in text) when (c) {
                '\u2018', '\u2019', '\u201A', '\u201B', '\u2032' -> append('\'')
                '\u201C', '\u201D', '\u201E', '\u201F', '\u2033' -> append('"')
                '\u2010', '\u2011', '\u2012', '\u2013', '\u2212' -> append('-')
                '\u2014', '\u2015' -> append("--")
                else -> append(c)
            }
        }
    }
}
