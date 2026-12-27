package com.meltemiapps.epistoli.drive

import com.meltemiapps.epistoli.Brand
import com.meltemiapps.epistoli.core.*
import com.meltemiapps.epistoli.messaging.TransportException
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URI
import java.net.URLEncoder
import java.time.Instant
import java.time.format.DateTimeParseException
import java.time.temporal.ChronoUnit
import java.util.UUID

/** Access tokens for the signed-in person's own Drive (drive.file scope only). Calls may block. */
interface DriveTokens {
    /** Throws [TransportException.AccountUnavailable] when the person has to connect again. */
    fun token(): String
    /** Google refused [token]: don't hand it out again. */
    fun refused(token: String)
}

/** Our package name and signing certificate (SHA-1, hex). Google wants both, because the key is limited to this app. */
data class AppId(val name: String, val certificate: String)

/** Something about the person's Google account or Drive that they can put right, or have to know. */
class DriveProblem(val kind: Kind) : IOException(kind.name) {
    enum class Kind { FULL, SHARING_FORBIDDEN, DRIVE_FORBIDDEN, BUSY, NOT_SET_UP, NO_GOOGLE_SERVICES, NOT_ALLOWED }
}

/**
 * Google Drive's web interface, version 3, with Android's own HTTPS. A person's token is only ever used on
 * their own files. Other people's folders are read with [apiKey], the app's own key, and nobody's account.
 */
class DriveHttp(private val tokens: DriveTokens, private val apiKey: String, private val app: AppId, private val base: String = GOOGLE) : DriveFiles {
    class HttpException(val status: Int, val reason: String? = null) : IOException("Drive answered $status${reason?.let { " ($it)" }.orEmpty()}")

    /** Not what was asked for, or far too much of it. */
    class BadAnswerException(message: String, cause: Throwable? = null) : IOException(message, cause)

    override fun account(): DriveAccount {
        val user = json(request("GET", "/drive/v3/about?fields=" + encode("user(permissionId,emailAddress)"), own = true))["user"] as? JsonObject ?: throw IOException("Drive's answer has no user")
        return expected { DriveAccount(user.string("permissionId"), user.optionalPrimitive("emailAddress")) }
    }

    override fun createFolder(name: String): DriveRef =
        ref(json(request("POST", "/drive/v3/files?fields=$REF", own = true, type = JSON, body = Wire.write("name" to str(name), "mimeType" to str(FOLDER)))))

    override fun shareByLink(folder: DriveRef): DriveRef {
        try {
            request("POST", "/drive/v3/files/${folder.id}/permissions?fields=id", own = true, type = JSON,
                body = Wire.write("type" to str("anyone"), "role" to str("reader"), "allowFileDiscovery" to JsonPrimitive(false)))
        } catch (e: HttpException) {
            // Work, school and children's accounts may not share by link. The folder is no use then.
            if (e.status != 400 && e.status != 403) throw e
            try { delete(folder) } catch (_: IOException) { }
            throw DriveProblem(DriveProblem.Kind.SHARING_FORBIDDEN)
        }
        // The link may have gained a resource key.
        return ref(json(request("GET", "/drive/v3/files/${folder.id}?fields=$REF", own = true)))
    }

    override fun status(folder: DriveRef): FolderStatus {
        val o = try { json(request("GET", "/drive/v3/files/${folder.id}?fields=ownedByMe,trashed", own = true)) } catch (e: HttpException) { if (e.status == 404) return FolderStatus.MISSING else throw e }
        fun yes(name: String) = (o[name] as? JsonPrimitive)?.content == "true"
        return if (!yes("ownedByMe")) FolderStatus.MISSING else if (yes("trashed")) FolderStatus.TRASHED else FolderStatus.OWN
    }

    override fun untrash(folder: DriveRef) { request("PATCH", "/drive/v3/files/${folder.id}?fields=id", own = true, type = JSON, body = Wire.write("trashed" to JsonPrimitive(false))) }

