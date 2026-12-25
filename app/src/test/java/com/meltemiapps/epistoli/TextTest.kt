package com.meltemiapps.epistoli

import com.meltemiapps.epistoli.core.trimmed
import com.meltemiapps.epistoli.keys.Passphrase
import com.meltemiapps.epistoli.ui.listTime
import com.meltemiapps.epistoli.ui.unrecognizedHint
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.time.LocalDate
import java.time.ZoneId

/** The same cases as the iPhone app's tests: both apps must turn what is typed into the same passphrase. */
class PassphraseTest {
    private val p = Passphrase(File("src/main/assets/eff_large_wordlist.txt").readText())
    private val words = "harbor lantern velvet candle ripple pebble"

    @Test fun sixWordsAreLowercasedAndJoinedWithSingleSpaces() {
        for (typed in listOf("Harbor lantern velvet candle ripple pebble", words.uppercase(), "  harbor  lantern   velvet\tcandle ripple pebble \n", words.replace(' ', '-'), words.replace(' ', '\n'),
            "Harbor\u2014lantern\u2013velvet \u2011candle\u00A0ripple\u2010pebble")) {
            assertEquals(words, p.normalized(typed)); assertTrue(p.isWordPassphrase(typed)); assertTrue(p.matches(typed, words))
        }
        assertTrue(p.isWordPassphrase("T-Shirt yo-yo drop-down felt-tip velvet candle"))
        assertEquals(p.normalized("T-Shirt yo-yo drop-down felt-tip velvet candle"), p.normalized("t shirt yo yo drop down felt tip velvet candle"))
        for (no in listOf("harbor lantern velvet candle ripple", "$words olive", words.replace("lantern", "lanturn"))) assertFalse(no, p.isWordPassphrase(no))
    }

    @Test fun freeTextKeepsCaseAndInnerSpacesButNotSmartPunctuation() {
        assertEquals("Kalimera Thessaloniki 2026", p.normalized("  Kalimera Thessaloniki 2026 "))
        assertEquals("Kalimera  Thessaloniki", p.normalized("Kalimera  Thessaloniki"))
        assertEquals("Don't \"panic\" - 42--ok", p.normalized("Don\u2019t \u201Cpanic\u201D \u2013 42\u2014ok"))
        assertFalse(p.matches("kalimera thessaloniki 2026", "Kalimera Thessaloniki 2026"))
        assertTrue(p.matches("Καλημέρα Θεσσαλονίκη", "Καλημε\u0301ρα Θεσσαλονι\u0301κη"))
        assertEquals("Harbor  lantern", p.normalized(" Harbor  lantern ", Passphrase.Normalization.LEGACY))
    }

    @Test fun lengths() {
        assertFalse(p.isAcceptable("12345678901")); assertTrue(p.isAcceptable("123456789012")); assertFalse(p.isAcceptable("   12345678901   "))
    }

    @Test fun unlistedWordsAreMarkedAsTheyAreTyped() {
        for ((typed, marked) in listOf("" to listOf<Int>(), "harbor lan" to listOf(), "harbor lanturn" to listOf(2), "harbor lanturn velvet " to listOf(2), "Harbor Lantern velvet candel ripple pebble" to listOf(4),
            "harbor lanturn velvet candel rippel pebble" to listOf(2, 4, 5), "harbor t-" to listOf(), "harbor t-shirt velvet" to listOf(), "harbor t shirt velvet" to listOf(), "my dog rex 2019" to listOf(),
            "kalimeraaaa" to listOf(), "the quick brown fox " to listOf(), "Καλημέρα Θεσσαλονίκη" to listOf())) assertEquals(typed, marked, p.unrecognizedWords(typed))
        assertEquals("Words 2, 4 and 5 aren't in the word list. Check their spelling.", unrecognizedHint(listOf(2, 4, 5)))
    }

    @Test fun generatedPassphrases() {
        assertEquals(7776, p.words.toSet().size)
        val seen = List(200) { p.generate() }
        assertEquals(200, seen.toSet().size)
        for (g in seen) { assertTrue(g, p.isWordPassphrase(g)); assertEquals(emptyList<Int>(), p.unrecognizedWords(g)); assertTrue(p.matches(g.uppercase(), g)) }
    }
}

class ScreensTextTest {
    @Test fun listTimes() {
        val today = LocalDate.of(2026, 12, 23)
        fun at(d: LocalDate) = d.atTime(9, 41).atZone(ZoneId.systemDefault()).toEpochSecond().toDouble()
        assertTrue(listTime(at(today), today).contains("9:41"))
        assertEquals("Mon", listTime(at(today.minusDays(2)), today))
        assertTrue(listTime(at(today.minusDays(9)), today).contains("14"))
        // A contact can put any date in a message: it must never crash the list.
        for (t in listOf(1e300, -1e300, Double.NaN, Double.POSITIVE_INFINITY)) listTime(t, today)
    }

    /** Google's view is told wherever the app speaks of privacy, in the same words. */
    @Test fun privacyCopySaysWhatGoogleSees() {
        for (part in listOf(DriveCopy.WHO_AND_WHEN, DriveCopy.CONTACTS, "your own Google Drive")) assertTrue(part, part in PrivacyCopy.text)
        assertTrue("who you message and when, as Apple can on iPhone" in DriveCopy.WHO_AND_WHEN && "while PGP is on" in DriveCopy.WHO_AND_WHEN)
        for (text in listOf(PrivacyCopy.text, DriveCopy.PGP_OFF)) for (untrue in listOf("no data collected", "No accounts")) assertFalse(text.contains(untrue, ignoreCase = true))
    }

    @Test fun reportsIncludeMessagesOnlyWhenAsked() {
        fun make(lines: List<ReportEmail.Line>?) = ReportEmail.make("a@example.com", "App", "Nikos", "AAAA BBBB", null, lines, "1.0").body
        assertTrue(make(null).contains("No messages are included."))
        val many = make(List(30) { ReportEmail.Line(1_700_000_000.0 + it, "Nikos", "message $it") })
        assertTrue(many.contains("message 29") && many.contains("message 10") && !many.contains("message 9\n"))
    }

    @Test fun acknowledgementsMatchTheNotices() {
        val all = Acknowledgements.parse(File("../docs/THIRD_PARTY_NOTICES.md").readText())
        assertTrue(all.size > 10 && all.all { it.licenceText.length > 100 || it.licence == "Public domain" })
    }

    @Test fun trimming() = assertEquals("a", "\u00A0\u2003 a\u2028\n".trimmed())
}
