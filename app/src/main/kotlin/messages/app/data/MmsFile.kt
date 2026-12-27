package messages.app.data

import java.io.ByteArrayOutputStream
import java.net.URLConnection
import java.nio.charset.Charset

// A picture message as the phone company delivers it, taken apart. The format is the one of MmsNotice, with the files after it.
class MmsFile(
    val from: String,
    // Everyone it went to, the owner of the phone too
    val to: List<String>,
    val subject: String,
    // In seconds, 0 = not told
    val date: Long,
    val id: String,
    val transaction: String,
    val version: Int,
    val parts: List<MmsPart>,
    // false: the end is missing
    val isComplete: Boolean,
)

class MmsPart(val type: String, private val charset: Int, val name: String, val id: String, val location: String, val data: ByteArray) {
    val text: String get() = String(data, charsetOf(charset)).trimEnd('\u0000')
}

private const val LOADED = 0x84
private const val CONTENT = 0x84
private const val DATE = 0x85
private const val TO = 0x97
private const val CC = 0x82
private const val ID = 0x8B
private const val RESULT = 0x99
private const val RESULT_OK = 0x80

// In the whole message. Each one is a file in the store of Android.
private const val MAX_PARTS = 50
private const val MAX_NAME = 100
private const val MAX_PEOPLE = 100
private const val MAX_DEPTH = 3

// Comes from outside, like the notice: null if nothing in it can be used, never a crash
fun parseMms(data: ByteArray): MmsFile? = try {
    val reader = Bytes(data)
    val headers = HashMap<Int, MutableList<ByteArray>>()
    var content: ByteArray? = null
    while (content == null && !reader.isAtEnd) {
        if (reader.peek() < 0x80) {
            reader.text()
            reader.text()
            continue
        }
        // What it consists of comes last, the files follow right after it
        val name = reader.byte()
        if (name == CONTENT) content = reader.value() else headers.getOrPut(name) { ArrayList() }.add(reader.value())
    }
    fun first(name: Int) = headers[name]?.firstOrNull()
    val isGood = first(TYPE)?.firstOrNull()?.toInt()?.and(0xFF) == LOADED && (first(RESULT)?.firstOrNull()?.toInt()?.and(0xFF) ?: RESULT_OK) == RESULT_OK
    if (!isGood || content == null) {
        null
    } else {
        val parts = ArrayList<MmsPart>()
        val media = media(content)
        val isComplete = if (isSeveral(media.type)) {
            readParts(reader, isChoice(media.type), parts, 1)
        } else {
            parts.add(MmsPart(cleanType(media.type, media.name), media.charset, media.name, "", "", reader.rest()))
            true
        }
        // Cut off before the first file: another try may bring more
        if (parts.isEmpty() && !isComplete) null else MmsFile(
            from = first(FROM)?.let(::address).orEmpty(),
            to = (headers[TO].orEmpty() + headers[CC].orEmpty()).map { encodedText(it, hasLength = false).substringBefore("/TYPE=").trim() }.filter { it.isNotEmpty() }.distinct().take(MAX_PEOPLE),
            subject = first(SUBJECT)?.let { encodedText(it, hasLength = false) }.orEmpty(),
            date = first(DATE)?.let { value -> runCatching { Bytes(value).number(value.size) }.getOrNull() } ?: 0,
            id = first(ID)?.let(::plainText).orEmpty(),
            transaction = first(TRANSACTION)?.let(::plainText).orEmpty(),
            version = first(VERSION)?.firstOrNull()?.toInt()?.and(0x7F) ?: 0x12,
            parts = parts.filter { it.data.isNotEmpty() },
            isComplete = isComplete,
        )
    }
} catch (_: IndexOutOfBoundsException) {
    null
}

private fun isSeveral(type: String) = "multipart" in type

// The same thing in several forms: one is enough
private fun isChoice(type: String) = type.endsWith("multipart.alternative") || type.endsWith("multipart/alternative")

// Returns false if the end is missing. What was read before that is kept.
private fun readParts(reader: Bytes, isChoice: Boolean, into: MutableList<MmsPart>, depth: Int): Boolean {
    try {
        val count = reader.varied()
        for (i in 0 until count) {
            if (into.size >= MAX_PARTS) return true
            val headerSize = reader.varied()
            val size = reader.varied()
            val headers = Bytes(reader.take(headerSize))
            val media = media(headers.value())
            var id = ""
            var location = ""
            var encoding = ""
            try {
                while (!headers.isAtEnd) {
                    if (headers.peek() < 0x80) {
                        val name = plainText(headers.text()).lowercase()
                        val value = plainText(headers.value())
                        if (name == "content-transfer-encoding") encoding = value.lowercase()
                        continue
                    }
                    val name = headers.byte()
                    val value = headers.value()
                    when (name) {
                        0x8E -> location = plainText(value)
                        0xC0 -> id = plainText(value).removePrefix("\"")
                        0xC8 -> encoding = plainText(value).lowercase()
                    }
                }
            } catch (_: IndexOutOfBoundsException) {
                // The file itself is still good
            }
            val isWhole = size <= reader.left
            val data = decoded(reader.take(minOf(size, reader.left)), encoding)
            if (!isChoice || i == 0) {
                if (isSeveral(media.type) && depth < MAX_DEPTH) {
                    readParts(Bytes(data), isChoice(media.type), into, depth + 1)
                } else {
                    val name = media.name.ifEmpty { location }
                    into.add(MmsPart(cleanType(media.type, name), media.charset, name.takeLast(MAX_NAME), id.take(MAX_NAME), location.takeLast(MAX_NAME), data))
                }
            }
            if (!isWhole) return false
        }
        return true
    } catch (_: IndexOutOfBoundsException) {
        return false
    }
}

