package com.meltemiapps.epistoli

import android.app.Activity
import android.app.Instrumentation
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.IntentFilter
import android.net.Uri
import android.provider.MediaStore
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.core.content.FileProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.meltemiapps.epistoli.core.*
import com.meltemiapps.epistoli.keys.*
import com.meltemiapps.epistoli.messaging.OutgoingAttachment
import com.meltemiapps.epistoli.ui.Route
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID

/** Every flow, on the real screens, with a second real phone, over the same pretend Google Drive. */
@RunWith(AndroidJUnit4::class)
class FlowTest {
    @get:Rule val ui = createEmptyComposeRule()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app = context.applicationContext as EpistoliApp
    private val root = sharedFolder()
    private val backupFolder = File(root, "my-backup")
    private val server = driveServer(root)
    private val mine = "me@example.com"; private val another = "another@example.com"
    private val options = Environment.Options("uitest", pretend(server, mine, another), lookEvery = 300, backupFolder = backupFolder)
    private val phones = mutableListOf<Phone>()
    private lateinit var activity: ActivityScenario<MainActivity>

    @Before fun launch() { ClosedScreens.watch(app); assertEquals("closed screens still in memory", 0, ClosedScreens.left()); Environment.erase(context, options); context.getSharedPreferences("app.uitest", 0).edit().clear().commit(); switch(options); open() }
    private fun open() { activity = ActivityScenario.launch(MainActivity::class.java) }
    private fun switch(o: Environment.Options) = runBlocking { withContext(Dispatchers.Main) { app.router.clear(); app.model.offerBackup = false; app.model.switchTo(o) } }
    @After fun close() { activity.close(); phones.forEach { it.close() }; server.close(); root.deleteRecursively(); assertEquals("leaks", emptyList<String>(), TestHooks.violations.toList().also { TestHooks.violations.clear() }) }

    // Helpers

