package com.meltemiapps.epistoli

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import androidx.core.content.edit
import androidx.core.net.toUri
import com.meltemiapps.epistoli.keys.*
import com.meltemiapps.epistoli.messaging.*
import com.meltemiapps.epistoli.storage.*
import java.io.File
import java.io.IOException

/**
 * The app's stores, wired to the Android Keystore and the SQLCipher database.
 *
 * One Keystore key wraps both the database key and the identity private key. Everything is in the
 * app's private storage and excluded from Android's own backups and device transfers.
 */
class Environment private constructor(
    private val context: Context, val options: Options, private val wrapper: KeystoreKeyWrapper,
    private val secrets: FileSecretStore, private val database: SealedDatabase, val marker: InstallMarker,
) {
    /** Where things live. Tests and demo data use their own names, so they never touch a real identity. */
    class Options(
        val name: String = "main",
        /** The loopback transport's folder, shared by two "phones" in tests. */
        val loopbackRoot: File? = null,
        /** Keeps the sealed backup in this folder instead of a file the person chooses. */
        val backupFolder: File? = null,
    )

    val identities = IdentityStore(secrets, wrapper)
    val contacts = ContactStore(database)
    val conversations = ConversationStore(database)
    val ledger = KeyBackupLedger(secrets)
    val passphrases = passphrases(context)
    val keyBackup = KeyBackup(passphrases)
    val loopbackRoot = options.loopbackRoot ?: File(folder(context, options), "Loopback")
    /** The person's chosen backup file; null when the backup is kept in a folder (tests, demo). */
    val backupFile: BackupFile? = if (options.backupFolder == null) BackupFile(context) else null
    val backups: KeyBackupStore = options.backupFolder?.let { FolderKeyBackupStore(it) } ?: backupFile!!
    val keyProtection get() = wrapper.protection()

    fun transport(identity: Identity): Transport = LoopbackTransport(loopbackRoot, identity.address)

    fun close() = database.close()

    /** Erases everything this app keeps on the device. The backup file, wherever the person keeps it, stays. */
    fun erase() {
        database.close()
        erase(context, options)
    }

    companion object {
        @Volatile private var sharedPassphrases: Passphrase? = null
        fun passphrases(context: Context): Passphrase = sharedPassphrases
            ?: Passphrase(context.assets.open("eff_large_wordlist.txt").bufferedReader().use { it.readText() }).also { sharedPassphrases = it }

        private fun folder(context: Context, o: Options) = File(context.noBackupFilesDir, o.name)
        private fun alias(o: Options) = "wrapping-key.${o.name}"

        fun open(context: Context, options: Options = Options()): Environment {
            val folder = folder(context, options)
            val secrets = FileSecretStore(File(folder, "secrets"))
            val wrapper = KeystoreKeyWrapper(context, alias(options))
            val database = SealedDatabase.open(File(folder, "store.sqlite"), DatabaseKeyProvider(secrets, wrapper).key())
            return Environment(context, options, wrapper, secrets, database, InstallMarker(context, File(folder, "install-marker")))
        }

        fun erase(context: Context, options: Options) {
            folder(context, options).deleteRecursively()
            KeystoreKeyWrapper.delete(alias(options))
        }
    }
}

/**
 * Says this installation has been set up. Android deletes an app's data and keys with the app, unless
 * the person ticks "Keep app data" when uninstalling. Then the key is still here after installing
 * again, and the app says "Welcome back".
 *
 * Android itself treats that exactly like an update (checked on Android 17: the same first-install
 * time and the same broadcasts). But an update from the store always has a higher version number, so
 * the same version installed at another time means it was installed again. If a newer version was
 * installed over kept data, it counts as an update and opens the chats: nothing is lost either way.
 */
class InstallMarker(context: Context, private val file: File) {
    private val now = context.packageManager.getPackageInfo(context.packageName, 0).let { "${BuildConfig.VERSION_CODE} ${it.lastUpdateTime}" }

