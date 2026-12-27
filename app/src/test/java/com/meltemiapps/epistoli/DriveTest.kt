package com.meltemiapps.epistoli

import com.meltemiapps.epistoli.core.*
import com.meltemiapps.epistoli.drive.*
import com.meltemiapps.epistoli.messaging.*
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException
import java.net.ServerSocket
import java.util.UUID
import kotlin.concurrent.thread

/** The transport's own rules, without cryptography. MessagingTest runs the whole messenger over the same pretend Drive. */
class DriveTransportTest {
    private val drive = FakeDrive()
    private inner class Side(val name: String) {
        val account = drive.account(name); val address = DriveTransport.createDoor(account); val state = MemoryDriveState(); val peers = mutableListOf<TransportAddress>()
        var transport = make()
        fun make() = DriveTransport(account, address, state, { peers }, { drive.clock })
        fun restart() { transport = make() }
        fun send(to: Side, id: UUID = UUID.randomUUID(), data: String = "sealed"): UUID {
            val chat = ConversationId.direct(address, to.address)!!
            transport.prepare(chat, listOf(to.address), emptyMap()) { _, i -> i.encoded() }
            transport.deliver(data.toByteArray(), id, chat, listOf(to.address)); return id
        }
        fun joinAll() = transport.inbox().filter { it.kind == InboxItem.Kind.INVITATION }.onEach { transport.join(Invitation.decode(it.read()!!)); transport.remove(it) }.size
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
    }

    @Test fun rejectedAndWaiting() {
        val id = a.send(b); b.joinAll()
        val item = b.transport.inbox().single(); val before = drive.downloads
        assertEquals("nothing is fetched before its turn", before, drive.downloads); item.read()
        b.transport.inbox().single().read(); assertEquals("a waiting item isn't fetched again", before + 1, drive.downloads)
        b.transport.reject(item); b.restart(); assertEquals(emptyList<UUID>(), b.ids())
        b.transport.retryRejected(); assertEquals(listOf(id), b.ids())
    }

    @Test fun refusesTooLargeWithoutFetching() {
        a.send(b); b.joinAll()
        a.send(b, data = "x".repeat(Envelope.MAX_BYTES + 5))
        val item = b.transport.inbox().last(); assertTrue("the messenger refuses it by its size", item.size > Envelope.MAX_BYTES)
        assertThrows(WireException::class.java) { item.read() }
    }

    /** Google won't give out files it takes for harmful, ever: that one is refused, and doesn't look like a lost connection. */
    @Test fun aFileGoogleWontGiveOutIsRefused() {
        a.send(b); b.joinAll(); drive.refused += drive.items.entries.first { it.value.name.endsWith(".json") }.key
        assertThrows(WireException::class.java) { b.transport.inbox().single().read() }
    }

    /** The answer to an upload got lost, but the file is there: it's sent, not failed, and there is one of it. */
    @Test fun aLostAnswerIsNotAFailure() {
        a.send(b); drive.lostAnswers = 1; val id = a.send(b)
        assertEquals(1, drive.items.values.count { it.name == "$id.json" })
        val chat = ConversationId.direct(a.address, b.address)!!; drive.broken += "x"
        assertTrue(a.account.has(a.state.own.getValue(chat), "$id.json"))
    }

    /** Someone who knows another person's folder can't claim it, and links to doors or to our own folders are refused. */
    @Test fun aFolderStaysItsOwnersWhoeverElseNamesIt() {
        val c = Side("c"); b.peers += c.address; val id = a.send(b); b.joinAll(); b.send(a)
        val chat = ConversationId.direct(b.address, c.address)!!; val folder = a.state.own.values.single()
        b.transport.join(Invitation(c.address, chat, "gdrive:$folder")); b.peers -= c.address
        assertEquals("the owner's messages still come", listOf(id), b.ids())
        for (link in listOf(DriveRef.of(a.address)!!, DriveRef.of(b.address)!!, b.state.own.values.single())) assertThrows(WireException::class.java) { b.transport.join(Invitation(c.address, chat, "gdrive:$link")) }
    }

