package messages.app.data

// What the phone company sends when a picture message is waiting: who it is from and where it can be loaded.
// The format is that of the Open Mobile Alliance, "MMS Encapsulation Protocol", on top of "WAP-230 WSP".
class MmsNotice(
    val from: String,
    val subject: String,
    val transaction: String,
    val location: String,
    val size: Long,
    val version: Int,
    private val expiry: Long,
    private val isExpiryFromNow: Boolean,
) {
    // In seconds, as Android keeps it
    fun expires(now: Long): Long = if (isExpiryFromNow) now / 1000 + expiry else expiry
}

internal const val SUBJECT = 0x96
internal const val FROM = 0x89
internal const val TYPE = 0x8C
internal const val TRANSACTION = 0x98
private const val LOCATION = 0x83
private const val SIZE = 0x8E
private const val EXPIRY = 0x88
internal const val VERSION = 0x8D

// Comes from outside: anything that isn't as it should be gives null, never a crash
fun parseNotice(data: ByteArray): MmsNotice? = try {
    val headers = HashMap<Int, ByteArray>()
    val reader = Bytes(data)
    while (!reader.isAtEnd) {
        val name = reader.byte()
        if (name < 0x80) {
            // A header with its name written out: name and value are both texts
            reader.skipText()
            reader.skipText()
        } else {
            headers[name] = reader.value()
        }
    }
    val location = headers[LOCATION]?.let(::plainText).orEmpty()
    if (headers[TYPE]?.firstOrNull()?.toInt()?.and(0xFF) != MMS_WAITING || location.isEmpty()) {
        null
    } else {
        val expiry = headers[EXPIRY]?.let { value -> runCatching { Bytes(value).run { byte() to number(byte()) } }.getOrNull() }
        MmsNotice(
            from = headers[FROM]?.let(::address).orEmpty(),
            subject = headers[SUBJECT]?.let { encodedText(it, hasLength = false) }.orEmpty(),
            transaction = headers[TRANSACTION]?.let(::plainText).orEmpty(),
            location = location,
            size = headers[SIZE]?.let { value -> runCatching { Bytes(value).number(value.size) }.getOrNull() } ?: 0,
            version = headers[VERSION]?.firstOrNull()?.toInt()?.and(0x7F) ?: 0x12,
            expiry = expiry?.second ?: 0,
            isExpiryFromNow = expiry?.first == 0x81,
        )
    }
} catch (_: IndexOutOfBoundsException) {
    null
}

// "+358401234567/TYPE=PLMN"; nothing if the sender wants to stay unknown
internal fun address(value: ByteArray): String =
    if (value.firstOrNull()?.toInt()?.and(0xFF) != 0x80) "" else encodedText(value.copyOfRange(1, value.size), hasLength = true).substringBefore("/TYPE=")

internal fun plainText(value: ByteArray) = String(value, Charsets.UTF_8).trimEnd('\u0000').removePrefix("\u007F")

// A text, or its length, its set of characters and the text
internal fun encodedText(value: ByteArray, hasLength: Boolean): String {
    val first = value.firstOrNull()?.toInt()?.and(0xFF) ?: return ""
    if (first in 0x20..0x7F) return plainText(value)
    val reader = Bytes(value)
    // Inside "from" the length is still there, elsewhere Bytes.value has taken it away
    if (hasLength) reader.length()
    val charset = reader.byte().let { if (it < 0x80) reader.number(it).toInt() else it and 0x7F }
    return String(reader.rest(), charsetOf(charset)).trimEnd('\u0000').removePrefix("\u007F")
}

// Reads packed values one after the other
internal class Bytes(private val data: ByteArray) {
    private var at = 0
    val isAtEnd get() = at >= data.size

    val left get() = data.size - at

    fun peek(): Int = data[at].toInt() and 0xFF

    fun byte(): Int = data[at++].toInt() and 0xFF

    fun take(size: Int): ByteArray {
        if (size < 0 || size > left) throw IndexOutOfBoundsException()
        return data.copyOfRange(at, at + size).also { at += size }
    }

    // Up to the zero that ends it
    fun text(): ByteArray {
        val end = (at until data.size).firstOrNull { data[it] == 0.toByte() } ?: throw IndexOutOfBoundsException()
        return take(end - at).also { at++ }
    }

    fun textOrRest(): ByteArray = try {
        text()
    } catch (_: IndexOutOfBoundsException) {
        rest()
    }

    fun rest(): ByteArray = data.copyOfRange(at, data.size).also { at = data.size }

    fun number(length: Int): Long {
        if (length !in 0..8) throw IndexOutOfBoundsException()
        var number = 0L
        repeat(length) { number = number shl 8 or byte().toLong() }
        return number
    }

    fun skipText() {
        while (byte() != 0) Unit
    }

    // 0 to 30: the length itself; 31: the length follows, 7 bits in each byte
    fun length(): Int {
        val first = byte()
        if (first < 31) return first
        if (first > 31) throw IndexOutOfBoundsException()
        return varied()
    }

    // A number with 7 bits in each byte
    fun varied(): Int {
        var length = 0
        repeat(5) {
            val next = byte()
            length = length shl 7 or (next and 0x7F)
            if (next < 0x80) return length
        }
        throw IndexOutOfBoundsException()
    }

    // The value of a header, whatever kind it is, without its length
    fun value(): ByteArray {
        val first = peek()
        if (first >= 0x80) return byteArrayOf(data[at++])
        return if (first <= 31) take(length()) else text()
    }
}