    override fun upload(folder: DriveRef, name: String, data: ByteArray) {
        val boundary = UUID.randomUUID().toString()
        val head = "--$boundary\r\nContent-Type: $JSON\r\n\r\n" + String(Wire.write("name" to str(name), "mimeType" to str(BYTES), "parents" to JsonArray(listOf(str(folder.id))))) +
            "\r\n--$boundary\r\nContent-Type: $BYTES\r\n\r\n"
        request("POST", "/upload/drive/v3/files?uploadType=multipart&fields=id", own = true, type = "multipart/related; boundary=$boundary",
            body = head.toByteArray() + data + "\r\n--$boundary--\r\n".toByteArray())
    }

    override fun list(folder: DriveRef) = list("'${folder.id}' in parents and trashed = false", folder)

    override fun has(folder: DriveRef, name: String) = list("'${folder.id}' in parents and name = '$name' and trashed = false", null).isNotEmpty()

    /** Everything this app put in the person's own Drive before [before]. With drive.file, Google shows us nothing else. */
    override fun ownBefore(before: Double) = list("'me' in owners and mimeType = '$BYTES' and trashed = false and createdTime < '${Instant.ofEpochSecond(before.toLong()).truncatedTo(ChronoUnit.SECONDS).toString().removeSuffix("Z")}'", null)

    /** [folder] is someone else's, read without an account; null: our own files. */
    private fun list(what: String, folder: DriveRef?): List<DriveFile> {
        val files = mutableListOf<DriveFile>(); var page: String? = null
        repeat(MAX_PAGES) {
            val query = "q=" + encode(what) + "&pageSize=$PAGE&orderBy=createdTime%20desc&fields=" + encode("nextPageToken,files($REF,name,size,createdTime)") +
                page?.let { "&pageToken=" + encode(it) }.orEmpty()
            val o = json(request("GET", "/drive/v3/files?$query", folder == null, folder))
            for (e in o["files"] as? JsonArray ?: throw IOException("Drive's answer has no files")) {
                val f = e as? JsonObject ?: continue
                try { if (f.string("name").length <= MAX_NAME) files += DriveFile(DriveRef.of(f.string("id") + f.optionalPrimitive("resourceKey")?.let { "/$it" }.orEmpty()) ?: continue, f.string("name"), f.optionalPrimitive("size")?.toLongOrNull() ?: 0, Instant.parse(f.string("createdTime")).toEpochMilli() / 1000.0) }
                catch (_: WireException) { } catch (_: DateTimeParseException) { }
            }
            page = expected { o.optionalPrimitive("nextPageToken") } ?: return files
        }
        return files
    }

    override fun download(file: DriveRef, limit: Long): ByteArray? =
        try { request("GET", "/drive/v3/files/${file.id}?alt=media", own = false, ref = file, limit = limit) } catch (e: HttpException) { if (e.status == 404) null else throw e }

    override fun delete(file: DriveRef) { try { request("DELETE", "/drive/v3/files/${file.id}", own = true) } catch (e: HttpException) { if (e.status != 404) throw e } }

    private fun <T> expected(body: () -> T): T = try { body() } catch (e: WireException) { throw BadAnswerException("unexpected answer from Drive", e) }
    private fun ref(o: JsonObject) = expected { DriveRef.of(o.string("id") + o.optionalPrimitive("resourceKey")?.let { "/$it" }.orEmpty()) } ?: throw IOException("unexpected file id")
    private fun json(data: ByteArray): JsonObject = expected { Wire.read(data) { it } }
    private fun encode(s: String) = URLEncoder.encode(s, "UTF-8")

    /** Tries again when that is safe: Google refused the token (once), or asked us to slow down. */
    private fun request(method: String, path: String, own: Boolean, ref: DriveRef? = null, type: String? = null, body: ByteArray? = null, limit: Long = MAX_ANSWER): ByteArray {
        var renewed = false; var waits = 0
        while (true) {
            val token = if (own) tokens.token() else null
            try { return once(method, path, token, ref, type, body, limit) } catch (e: HttpException) {
                val slowDown = e.status == 429 || e.reason in SLOW_DOWN
                when {
                    token != null && e.status == 401 -> { tokens.refused(token); if (renewed) throw TransportException.AccountUnavailable(); renewed = true }
                    // 5xx: a file may have been stored all the same, so only reading is tried again.
                    (slowDown || e.status >= 500 && method == "GET") && waits < PAUSES.size -> Thread.sleep(PAUSES[waits++])
                    slowDown -> throw DriveProblem(DriveProblem.Kind.BUSY)
                    e.reason == "storageQuotaExceeded" -> throw DriveProblem(DriveProblem.Kind.FULL)
                    e.reason == "domainPolicy" -> throw DriveProblem(DriveProblem.Kind.DRIVE_FORBIDDEN)
                    // The key or the project isn't set up for this app: nothing the person can do.
                    e.reason in NOT_SET_UP || !own && e.reason == KEY_REFUSED -> throw DriveProblem(DriveProblem.Kind.NOT_SET_UP)
                    e.reason == "insufficientPermissions" -> throw TransportException.AccountUnavailable()
                    else -> throw e
                }
            }
        }
    }

