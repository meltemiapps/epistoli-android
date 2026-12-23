package com.meltemiapps.epistoli

import android.content.Intent
import android.os.StrictMode
import com.meltemiapps.epistoli.ui.BackgroundPreset
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Debug and demo builds only (never the shipping build): switches given when the app is started.
 * - `demo.data`: start again with fictional people, in stores of their own.
 * - `demo.welcomeBack`: as if the app had been uninstalled keeping its data, and installed again.
 * - `demo.keyChange`: Nikos has a new key that nobody has checked in person.
 * - `demo.background`: aegean, sunset, olive or night.
 */
object TestHooks {
    var isDemo = false; private set

    /** Any slow work on the main thread, leak or unsafe file sharing stops the app, so tests fail. */
    fun strictMode() {
        StrictMode.setThreadPolicy(StrictMode.ThreadPolicy.Builder().detectDiskReads().detectDiskWrites().detectNetwork().detectCustomSlowCalls().penaltyLog().penaltyDeath().build())
        StrictMode.setVmPolicy(StrictMode.VmPolicy.Builder().detectActivityLeaks().detectLeakedClosableObjects().detectLeakedRegistrationObjects().detectFileUriExposure().detectContentUriWithoutPermission().detectCleartextNetwork().penaltyLog().build())
    }

    suspend fun beforeOpen(intent: Intent, app: EpistoliApp) {
        if (!intent.getBooleanExtra("demo.data", false)) return
        isDemo = true
        val options = withContext(Dispatchers.IO) {
            val folder = File(app.noBackupFilesDir, "demo-shared")
            val options = Environment.Options("demo", loopbackRoot = folder, backupFolder = File(folder, "backup"))
            Environment.erase(app, options)
            folder.deleteRecursively()
            val env = Environment.open(app, options)
            DemoData.seed(env, keyChange = intent.getBooleanExtra("demo.keyChange", false))
            if (intent.getBooleanExtra("demo.welcomeBack", false)) env.marker.expire()
            env.close()
            options
        }
        app.appearance.select(BackgroundPreset.entries.firstOrNull { it.key == intent.getStringExtra("demo.background") } ?: BackgroundPreset.AEGEAN)
        app.model.switchTo(options)
    }
}
