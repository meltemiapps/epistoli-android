package com.meltemiapps.epistoli.drive

import com.meltemiapps.epistoli.Brand
import com.meltemiapps.epistoli.core.*
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.net.URLEncoder
import java.time.Instant
import java.time.format.DateTimeParseException
import java.util.UUID

/**
 * Google Drive's web interface, version 3, with Android's own HTTPS and no Google library.
 * [token] gives an access token for the signed-in person (drive.file scope only). [apiKey] is the app's
 * own key, for reading folders shared by link. A person's token is never used on someone else's folder.
 */
class DriveHttp(private val token: () -> String, private val apiKey: String, private val base: String = "https://www.googleapis.com",
    /** Our package name and signing certificate (SHA-1, hex). Google wants both when the key is limited to this app. */
    private val app: Pair<String, String>? = null) : DriveFiles {
    class HttpException(val status: Int) : IOException("Drive answered $status")

    override fun createFolder(name: String): DriveRef =
        ref(json(request("POST", "/drive/v3/files?fields=$REF", own = true, type = JSON, body = Wire.write("name" to str(name), "mimeType" to str(FOLDER)))))

    override fun shareByLink(folder: DriveRef): DriveRef {
        request("POST", "/drive/v3/files/${folder.id}/permissions?fields=id", own = true, type = JSON,
            body = Wire.write("type" to str("anyone"), "role" to str("reader"), "allowFileDiscovery" to JsonPrimitive(false)))
        // The link may have gained a resource key.
        return ref(json(request("GET", "/drive/v3/files/${folder.id}?fields=$REF", own = true)))
    }

    override fun upload(folder: DriveRef, name: String, data: ByteArray) {
        val boundary = UUID.randomUUID().toString()
        val head = "--$boundary\r\nContent-Type: $JSON\r\n\r\n" + String(Wire.write("name" to str(name), "mimeType" to str(BYTES), "parents" to JsonArray(listOf(str(folder.id))))) +
            "\r\n--$boundary\r\nContent-Type: $BYTES\r\n\r\n"
        request("POST", "/upload/drive/v3/files?uploadType=multipart&fields=id", own = true, type = "multipart/related; boundary=$boundary",
            body = head.toByteArray() + data + "\r\n--$boundary--\r\n".toByteArray())
    }

    override fun listOwn(folder: DriveRef) = list(folder, own = true)
    override fun list(folder: DriveRef) = list(folder, own = false)

    private fun list(folder: DriveRef, own: Boolean): List<DriveFile> {
        val files = mutableListOf<DriveFile>(); var page: String? = null
        repeat(MAX_PAGES) {
            val query = "q=" + encode("'${folder.id}' in parents and trashed = false") + "&pageSize=1000&orderBy=createdTime%20desc&fields=" + encode("nextPageToken,files($REF,name,size,createdTime)") +
                page?.let { "&pageToken=" + encode(it) }.orEmpty()
            val o = json(request("GET", "/drive/v3/files?$query", own, folder))
            for (e in o["files"] as? JsonArray ?: throw IOException("Drive's answer has no files")) {
                val f = e as? JsonObject ?: continue
                try { files += DriveFile(ref(f), f.string("name"), f.optionalPrimitive("size")?.toLongOrNull() ?: 0, Instant.parse(f.string("createdTime")).toEpochMilli() / 1000.0) }
                catch (_: WireException) { } catch (_: DateTimeParseException) { }
            }
            page = o.optionalPrimitive("nextPageToken") ?: return files
        }
        return files
    }

    override fun download(file: DriveRef, limit: Long): ByteArray? =
        try { request("GET", "/drive/v3/files/${file.id}?alt=media", own = false, ref = file, limit = limit) } catch (e: HttpException) { if (e.status == 404) null else throw e }

    override fun delete(file: DriveRef) { try { request("DELETE", "/drive/v3/files/${file.id}", own = true) } catch (e: HttpException) { if (e.status != 404) throw e } }

    private fun ref(o: JsonObject) = DriveRef.of(o.string("id") + o.optionalPrimitive("resourceKey")?.let { "/$it" }.orEmpty()) ?: throw IOException("unexpected file id")
    private fun json(data: ByteArray): JsonObject = try { Wire.read(data) { it } } catch (e: WireException) { throw IOException("unexpected answer from Drive", e) }
    private fun encode(s: String) = URLEncoder.encode(s, "UTF-8")

    private fun request(method: String, path: String, own: Boolean, ref: DriveRef? = null, type: String? = null, body: ByteArray? = null, limit: Long = MAX_ANSWER): ByteArray {
        val c = URI(base + path).toURL().openConnection() as HttpURLConnection
        try {
            c.requestMethod = method; c.connectTimeout = 15_000; c.readTimeout = 60_000; c.instanceFollowRedirects = false; c.useCaches = false
            c.setRequestProperty("User-Agent", Brand.ASCII_NAME)
            if (own) c.setRequestProperty("Authorization", "Bearer ${token()}") else {
                c.setRequestProperty("X-Goog-Api-Key", apiKey)
                app?.let { (name, certificate) -> c.setRequestProperty("X-Android-Package", name); c.setRequestProperty("X-Android-Cert", certificate) }
            }
            ref?.key?.let { c.setRequestProperty("X-Goog-Drive-Resource-Keys", "${ref.id}/$it") }
            if (body != null) { c.doOutput = true; c.setRequestProperty("Content-Type", type); c.setFixedLengthStreamingMode(body.size); c.outputStream.use { it.write(body) } }
            val status = c.responseCode
            if (status !in 200..299) throw HttpException(status)
            if (c.contentLengthLong > limit) throw IOException("too large")
            return c.inputStream.use { input ->
                val out = ByteArrayOutputStream(); val buffer = ByteArray(64 * 1024)
                while (true) { val n = input.read(buffer); if (n < 0) break; out.write(buffer, 0, n); if (out.size() > limit) throw IOException("too large") }
                out.toByteArray()
            }
        } finally { c.disconnect() }
    }

    companion object {
        private const val REF = "id,resourceKey"; private const val JSON = "application/json; charset=UTF-8"; private const val BYTES = "application/octet-stream"
        private const val FOLDER = "application/vnd.google-apps.folder"
        private const val MAX_ANSWER = 8L * 1024 * 1024; private const val MAX_PAGES = 10
    }
}
