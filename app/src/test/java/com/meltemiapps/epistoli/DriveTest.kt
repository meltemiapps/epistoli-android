package com.meltemiapps.epistoli

import com.meltemiapps.epistoli.core.*
import com.meltemiapps.epistoli.drive.*
import com.meltemiapps.epistoli.messaging.*
import com.meltemiapps.epistoli.storage.*
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException
import java.net.ServerSocket
import java.util.UUID
import kotlin.concurrent.thread

class MemoryStore : SecretStore {
    val map = mutableMapOf<String, ByteArray>()
    override fun data(account: String) = map[account]
    override fun set(account: String, data: ByteArray) { map[account] = data }
    override fun delete(account: String) { map.remove(account) }
}
object Flip : KeyWrapper {
    override fun wrap(secret: ByteArray) = ByteArray(secret.size) { (secret[it].toInt() xor 0x55).toByte() }
    override fun unwrap(wrapped: ByteArray) = wrap(wrapped)
}

/** The transport's own rules, without cryptography. MessagingTest runs the whole messenger over the same pretend Drive. */
class DriveTransportTest {
    private val drive = FakeDrive()
    private inner class Side(val name: String) {
        val account = drive.account(name); val address = DriveTransport.createDoor(account); val store = MemoryStore(); val peers = mutableListOf<TransportAddress>()
        var transport = make()
        fun make() = DriveTransport(account, address, DriveState(store, Flip), { peers }, { drive.clock })
        fun restart() { transport = make() }
        fun send(to: Side, id: UUID = UUID.randomUUID(), data: String = "sealed"): UUID {
            val chat = ConversationId.direct(address, to.address)!!
            transport.prepare(chat, listOf(to.address), emptyMap()) { _, i -> i.encoded() }
            transport.deliver(data.toByteArray(), id, chat, listOf(to.address)); return id
        }
        fun joinAll() = transport.inbox().filter { it.kind == InboxItem.Kind.INVITATION }.onEach { transport.join(Invitation.decode(it.data)); transport.remove(it) }.size
        fun ids() = transport.inbox().map { it.id }
    }
    private val a = Side("a"); private val b = Side("b")
    init { a.peers += b.address; b.peers += a.address }

    @Test fun invitesOnceAndDelivers() {
        val first = a.send(b); val second = a.send(b)
        assertEquals(1, drive.items.values.count { it.name.endsWith(".invite") })
        assertEquals(1, b.joinAll())
        assertEquals(listOf(first, second), b.ids())
        b.transport.remove(b.transport.inbox().first()); b.restart()
        assertEquals(listOf(second), b.ids())
        a.restart(); a.send(b)
        assertEquals("still one folder and one invitation", 1, drive.items.values.count { it.name.endsWith(".invite") })
        assertEquals(2, drive.items.values.count { it.owner == "a" && it.data == null })
    }

    @Test fun everyoneWritesOnlyToTheirOwnDrive() {
        a.send(b); b.joinAll(); b.send(a); a.joinAll()
        assertEquals(1, a.ids().size)
        val folderOfA = DriveRef(drive.items.entries.first { it.value.owner == "a" && it.value.name.startsWith("c-") }.key)
        assertThrows(IOException::class.java) { b.account.upload(folderOfA, "x", ByteArray(1)) }
        assertTrue(drive.items.values.filter { it.data == null }.all { it.shared })
    }

    @Test fun namesRevealNothing() {
        a.send(b)
        for (i in drive.items.values) assertTrue(i.name, Regex("(c-|door-)?[0-9a-f-]{36}(\\.json|\\.invite)?").matches(i.name))
        val key = a.address.value.substringBefore('/')
        assertFalse(a.store.map.values.any { String(it, Charsets.ISO_8859_1).contains(key) })
    }

    @Test fun rejectedAndWaiting() {
        val id = a.send(b); b.joinAll()
        val item = b.transport.inbox().single(); val before = drive.downloads
        b.transport.inbox(); assertEquals("a waiting item isn't fetched again", before, drive.downloads)
        b.transport.reject(item); b.restart(); assertEquals(emptyList<UUID>(), b.ids())
        b.transport.retryRejected(); assertEquals(listOf(id), b.ids())
    }

