package com.meltemiapps.epistoli.soak

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** Uses the app for 15 minutes (or `minutes`), over and over, and fails if it stops or its memory keeps growing. */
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

    @Test fun soak() {
        val minutes = d.arguments.getString("minutes")?.toDouble() ?: 15.0
        d.shell("logcat -c"); d.start("demo.data"); d.find("chats.qr")
        val pid = d.pid; val start = System.currentTimeMillis(); val samples = mutableListOf<Sample>(); var round = 0
        val log = File(InstrumentationRegistry.getInstrumentation().context.filesDir, "soak.csv").apply { writeText("minutes,total_kb,java_kb,native_kb,round\n") }
        while (System.currentTimeMillis() - start < minutes * 60_000) {
            round++
            d.tap("chat.Alex"); d.type("chat.field", "Message $round, γεια σου"); d.tap("chat.send"); d.find("bubble.mine")
            repeat(3) { d.scroll(false) }; repeat(3) { d.scroll(true) }
            d.tap("chat.attach"); d.tap("attach.cancel"); d.tap("chat.title"); d.find("contact.message"); d.back(); d.back()
            d.tap("chat.Οικογένεια"); d.find("bubble.theirs"); d.back()
            d.tap("chats.qr"); d.find("mycode.qr"); d.tapText("Scan"); d.find("scan.paste.field"); d.back()
            if (round % 3 == 0) { d.tap("chats.settings"); d.tap("settings.appearance"); for (p in listOf("sunset", "night", "aegean")) d.tap("appearance.$p"); d.back(); d.back() }
            if (round % 5 == 0) { d.tap("chats.settings"); d.tap("settings.backup.update"); d.type("backup.existing", PASSPHRASE); d.tap("backup.save"); d.find("backup.finish"); d.tap("backup.finish"); d.back() }
            if (round % 4 == 0) { d.device.pressHome(); Thread.sleep(500); d.shell("am start -n ${d.app}/com.meltemiapps.epistoli.MainActivity"); d.find("chats.qr") }
            if (round % 6 == 0) { d.device.setOrientationLandscape(); d.find("chats.qr"); d.device.setOrientationNatural(); d.find("chats.qr") }
            assertEquals("the app was restarted", pid, d.pid)
            memory(start).let { samples += it; log.appendText("%.2f,%d,%d,%d,%d\n".format(java.util.Locale.ROOT, it.minutes, it.total, it.java, it.native, round)); Log.i("Soak", "round $round ${it.total} KB") }
        }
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
}
