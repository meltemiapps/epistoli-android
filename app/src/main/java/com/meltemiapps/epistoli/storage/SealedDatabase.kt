package com.meltemiapps.epistoli.storage

import android.database.Cursor
import com.meltemiapps.epistoli.core.toHex
import net.zetetic.database.DatabaseErrorHandler
import net.zetetic.database.sqlcipher.SQLiteConnection
import net.zetetic.database.sqlcipher.SQLiteDatabase
import net.zetetic.database.sqlcipher.SQLiteDatabaseHook
import java.io.Closeable
import java.io.File
import java.util.Locale

/** The app's SQLCipher database (AES-256, a random raw key). Every table is created here. */
class SealedDatabase private constructor(private val db: SQLiteDatabase) : Closeable {
    fun <T> write(body: SealedDatabase.() -> T): T {
        db.beginTransaction()
        try {
            val result = body()
            db.setTransactionSuccessful()
            return result
        } finally { db.endTransaction() }
    }

    fun execute(sql: String, vararg args: Any?) = db.execSQL(sql, args.map(::bindable).toTypedArray())

    fun <T> query(sql: String, vararg args: Any?, row: (Row) -> T): List<T> =
        db.rawQuery(sql, *args.map(::bindable).toTypedArray()).use { c ->
            val r = Row(c)
            buildList { while (c.moveToNext()) add(row(r)) }
        }

    fun <T> first(sql: String, vararg args: Any?, row: (Row) -> T): T? = query(sql, *args, row = row).firstOrNull()

    override fun close() = db.close()

    private fun bindable(v: Any?): Any? = if (v is Boolean) (if (v) 1L else 0L) else v

    class Row(private val c: Cursor) {
        private fun i(name: String) = c.getColumnIndexOrThrow(name)
        fun text(name: String): String = c.getString(i(name))
        fun textOrNull(name: String): String? = i(name).let { if (c.isNull(it)) null else c.getString(it) }
        fun long(name: String): Long = c.getLong(i(name))
        fun bool(name: String): Boolean = long(name) != 0L
        fun double(name: String): Double = c.getDouble(i(name))
        fun doubleOrNull(name: String): Double? = i(name).let { if (c.isNull(it)) null else c.getDouble(it) }
        fun blob(name: String): ByteArray = c.getBlob(i(name)) ?: ByteArray(0)
    }

    companion object {
        /** One entry per schema version, run in order. Never change an entry that has shipped. */
        private val migrations: List<List<String>> = listOf(
            listOf(
                """CREATE TABLE contact (id TEXT PRIMARY KEY NOT NULL, displayName TEXT NOT NULL, address TEXT NOT NULL UNIQUE,
                   keyChangedAt REAL, createdAt REAL NOT NULL, mailbox TEXT, blockedAt REAL)""",
                """CREATE TABLE contactKey (id INTEGER PRIMARY KEY AUTOINCREMENT, contactId TEXT NOT NULL REFERENCES contact(id) ON DELETE CASCADE,
                   fingerprint TEXT NOT NULL, publicKey BLOB NOT NULL, source TEXT NOT NULL, firstSeen REAL NOT NULL, replacedAt REAL)""",
                "CREATE INDEX contactKey_contact ON contactKey(contactId)",
                "CREATE INDEX contactKey_fingerprint ON contactKey(fingerprint)",
                """CREATE TABLE conversation (id TEXT PRIMARY KEY NOT NULL, owner TEXT NOT NULL, title TEXT, pgp INTEGER NOT NULL, pgpLamport INTEGER NOT NULL DEFAULT 0,
                   lamport INTEGER NOT NULL, createdAt REAL NOT NULL, lastActivity REAL NOT NULL)""",
                """CREATE TABLE conversationMember (conversationId TEXT NOT NULL REFERENCES conversation(id) ON DELETE CASCADE,
                   address TEXT NOT NULL, PRIMARY KEY (conversationId, address))""",
                // Its ID is the message's. The blob's own ID is the sender's choice, so two senders could pick the same.
                "CREATE TABLE attachment (id TEXT PRIMARY KEY NOT NULL, data BLOB NOT NULL)",
                """CREATE TABLE message (id TEXT PRIMARY KEY NOT NULL, conversationId TEXT NOT NULL REFERENCES conversation(id) ON DELETE CASCADE,
                   sender TEXT NOT NULL, outgoing INTEGER NOT NULL, lamport INTEGER NOT NULL, sentAt REAL NOT NULL, receivedAt REAL NOT NULL,
                   pgp INTEGER NOT NULL, content TEXT NOT NULL, attachmentId TEXT REFERENCES attachment(id) ON DELETE SET NULL)""",
                "CREATE INDEX message_order ON message(conversationId, lamport)",
                "CREATE INDEX message_attachment ON message(attachmentId)",
            ),
            // 1.0.0 (2): Google Drive delivery (drive/DriveState.kt).
            listOf(
                "CREATE TABLE driveValue (name TEXT PRIMARY KEY NOT NULL, value TEXT NOT NULL)",
                "CREATE TABLE driveOwn (conversation TEXT PRIMARY KEY NOT NULL, folder TEXT NOT NULL)",
                "CREATE TABLE driveInvited (conversation TEXT NOT NULL, person TEXT NOT NULL, PRIMARY KEY (conversation, person))",
                "CREATE TABLE driveJoined (folder TEXT NOT NULL, owner TEXT NOT NULL, conversation TEXT NOT NULL, PRIMARY KEY (folder, owner))",
                "CREATE TABLE driveDone (folder TEXT NOT NULL, id TEXT NOT NULL, rejected INTEGER NOT NULL, PRIMARY KEY (folder, id))",
                // Where a contact, or (without one) we ourselves, could be reached before. Messages written to or from there still count.
                "CREATE TABLE formerAddress (address TEXT PRIMARY KEY NOT NULL, contactId TEXT REFERENCES contact(id) ON DELETE CASCADE)",
            ),
        )

        init { System.loadLibrary("sqlcipher") }

        /** Opens (or creates) the database with a raw 32-byte key. Throws if the key is wrong. */
        fun open(file: File, key: ByteArray): SealedDatabase {
            require(key.size == 32) { "SQLCipher raw key must be 32 bytes" }
            file.parentFile?.mkdirs()
            val raw = "x'${key.toHex().uppercase(Locale.ROOT)}'".toByteArray()
            val hook = object : SQLiteDatabaseHook {
                override fun preKey(connection: SQLiteConnection) {}
                override fun postKey(connection: SQLiteConnection) { connection.executeRaw("PRAGMA cipher_memory_security = ON", emptyArray(), null) }
            }
            // The library's own handler DELETES a database it can't read, and a wrong key looks like that.
            val keepFile = DatabaseErrorHandler { _, _ -> }
            val db = try {
                SQLiteDatabase.openDatabase(file.path, raw, null,
                    SQLiteDatabase.CREATE_IF_NECESSARY or SQLiteDatabase.ENABLE_WRITE_AHEAD_LOGGING, keepFile, hook)
            } catch (e: android.database.SQLException) { throw SealedStorageException("the database can't be opened with this key", e) }
            try {
                db.setForeignKeyConstraintsEnabled(true)
                val sealed = SealedDatabase(db)
                val from = db.version
                if (from > migrations.size) throw SealedStorageException("the database is from a newer version of the app")
                for (v in from until migrations.size) sealed.write { migrations[v].forEach { execute(it) }; db.version = v + 1 }
                return sealed
            } catch (e: Exception) {
                db.close()
                throw if (e is android.database.SQLException) SealedStorageException("the database can't be opened with this key", e) else e
            }
        }
    }
}