private class Media(val type: String, val charset: Int, val name: String)

// "text/plain; charset=utf-8; name=words.txt", packed
private fun media(value: ByteArray): Media {
    val reader = Bytes(value)
    val first = reader.peek()
    val type = if (first >= 0x80) wellKnown[reader.byte() and 0x7F] ?: "application/octet-stream" else plainText(reader.textOrRest())
    var charset = 0
    var name = ""
    try {
        while (!reader.isAtEnd) {
            val key = if (reader.peek() >= 0x80) reader.byte() and 0x7F else when (plainText(reader.text()).lowercase()) {
                "charset" -> 0x01
                "name", "filename" -> 0x05
                else -> -1
            }
            when (key) {
                0x01 -> charset = reader.charset()
                0x05, 0x06, 0x17, 0x18 -> name = plainText(reader.value())
                else -> reader.value()
            }
        }
    } catch (_: IndexOutOfBoundsException) {
        // Known well enough without the rest
    }
    return Media(type.trim().lowercase(), charset, name)
}

private fun Bytes.charset(): Int = when {
    peek() >= 0x80 -> byte() and 0x7F
    peek() <= 31 -> number(length()).toInt()
    else -> when (plainText(text()).lowercase()) {
        "us-ascii" -> 3
        "iso-8859-1" -> 4
        "utf-16" -> 1015
        else -> MMS_UTF8
    }
}

// The numbers of the IANA
internal fun charsetOf(number: Int): Charset {
    val name = when (number) {
        in 4..12 -> "ISO-8859-${number - 3}"
        17 -> "Shift_JIS"
        1000, 1013 -> "UTF-16BE"
        1014 -> "UTF-16LE"
        1015 -> "UTF-16"
        2025 -> "GB2312"
        2026 -> "Big5"
        2252 -> "windows-1252"
        else -> return Charsets.UTF_8
    }
    return try {
        Charset.forName(name)
    } catch (_: IllegalArgumentException) {
        Charsets.UTF_8
    }
}

// Some phones only say "a file" or "some picture"
private fun cleanType(type: String, name: String): String = when {
    type == "image/jpg" -> "image/jpeg"
    type.isEmpty() || type.endsWith("/*") || type == "application/octet-stream" ->
        (if (name.endsWith(".vcf", ignoreCase = true)) "text/x-vcard" else URLConnection.guessContentTypeFromName(name)) ?: "application/octet-stream"
    else -> type
}

private fun decoded(data: ByteArray, encoding: String): ByteArray = when (encoding) {
    "base64" -> try {
        java.util.Base64.getMimeDecoder().decode(data)
    } catch (_: IllegalArgumentException) {
        data
    }
    "quoted-printable" -> unquoted(data)
    else -> data
}

private fun unquoted(data: ByteArray): ByteArray {
    val out = ByteArrayOutputStream(data.size)
    var at = 0
    while (at < data.size) {
        if (data[at] != '='.code.toByte()) {
            out.write(data[at++].toInt())
            continue
        }
        val high = data.getOrNull(at + 1)?.let { Character.digit(it.toInt(), 16) } ?: -1
        val low = data.getOrNull(at + 2)?.let { Character.digit(it.toInt(), 16) } ?: -1
        when {
            high >= 0 && low >= 0 -> {
                out.write(high * 16 + low)
                at += 3
            }
            // "=" at the end of a line: the line goes on
            data.getOrNull(at + 1) == '\r'.code.toByte() && data.getOrNull(at + 2) == '\n'.code.toByte() -> at += 3
            data.getOrNull(at + 1) == '\n'.code.toByte() -> at += 2
            else -> out.write(data[at++].toInt())
        }
    }
    return out.toByteArray()
}

// Told to the phone company, or it sends the same message again. isLater: it was loaded by hand, not when the notice came.
fun confirmation(transaction: String, isLater: Boolean): ByteArray = ByteArrayOutputStream().apply {
    write(TYPE)
    write(if (isLater) 0x85 else 0x83)
    write(TRANSACTION)
    write(transaction.toByteArray())
    write(0)
    write(VERSION)
    write(0x92)
    if (!isLater) {
        // Status: loaded
        write(0x95)
        write(0x81)
    }
}.toByteArray()

// Numbers for types, from the list of the Open Mobile Alliance. Only those that can be in a message.
private val wellKnown = mapOf(
    0x00 to "*/*",
    0x01 to "text/*",
    0x02 to "text/html",
    0x03 to "text/plain",
    0x06 to "text/x-vcalendar",
    0x07 to "text/x-vcard",
    0x0B to "multipart/*",
    0x0C to "multipart/mixed",
    0x0F to "multipart/alternative",
    0x10 to "application/*",
    0x1C to "image/*",
    0x1D to "image/gif",
    0x1E to "image/jpeg",
    0x1F to "image/tiff",
    0x20 to "image/png",
    0x21 to "image/vnd.wap.wbmp",
    0x22 to "application/vnd.wap.multipart.*",
    0x23 to "application/vnd.wap.multipart.mixed",
    0x26 to "application/vnd.wap.multipart.alternative",
    0x27 to "application/xml",
    0x28 to "text/xml",
    0x33 to "application/vnd.wap.multipart.related",
    0x3B to "application/xhtml+xml",
    0x4F to "audio/*",
    0x50 to "video/*",
)
