package com.meltemiapps.epistoli

import com.meltemiapps.epistoli.core.*
import com.meltemiapps.epistoli.drive.*
import kotlinx.serialization.json.*
import java.io.*
import java.net.*
import java.time.Instant
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import kotlin.concurrent.thread

/**
 * A pretend Google Drive on this device, answering the same web requests as the real one. It enforces what the design
 * relies on: a token reaches only its own account's files, others are read with the app's key, package and certificate,
 * and only when shared by link; a folder with a resource key needs that too. Files are kept in [folder], not in memory.
 */
class FakeDriveServer(private val folder: File, private val app: AppId) : Closeable {
    class Item(val id: String, val owner: String, val name: String, val parent: String?, val size: Long, val created: Double) {
        @Volatile var shared = false; @Volatile var key: String? = null; @Volatile var trashed = false
        val isFolder get() = size < 0
    }
    /** What was asked, for tests: method, path, and whether it was with a token or with the key. */
    class Request(val method: String, val path: String, val account: String?)

    val items = ConcurrentHashMap<String, Item>()
    val requests = java.util.Collections.synchronizedList(mutableListOf<Request>())
    private val tokens = ConcurrentHashMap<String, String>()
    /** Accounts that let the app use their Drive. Taking one out is what "Remove access" does at Google. */
    val granted: MutableSet<String> = ConcurrentHashMap.newKeySet()
    val full: MutableSet<String> = ConcurrentHashMap.newKeySet()
    val noSharing: MutableSet<String> = ConcurrentHashMap.newKeySet()
    /** The next requests that change something are answered 403 "slow down". */
    @Volatile var slowDowns = 0
    @Volatile var offline = false
    /** Files Google won't give out (403), by ID. */
    val refused: MutableSet<String> = ConcurrentHashMap.newKeySet()
    /** The next uploads are stored, but the connection breaks before the answer. */
    @Volatile var lostAnswers = 0
    @Volatile var created: Double? = null
    @Volatile var pageLimit = 1000
    /** Added to the clock, to make things old. */
    @Volatile var ahead = 0.0

    private val socket = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
    private val open: MutableSet<Socket> = ConcurrentHashMap.newKeySet()
    private val workers = Executors.newCachedThreadPool { Thread(it, "fake-drive").apply { isDaemon = true } }
    val base = "http://127.0.0.1:${socket.localPort}"
    val apiKey = "test-key"

    init {
        folder.mkdirs()
        thread(isDaemon = true, name = "fake-drive") {
            while (true) { val s = try { socket.accept() } catch (_: IOException) { break }; open += s; workers.execute { try { serve(s) } catch (_: IOException) { } finally { open -= s; s.close() } } }
        }
    }

    fun token(account: String): String { granted += account; return "token-${UUID.randomUUID()}".also { tokens[it] = account } }
    fun expireTokens() = tokens.clear()
    /** Drive as [account] sees it, through the app's own web client. */
    fun drive(account: String): DriveFiles = object : DriveTokens { val t = token(account); override fun token() = t; override fun refused(token: String) {} }.let { DriveHttp(it, apiKey, app, base) }
    fun of(account: String) = items.values.filter { it.owner == account }
    fun data(item: Item) = File(folder, item.id).readBytes()
    /** Every stored byte, for the tests that look for what mustn't be readable. */
    fun files() = items.values.filter { !it.isFolder }
    fun deleteForGood(item: Item) { items.values.filter { it.parent == item.id }.forEach(::deleteForGood); items -= item.id; File(folder, item.id).delete() }

    override fun close() { socket.close(); open.forEach { it.close() }; workers.shutdownNow() }

    private class Problem(val status: Int, val reason: String) : Exception(reason)
    private class Answer(val status: Int, val length: Long, val body: InputStream)
    private fun json(o: JsonObject, status: Int = 200) = o.toString().toByteArray().let { Answer(status, it.size.toLong(), it.inputStream()) }

    private fun serve(s: Socket) {
        val input = s.getInputStream().buffered(); val output = s.getOutputStream().buffered()
        fun line(): String? { val b = StringBuilder(); while (true) { val c = input.read(); if (c < 0) return null; if (c == 10) break; if (c != 13) b.append(c.toChar()) }; return b.toString() }
        while (true) {
            val first = line() ?: return
            val headers = generateSequence { line()?.ifEmpty { null } }.associate { it.substringBefore(':').lowercase() to it.substringAfter(':').trim() }
            val body = ByteArray(headers["content-length"]?.toInt() ?: 0); DataInputStream(input).readFully(body)
            if (offline) return
            val (method, target) = first.split(' ')
            val answer = try { answer(method, target, headers, body) } catch (p: Problem) {
                json(buildJsonObject { putJsonObject("error") { put("code", p.status); putJsonArray("errors") { addJsonObject { put("reason", p.reason) } } } }, p.status)
            }
            if (lostAnswers > 0 && target.startsWith("/upload")) { lostAnswers--; answer.body.close(); return }
            output.write("HTTP/1.1 ${answer.status} X\r\nContent-Type: application/json\r\nContent-Length: ${answer.length}\r\n\r\n".toByteArray())
            answer.body.use { it.copyTo(output) }; output.flush()
        }
    }