    private fun phone(name: String) = Phone(name, root, server).also { phones += it }
    private fun node(tag: String) = ui.onNodeWithTag(tag, useUnmergedTree = true)
    /** None while one screen gives way to another (Google's and ours): then there is nothing to look at for a moment. */
    private fun count(tag: String) = try { ui.onAllNodesWithTag(tag, useUnmergedTree = true).fetchSemanticsNodes().size } catch (_: IllegalStateException) { 0 }
    private fun until(what: String, condition: () -> Boolean) = try { ui.waitUntil(what, 15_000) { try { condition() } catch (e: IllegalStateException) { if ("No compose hierarchies" in e.message.orEmpty()) false else throw e } } } catch (e: ComposeTimeoutException) {
        val shown = ui.onAllNodes(SemanticsMatcher("any") { true }, useUnmergedTree = true).fetchSemanticsNodes().mapNotNull { n ->
            listOfNotNull(n.config.getOrNull(SemanticsProperties.TestTag), n.config.getOrNull(SemanticsProperties.Text)?.joinToString { it.text.take(80) }).joinToString("=").ifEmpty { null } }
        throw AssertionError("not so: $what. On screen: $shown", e)
    }
    private fun await(tag: String) = until("$tag is shown") { count(tag) > 0 }
    private fun gone(tag: String) = until("$tag is gone") { count(tag) == 0 }
    private fun scrolls(tag: String) = node(tag).let { n -> try { n.performScrollTo() } catch (_: AssertionError) { n } }
    /** Waits until it can be seen: the keyboard may still be moving the page. */
    private fun visible(tag: String): SemanticsNodeInteraction { await(tag); until("$tag can be seen") { scrolls(tag).isDisplayed() }; return node(tag) }
    /** Waits until it can be pressed and has stopped moving: on a busy computer a tap can otherwise land where it was. */
    private fun tap(tag: String) {
        visible(tag); var last: androidx.compose.ui.geometry.Rect? = null
        until("$tag is enabled and still") { val n = node(tag).fetchSemanticsNode(); val now = n.boundsInRoot; val still = now == last; last = now; Thread.sleep(300); still && SemanticsProperties.Disabled !in n.config }
        visible(tag).performClick()
    }
    private fun type(tag: String, text: String) { await(tag); scrolls(tag).performTextReplacement(text) }
    private fun sees(text: String) = until("“$text” is shown") { ui.onAllNodesWithText(text, substring = true, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
    private fun never(text: String) = ui.onAllNodesWithText(text, substring = true, useUnmergedTree = true).assertCountEquals(0)
    private fun enabled(tag: String, yes: Boolean) { await(tag); node(tag).let { if (yes) it.assertIsEnabled() else it.assertIsNotEnabled() } }
    private fun back() = tap("header.back")
    /** Back to the chats list, however many pages are open. */
    private fun home() { var n = 0; while (count("chats.qr") == 0) { back(); ui.waitForIdle(); check(n++ < 5) } }
    private fun textOf(tag: String) = node(tag).fetchSemanticsNode().config[SemanticsProperties.Text].joinToString("") { it.text }

    private fun onboard(name: String = "Eleni") {
        type("onboarding.name", name); tap("onboarding.create"); google(mine); await("chats.qr")
    }
    /** On the pretend Google screen. */
    private fun google(account: String) { await("fake.$account"); node("fake.$account").performClick() }
    private fun paste(code: String) { tap("chats.qr"); ui.onNodeWithText("Scan").performClick(); type("scan.paste.field", code); tap("scan.paste.check"); await("result.accept") }
    private fun notNow() { await("dialog.cancel"); tap("dialog.cancel"); gone("dialog") }
    /** Me, on the screen, and Nikos, who has my code; I add him from his. */
    private fun withNikos(scanned: Boolean = false): Phone {
        onboard(); val nikos = phone("Nikos")
        nikos.env.contacts.offer(ContactCodec.read(app.model.myCode!!, KeySource.SCANNED_IN_PERSON), nikos.me)
        if (scanned) scan(nikos) else paste(nikos.code())
        tap("result.accept"); notNow(); await("contact.message")
        return nikos
    }
    /** What the camera does with a code it reads; the camera itself is tested in CameraTest. */
    private fun scan(p: Phone) { ui.runOnUiThread { app.router.open(Route.CheckCode(ContactCodec.read(p.code(), KeySource.SCANNED_IN_PERSON))) }; await("result.accept") }
    private fun send(text: String) { type("chat.field", text); tap("chat.send") }

    /** Answers the next [action] with [result] instead of opening another app. Returns the intent that asked. */
    private fun answering(action: String, result: Uri?, body: () -> Unit): Intent {
        var seen: Intent? = null
        val monitor = object : Instrumentation.ActivityMonitor() {
            override fun onStartActivity(intent: Intent) = if (intent.action != action) null else {
                seen = intent; Instrumentation.ActivityResult(if (result == null) Activity.RESULT_CANCELED else Activity.RESULT_OK, Intent().setData(result).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
            }
        }
        instrumentation.addMonitor(monitor)
        try { body(); ui.waitUntil("$action is asked for", 10_000) { seen != null } } finally { instrumentation.removeMonitor(monitor) }
        return seen!!
    }
    private fun file(name: String, data: ByteArray): Uri = FileProvider.getUriForFile(context, "${context.packageName}.files", File(context.cacheDir, "opened/$name").apply { parentFile!!.mkdirs(); writeBytes(data) })

    // Flows

    @Test fun onboardingAndMyCode() {
        await("onboarding.terms"); sees("By continuing you agree to the Terms"); sees("Επιστολή"); enabled("onboarding.create", false)
        type("onboarding.name", "   "); enabled("onboarding.create", false)
        onboard("Ελένη"); sees("No contacts yet"); assertEquals("Ελένη", app.model.identity!!.displayName)
        tap("chats.qr"); await("mycode.qr"); sees(app.model.identity!!.fingerprint.grouped.take(24)); tap("mycode.copy"); sees("Copied")
        ui.runOnUiThread { assertEquals(app.model.myCode, context.getSystemService(ClipboardManager::class.java).primaryClip!!.getItemAt(0).text) }
        back(); tap("chats.settings"); await("settings.version"); assertEquals("1.0.0 (2)", textOf("settings.version")); sees("Not backed up"); enabled("settings.backup.erase", false)
        // Closed and opened again: straight to the chats, same key.
        val key = app.model.identity!!.fingerprint
        activity.close(); switch(options); open(); await("chats.qr"); assertEquals(key, app.model.identity!!.fingerprint)
    }

    @Test fun badCodesAreExplained() {
        onboard(); tap("chats.qr"); ui.onNodeWithText("Scan").performClick()
        for ((code, says) in listOf("https://example.com" to "That isn't a Επιστολή code.", "KEY:0000." to "The code is damaged or incomplete")) { type("scan.paste.field", code); tap("scan.paste.check"); sees(says) }
        ui.runOnUiThread { context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("", app.model.myCode)) }
        tap("scan.paste"); await("result.refused"); sees("This is your own code")
    }

    @Test fun addAContactAndChat() {
        val nikos = withNikos()
        await("badge.unverified"); sees("Pasted codes are Unverified"); tap("contact.message"); await("chat.field")
        sees("Scan their code in person to check their key."); enabled("chat.send", false)
        send("Καλημέρα Νίκο! 👋"); await("bubble.mine")
        ui.waitUntil(10_000) { nikos.messenger.receive().received == 1 }
        val chat = nikos.chat(phonesMe(nikos)); assertEquals(listOf("Καλημέρα Νίκο! 👋"), nikos.texts(chat))
        nikos.messenger.send("Γεια!", chat); await("bubble.theirs"); sees("Γεια!")
        node("chat.field").assert(hasText("")); ui.waitUntil(5000) { count("chat.error") == 0 }
        back(); await("chat.Nikos"); sees("PGP · Γεια!")
    }
    private fun phonesMe(p: Phone) = p.env.contacts.all().single { it.address == app.model.identity!!.address }
    private fun Phone.chat(c: Contact) = messenger.directConversation(c).id

    @Test fun pgpOffAndOn() {
        val nikos = withNikos(scanned = true)
        await("badge.verified"); tap("contact.message"); sees("Keys checked by QR code"); tap("chat.pgp"); await("pgp.confirmOff"); tap("dialog.cancel"); gone("dialog"); sees("End-to-end encrypted")
        tap("chat.pgp"); tap("pgp.confirmOff"); sees("PGP off: Google can read new messages, photos and files in this chat"); sees("You turned PGP off for this chat"); send("Open"); sees("Google can read it")
        ui.waitUntil(10_000) { nikos.messenger.receive().received > 0 }; val chat = nikos.chat(phonesMe(nikos))
        ui.waitUntil(10_000) { nikos.messenger.receive(); nikos.messages(chat).size == 2 }
        nikos.messenger.setPgp(true, chat); sees("Nikos turned PGP on for this chat"); sees("PGP on: only the people")
    }

    @Test fun aChangedKeyWarnsUntilScanned() {
        val nikos = withNikos(scanned = true); back()
        nikos.use(nikos.env.identities.replaceKey(nikos.me)); paste(nikos.code()); await("warning.keychange"); tap("result.accept"); await("banner.keychange"); await("badge.unverified")
        ui.waitUntil(3000) { !app.model.offerBackup }
        sees("Old key"); tap("contact.message"); await("banner.keychange"); send("Is it you?"); await("keychange.send"); tap("dialog.cancel"); gone("dialog"); assertEquals(0, count("bubble.mine"))
        node("chat.field").assert(hasText("Is it you?"))
        tap("chat.send"); tap("keychange.send"); await("bubble.mine"); send("Second"); sees("Second"); assertEquals(0, count("dialog"))
        back(); await("chat.Nikos"); sees("Key changed · not checked in person")
        scan(nikos); tap("result.accept"); await("badge.verified"); assertEquals(0, count("banner.keychange"))
    }

    @Test fun blockUnblockRenameDelete() {
        val nikos = withNikos(); val chat = nikos.chat(phonesMe(nikos))
        tap("contact.block"); tap("confirmBlock"); await("contact.blockedNote"); nikos.messenger.send("Hello?", chat); Thread.sleep(4000); assertTrue(app.model.conversations.isEmpty())
        tap("contact.message"); await("chat.blocked"); assertEquals(0, count("chat.field")); tap("chat.unblock"); await("chat.field")
        nikos.messenger.send("Back again", chat); sees("Back again"); never("Hello?")
        tap("chat.menu"); tap("menu.block"); tap("confirmBlock"); await("chat.blocked"); tap("chat.menu"); tap("menu.block"); gone("chat.blocked")
        tap("chat.menu"); tap("menu.view"); tap("contact.rename"); type("rename.field", " "); enabled("rename.save", false); type("rename.field", "Νικόλας"); tap("rename.save"); sees("Message Νικόλας")
        tap("contact.delete"); tap("contact.confirmDelete"); gone("contact.delete"); ui.waitUntil(5000) { app.model.contacts.isEmpty() && app.model.conversations.isEmpty() }
    }

    @Test fun reportsOpenTheMailApp() {
        withNikos(); tap("contact.message"); send("something private"); sees("something private")
        tap("chat.menu"); tap("menu.report"); await("report")
        val plain = answering(Intent.ACTION_SENDTO, null) { tap("report.write") }.data.toString()
        assertTrue(plain, plain.startsWith("mailto:support@meltemiapps.co.uk?subject=Report") && "something%20private" !in plain && "No%20messages%20are%20included" in plain)
        gone("report"); tap("chat.menu"); tap("menu.view"); tap("contact.report"); tap("report.includeMessages"); sees("copied into the email as plain text")
        assertTrue("something%20private" in answering(Intent.ACTION_SENDTO, null) { tap("report.write") }.data.toString())
        gone("report"); tap("contact.report"); tap("report.block"); gone("report.block"); tap("report.cancel"); await("contact.blockedNote")
    }

    @Test fun groups() {
        val nikos = withNikos(); back(); val maria = phone("Maria")
        paste(maria.code()); tap("result.accept"); await("contact.message"); ui.runOnUiThread { app.model.offerBackup = false }; back()
        nikos.add(maria); for (p in listOf(maria)) p.env.contacts.offer(ContactCodec.read(app.model.myCode!!, KeySource.SCANNED_IN_PERSON), p.me)
        tap("chats.newGroup"); enabled("group.create", false); type("group.name", "Οικογένεια"); enabled("group.create", false)
        tap("group.member.Nikos"); tap("group.member.Maria"); tap("group.create"); await("chat.field"); send("Dinner at 8"); await("bubble.mine")
        for (p in listOf(nikos, maria)) ui.waitUntil(10_000) { p.messenger.receive().received == 1 }
        val g = nikos.env.conversations.conversations().single().id; assertEquals(2, nikos.env.conversations.conversation(g)!!.members.size)
        nikos.messenger.send("I'll bring bread", g); sees("I'll bring bread"); assertEquals("Οικογένεια", app.model.conversation(g)!!.title)
        ui.onAllNodesWithText("Nikos").onFirst().assertExists(); back(); await("chat.Οικογένεια")
    }

    @Test fun photosAndFiles() {
        val nikos = withNikos(); tap("contact.message"); val chat = nikos.chat(phonesMe(nikos))
        val photo = DemoData.harbour()
        tap("chat.attach"); await("attach.sheet"); sees("encrypted on your phone before it leaves"); tap("attach.cancel"); gone("attach.sheet")
        tap("chat.attach"); answering(MediaStore.ACTION_PICK_IMAGES, file("holiday.jpg", photo)) { tap("attach.photos") }; await("attachment.mine"); sees("from Photos")
        ui.waitUntil(10_000) { nikos.messenger.receive().received == 1 }
        val sent = nikos.messages(chat).single(); val info = (sent.content as MessageContent.Attachment).info
        assertArrayEquals(photo, nikos.env.conversations.attachmentData(sent.id)); assertTrue(info.name, info.name.startsWith("Photo-") && info.name.endsWith(".jpg"))
        tap("attachment.mine"); await("photo.viewer"); tap("photo.close"); gone("photo.viewer")
        tap("chat.attach"); answering(Intent.ACTION_OPEN_DOCUMENT, file("recipe.pdf", "%PDF-1.7".toByteArray())) { tap("attach.files") }; sees("recipe.pdf"); sees("from Files")
        // Another app opens documents, from one decrypted copy it is lent.
        val opened = answering(Intent.ACTION_VIEW, null) { ui.onNodeWithText("recipe.pdf", useUnmergedTree = true).performClick() }
        assertTrue(opened.type == "application/pdf" && opened.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0 && opened.data!!.scheme == "content")
        tap("chat.attach"); answering(Intent.ACTION_OPEN_DOCUMENT, file("huge.bin", ByteArray(MAX_ATTACHMENT_BYTES + 1))) { tap("attach.files") }; await("chat.error"); sees("too large"); tap("chat.error"); gone("chat.error")
        tap("chat.attach"); answering(Intent.ACTION_OPEN_DOCUMENT, null) { tap("attach.files") }; ui.waitForIdle(); assertEquals(2, count("attachment.mine"))
        nikos.messenger.send(OutgoingAttachment(photo, "from-nikos.jpg", "image/jpeg", AttachmentSource.PHOTOS), chat); await("attachment.theirs"); sees("from-nikos.jpg")
    }

    @Test fun appearance() {
        onboard(); tap("chats.settings"); tap("settings.appearance"); sees("No analytics, ads or tracking."); sees("Google can see who you message and when, as Apple can on iPhone.")
        for (p in listOf("sunset", "olive", "night", "aegean")) { tap("appearance.$p"); ui.waitUntil(5000) { node("appearance.$p").fetchSemanticsNode().config[SemanticsProperties.Selected] } }
        answering(MediaStore.ACTION_PICK_IMAGES, file("wall.jpg", DemoData.harbour())) { tap("appearance.photos") }; sees("Choose another photo…")
        answering(MediaStore.ACTION_PICK_IMAGES, file("bad.jpg", ByteArray(50))) { tap("appearance.photos") }; sees("Couldn't use this photo")
        tap("appearance.aegean"); back(); tap("settings.acknowledgements"); tap("ack.GopenPGP"); sees("Permission is hereby granted"); back(); back()
    }

    private fun backUp(): String {
        tap("chats.settings"); tap("settings.backup.create"); await("backup.words"); val words = textOf("backup.words"); assertEquals(6, words.split(" ").size)
        enabled("backup.save", false); tap("backup.wroteItDown"); tap("backup.save"); type("backup.check", "harbor velvet candle ripple pebble olive"); tap("backup.checkSave"); await("backup.error")
        assertFalse(backupFolder.exists()); type("backup.check", words.uppercase().replace(" ", "  ")); tap("backup.checkSave"); await("backup.done"); tap("backup.finish"); sees("Backed up ")
        return words
    }

    @Test fun backUpUpdateChangeAndDelete() {
        withNikos(); back(); val words = backUp(); val nikosId = app.model.contacts.single()
        runBlocking { withContext(Dispatchers.Main) { app.model.setBlocked(nikosId, true) } }; sees("Out of date"); enabled("settings.backup.erase", false)
        tap("settings.backup.update"); type("backup.existing", "wrong wrong wrong"); tap("backup.save"); await("backup.error"); type("backup.existing", words); tap("backup.save"); tap("backup.finish"); sees("Backed up ")
        tap("settings.backup.change"); ui.onNodeWithText("My own").performClick(); tap("backup.wroteItDown"); type("backup.own", "short"); enabled("backup.save", false); sees("5 of 12 characters")
        type("backup.own", "Καλημέρα κόσμε 2026"); tap("backup.save"); type("backup.check", "Καλημέρα κόσμε 2026"); tap("backup.checkSave"); tap("backup.finish")
        val sealed = File(backupFolder, "KeyBackup.pgp").readBytes(); val backup = KeyBackup(Environment.passphrases(context))
        backup.open(sealed, "Καλημέρα κόσμε 2026"); throws<KeyBackupException.WrongPassphraseOrDamaged> { backup.open(sealed, words) }
        tap("settings.backup.delete"); tap("settings.backup.confirmDelete"); sees("Backup deleted."); sees("Not backed up")
    }

    @Test fun eraseAndRestoreOnANewPhone() {
        withNikos(); back(); val words = backUp(); val key = app.model.identity!!.fingerprint
        tap("settings.backup.erase"); tap("settings.backup.confirmErase"); await("erase.field"); enabled("erase.go", false); type("erase.field", "erase"); enabled("erase.go", false); type("erase.field", "ERASE"); tap("erase.go")
        await("restore.found"); await("onboarding.terms"); type("restore.passphrase", "harbor lanturn velvet "); await("restore.passphrase.unrecognized"); sees("Word 2 isn't in the word list"); tap("restore.go"); await("restore.error")
        type("restore.passphrase", words.replaceFirstChar { it.uppercase() }); tap("restore.go"); await("connect.title"); await("connect.terms"); tap("connect.go"); google(mine); await("chat.Nikos"); assertEquals(key, app.model.identity!!.fingerprint)
        tap("chats.settings"); sees("Backed up ")
    }

    /** The backup is looked at before the only other copy of the key goes. */
    @Test fun neverErasesWithoutTheBackup() {
        withNikos(); back(); backUp(); val file = File(backupFolder, "KeyBackup.pgp"); val good = file.readBytes(); val key = app.model.identity!!.fingerprint
        tap("settings.backup.erase"); tap("settings.backup.confirmErase"); type("erase.field", "ERASE")
        for ((broken, says) in listOf(null to "can't be found", "a letter, not a backup, but a long one".toByteArray() + good to "isn't a", good.clone().also { it[good.size - 1] = (it[good.size - 1] + 1).toByte() } to "has changed")) {
            if (broken == null) file.delete() else file.writeBytes(broken)
            tap("erase.go"); sees(says); sees("Nothing was erased"); assertEquals(key, app.model.environment!!.identities.load()!!.fingerprint)
        }
        file.writeBytes(good); tap("erase.go"); await("restore.found")
    }

    /** Passphrases can't be captured: on every screen that has one, and until the last has gone. */
    @Test fun passphraseScreensAreSecret() {
        fun secret() = java.util.concurrent.atomic.AtomicBoolean().also { r -> activity.onActivity { r.set(it.window.attributes.flags and android.view.WindowManager.LayoutParams.FLAG_SECURE != 0) } }.get()
        fun expect(yes: Boolean) { ui.waitForIdle(); ui.waitUntil(5000) { secret() == yes } }
        onboard(); expect(false); backUp(); expect(false)
        tap("settings.backup.restore"); await("restore.passphrase"); expect(true); back(); expect(false)
        tap("settings.backup.change"); await("backup.words"); expect(true); ui.onNodeWithText("My own").performClick(); await("backup.own"); expect(true); ui.onNodeWithText("Suggested words").performClick(); await("backup.words"); expect(true); back(); expect(false)
        reinstall(); expect(false); tap("welcome.restore"); await("restore.passphrase"); expect(true); tap("welcome.back"); expect(false); tap("welcome.useKey"); await("chats.qr")
    }

    /** A new phone without a backup has a new address, so it looks like a second person with the same name. */
    @Test fun aSecondContactWithTheSameNameIsPointedOut() {
        withNikos(); back(); val other = phone("nikos"); paste(other.code()); await("result.namesake"); sees("You already have a contact named Nikos"); type("result.name", "Someone else"); gone("result.namesake"); back()
    }

    @Test fun startFreshInsteadOfRestoring() {
        onboard(); backUp(); val key = app.model.identity!!.fingerprint
        tap("settings.backup.erase"); tap("settings.backup.confirmErase"); type("erase.field", "ERASE"); tap("erase.go")
        await("restore.found"); tap("restore.skip"); tap("restore.confirmFresh"); onboard("Again"); assertNotEquals(key, app.model.identity!!.fingerprint)
    }

    private fun reinstall() { activity.close(); app.model.environment!!.marker.expire(); switch(options); open(); await("welcome.title"); await("welcome.terms") }

    @Test fun welcomeBackKeepingTheKey() {
        withNikos(); val key = app.model.identity!!.fingerprint; reinstall(); tap("welcome.useKey"); await("chat.Nikos"); assertEquals(key, app.model.identity!!.fingerprint)
        activity.close(); switch(options); open(); await("chats.qr")
    }

    @Test fun welcomeBackRestoringAnotherKey() {
        onboard("Old"); val words = backUp(); val old = app.model.identity!!.fingerprint
        tap("settings.debug.newphone"); sees("New key created"); assertNotEquals(old, app.model.identity!!.fingerprint)
        reinstall(); tap("welcome.restore"); type("restore.passphrase", words); tap("restore.go"); await("restore.confirmKeyChange"); tap("dialog.cancel"); gone("dialog"); assertNotEquals(old, app.model.identity!!.fingerprint)
        tap("restore.go"); tap("restore.confirmKeyChange"); await("chats.qr"); assertEquals(old, app.model.identity!!.fingerprint)
    }

    @Test fun restoreFromSettings() {
        withNikos(); back(); val words = backUp(); val c = app.model.contacts.single()
        runBlocking { withContext(Dispatchers.Main) { app.model.delete(c) } }
        tap("settings.backup.restore"); type("restore.passphrase", words); tap("restore.go"); await("restore.done"); tap("restore.finish"); assertEquals(c.id, app.model.contacts.single().id)
    }

    /** Turning the phone keeps what is on screen, typed text included. */
    @Test fun rotationKeepsTheScreen() {
        withNikos(); tap("contact.message"); type("chat.field", "half a mess")
        val device = androidx.test.uiautomator.UiDevice.getInstance(instrumentation)
        try { device.setOrientationLandscape(); ui.waitForIdle(); await("chat.field"); node("chat.field").assert(hasText("half a mess")) } finally { device.setOrientationNatural() }
        await("chat.field"); device.unfreezeRotation()
        // And opening another page on top, then coming back.
        node("chat.field").assert(hasText("half a mess")); tap("chat.menu"); tap("menu.view"); await("contact.message"); back(); await("chat.field"); node("chat.field").assert(hasText("half a mess"))
    }

    @Test fun googleSaysNoOrThePersonDoes() {
        await("drive.whoAndWhen"); type("onboarding.name", "Eleni"); tap("onboarding.create"); google("cancel"); sees("nothing was allowed"); assertNull(app.model.identity)
        tap("onboarding.create"); google(FakeSignIn.UNTICKED); sees("leave that box ticked")
        server.noSharing += mine; tap("onboarding.create"); google(mine); sees("doesn't allow sharing by link"); assertNull(app.model.identity)
        server.offline = true; tap("onboarding.create"); sees("no connection to Google Drive"); server.offline = false
        tap("onboarding.create"); google(another); await("chats.qr"); tap("chats.settings"); sees(another); sees("Connected")
    }

    /** Access taken away at Google: said on the chats list, messages stay unsent, and connecting again puts it right. */
    @Test fun connectingAgain() {
        val nikos = withNikos(); server.granted -= mine; server.expireTokens(); tap("contact.message"); send("Are you there?"); await("chat.error"); sees("connect your Drive again")
        ui.waitUntil(5000) { node("chat.field").fetchSemanticsNode().config[SemanticsProperties.EditableText].text == "Are you there?" }; assertEquals(0, count("bubble.mine"))
        home(); await("drive.banner"); tap("drive.banner.open"); tap("settings.drive.again"); google(another); await("settings.drive.other")
        tap("settings.drive.again"); google(mine); sees("Connected"); gone("settings.drive.again"); val address = app.model.identity!!.address
        home(); gone("drive.banner"); ui.runOnUiThread { app.router.open(Route.Chat(app.model.conversations.firstOrNull()?.id ?: ConversationId.direct(address, nikos.me.address)!!)) }
        send("Now?"); await("bubble.mine"); ui.waitUntil(10_000) { nikos.messenger.receive().received == 1 }
    }

    /** The same person with another account: the chat goes on after a scan. */
    @Test fun newCodeForAnotherAccount() {
        val nikos = withNikos(); tap("contact.message"); send("Before"); await("bubble.mine"); val old = app.model.identity!!.address; ui.waitUntil(10_000) { nikos.messenger.receive().received == 1 }
        home(); tap("chats.settings"); tap("settings.drive.change"); tap("settings.drive.confirmChange"); google(another); sees(another); assertNotEquals(old, app.model.identity!!.address)
        val offer = ContactCodec.read(app.model.myCode!!, KeySource.SCANNED_IN_PERSON); assertTrue(nikos.env.accept(offer, nikos.me).second is KeyOfferOutcome.Moved)
        nikos.messenger.send("Got your new code", nikos.chat(phonesMe(nikos))); home(); tap("chat.Nikos"); sees("Before"); sees("Got your new code")
    }

    @Test fun aContactWithANewCodeKeepsTheChat() {
        val nikos = withNikos(scanned = true); tap("contact.message"); send("Before"); await("bubble.mine"); ui.waitUntil(10_000) { nikos.messenger.receive().received == 1 }; home()
        nikos.env.connect(server.token("nikos.new@example.com"), nikos.me, newCode = true); nikos.use(nikos.env.identities.load()!!); nikos.env.settled()
        tap("chats.qr"); ui.onNodeWithText("Scan").performClick(); type("scan.paste.field", nikos.code()); tap("scan.paste.check"); await("result.refused"); sees("Scan this code in person"); home()
        scan(nikos); await("result.moved"); tap("result.accept"); await("contact.message"); if (app.model.offerBackup) notNow(); tap("contact.message"); sees("Before"); send("And after"); sees("And after")
        ui.waitUntil(10_000) { nikos.messenger.receive().received == 1 }; assertEquals(listOf("Before", "And after"), nikos.texts(nikos.chat(phonesMe(nikos))))
    }

    /** Coming from 1.0.0 (1): the key and contacts are there, but the address leads nowhere. */
    @Test fun updatingFromTheFirstVersion() {
        activity.close(); Environment.erase(context, options); val key = Environment.open(context, options).run { val me = identities.create("Eleni", IdentityStore.newLoopbackAddress()); marker.write(); close(); me.fingerprint }
        switch(options); open(); await("connect.title"); sees("Your code changes"); await("drive.whoAndWhen"); tap("connect.go"); google(mine); await("chats.qr")
        assertEquals(key, app.model.identity!!.fingerprint); assertEquals("gdrive", app.model.identity!!.address.scheme)
    }

    @Test fun restoringWithAnotherAccount() {
        withNikos(); back(); val words = backUp(); val old = app.model.identity!!.address
        tap("settings.backup.erase"); tap("settings.backup.confirmErase"); type("erase.field", "ERASE"); tap("erase.go"); await("restore.found"); type("restore.passphrase", words); tap("restore.go")
        tap("connect.go"); google(another); await("connect.other"); tap("connect.choose"); google(another); await("connect.other"); tap("connect.newCode"); google(another); await("chat.Nikos"); assertNotEquals(old, app.model.identity!!.address)
    }
}
