package com.meltemiapps.epistoli.core

import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.longOrNull
import java.util.Base64
import java.util.Locale
import java.util.UUID

// The wire format, version 1 (docs/WIRE_FORMAT.md): the same JSON as the iPhone app writes and reads.
// Keys are sorted, dates are seconds since 1970, data is Base64 and UUIDs are upper case.

enum class ConversationKind { DIRECT, GROUP }

const val MAX_GROUP_MEMBERS = 32
const val MAX_ATTACHMENT_BYTES = 25 * 1024 * 1024

/** `d:` + both addresses, sorted, joined by a space; or `g:` + a random UUID. */
@JvmInline
value class ConversationId private constructor(val raw: String) {
    val kind: ConversationKind get() = if (raw.startsWith("g:")) ConversationKind.GROUP else ConversationKind.DIRECT
    /** The two addresses of a direct chat; empty for a group. */
    val directMembers: List<TransportAddress>
        get() = if (kind == ConversationKind.GROUP) emptyList() else raw.drop(2).split(' ').mapNotNull { TransportAddress.of(it) }
    override fun toString() = raw

    companion object {
        fun of(raw: String): ConversationId? {
            if (raw.toByteArray().size > 2 * ContactCode.MAX_ADDRESS_BYTES + 3) return null
            when {
                raw.startsWith("g:") -> if (parseUuid(raw.drop(2)) == null) return null
                raw.startsWith("d:") -> {
                    val parts = raw.drop(2).split(' ')
                    if (parts.size != 2 || parts[0] >= parts[1] || parts.any { TransportAddress.of(it) == null }) return null
                }
                else -> return null
            }
            return ConversationId(raw)
        }
        fun direct(a: TransportAddress, b: TransportAddress): ConversationId? {
            if (a == b) return null
            val (low, high) = if (a < b) a to b else b to a
            return of("d:$low $high")
        }
        fun newGroup() = ConversationId("g:" + UUID.randomUUID())
    }
}

private val uuidPattern = Regex("[0-9A-Fa-f]{8}-[0-9A-Fa-f]{4}-[0-9A-Fa-f]{4}-[0-9A-Fa-f]{4}-[0-9A-Fa-f]{12}")
/** Strict: `UUID.fromString` alone also accepts short groups. */
fun parseUuid(s: String): UUID? = if (uuidPattern.matches(s)) UUID.fromString(s) else null
/** As Swift's `uuidString`: also what ordering ties are broken by. */
val UUID.upper: String get() = toString().uppercase(Locale.ROOT)

object Lamport {
    /** Counters above this are refused on receipt, on iPhone too: nobody writes 2^62 messages, and a
     *  value near the top of the range would overflow the next one. */
    const val MAX = 1L shl 62
    /** Nor may one message jump this far ahead of the chat. A fixed maximum alone isn't enough: after a
     *  message with the highest accepted counter, every reply would be refused, and the chat be dead. */
    const val MAX_JUMP = 1L shl 32
    fun accepts(local: Long, received: Long) = received in 0..MAX && received - local <= MAX_JUMP
    fun next(local: Long) = local + 1
    fun merge(local: Long, received: Long) = maxOf(local, received)
}

enum class AttachmentSource(val wire: String, val label: String) {
    PHOTOS("photos", "Photos"), FILES("files", "Files"), ICLOUD_DRIVE("iCloudDrive", "iCloud Drive");
    companion object { fun of(wire: String) = entries.firstOrNull { it.wire == wire } }
}

data class AttachmentInfo(
    val blob: UUID, val name: String, val mime: String,
    /** Before encryption. */
    val size: Long,
    val source: AttachmentSource,
    /** SHA-256 of the blob as stored on the transport, lower-case hex. */
    val blobSha256: String,
) {
    /** "2.4 MB · from Photos" */
    val detail: String get() = formatBytes(size) + " · from " + source.label
}

/** As Apple's `ByteCountFormatter` with the file style: decimal units, no decimals below 1 MB. */
fun formatBytes(n: Long): String = when {
    n == 0L -> "Zero KB"
    n == 1L -> "1 byte"
    n < 1000 -> "$n bytes"
    n < 999_500 -> "${Math.round(n / 1000.0)} KB"
    else -> String.format(Locale.UK, "%.1f", n / 1_000_000.0).removeSuffix(".0") + " MB"
}

sealed interface MessageContent {
    data class Text(val text: String) : MessageContent
    data class Attachment(val info: AttachmentInfo) : MessageContent
    /** Someone turned PGP on or off for the chat. */
    data class PgpSetting(val on: Boolean) : MessageContent
}

