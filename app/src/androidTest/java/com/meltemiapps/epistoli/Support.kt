package com.meltemiapps.epistoli

import android.content.Context
import androidx.test.platform.app.InstrumentationRegistry
import com.meltemiapps.epistoli.core.*
import com.meltemiapps.epistoli.drive.*
import com.meltemiapps.epistoli.keys.*
import com.meltemiapps.epistoli.messaging.*
import java.io.Closeable
import java.io.File
import java.util.Base64
import java.util.UUID

val context: Context get() = InstrumentationRegistry.getInstrumentation().targetContext

inline fun <reified T : Throwable> throws(body: () -> Unit): T {
    try { body() } catch (e: Throwable) { if (e is T) return e; throw AssertionError("expected ${T::class.simpleName}, got $e", e) }
    throw AssertionError("expected ${T::class.simpleName}, nothing was thrown")
}

/** A folder two or more phones use as their transport. */
fun sharedFolder() = File(context.cacheDir, "shared-${UUID.randomUUID()}").apply { mkdirs() }

fun driveServer(root: File) = FakeDriveServer(File(root, "drive"), GoogleSignIn.appId(context))
fun pretend(server: FakeDriveServer, vararg accounts: String) = Environment.PretendDrive(FakeSignIn(context, server, accounts.toList()), server.base, server.apiKey)

/** One phone, on a shared folder or, with [server], on a pretend Google Drive: the app's real stores, Keystore key and database, under a name of its own. */
class Phone(name: String?, val root: File = sharedFolder(), val server: FakeDriveServer? = null) : Closeable {
    val account = "${UUID.randomUUID()}@example.com"
    val options = Environment.Options("test-${UUID.randomUUID()}", server?.let { pretend(it, account) }, if (server == null) loopbackDelivery(root) else null, backupFolder = File(root, "backup-${UUID.randomUUID()}"))
    var env = Environment.open(context, options)
    lateinit var me: Identity
    lateinit var messenger: Messenger

    init { if (name != null) use(if (server == null) env.identities.create(name) else env.identities.create(name, env.connect(server.token(account), null, newCode = true)).also { env.settled() }) }

    fun use(identity: Identity) { me = identity; messenger = Messenger(me, env.contacts, env.conversations, env.transport(me)) }
    fun code() = ContactCodec.code(me)
    fun add(other: Phone, scanned: Boolean = false) = env.contacts.offer(ContactCodec.read(other.code(), if (scanned) KeySource.SCANNED_IN_PERSON else KeySource.RECEIVED_OTHERWISE), me)
    fun contact(other: Phone) = env.contacts.all().first { it.address == other.me.address }
    fun chat(other: Phone) = messenger.directConversation(contact(other)).id
    fun messages(id: ConversationId) = env.conversations.messages(id)
    fun texts(id: ConversationId) = messages(id).mapNotNull { (it.content as? MessageContent.Text)?.text }
    fun contents() = KeyBackupContents(me, env.contacts.all())
    fun loopback() = LoopbackTransport(root, me.address)
    override fun close() = env.erase()
}

fun befriend(vararg phones: Phone) { for (a in phones) for (b in phones) if (a !== b) a.add(b, scanned = true) }

fun ByteArray.contains(needle: ByteArray): Boolean {
    if (needle.isEmpty() || size < needle.size) return needle.isEmpty()
    // Boyer-Moore-Horspool: quick enough for thousands of needles in small files.
    val skip = IntArray(256) { needle.size }
    for (i in 0 until needle.size - 1) skip[needle[i].toInt() and 0xFF] = needle.size - 1 - i
    var at = 0
    while (at <= size - needle.size) {
        var i = needle.size - 1
        while (i >= 0 && this[at + i] == needle[i]) i--
        if (i < 0) return true
        at += skip[this[at + needle.size - 1].toInt() and 0xFF]
    }
    return false
}
fun ByteArray.contains(text: String) = contains(text.toByteArray())

/** Finds pieces of a private key, raw, in hex or in Base64, that aren't also in the public key. As on iPhone. */
class LeakScanner(identity: Identity) {
    private val needles = buildList {
        add("armour" to "PRIVATE KEY BLOCK".toByteArray())
        val secret = identity.privateKey.data; val public = identity.publicKey.data
        for (start in 0..secret.size - 16 step 4) {
            val w = secret.copyOfRange(start, start + 16)
            if (public.contains(w)) continue
            add("binary" to w); add("hex" to w.toHex().toByteArray()); add("hex" to w.toHex().uppercase().toByteArray())
        }
        val b64 = Base64.getEncoder()
        val publicText = (0..2).map { b64.encodeToString(public.drop(it).toByteArray()) }
        for (offset in 0..2) {
            val text = b64.encodeToString(secret.drop(offset).toByteArray())
            for (start in 0 until text.length - 24 step 4) text.substring(start, start + 24).let { p -> if (publicText.none { p in it }) add("base64" to p.toByteArray()) }
        }
    }
    fun find(data: ByteArray): Set<String> = needles.filter { data.contains(it.second) }.map { it.first }.toSet()
    /** Every file under [folder]. Returns what was found, and how many files were read. */
    fun find(folder: File): Pair<Map<String, Set<String>>, Int> {
        val files = folder.walkTopDown().filter { it.isFile }.toList()
        return files.associate { it.path to find(it.readBytes()) }.filterValues { it.isNotEmpty() } to files.size
    }
}
