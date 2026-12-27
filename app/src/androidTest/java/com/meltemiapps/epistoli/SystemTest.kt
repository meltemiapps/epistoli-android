package com.meltemiapps.epistoli

import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.*
import com.meltemiapps.epistoli.core.KeySource
import com.meltemiapps.epistoli.keys.*
import com.meltemiapps.epistoli.ui.decodeQr
import com.meltemiapps.epistoli.ui.qrBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.*
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.runner.RunWith
import java.io.File
import java.util.regex.Pattern

/** With Android's own screens: the camera and its permission, and the file picker. Driven from outside, as a person would. */
@RunWith(AndroidJUnit4::class)
class SystemTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val device = UiDevice.getInstance(instrumentation)
    private val app = context.applicationContext as EpistoliApp
    private val root = sharedFolder()
    /** No backup folder: the backup is a file chosen with Android's picker, as in the shipping app. */
    private val options = Environment.Options("systemtest", other = loopbackDelivery(root))
    private lateinit var activity: ActivityScenario<MainActivity>

    @Before fun launch() { ClosedScreens.watch(app); assertEquals("closed screens still in memory", 0, ClosedScreens.left()); Environment.erase(context, options); BackupFile(context).forget()
        // The app offers a backup once ever, and the emulator remembers that from the last run.
        context.getSharedPreferences("app.${options.name}", android.content.Context.MODE_PRIVATE).edit().clear().commit()
        switch(); activity = ActivityScenario.launch(MainActivity::class.java) }
    @After fun close() { activity.close(); app.model.environment?.erase(); root.deleteRecursively(); assertEquals("leaks", emptyList<String>(), TestHooks.violations.toList().also { TestHooks.violations.clear() }) }
    private fun switch() = runBlocking { withContext(Dispatchers.Main) { app.router.clear(); app.model.switchTo(options) } }

    private fun find(what: BySelector) = device.wait(Until.findObject(what), 15_000) ?: throw AssertionError("not found: $what. Screen: " + java.io.ByteArrayOutputStream().also { device.dumpWindowHierarchy(it) }.toString().let { Regex("(?:text|resource-id)=\"([^\"]+)\"").findAll(it).map { m -> m.groupValues[1] }.toList() })
    private fun tag(tag: String): UiObject2 {
        repeat(8) { device.wait(Until.findObject(By.res(tag)), 1500)?.let { return it }; device.swipe(device.displayWidth * 2 / 3, device.displayHeight * 3 / 5, device.displayWidth * 2 / 3, device.displayHeight / 4, 20) }
        return find(By.res(tag))
    }
    private fun tap(tag: String) { tag(tag); device.waitForIdle(); tag(tag).click() }
    private fun tapText(text: String) { val t = Pattern.compile(text, Pattern.CASE_INSENSITIVE); find(By.text(t)).click() }
    private fun onboard() { tag("onboarding.name").text = "Eleni"; tap("onboarding.create"); tag("chats.qr") }

    @Test fun qrCodesReadBack() = Phone("Μαρία", root).use { p ->
        val b = qrBitmap(p.code()); val n = 6
        val pixels = IntArray(b.width * b.height).also { b.getPixels(it, 0, b.width, 0, 0, b.width, b.height) }
        val big = IntArray(pixels.size * n * n) { i -> pixels[(i / (b.width * n) / n) * b.width + (i % (b.width * n)) / n] }
        assertEquals(p.code(), decodeQr(com.google.zxing.RGBLuminanceSource(b.width * n, b.height * n, big)))
        assertNull(decodeQr(com.google.zxing.RGBLuminanceSource(100, 100, IntArray(10_000) { -1 })))
    }

    /** The emulator's camera shows a picture of a QR code (scripts/test.sh starts it that way). */
    @Test fun scansWithTheCamera() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("camera") == "qr")
        onboard(); tap("chats.qr"); tapText("Scan"); tap("scan.allow"); tapText("While using the app|Only this time")
        tag("result.accept"); find(By.res("badge.verified")); tap("result.accept"); tap("dialog.cancel"); tag("contact.message"); assertTrue(app.model.contacts.single().isVerified)
    }

    @Test fun theBackupIsAFileThePersonChooses() {
        val name = "Epistoli-backup.epkb"
        onboard(); tap("chats.settings"); tap("settings.backup.create"); tap("backup.wroteItDown")
        repeat(6) { if (!device.hasObject(By.res("backup.words"))) device.swipe(device.displayWidth * 2 / 3, device.displayHeight / 3, device.displayWidth * 2 / 3, device.displayHeight * 4 / 5, 20) }
        val words = tag("backup.words").text; tap("backup.save"); tag("backup.check").text = words; tap("backup.checkSave")
        find(By.pkg(Pattern.compile(".*documentsui"))); tapText("Save"); tag("backup.finish").click()
        val uri = app.model.backupFile!!.uri!!; assertEquals("content", uri.scheme); val key = app.model.identity!!.fingerprint
        assertEquals("EPKB", context.contentResolver.openInputStream(uri)!!.use { String(it.readBytes(), 0, 4) })
        // Kept after the app is closed; a second backup replaces the same file.
        switch(); tap("chats.settings"); tap("settings.backup.update"); tag("backup.existing").text = words; tap("backup.save"); tap("backup.finish"); assertEquals(uri, app.model.backupFile!!.uri)
        // As on a new phone: nothing here, and the file is picked by hand.
        BackupFile(context).forget(); app.model.environment!!.erase(); switch()
        tap("onboarding.restore"); val shown = Pattern.compile("Epistoli-backup.*"); if (device.wait(Until.findObject(By.text(shown)), 5000) == null) { find(By.desc(Pattern.compile("Show roots|.*menu.*"))).click(); tapText("Downloads|Documents") }
        find(By.text(shown)).click(); tag("restore.found"); tag("restore.passphrase").text = words; tap("restore.go"); tag("chats.qr"); assertEquals(key, app.model.identity!!.fingerprint)
        // Deleting it in the app deletes the file.
        tap("chats.settings"); tap("settings.backup.delete"); tap("settings.backup.confirmDelete"); find(By.text(Pattern.compile("Backup deleted.*|Couldn't.*")))
        assertEquals(name, "Backup deleted.", tag("settings.backup.message").text); assertNull(app.model.backupFile!!.uri)
    }
}