    private fun answer(method: String, target: String, headers: Map<String, String>, body: ByteArray): Answer {
        val path = target.substringBefore('?')
        val query = target.substringAfter('?', "").split('&').filter { it.isNotEmpty() }.associate { it.substringBefore('=') to URLDecoder.decode(it.substringAfter('='), "UTF-8") }
        val authorization = headers["authorization"]
        val account = if (authorization != null) {
            if (headers.keys.any { it.startsWith("x-goog-api") }) throw Problem(400, "tokenAndKey")
            tokens[authorization.removePrefix("Bearer ")]?.takeIf { it in granted } ?: throw Problem(401, "authError")
        } else {
            if (headers["x-goog-api-key"] != apiKey) throw Problem(403, "keyInvalid")
            if (headers["x-android-package"] != app.name || headers["x-android-cert"] != app.certificate) throw Problem(403, "API_KEY_ANDROID_APP_BLOCKED")
            if (method != "GET") throw Problem(401, "required")
            null
        }
        requests += Request(method, path, account)
        if (method != "GET" && slowDowns > 0) { slowDowns--; throw Problem(403, "userRateLimitExceeded") }
        val keys = headers["x-goog-drive-resource-keys"].orEmpty().split(',').associate { it.substringBefore('/') to it.substringAfter('/', "") }
        val parts = path.removePrefix("/upload").removePrefix("/drive/v3/").split('/')

        /** As Google does it: whatever the caller may not see doesn't exist. */
        fun find(id: String): Item {
            val item = items[id] ?: throw Problem(404, "notFound")
            if (account != null) return item.takeIf { it.owner == account } ?: throw Problem(404, "notFound")
            val shared = generateSequence(item) { i -> i.parent?.let { items[it] } }.firstOrNull { it.shared } ?: throw Problem(404, "notFound")
            if (shared.trashed || shared === item && item.key != null && keys[item.id] != item.key) throw Problem(404, "notFound")
            return item
        }
        fun describe(i: Item) = buildJsonObject {
            put("id", i.id); i.key?.let { put("resourceKey", it) }; put("name", i.name); if (!i.isFolder) put("size", i.size.toString())
            put("createdTime", Instant.ofEpochMilli((i.created * 1000).toLong()).toString()); put("ownedByMe", i.owner == account); put("trashed", i.trashed)
        }
        return when {
            parts == listOf("about") -> json(buildJsonObject { putJsonObject("user") { put("permissionId", sha256Hex(account!!.toByteArray()).take(20)); put("emailAddress", account) } })
            method == "GET" && parts == listOf("files") -> {
                val q = query.getValue("q"); if ("trashed = false" !in q) throw Problem(400, "invalid")
                val found = Regex("'([^']+)' in parents(?: and name = '([^']+)')? and trashed = false").matchEntire(q)?.let { m -> val f = find(m.groupValues[1]); if (!f.isFolder) throw Problem(404, "notFound"); items.values.filter { it.parent == f.id && (m.groupValues[2].isEmpty() || it.name == m.groupValues[2]) } }
                    ?: Regex("'me' in owners .*createdTime < '([^']+)'").matchEntire(q)?.let { m -> val t = Instant.parse(m.groupValues[1] + "Z").epochSecond; of(account!!).filter { !it.isFolder && it.created < t } } ?: throw Problem(400, "invalid")
                val sorted = found.filter { !it.trashed }.sortedWith(compareByDescending<Item> { it.created }.thenBy { it.id })
                val at = query["pageToken"]?.toInt() ?: 0; val size = minOf(query.getValue("pageSize").toInt(), pageLimit)
                json(buildJsonObject { if (at + size < sorted.size) put("nextPageToken", "${at + size}"); put("files", JsonArray(sorted.drop(at).take(size).map(::describe))) })
            }
            method == "GET" && query["alt"] == "media" -> find(parts[1]).let { if (it.id in refused) throw Problem(403, "cannotDownloadAbusiveFile"); Answer(200, it.size, File(folder, it.id).inputStream()) }
            method == "GET" -> json(describe(find(parts[1])))
            method == "POST" && parts.size == 3 && parts[2] == "permissions" -> {
                if (account in noSharing) throw Problem(400, "invalidSharingRequest")
                val o = Json.parseToJsonElement(String(body)).jsonObject
                if (o["type"]?.jsonPrimitive?.content != "anyone" || o["role"]?.jsonPrimitive?.content != "reader" || o["allowFileDiscovery"]?.jsonPrimitive?.content != "false") throw Problem(400, "invalid")
                find(parts[1]).run { shared = true; key = "key-" + id.takeLast(6) }
                json(buildJsonObject { put("id", "anyoneWithLink") })
            }
            method == "POST" -> {
                if (account in full) throw Problem(403, "storageQuotaExceeded")
                val upload = path.startsWith("/upload"); val gap = "\r\n\r\n".toByteArray()
                fun after(from: Int): Int { var i = from; while (!gap.indices.all { body[i + it] == gap[it] }) i++; return i + 4 }
                val metaAt = if (upload) after(0) else 0; val dataAt = if (upload) after(metaAt) else 0
                val o = Json.parseToJsonElement(if (upload) String(body, metaAt, dataAt - metaAt).substringBefore("\r\n--") else String(body)).jsonObject
                val parent = (o["parents"] as? JsonArray)?.single()?.jsonPrimitive?.content?.also { find(it) }
                val end = body.size - (if (upload) headers.getValue("content-type").substringAfter("boundary=").length + 8 else 0)
                val item = Item("f" + UUID.randomUUID().toString().replace("-", ""), account!!, o.getValue("name").jsonPrimitive.content, parent, if (upload) (end - dataAt).toLong() else -1, created ?: (nowSeconds() + ahead))
                if (upload) File(folder, item.id).outputStream().use { it.write(body, dataAt, end - dataAt) }
                items[item.id] = item; json(describe(item))
            }
            method == "PATCH" -> find(parts[1]).let { it.trashed = Json.parseToJsonElement(String(body)).jsonObject.getValue("trashed").jsonPrimitive.boolean; json(describe(it)) }
            method == "DELETE" -> { deleteForGood(find(parts[1])); Answer(204, 0, ByteArray(0).inputStream()) }
            else -> throw Problem(400, "invalid")
        }
    }
}
