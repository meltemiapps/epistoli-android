package com.meltemiapps.epistoli.soak

import android.content.ContentValues
import android.provider.MediaStore
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Until
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.regex.Pattern

/**
 * The shipping app itself, made from the signed bundle and without any test switches. scripts/test.sh release runs this.
 * There is no Google account on the emulator, so it goes as far as Google's own screen and back. The chats beyond it are
 * tested in the demo build, made the same way, over a pretend Drive.
 */
@RunWith(AndroidJUnit4::class)
class ReleaseTest {
    private val d = Driver()
    private val context = InstrumentationRegistry.getInstrumentation().context

    /** Google's screen, or its answer, and then back to the app, which says that nothing was connected. */
    private fun askGoogle(button: String, error: String): String {
        d.tap(button)
        val google = d.device.wait(Until.hasObject(By.pkg(Pattern.compile("com\\.google\\.android\\.gms|com\\.android\\.settings"))), 25_000) == true
        repeat(4) { if (!d.has(error, 2500)) d.device.pressBack() }
        val says = d.find(error).let { e -> e.text ?: e.findObjects(By.clazz("android.widget.TextView")).joinToString(" ") { it.text.orEmpty() } }
        return "Google's screen shown: $google; the app then said: $says"
    }

    @Test fun theShippingAppWorks() {
        assumeTrue(d.app == "com.meltemiapps.epistoli")
        d.shell("logcat -c"); d.shell("pm clear ${d.app}"); d.start("demo.data")   // the demo switches do nothing
        d.find("drive.whoAndWhen"); d.type("onboarding.name", "Eleni")
        val seen = mutableListOf(askGoogle("onboarding.create", "onboarding.error")); d.find("onboarding.create"); assertFalse(d.has("chats.qr"))

        // A backup file made by the app: the key, the contacts and the encrypted database work in the shipping code.
        val name = "Epistoli-release-test.epkb"; val downloads = MediaStore.Downloads.EXTERNAL_CONTENT_URI
        val file = context.contentResolver.insert(downloads, ContentValues().apply { put(MediaStore.Downloads.DISPLAY_NAME, name); put(MediaStore.Downloads.MIME_TYPE, "application/octet-stream") })!!
        try {
            context.contentResolver.openOutputStream(file)!!.use { out -> context.assets.open("backup.epkb").use { it.copyTo(out) } }
            d.tap("onboarding.restore"); val shown = By.text(name)
            if (d.device.wait(Until.findObject(shown), 5000) == null) { d.device.wait(Until.findObject(By.desc(Pattern.compile("Show roots|.*menu.*"))), 5000).click(); d.tapText("Downloads") }
            d.device.wait(Until.findObject(shown), 10_000).click(); d.find("restore.found")
            // The passphrase can't be photographed: Android gives a black picture of the whole window.
            Thread.sleep(500)
            InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot()?.let { picture -> val soft = picture.copy(android.graphics.Bitmap.Config.ARGB_8888, false); val x = soft.width / 2
                assertEquals("the words can be photographed", 1, (soft.height / 5 until soft.height * 4 / 5 step 7).map { soft.getPixel(x, it) }.toSet().size) }
            d.type("restore.passphrase", PASSPHRASE); d.tap("restore.go"); d.find("connect.title")
            seen += askGoogle("connect.go", "connect.error")
            // Closed and opened again: the key is still there, and so is the question.
            d.start(); d.find("connect.title")
        } finally { context.contentResolver.delete(file, null, null) }
        android.util.Log.i("ReleaseTest", seen.joinToString(" | "))
        assertEquals("crashes", emptyList<String>(), d.shell("logcat -d -b crash,main").lines().filter { "FATAL EXCEPTION" in it || "Fatal signal" in it })
    }
}