data class GroupMember(val address: TransportAddress, val name: String, val publicKey: ByteArray) {
    override fun equals(other: Any?) = other is GroupMember && address == other.address && name == other.name && publicKey.contentEquals(other.publicKey)
    override fun hashCode() = address.hashCode()
}

data class GroupInfo(val title: String, val members: List<GroupMember>)

/** The signed (and, with PGP on, encrypted) inside of an envelope. */
data class Payload(
    val id: UUID, val from: TransportAddress, val conversation: ConversationId, val group: GroupInfo?,
    val lamport: Long, val sentAt: Double, val content: MessageContent, val v: Int = VERSION,
) {
    fun encoded(): ByteArray = Wire.write(
        "v" to num(v), "id" to str(id.upper), "from" to str(from.raw), "conversation" to str(conversation.raw),
        "group" to group?.let { g ->
            Wire.obj("title" to str(g.title), "members" to JsonArray(g.members.map {
                Wire.obj("address" to str(it.address.raw), "name" to str(it.name), "publicKey" to b64(it.publicKey))
            }))
        },
        "lamport" to num(lamport), "sentAt" to num(sentAt), "content" to Wire.content(content),
    )

    companion object {
        const val VERSION = 1
        fun decode(data: ByteArray): Payload = Wire.read(data) { o ->
            Payload(
                v = o.int("v"), id = o.uuid("id"), from = o.address("from"),
                conversation = ConversationId.of(o.string("conversation")) ?: throw WireException("conversation"),
                group = o.optional("group")?.let { g ->
                    val members = g["members"] as? JsonArray ?: throw WireException("members")
                    GroupInfo(g.string("title"), members.map { m ->
                        val mo = m as? JsonObject ?: throw WireException("member")
                        GroupMember(mo.address("address"), mo.string("name"), mo.data("publicKey"))
                    })
                },
                lamport = o.long("lamport").also { if (it < 0 || it > Lamport.MAX) throw WireException("lamport out of range") },
                // Up to the year 9999. The sender's clock may be wrong, but it must be a date.
                sentAt = o.double("sentAt").also { if (!it.isFinite() || it < 0 || it > 253_402_300_799.0) throw WireException("sentAt") },
                content = Wire.content(o.optional("content") ?: throw WireException("content")),
            )
        }
    }
}

/** What the transport stores: one file per message. */
class Envelope(val id: UUID, val from: TransportAddress, val mode: Mode, val body: ByteArray, val signature: ByteArray? = null, val v: Int = VERSION) {
    enum class Mode(val wire: String) {
        /** `body` is an OpenPGP message: encrypted to every member and signed by the sender. */
        PGP("pgp"),
        /** PGP off: `body` is the payload in the clear, `signature` a detached signature over it. */
        SIGNED("signed"),
    }

    fun encoded(): ByteArray = Wire.write(
        "v" to num(v), "id" to str(id.upper), "from" to str(from.raw), "mode" to str(mode.wire), "body" to b64(body),
        "signature" to signature?.let { b64(it) },
    )

    companion object {
        const val VERSION = 1
        const val MAX_BYTES = 1024 * 1024
        fun decode(data: ByteArray): Envelope {
            if (data.size > MAX_BYTES) throw WireException("too large")
            return Wire.read(data) { o ->
                val v = o.int("v")
                if (v != VERSION) throw WireException("unsupported version $v")
                val mode = Mode.entries.firstOrNull { it.wire == o.string("mode") } ?: throw WireException("mode")
                val signature = o.optionalPrimitive("signature")?.let { decodeBase64(it) }
                if ((mode == Mode.SIGNED) != (signature != null)) throw WireException("signature")
                Envelope(o.uuid("id"), o.address("from"), mode, o.data("body"), signature, v)
            }
        }
    }
}

/** Tells a member where a conversation lives. Always sealed to that member alone and signed. */
data class Invitation(val from: TransportAddress, val conversation: ConversationId, val link: String, val v: Int = VERSION) {
    fun encoded(): ByteArray = Wire.write("v" to num(v), "from" to str(from.raw), "conversation" to str(conversation.raw), "link" to str(link))

    companion object {
        const val VERSION = 1
        const val MAX_BYTES = 64 * 1024
        const val LIFETIME_SECONDS = 7 * 24 * 60 * 60.0
        fun decode(data: ByteArray): Invitation = Wire.read(data) { o ->
            Invitation(o.address("from"), ConversationId.of(o.string("conversation")) ?: throw WireException("conversation"), o.string("link"), o.int("v"))
        }
    }
}

