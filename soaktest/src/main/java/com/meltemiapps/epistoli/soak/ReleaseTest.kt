package com.meltemiapps.epistoli.soak

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Until
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/** The shipping app itself, made from the signed bundle and without any test switches. scripts/test.sh release runs this. */
@RunWith(AndroidJUnit4::class)
class ReleaseTest {
    private val d = Driver()

    @Test fun theShippingAppWorks() {
        assumeTrue(d.app == "com.meltemiapps.epistoli")
        d.shell("logcat -c"); d.shell("pm clear ${d.app}"); d.start()
        d.type("onboarding.name", "Eleni"); d.tap("onboarding.create"); d.find("chats.qr")
        d.tap("chats.qr"); d.find("mycode.qr"); d.tapText("Scan")
        d.type("scan.paste.field", InstrumentationRegistry.getInstrumentation().context.assets.open("code.txt").reader().readText()); d.tap("scan.paste.check"); d.tap("result.accept")
        if (d.has("dialog.cancel", 4000)) d.tap("dialog.cancel")
        d.tap("contact.message"); d.find("banner.notdelivered"); d.type("chat.field", "Καλημέρα"); d.tap("chat.send"); d.find("bubble.mine")
        // Closed and opened again: the key, the contact and the message are still there. The demo switches do nothing.
        d.start("demo.data"); d.find("chats.settings"); assertTrue(d.device.wait(Until.hasObject(By.textContains("Καλημέρα")), 5000)); assertFalse(d.has("chat.Alex"))
        // The passphrase can't be photographed: Android gives a black picture of the whole window.
        d.tap("chats.settings"); d.tap("settings.backup.create"); d.find("backup.words"); Thread.sleep(500)
        val picture = InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot()
        if (picture != null) { val soft = picture.copy(android.graphics.Bitmap.Config.ARGB_8888, false); val x = soft.width / 2
            assertEquals("the words can be photographed", 1, (soft.height / 5 until soft.height * 4 / 5 step 7).map { soft.getPixel(x, it) }.toSet().size) }
        assertEquals("crashes", emptyList<String>(), d.shell("logcat -d -b crash,main").lines().filter { "FATAL EXCEPTION" in it || "Fatal signal" in it })
    }
}
