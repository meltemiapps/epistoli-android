package com.meltemiapps.epistoli.soak

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** Every screen, with made-up people. The first five are the store's, as on iPhone. scripts/screenshots.sh runs this. */
@RunWith(AndroidJUnit4::class)
class ScreenshotTest {
    private val d = Driver()
    private val folder = File(InstrumentationRegistry.getInstrumentation().context.filesDir, "shots").apply { mkdirs() }
    private fun shot(name: String) { d.device.waitForIdle(400); Thread.sleep(600); check(d.device.takeScreenshot(File(folder, "$name.png"))) }

    @Test fun chats() {
        d.start("demo.data"); d.find("chats.qr"); if (d.tablet) d.tap("chat.Οικογένεια"); shot("01-chats")
        d.tap("chat.Alex"); d.find("attachment.theirs"); shot("02-conversation")
        d.tap("attachment.theirs"); d.find("photo.close"); shot("06-photo"); d.tap("photo.close")
        d.tap("chat.attach"); d.find("attach.photos"); shot("07-attach"); d.tap("attach.cancel")
        d.tap("chat.menu"); d.find("menu.report"); shot("08-chat-menu"); d.tap("menu.report"); d.find("report.write"); shot("09-report"); d.tap("report.cancel")
        d.tap("chat.pgp"); d.find("pgp.confirmOff"); shot("10-pgp-off"); d.tap("dialog.cancel")
        d.tap("chat.title"); d.find("contact.message"); shot("11-contact"); d.find("contact.block"); shot("12-contact-block"); d.tap("contact.block"); d.find("confirmBlock"); shot("13-block"); d.tap("dialog.cancel")
        d.device.pressBack(); d.device.pressBack()
        d.tap("chats.qr"); d.find("mycode.qr"); shot("03-my-code"); d.tapText("Scan"); d.find("scan.paste.field"); shot("14-scan")
        d.type("scan.paste.field", InstrumentationRegistry.getInstrumentation().context.assets.open("code.txt").reader().readText()); d.tap("scan.paste.check"); d.find("result.accept"); shot("15-check-code"); d.back(); d.back()
        d.tap("chat.Οικογένεια"); d.find("bubble.theirs"); shot("16-group"); d.back(); d.tap("chats.newGroup"); d.type("group.name", "Διακοπές"); d.tap("group.member.Alex"); d.tap("group.member.Sofia"); shot("17-new-group"); d.back()
    }

    @Test fun settings() {
        d.start("demo.data"); d.tap("chats.settings"); d.find("settings.drive.change"); shot("36-settings-drive"); d.find("settings.backup.update"); shot("04-settings-backup"); d.find("settings.acknowledgements"); shot("18-settings-end")
        d.tap("settings.acknowledgements"); d.find("ack.GopenPGP"); shot("19-acknowledgements"); d.tap("ack.GopenPGP"); shot("20-acknowledgement"); d.back(); d.back()
        d.tap("settings.appearance"); d.find("appearance.aegean"); shot("21-appearance"); d.back()
        d.tap("settings.backup.update"); d.find("backup.existing"); shot("22-back-up-now"); d.back()
        d.tap("settings.backup.change"); d.find("backup.words"); shot("23-backup-words"); d.tap("backup.wroteItDown"); d.tap("backup.save"); d.type("backup.check", "harbor lanturn velvet"); shot("24-check-words"); d.back()
        d.tap("settings.backup.restore"); d.find("restore.passphrase"); shot("25-restore"); d.back()
        d.tap("settings.backup.erase"); d.tap("settings.backup.confirmErase"); d.find("erase.field"); shot("26-erase")
        d.type("erase.field", "ERASE"); d.tap("erase.go"); d.find("restore.found"); shot("27-backup-found"); d.tap("restore.skip"); d.tap("restore.confirmFresh"); d.find("onboarding.create"); shot("28-onboarding")
    }

    @Test fun otherStarts() {
        d.start("demo.data", "demo.welcomeBack"); d.find("welcome.title"); shot("05-welcome-back"); d.tap("welcome.restore"); d.find("restore.go"); shot("29-welcome-restore")
        d.start("demo.data", "demo.keyChange", background = "sunset"); d.tap("chat.Nikos"); d.find("banner.keychange"); shot("30-key-changed"); d.type("chat.field", "Is it you?"); d.tap("chat.send"); d.find("keychange.send"); shot("31-key-changed-send"); d.tap("dialog.cancel")
        d.tap("chat.title"); d.find("warning.keychange"); shot("32-key-changed-contact")
        d.start("demo.data"); d.tap("chats.settings"); d.tap("settings.backup.erase"); d.tap("settings.backup.confirmErase"); d.type("erase.field", "ERASE"); d.tap("erase.go")
        d.type("restore.passphrase", PASSPHRASE); d.tap("restore.go"); d.find("connect.title"); shot("35-connect-drive")
        for (b in listOf("olive", "night")) { d.start("demo.data", background = b); d.find("chats.qr"); if (d.tablet) d.tap("chat.Alex"); shot("33-$b") }
        if (d.tablet) { d.start("demo.data"); d.find("chats.qr"); check(d.device.hasObject(By.text("No chat selected"))); shot("34-no-chat") }
    }
}