    private fun once(method: String, path: String, token: String?, ref: DriveRef?, type: String?, body: ByteArray?, limit: Long): ByteArray {
        val c = URI(base + path).toURL().openConnection() as HttpURLConnection
        var finished = false
        try {
            // Android's HttpURLConnection takes PATCH.
            c.requestMethod = method; c.connectTimeout = 10_000; c.readTimeout = 60_000; c.instanceFollowRedirects = false; c.useCaches = false
            c.setRequestProperty("User-Agent", Brand.ASCII_NAME)
            if (token != null) c.setRequestProperty("Authorization", "Bearer $token") else {
                c.setRequestProperty("X-Goog-Api-Key", apiKey); c.setRequestProperty("X-Android-Package", app.name); c.setRequestProperty("X-Android-Cert", app.certificate)
            }
            ref?.key?.let { c.setRequestProperty("X-Goog-Drive-Resource-Keys", "${ref.id}/$it") }
            if (body != null) { c.doOutput = true; c.setRequestProperty("Content-Type", type); c.setFixedLengthStreamingMode(body.size); c.outputStream.use { it.write(body) } }
            val status = c.responseCode
            if (status !in 200..299) throw HttpException(status, c.errorStream?.use { reason(read(it, 64 * 1024)) })
            if (c.contentLengthLong > limit) throw BadAnswerException("too large")
            return c.inputStream.use { read(it, limit) }.also { finished = true }
        } finally { if (!finished) c.disconnect() }   // otherwise the connection is kept for the next call
    }

    private fun read(input: InputStream, limit: Long): ByteArray {
        val out = ByteArrayOutputStream(); val buffer = ByteArray(64 * 1024)
        while (true) { val n = input.read(buffer); if (n < 0) break; out.write(buffer, 0, n); if (out.size() > limit) throw BadAnswerException("too large") }
        return out.toByteArray()
    }

    /** `{"error": {"errors": [{"reason": …}], "details": [{"reason": …}]}}` */
    private fun reason(data: ByteArray): String? = try {
        Wire.read(data) { o ->
            val error = o["error"] as? JsonObject
            listOf("details", "errors").firstNotNullOfOrNull { k -> (error?.get(k) as? JsonArray)?.firstNotNullOfOrNull { (it as? JsonObject)?.optionalPrimitive("reason") } }
        }
    } catch (_: WireException) { null }

    companion object {
        const val GOOGLE = "https://www.googleapis.com"
        private const val REF = "id,resourceKey"; private const val JSON = "application/json; charset=UTF-8"; private const val BYTES = "application/octet-stream"
        private const val FOLDER = "application/vnd.google-apps.folder"
        private const val MAX_ANSWER = 8L * 1024 * 1024; private const val MAX_PAGES = 10; private const val PAGE = 1000
        /** Ours are shorter; nobody else's matter. */
        private const val MAX_NAME = 60
        /** The most files one look at a folder can return. */
        const val MAX_LISTED = MAX_PAGES * PAGE
        private val PAUSES = longArrayOf(700, 2500)
        private val SLOW_DOWN = setOf("rateLimitExceeded", "userRateLimitExceeded", "sharingRateLimitExceeded", "RATE_LIMIT_EXCEEDED")
        /** What Google says to a copy of the app whose certificate isn't on the key's list (seen on 27 December 2026). */
        private const val KEY_REFUSED = "ACCESS_DENIED"
        private val NOT_SET_UP = setOf("accessNotConfigured", "SERVICE_DISABLED", "API_KEY_INVALID", "API_KEY_ANDROID_APP_BLOCKED", "API_KEY_SERVICE_BLOCKED", "keyInvalid", "dailyLimitExceeded")
    }
}
