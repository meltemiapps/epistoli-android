package com.meltemiapps.epistoli.storage

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyInfo
import android.security.keystore.KeyProperties
import android.security.keystore.StrongBoxUnavailableException
import android.util.AtomicFile
import java.io.File
import java.security.KeyStore
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec

class SealedStorageException(message: String, cause: Throwable? = null) : Exception(message, cause)

/** Encrypts small secrets so they can be stored at rest. */
interface KeyWrapper {
    fun wrap(secret: ByteArray): ByteArray
    fun unwrap(wrapped: ByteArray): ByteArray
}

/** Somewhere to keep small secrets (already wrapped) by name. */
interface SecretStore {
    fun data(account: String): ByteArray?
    fun set(account: String, data: ByteArray)
    fun delete(account: String)
}

/**
 * AES-256-GCM with a key that lives in the Android Keystore: in StrongBox (a separate security chip)
 * where the phone has one, otherwise in the phone's trusted hardware. The key can't be read out,
 * not even by this app. The counterpart of the iPhone's Secure Enclave key.
 */
class KeystoreKeyWrapper(context: Context, private val alias: String) : KeyWrapper {
    enum class Protection { STRONGBOX, HARDWARE, SOFTWARE }

    private val key: SecretKey = load(alias) ?: create(context, alias)

    override fun wrap(secret: ByteArray): ByteArray {
        val cipher = Cipher.getInstance(TRANSFORMATION).apply { init(Cipher.ENCRYPT_MODE, key) }
        val iv = cipher.iv
        check(iv.size == IV_BYTES)
        return byteArrayOf(FORMAT) + iv + cipher.doFinal(secret)
    }

    override fun unwrap(wrapped: ByteArray): ByteArray {
        if (wrapped.size <= 1 + IV_BYTES || wrapped[0] != FORMAT) throw SealedStorageException("wrapped secret is damaged")
        try {
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, wrapped, 1, IV_BYTES))
            return cipher.doFinal(wrapped, 1 + IV_BYTES, wrapped.size - 1 - IV_BYTES)
        } catch (e: java.security.GeneralSecurityException) {
            throw SealedStorageException("can't unwrap: the key that protected this data is gone or different", e)
        }
    }

    /** Where the key actually lives, read back from the Keystore. Shown in Settings. */
    fun protection(): Protection {
        val info = SecretKeyFactory.getInstance(key.algorithm, PROVIDER).getKeySpec(key, KeyInfo::class.java) as KeyInfo
        if (Build.VERSION.SDK_INT >= 31) {
            return when (info.securityLevel) {
                KeyProperties.SECURITY_LEVEL_STRONGBOX -> Protection.STRONGBOX
                KeyProperties.SECURITY_LEVEL_TRUSTED_ENVIRONMENT, KeyProperties.SECURITY_LEVEL_UNKNOWN_SECURE -> Protection.HARDWARE
                else -> Protection.SOFTWARE
            }
        }
        // Before Android 12 the system says only "in secure hardware", not which kind.
        @Suppress("DEPRECATION")
        return if (info.isInsideSecureHardware) Protection.HARDWARE else Protection.SOFTWARE
    }

    companion object {
        private const val PROVIDER = "AndroidKeyStore"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val IV_BYTES = 12
        private const val FORMAT: Byte = 1

        private fun keystore() = KeyStore.getInstance(PROVIDER).apply { load(null) }
        private fun load(alias: String): SecretKey? = keystore().getKey(alias, null) as SecretKey?

        fun exists(alias: String) = keystore().containsAlias(alias)
        /** Anything wrapped with it becomes unrecoverable. */
        fun delete(alias: String) = keystore().deleteEntry(alias)

        private fun create(context: Context, alias: String): SecretKey {
            if (context.packageManager.hasSystemFeature(PackageManager.FEATURE_STRONGBOX_KEYSTORE)) {
                try { return generate(alias, strongBox = true) } catch (_: StrongBoxUnavailableException) { }
            }
            return generate(alias, strongBox = false)
        }

        private fun generate(alias: String, strongBox: Boolean): SecretKey {
            val spec = KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setKeySize(256)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setRandomizedEncryptionRequired(true)
                .setIsStrongBoxBacked(strongBox)
            // As iOS's WhenUnlocked. Only from Android 15: earlier versions had faults that could make
            // such a key unusable for good, which here would lose the person's identity.
            if (Build.VERSION.SDK_INT >= 35) spec.setUnlockedDeviceRequired(true)
            return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, PROVIDER).apply { init(spec.build()) }.generateKey()
        }
    }
}

/** Small files in the app's no-backup folder. Whatever is secret in them is wrapped by [KeystoreKeyWrapper] first. */
class FileSecretStore(private val folder: File) : SecretStore {
    private fun file(account: String) = AtomicFile(File(folder, account))

    override fun data(account: String): ByteArray? = try { file(account).readFully() } catch (_: java.io.FileNotFoundException) { null }

    override fun set(account: String, data: ByteArray) {
        if (!folder.isDirectory && !folder.mkdirs()) throw SealedStorageException("can't create $folder")
        val f = file(account)
        val out = f.startWrite()
        try { out.write(data); f.finishWrite(out) } catch (e: java.io.IOException) { f.failWrite(out); throw e }
    }

    override fun delete(account: String) = file(account).delete()
}

/** The SQLCipher key: 32 random bytes, generated once, stored only in wrapped form. */
class DatabaseKeyProvider(private val store: SecretStore, private val wrapper: KeyWrapper) {
    fun key(): ByteArray {
        store.data(ACCOUNT)?.let { return wrapper.unwrap(it) }
        val key = ByteArray(32).also { SecureRandom().nextBytes(it) }
        store.set(ACCOUNT, wrapper.wrap(key))
        return key
    }

    companion object { const val ACCOUNT = "database-key.wrapped" }
}