    /** Files in a folder that is in the bin can't be read by anyone, and Drive takes them without a word. */
    @Test fun aChatFolderInTheBinIsTakenOutBeforeWriting() {
        a.send(b); b.joinAll(); val folder = drive.items.getValue(a.state.own.values.single().id); folder.trashed = true
        drive.clock += 10 * 60; val id = a.send(b); assertFalse(folder.trashed); assertTrue(id in b.ids())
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

    /** Found out only when sending: the messenger prepares again, which makes a new folder and a new invitation. */
    @Test fun aFolderDeletedJustNowIsForgotten() {
        a.send(b); val chat = ConversationId.direct(a.address, b.address)!!; val folder = a.state.own.getValue(chat); drive.items -= folder.id
        assertThrows(TransportException.FolderGone::class.java) { a.transport.deliver(ByteArray(1), UUID.randomUUID(), chat, listOf(b.address)) }
        val id = a.send(b); assertNotEquals(folder, a.state.own.getValue(chat)); assertEquals(2, b.joinAll()); assertEquals(listOf(id), b.ids())
    }

    /** With the door gone too, it's another account or everything was deleted: nothing is forgotten, and the person is told. */
    @Test fun aMissingDoorIsReported() {
        a.send(b); val door = DriveRef.of(a.address)!!.id; val chat = ConversationId.direct(a.address, b.address)!!
        drive.items.getValue(door).trashed = true; a.transport.check(); assertFalse("taken out of the bin", drive.items.getValue(door).trashed)
        drive.items -= door; drive.items -= a.state.own.getValue(chat).id
        assertThrows(TransportException.DoorGone::class.java) { a.transport.check() }
        assertThrows(TransportException.DoorGone::class.java) { a.transport.deliver(ByteArray(1), UUID.randomUUID(), chat, listOf(b.address)) }
        assertTrue(chat in a.state.own); val c = Side("c")
        assertThrows(TransportException.DoorGone::class.java) { a.send(c) }
    }

    @Test fun saysWhoseDoorAndFolderItCameFrom() { a.send(b); assertEquals(a.address, b.transport.inbox().single().from); b.joinAll(); assertEquals(a.address, b.transport.inbox().single().from) }

    @Test fun peopleWhoAreNoLongerContactsAreNotRead() { a.send(b); b.joinAll(); b.peers.clear(); assertEquals(emptyList<UUID>(), b.ids()); b.peers += a.address; assertEquals(1, b.ids().size) }

    @Test fun forgetsWhatTheSenderClearedAway() {
        a.send(b); b.joinAll(); b.transport.inbox().forEach(b.transport::remove); assertEquals(1, b.state.done.keys.count { it.second.toString().let { id -> drive.items.values.any { i -> i.name == "$id.json" } } })
        drive.clock += DriveTransport.KEEP_SECONDS + 10; a.transport.inbox(); b.ids(); assertEquals("only the invitation is left", 1, b.state.done.size)
    }

    /** Only files named the way this app names them, and never invitations. */
    @Test fun tidyingLeavesOtherFilesAlone() {
        a.send(b); val door = DriveRef.of(a.address)!!; a.account.upload(door, "letter.json", ByteArray(3)); drive.clock += DriveTransport.KEEP_SECONDS + 10; a.transport.inbox()
        assertEquals(setOf("letter.json"), drive.items.values.filter { it.data != null && !it.name.endsWith(".invite") }.map { it.name }.toSet())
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
        a.send(b); b.joinAll(); b.state.joined.clear(); b.state.done.clear(); b.restart()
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
    private val refused = mutableListOf<String>()
    private val tokens = object : DriveTokens { override fun token() = if (refused.isEmpty()) "person-token" else "new-token"; override fun refused(token: String) { refused += token } }
    private fun error(reason: String) = """{"error":{"errors":[{"reason":"$reason"}]}}"""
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
            test(DriveHttp(tokens, "app-key", AppId("com.example.app", "AB12"), "http://127.0.0.1:${server.localPort}"), seen)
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

    @Test fun badAnswers() = serve(404 to "", 200 to "x".repeat(50), 500 to "", 500 to "", 500 to "", 200 to "<html>", 302 to "") { d, _ ->
        assertNull(d.download(folder, 10)); assertThrows(IOException::class.java) { d.download(folder, 10) }
        assertEquals(500, assertThrows(DriveHttp.HttpException::class.java) { d.list(folder) }.status)
        assertThrows(IOException::class.java) { d.list(folder) }; assertThrows(IOException::class.java) { d.list(folder) }
    }

    @Test fun aRefusedTokenIsRenewedOnce() {
        serve(401 to "", 200 to """{"id":"made-12345678"}""") { d, seen -> d.createFolder("c-1"); assertEquals(listOf("Bearer person-token", "Bearer new-token"), seen.map { it.headers["authorization"] }) }
        assertEquals(listOf("person-token"), refused)
        serve(401 to "", 401 to "") { d, _ -> assertThrows(TransportException.AccountUnavailable::class.java) { d.createFolder("c-1") } }
    }

    @Test fun slowsDownWhenAsked() {
        serve(403 to error("userRateLimitExceeded"), 429 to "", 200 to """{"id":"made-12345678"}""") { d, seen -> d.createFolder("c-1"); assertEquals(3, seen.size) }
        serve(429 to "", 429 to "", 429 to "") { d, _ -> assertEquals(DriveProblem.Kind.BUSY, assertThrows(DriveProblem::class.java) { d.createFolder("c-1") }.kind) }
    }

    /** It may have been stored all the same, so a second try could make a second file. */
    @Test fun aFailedUploadIsNotSentTwice() = serve(500 to "", 200 to "{}") { d, seen ->
        assertThrows(DriveHttp.HttpException::class.java) { d.upload(folder, "n.json", ByteArray(3)) }; assertEquals(1, seen.size); d.delete(folder)
    }

    @Test fun problemsThePersonCanSolve() {
        for ((reason, kind) in listOf("storageQuotaExceeded" to DriveProblem.Kind.FULL, "domainPolicy" to DriveProblem.Kind.DRIVE_FORBIDDEN, "accessNotConfigured" to DriveProblem.Kind.NOT_SET_UP))
            serve(403 to error(reason)) { d, _ -> assertEquals(kind, assertThrows(DriveProblem::class.java) { d.createFolder("c-1") }.kind) }
        serve(400 to error("invalidSharingRequest"), 204 to "") { d, seen ->
            assertEquals(DriveProblem.Kind.SHARING_FORBIDDEN, assertThrows(DriveProblem::class.java) { d.shareByLink(folder) }.kind); assertTrue("the useless folder is taken away", seen[1].line.startsWith("DELETE"))
        }
        // The first is Google's real answer to a wrong or missing certificate.
        for (reason in listOf("ACCESS_DENIED", "API_KEY_ANDROID_APP_BLOCKED")) serve(403 to """{"error":{"details":[{"reason":"$reason"}],"errors":[{"reason":"forbidden"}]}}""") { d, _ ->
            assertEquals(DriveProblem.Kind.NOT_SET_UP, assertThrows(DriveProblem::class.java) { d.list(folder) }.kind)
        }
        for (e in DriveProblem.Kind.entries) assertTrue(AppModel.describeDrive(DriveProblem(e)).length > 20)
    }

    @Test fun readsTheAccountAndFolders() = serve(200 to """{"user":{"permissionId":"123","emailAddress":"a@example.com"}}""", 200 to """{"ownedByMe":true,"trashed":true}""", 200 to """{"ownedByMe":false,"trashed":false}""", 404 to "") { d, _ ->
        assertEquals(DriveAccount("123", "a@example.com"), d.account())
        assertEquals(listOf(FolderStatus.TRASHED, FolderStatus.MISSING, FolderStatus.MISSING), List(3) { d.status(folder) })
    }
}
