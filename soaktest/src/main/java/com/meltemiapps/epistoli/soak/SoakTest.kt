package com.meltemiapps.epistoli.soak

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.BySelector
import androidx.test.uiautomator.StaleObjectException
import androidx.test.uiautomator.Until
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.regex.Pattern

/**
 * Uses the app for 15 minutes (or `minutes`), over and over, and fails if it stops or its memory keeps growing.
 * "Dimitra" (TestHooks) answers each message, every third time with a photo too, so messages and
 * attachments are received, checked, stored and shown all the while.
 */
@RunWith(AndroidJUnit4::class)
class SoakTest {
    private val d = Driver()
    private class Sample(val minutes: Double, val total: Int, val java: Int, val native: Int)

    private fun memory(start: Long): Sample {
        val t = d.shell("dumpsys meminfo -s ${d.app}")
        fun kb(name: String) = Regex("$name:\\s+(\\d+)").find(t)?.groupValues?.get(1)?.toInt() ?: throw AssertionError("no meminfo: $t")
        return Sample((System.currentTimeMillis() - start) / 60_000.0, kb("TOTAL PSS"), kb("Java Heap"), kb("Native Heap"))
    }
    private fun List<Int>.median() = sorted()[size / 2]

    /** The picker's lists slide and reload, so what was found may be gone a moment later. */
    private fun press(what: BySelector) {
        repeat(4) {
            d.device.waitForIdle(500)
            try { d.device.wait(Until.findObject(what), 5000)?.let { it.click(); return } } catch (_: StaleObjectException) { }
        }
        throw AssertionError("not in the file picker: $what")
    }

    /** A tap while the list is still scrolling to the new photo only stops the scrolling, so tap again, as a person would. */
    private fun openPhoto() {
        for (attempt in 1..3) { d.tap("attachment.theirs"); if (d.has("photo.close", 4000)) { d.tap("photo.close"); return }; missed++ }
        throw AssertionError("the photo didn't open")
    }
    private var missed = 0

    /** Through Android's own file picker, as a person would. */
    private fun sendFile() {
        d.tap("chat.attach"); d.tap("attach.files")
        val name = By.text(FILE)
        if (d.device.wait(Until.findObject(name), 4000) == null) {
            press(By.desc(Pattern.compile("Show roots|.*menu.*"))); press(By.text("Downloads"))
        }
        press(name)
        // The picker ignores a tap while its list is still loading, and stays open: tap again, as a person would.
        repeat(3) { if (!d.device.wait(Until.gone(By.pkg(PICKER)), 4000)) { missed++; press(name) } }
        assertTrue("the picker didn't take the file", d.device.wait(Until.gone(By.pkg(PICKER)), 4000))
        assertTrue("the file wasn't sent", d.has("attachment.mine", 20_000))
    }

    @Test fun soak() {
        val minutes = d.arguments.getString("minutes")?.toDouble() ?: 15.0
        d.shell("logcat -c"); d.start("demo.data", "demo.partner"); d.find("chats.qr")
        d.shell("cp /system/fonts/Roboto-Regular.ttf /sdcard/Download/$FILE"); var received = 0; var sent = 0
        val pid = d.pid; val start = System.currentTimeMillis(); val samples = mutableListOf<Sample>(); var round = 0
        val log = File(InstrumentationRegistry.getInstrumentation().context.filesDir, "soak.csv").apply { writeText("minutes,total_kb,java_kb,native_kb,round\n") }
        while (System.currentTimeMillis() - start < minutes * 60_000) {
            round++
            d.tap("chat.Alex"); d.type("chat.field", "Message $round, γεια σου"); d.tap("chat.send"); d.find("bubble.mine")
            repeat(3) { d.scroll(false) }; repeat(3) { d.scroll(true) }
            d.tap("chat.attach"); d.tap("attach.cancel"); d.tap("chat.title"); d.find("contact.message"); d.back(); d.back()
            d.tap("chat.Dimitra"); d.type("chat.field", "Question $round"); d.tap("chat.send"); received++
            assertTrue("answer $received didn't come", d.device.wait(Until.hasObject(By.text("Answer $received")), 20_000))
            if (received % 3 == 0) { assertTrue("no photo", d.device.wait(Until.hasObject(By.textContains("harbour-$received")), 20_000)); openPhoto() }
            if (round % 5 == 0) { sendFile(); sent++; received++; assertTrue("no answer to the file", d.device.wait(Until.hasObject(By.text("Answer $received")), 30_000)) }
            d.back()
            d.tap("chat.Οικογένεια"); d.find("bubble.theirs"); d.back()
            d.tap("chats.qr"); d.find("mycode.qr"); d.tapText("Scan"); d.find("scan.paste.field"); d.back()
            if (round % 3 == 0) { d.tap("chats.settings"); d.tap("settings.appearance"); for (p in listOf("sunset", "night", "aegean")) d.tap("appearance.$p"); d.back(); d.back() }
            if (round % 5 == 0) { d.tap("chats.settings"); d.tap("settings.backup.update"); d.type("backup.existing", PASSPHRASE); d.tap("backup.save"); d.find("backup.finish"); d.tap("backup.finish"); d.back() }
            if (round % 4 == 0) { d.device.pressHome(); Thread.sleep(500); d.shell("am start -n ${d.app}/com.meltemiapps.epistoli.MainActivity"); d.find("chats.qr") }
            if (round % 6 == 0) { d.device.setOrientationLandscape(); d.find("chats.qr"); d.device.setOrientationNatural(); d.find("chats.qr") }
            assertEquals("the app was restarted", pid, d.pid)
            memory(start).let { samples += it; log.appendText("%.2f,%d,%d,%d,%d\n".format(java.util.Locale.ROOT, it.minutes, it.total, it.java, it.native, round)); Log.i("Soak", "round $round ${it.total} KB") }
        }
        log.appendText("# answers received $received, files sent $sent, taps repeated $missed\n"); assertTrue("no files were sent", sent > 0 || minutes < 5)
        val crashes = d.shell("logcat -d -b crash,main,system").lines().filter { ("FATAL EXCEPTION" in it || "ANR in" in it || "Fatal signal" in it) }
        assertEquals("crashes", emptyList<String>(), crashes)
        // After warming up, the last third must not be higher than the first third by more than a tenth.
        val settled = samples.filter { it.minutes > minutes * 0.2 }; val third = settled.size / 3; assertTrue("too few rounds: $round", third >= 3)
        for ((name, of) in listOf<Pair<String, (Sample) -> Int>>("total" to { it.total }, "native" to { it.native }, "java" to { it.java })) {
            val before = settled.take(third).map(of).median(); val after = settled.takeLast(third).map(of).median()
            log.appendText("# $name: first third $before KB, last third $after KB\n")
            assertTrue("$name memory grew from $before to $after KB", after <= before * 1.10 + 4096)
        }
    }

    private companion object { const val FILE = "soak-file.ttf"; const val PICKER = "com.google.android.documentsui" }
}
