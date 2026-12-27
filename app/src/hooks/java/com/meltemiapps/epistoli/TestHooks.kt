package com.meltemiapps.epistoli

import android.content.Intent
import android.os.StrictMode
import com.meltemiapps.epistoli.core.AttachmentSource
import com.meltemiapps.epistoli.core.KeySource
import com.meltemiapps.epistoli.drive.GoogleSignIn
import com.meltemiapps.epistoli.keys.ContactCodec
import com.meltemiapps.epistoli.messaging.Messenger
import com.meltemiapps.epistoli.messaging.OutgoingAttachment
import com.meltemiapps.epistoli.ui.BackgroundPreset
import kotlinx.coroutines.*
import java.io.File

/**
 * Debug and demo builds only (never the shipping build): switches given when the app is started.
 * - `demo.data`: start again with fictional people, in stores of their own, and a pretend Google Drive on this device.
 * - `demo.welcomeBack`: as if the app had been uninstalled keeping its data, and installed again.
 * - `demo.keyChange`: Nikos has a new key that nobody has checked in person.
 * - `demo.partner`: "Dimitra" answers every message, with real encryption, from stores of her own. For the soak test.
 * - `demo.background`: aegean, sunset, olive or night.
 */
object TestHooks {
    var isDemo = false; private set

    /** Leaks and unsafe file sharing noticed so far. Every UI test checks there are none. */
    val violations = java.util.concurrent.CopyOnWriteArrayList<String>()
    private val partnerScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** The pretend Drive answers on the device itself, without TLS. Anything else unencrypted still counts. */
    private val PRETEND_DRIVE = Regex("cleartext network traffic from UID \\d+ to /127\\.0\\.0\\.1")

    /** Slow work on the main thread stops the app at once. Leaks are found later, in no particular place, so they're collected. */
    fun strictMode() {
        StrictMode.setThreadPolicy(StrictMode.ThreadPolicy.Builder().detectDiskReads().detectDiskWrites().detectNetwork().detectCustomSlowCalls().penaltyLog().penaltyDeath().build())
        StrictMode.setVmPolicy(StrictMode.VmPolicy.Builder().detectActivityLeaks().detectLeakedClosableObjects().detectLeakedRegistrationObjects().detectFileUriExposure().detectContentUriWithoutPermission().detectCleartextNetwork().penaltyLog()
            // Android's own window code leaves these behind whenever a window closes; no app code is involved.
            .penaltyListener({ it.run() }) { v -> v.stackTraceToString().let { if ("Callsite: InsetsSourceControl" !in it && !PRETEND_DRIVE.containsMatchIn(it)) violations += it } }.build())
    }

    suspend fun beforeOpen(intent: Intent, app: EpistoliApp) {
        if (!intent.getBooleanExtra("demo.data", false)) return
        isDemo = true
        val options = withContext(Dispatchers.IO) {
            val folder = File(app.noBackupFilesDir, "demo-shared")
            folder.deleteRecursively()
            val server = FakeDriveServer(File(folder, "drive"), GoogleSignIn.appId(app))
            val options = Environment.Options("demo", drive = Environment.PretendDrive(FakeSignIn(app, server, listOf(DemoData.ACCOUNT, "eleni.work@example.com")), server.base, server.apiKey),
                lookEvery = 1000, backupFolder = File(folder, "backup"))
            Environment.erase(app, options)
            val env = Environment.open(app, options)
            DemoData.seed(env, server, keyChange = intent.getBooleanExtra("demo.keyChange", false))
            if (intent.getBooleanExtra("demo.welcomeBack", false)) env.marker.expire()
            if (intent.getBooleanExtra("demo.partner", false)) startPartner(app, folder, server, env)
            env.close()
            options
        }
        app.appearance.select(BackgroundPreset.entries.firstOrNull { it.key == intent.getStringExtra("demo.background") } ?: BackgroundPreset.AEGEAN)
        app.model.switchTo(options)
    }

    private fun startPartner(app: EpistoliApp, folder: File, server: FakeDriveServer, mine: Environment) {
        val me = mine.identities.load()!!
        val options = Environment.Options("demo-partner", drive = Environment.PretendDrive(FakeSignIn(app, server, emptyList()), server.base, server.apiKey), backupFolder = File(folder, "partner-backup"))
        Environment.erase(app, options)
        val env = Environment.open(app, options)
        val partner = env.identities.create("Dimitra", env.connect(server.token("dimitra@example.com"), null, newCode = true)).also { env.settled() }
        mine.contacts.offer(ContactCodec.read(ContactCodec.code(partner), KeySource.SCANNED_IN_PERSON), me)
        val contact = env.contacts.offer(ContactCodec.read(ContactCodec.code(me), KeySource.SCANNED_IN_PERSON), partner).first
        val messenger = Messenger(partner, env.contacts, env.conversations, env.transport(partner))
        val chat = messenger.directConversation(contact).id
        val photo = DemoData.harbour()
        partnerScope.launch {
            var answers = 0
            while (true) {
                if (messenger.receive().received > 0) {
                    answers++
                    messenger.send("Answer $answers", chat)
                    if (answers % 3 == 0) messenger.send(OutgoingAttachment(photo, "harbour-$answers.jpg", "image/jpeg", AttachmentSource.PHOTOS), chat)
                }
                delay(300)
            }
        }
    }
}