class WireException(message: String) : Exception(message)

fun str(s: String): JsonElement = JsonPrimitive(s)
fun num(n: Number): JsonElement = JsonPrimitive(n)
fun b64(b: ByteArray): JsonElement = JsonPrimitive(Base64.getEncoder().encodeToString(b))
fun decodeBase64(s: String): ByteArray = try { Base64.getDecoder().decode(s) } catch (_: IllegalArgumentException) { throw WireException("base64") }

/** Reading and writing JSON objects field by field, so the format is exactly what is written here. */
object Wire {
    fun obj(vararg fields: Pair<String, JsonElement?>): JsonObject =
        JsonObject(fields.filter { it.second != null }.sortedBy { it.first }.associate { it.first to it.second!! })

    fun write(vararg fields: Pair<String, JsonElement?>): ByteArray = obj(*fields).toString().toByteArray()

    fun <T> read(data: ByteArray, body: (JsonObject) -> T): T {
        val text = strictUtf8(data) ?: throw WireException("not UTF-8")
        val element = try { Json.parseToJsonElement(text) } catch (e: SerializationException) { throw WireException("not JSON") } catch (e: StackOverflowError) { throw WireException("nested too deeply") }
        return body(element as? JsonObject ?: throw WireException("not an object"))
    }

    fun content(c: MessageContent): JsonObject = when (c) {
        is MessageContent.Text -> obj("type" to str("text"), "text" to str(c.text))
        is MessageContent.PgpSetting -> obj("type" to str("pgpSetting"), "on" to JsonPrimitive(c.on))
        is MessageContent.Attachment -> obj("type" to str("attachment"), "attachment" to obj(
            "blob" to str(c.info.blob.upper), "name" to str(c.info.name), "mime" to str(c.info.mime), "size" to num(c.info.size),
            "source" to str(c.info.source.wire), "blobSHA256" to str(c.info.blobSha256)))
    }

    fun content(o: JsonObject): MessageContent = when (val type = o.string("type")) {
        "text" -> MessageContent.Text(o.string("text"))
        "pgpSetting" -> MessageContent.PgpSetting((o["on"] as? JsonPrimitive)?.takeIf { !it.isString }?.booleanOrNull ?: throw WireException("on"))
        "attachment" -> {
            val a = o.optional("attachment") ?: throw WireException("attachment")
            MessageContent.Attachment(AttachmentInfo(
                a.uuid("blob"), a.shortString("name", 8192), a.shortString("mime", 1024), a.long("size").also { if (it < 0) throw WireException("size") },
                AttachmentSource.of(a.string("source")) ?: throw WireException("source"), a.string("blobSHA256")))
        }
        // Refused, so an older app never misreads a newer one.
        else -> throw WireException("unknown content type $type")
    }
}

private fun JsonObject.primitive(key: String) = this[key] as? JsonPrimitive ?: throw WireException(key)
fun JsonObject.optional(key: String): JsonObject? = when (val e = this[key]) { null, kotlinx.serialization.json.JsonNull -> null; is JsonObject -> e; else -> throw WireException(key) }
fun JsonObject.optionalPrimitive(key: String): String? = when (val e = this[key]) { null, kotlinx.serialization.json.JsonNull -> null; is JsonPrimitive -> if (e.isString) e.content else throw WireException(key); else -> throw WireException(key) }
fun JsonObject.string(key: String): String = primitive(key).takeIf { it.isString }?.content ?: throw WireException(key)
private fun JsonObject.shortString(key: String, max: Int): String = string(key).also { if (it.toByteArray().size > max) throw WireException("$key is too long") }
fun JsonObject.double(key: String): Double = primitive(key).takeIf { !it.isString }?.doubleOrNull ?: throw WireException(key)
fun JsonObject.long(key: String): Long = primitive(key).takeIf { !it.isString }?.let { p ->
    p.longOrNull ?: p.doubleOrNull?.takeIf { it == Math.rint(it) && Math.abs(it) < 9e15 }?.toLong()
} ?: throw WireException(key)
fun JsonObject.int(key: String): Int = long(key).let { if (it in Int.MIN_VALUE..Int.MAX_VALUE) it.toInt() else throw WireException(key) }
fun JsonObject.uuid(key: String): UUID = parseUuid(string(key)) ?: throw WireException(key)
fun JsonObject.address(key: String): TransportAddress = TransportAddress.of(string(key)) ?: throw WireException(key)
fun JsonObject.data(key: String): ByteArray = decodeBase64(string(key))