    @Test fun refusesTooLargeWithoutFetching() {
        a.send(b); b.joinAll()
        val before = drive.downloads
        a.send(b, data = "x".repeat(Envelope.MAX_BYTES + 5))
        assertEquals(Envelope.MAX_BYTES + 1, b.transport.inbox().last().data.size)
        assertEquals(before + 1, drive.downloads)
    }

    /** Clearing up our own old files must never stop anyone's messages, and a folder that was deleted is made again. */
    @Test fun aFolderDeletedInDriveDoesNotStopMessages() {
        a.send(b); b.joinAll(); b.send(a); a.joinAll(); assertEquals(1, a.ids().size)
        val folder = drive.items.entries.first { it.value.owner == "a" && it.value.name.startsWith("c-") }.key
        drive.items.keys.removeAll { it == folder || drive.items[it]?.parent == folder }
        drive.clock += 2 * 24 * 60 * 60
        assertEquals(1, a.ids().size); a.restart()
        val id = a.send(b); b.joinAll(); assertTrue(id in b.ids())
    }

    @Test fun blobsComeFromTheSendersFolder() {
        val chat = ConversationId.direct(a.address, b.address)!!; val blob = UUID.randomUUID()
        a.send(b); a.transport.putBlob(ByteArray(3000) { 7 }, blob, chat); b.joinAll()
        val route = b.transport.inbox().single().route
        assertEquals(3000, b.transport.blob(blob, route)!!.size)
        assertNull(b.transport.blob(UUID.randomUUID(), route)); assertNull(b.transport.blob(blob, null))
    }

    @Test fun oneUnreachableFriendDoesNotStopTheOthers() {
        val c = Side("c"); b.peers += c.address; a.send(b); c.send(b)
        drive.broken += DriveRef.of(c.address)!!.id
        assertEquals(1, b.transport.inbox().size)
        drive.broken += DriveRef.of(a.address)!!.id
        assertThrows(IOException::class.java) { b.transport.inbox() }
    }

    @Test fun aNewPhoneFindsTheChatsAgain() {
        a.send(b); b.joinAll(); b.store.map.clear(); b.restart()
        assertEquals(1, b.joinAll()); assertEquals(1, b.ids().size)
    }

    @Test fun oldMessagesAreTidiedButInvitationsStay() {
        a.send(b); drive.clock += DriveTransport.KEEP_SECONDS + 10; a.transport.inbox()
        assertEquals(0, drive.items.values.count { it.name.endsWith(".json") }); assertEquals(1, drive.items.values.count { it.name.endsWith(".invite") })
    }

    @Test fun refusesOtherAddressesAndLinks() {
        val chat = ConversationId.direct(a.address, TransportAddress.of("icloud:_x")!!)!!
        assertThrows(TransportException.UnsupportedAddress::class.java) { a.transport.prepare(chat, listOf(TransportAddress.of("icloud:_x")!!), emptyMap()) { _, _ -> ByteArray(0) } }
        for (link in listOf("https://example.com/x", "gdrive:../../etc", "gdrive:", "icloud:abc"))
            assertThrows(WireException::class.java) { a.transport.join(Invitation(b.address, chat, link)) }
    }
}

/** The web client against a small local server: what is sent, with which credentials, and how bad answers are handled. */
class DriveHttpTest {
    private class Request(val line: String, val headers: Map<String, String>, val body: String)
    private fun serve(vararg answers: Pair<Int, String>, test: (DriveHttp, List<Request>) -> Unit) {
        val seen = java.util.Collections.synchronizedList(mutableListOf<Request>())
        ServerSocket(0, 5, java.net.InetAddress.getLoopbackAddress()).use { server ->
            val worker = thread(isDaemon = true) {
                try {
                    for ((status, body) in answers) server.accept().use { s ->
                        val input = s.getInputStream().buffered()
                        fun line(): String { val b = StringBuilder(); while (true) { val c = input.read(); if (c < 0 || c == 10) break; if (c != 13) b.append(c.toChar()) }; return b.toString() }
                        val first = line(); val headers = generateSequence { line().ifEmpty { null } }.associate { it.substringBefore(':').lowercase() to it.substringAfter(':').trim() }
                        val data = ByteArray(headers["content-length"]?.toInt() ?: 0); var at = 0
                        while (at < data.size) at += input.read(data, at, data.size - at)
                        seen += Request(first, headers, data.toString(Charsets.ISO_8859_1))
                        val out = body.toByteArray()
                        s.getOutputStream().run { write("HTTP/1.1 $status X\r\nContent-Length: ${out.size}\r\nConnection: close\r\n\r\n".toByteArray()); write(out); flush() }
                    }
                } catch (_: IOException) { }
            }
            test(DriveHttp({ "person-token" }, "app-key", "http://127.0.0.1:${server.localPort}", "com.example.app" to "AB12"), seen)
            worker.join(2000)
        }
    }
    private val folder = DriveRef("folder-1234567", "res-key")