    /** Checks, and moves the marker along after an update. */
    fun isCurrent(): Boolean {
        if (!file.exists()) return false
        val then = file.readText()
        if (then == now) return true
        if (then.substringBefore(' ').toIntOrNull().let { it == null || it >= BuildConfig.VERSION_CODE }) return false
        write()
        return true
    }
    fun write() = file.writeText(now)
    /** As if the app had been uninstalled (keeping its data) and installed again. For tests. */
    fun expire() = file.writeText("${BuildConfig.VERSION_CODE} 0")
    /** As if this were the first launch after an update. For tests. */
    fun age() = file.writeText("${BuildConfig.VERSION_CODE - 1} 0")
}

enum class LaunchState {
    /** No key: create one, or restore a backup. */
    ONBOARDING,
    /** A key survived from an earlier installation. */
    WELCOME_BACK,
    READY;

    companion object {
        fun of(markerIsCurrent: Boolean, hasKey: Boolean) = when { !hasKey -> ONBOARDING; markerIsCurrent -> READY; else -> WELCOME_BACK }
    }
}

/**
 * The sealed backup as a file the person chose with Android's own file picker: in their Google Drive,
 * on the phone or on a memory card. The app is given that one file and no other access, so this needs
 * no permission, no account and no sign-in.
 */
class BackupFile(private val context: Context) : KeyBackupStore {
    private val prefs by lazy { context.getSharedPreferences("backup", Context.MODE_PRIVATE) }
    val uri: Uri? get() = prefs.getString("uri", null)?.toUri()

    /** Remembers the file, and keeps access to it after a restart. */
    fun choose(uri: Uri) {
        val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        val old = this.uri
        // Some file providers grant access only until the app closes; the file still works until then.
        try { context.contentResolver.takePersistableUriPermission(uri, flags) } catch (_: SecurityException) {
            try { context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) } catch (_: SecurityException) { }
        }
        if (old != null && old != uri) try { context.contentResolver.releasePersistableUriPermission(old, flags) } catch (_: SecurityException) { }
        prefs.edit(commit = true) { putString("uri", uri.toString()) }
    }

    fun forget() = prefs.edit(commit = true) { remove("uri") }

    override fun fetch(): ByteArray? {
        val uri = uri ?: return null
        return try {
            context.contentResolver.openInputStream(uri)?.use { it.readNBytesCompat(KeyBackup.MAX_BYTES + 1) }?.takeIf { it.isNotEmpty() }
        } catch (_: java.io.FileNotFoundException) { null } catch (_: SecurityException) { null } catch (_: IllegalArgumentException) { null }
    }

    override fun save(sealed: ByteArray) {
        val uri = uri ?: throw IOException("no backup file chosen")
        try {
            // "wt": a shorter backup must not leave the end of a longer one behind.
            (context.contentResolver.openOutputStream(uri, "wt") ?: throw IOException("the file can't be opened")).use { it.write(sealed) }
        } catch (e: SecurityException) { throw IOException("the app no longer has access to the backup file", e) }
        if (fetch()?.contentEquals(sealed) != true) throw IOException("the file couldn't be checked after saving")
    }

    override fun delete() {
        val uri = uri ?: return
        val gone = try { DocumentsContract.deleteDocument(context.contentResolver, uri) } catch (_: java.io.FileNotFoundException) { true }
            catch (e: SecurityException) { throw IOException("the app no longer has access to the backup file", e) }
            catch (e: RuntimeException) { throw IOException(e.message, e) }
        if (!gone) throw IOException("the file couldn't be deleted")
        forget()
    }
}

/** At most [limit] bytes, so a huge file can't fill the memory. */
fun java.io.InputStream.readNBytesCompat(limit: Int): ByteArray {
    val out = java.io.ByteArrayOutputStream()
    val buffer = ByteArray(64 * 1024)
    while (out.size() < limit) {
        val n = read(buffer, 0, minOf(buffer.size, limit - out.size()))
        if (n < 0) break
        out.write(buffer, 0, n)
    }
    return out.toByteArray()
}