    @Test fun ownCallsUseTheTokenAndOthersTheKey() = serve(200 to """{"id":"made-12345678"}""", 200 to "{}", 200 to """{"id":"made-12345678","resourceKey":"k-1"}""", 200 to """{"files":[]}""", 200 to "data") { d, seen ->
        val made = d.createFolder("c-1"); assertEquals(DriveRef("made-12345678", "k-1"), d.shareByLink(made))
        d.list(folder); assertEquals("data", String(d.download(folder, 10)!!))
        for (r in seen.take(3)) { assertEquals("Bearer person-token", r.headers["authorization"]); assertNull(r.headers["x-goog-api-key"]) }
        for (r in seen.drop(3)) { assertNull("a person's token never goes to someone else's folder", r.headers["authorization"]); assertEquals("app-key", r.headers["x-goog-api-key"]); assertEquals("com.example.app", r.headers["x-android-package"]); assertEquals("AB12", r.headers["x-android-cert"]); assertEquals("folder-1234567/res-key", r.headers["x-goog-drive-resource-keys"]) }
        assertTrue(seen[1].body.contains("\"allowFileDiscovery\":false") && seen[1].body.contains("\"role\":\"reader\"") && seen[1].body.contains("\"type\":\"anyone\""))
        assertTrue(seen.all { it.headers["user-agent"] == "Epistoli" })
    }

    @Test fun uploadsNameParentAndBytes() = serve(200 to """{"id":"x"}""") { d, seen ->
        d.upload(folder, "n.json", "PAYLOAD".toByteArray())
        assertTrue(seen[0].line.startsWith("POST /upload/drive/v3/files?uploadType=multipart"))
        assertTrue(seen[0].body.contains("\"parents\":[\"folder-1234567\"]") && seen[0].body.contains("\r\n\r\nPAYLOAD\r\n--"))
    }

    @Test fun listsPagesAndSkipsOddEntries() = serve(
        200 to """{"nextPageToken":"p 2","files":[{"id":"file-1234567","name":"a","size":"12","createdTime":"2026-12-01T10:00:00.500Z"},{"id":"../bad","name":"b","createdTime":"2026-12-01T10:00:00Z"},{"name":"c"}]}""".replace("../bad", "ok-123456789").replace("\"2026-12-01T10:00:00Z\"", "\"never\""),
        200 to """{"files":[{"id":"file-7654321","name":"z","createdTime":"2026-12-01T10:00:00Z"}]}""") { d, seen ->
        val files = d.list(folder)
        assertEquals(listOf("a", "z"), files.map { it.name }); assertEquals(12, files[0].size); assertEquals(1796119200.5, files[0].created, 0.01)
        assertTrue(seen[1].line.contains("pageToken=p+2"))
    }

    @Test fun badAnswers() = serve(404 to "", 200 to "x".repeat(50), 500 to "", 200 to "<html>", 302 to "") { d, _ ->
        assertNull(d.download(folder, 10)); assertThrows(IOException::class.java) { d.download(folder, 10) }
        assertEquals(500, assertThrows(DriveHttp.HttpException::class.java) { d.list(folder) }.status)
        assertThrows(IOException::class.java) { d.list(folder) }; assertThrows(IOException::class.java) { d.list(folder) }
    }
}
