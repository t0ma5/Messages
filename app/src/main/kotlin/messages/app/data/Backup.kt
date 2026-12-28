// Messages as a file. Written in the format of Fossify Messages, so other people's apps can read it. Read from that format
// and from the XML of "SMS Backup & Restore".
package messages.app.data

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.provider.Telephony.Mms
import android.provider.Telephony.Sms
import android.telephony.PhoneNumberUtils
import android.util.Base64
import android.util.JsonReader
import android.util.JsonToken
import android.util.JsonWriter
import android.util.Log
import android.util.Xml
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.io.BufferedInputStream
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.coroutines.coroutineContext
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserException

// part: 0 to 1
data class Progress(val isImport: Boolean, val count: Int, val part: Float)

// skipped: picture messages in an XML file. known: they were there already.
data class Outcome(val isImport: Boolean, val done: Int, val known: Int = 0, val skipped: Int = 0, val failed: Int = 0, val isBroken: Boolean = false, val isCancelled: Boolean = false)

// tried: the wrong password, null before the first try
class Asks(val uri: Uri, val tried: String?)

// One at a time. Goes on when the page is left.
class Backup(private val context: Context, private val scope: CoroutineScope, private val store: Store, private val library: Library, private val sender: Sender, private val settings: Settings) {
    var progress by mutableStateOf<Progress?>(null)
        private set

    // What came of it, until it was shown
    var outcome by mutableStateOf<Outcome?>(null)

    // This file can't be read without its password
    var asks by mutableStateOf<Asks?>(null)
    private var job: Job? = null

    fun cancel() {
        job?.cancel()
    }

    // isSealed: with the password from the settings
    fun save(uri: Uri, isSealed: Boolean = false) = start(false) { count ->
        var isDone = false
        try {
            val key = if (isSealed) checkNotNull(BackupKey.read(settings.backupKey)) { "No password" } else null
            val writer = Exporter(context, key) { done, part -> count(done, part) }
            val failed = writer.write(uri)
            isDone = true
            Outcome(false, writer.done, failed = failed)
        } finally {
            // Half a file looks like a backup, but isn't one
            if (!isDone) discard(uri)
        }
    }

    fun load(uri: Uri, password: String? = null) = start(true) { count ->
        val reader = Importer(context, store, sender) { done, part -> count(done, part) }
        library.isPaused = true
        try {
            reader.read(uri, { BackupKey.read(settings.backupKey) }, password)
            reader.outcome()
        } catch (_: NeedsPassword) {
            asks = Asks(uri, password)
            null
        } finally {
            if (reader.done > 0) store.repairDates()
            library.isPaused = false
        }
    }

    private fun start(isImport: Boolean, work: suspend ((Int, Float) -> Unit) -> Outcome?) {
        if (job?.isActive == true) return
        outcome = null
        asks = null
        progress = Progress(isImport, 0, 0f)
        var last = 0
        job = scope.launch {
            outcome = try {
                withContext(Dispatchers.IO) {
                    work { done, part ->
                        last = done
                        progress = Progress(isImport, done, part)
                    }
                }
            } catch (_: CancellationException) {
                Outcome(isImport, last, isCancelled = true)
            } catch (e: Exception) {
                // The file is broken, is no backup, or there is no room left
                Log.e("Messages", "Backup", e)
                Outcome(isImport, last, isBroken = true)
            }
            progress = null
            library.refresh()
        }
    }

    private fun discard(uri: Uri) {
        try {
            android.provider.DocumentsContract.deleteDocument(context.contentResolver, uri)
        } catch (e: Exception) {
            Log.w("Messages", "The unfinished file could not be deleted", e)
        }
    }
}

private val smsColumns = arrayOf(
    Sms.SUBSCRIPTION_ID, Sms.ADDRESS, Sms.BODY, Sms.DATE, Sms.DATE_SENT, Sms.LOCKED, Sms.PROTOCOL, Sms.READ, Sms.STATUS, Sms.TYPE, Sms.SERVICE_CENTER,
)

private val mmsColumns = arrayOf(
    Mms._ID, Mms.CREATOR, Mms.CONTENT_TYPE, Mms.DELIVERY_REPORT, Mms.DATE, Mms.DATE_SENT, Mms.LOCKED, Mms.MESSAGE_TYPE, Mms.MESSAGE_BOX, Mms.READ,
    Mms.READ_REPORT, Mms.SEEN, Mms.TEXT_ONLY, Mms.STATUS, Mms.SUBJECT, Mms.SUBJECT_CHARSET, Mms.SUBSCRIPTION_ID, Mms.TRANSACTION_ID,
)

private val partColumns = arrayOf(
    Mms.Part._ID, Mms.Part.CONTENT_DISPOSITION, Mms.Part.CHARSET, Mms.Part.CONTENT_ID, Mms.Part.CONTENT_LOCATION, Mms.Part.CONTENT_TYPE,
    Mms.Part.CT_START, Mms.Part.CT_TYPE, Mms.Part.FILENAME, Mms.Part.NAME, Mms.Part.SEQ, Mms.Part.TEXT,
)

// Only what was really sent or received: a notice about a waiting message is worth nothing on another phone
private const val WHOLE_MMS = "${Mms.MESSAGE_TYPE} IN ($MMS_SENT, $MMS_RECEIVED)"

// Android keeps these as text, everything else as a file. A contact card ("text/x-vcard") is a file too.
internal fun isText(type: String) = type.lowercase() in setOf("text/plain", "text/html", "application/smil")

// key: null writes a file that everyone can read
internal class Exporter(context: Context, private val key: BackupKey?, private val onCount: (Int, Float) -> Unit = { _, _ -> }) {
    private val resolver = context.contentResolver
    private var total = 0
    var done = 0
        private set

    // Returns how many files in messages could not be read
    suspend fun write(uri: Uri): Int {
        var failed = 0
        total = count(Sms.CONTENT_URI, null) + count(Mms.CONTENT_URI, WHOLE_MMS)
        // "wt": what was in the file before must not stay at its end
        val stream = resolver.openOutputStream(uri, "wt") ?: throw IOException("No file")
        val file = if (key == null) stream else SealedOutput(stream, key)
        JsonWriter(file.bufferedWriter()).use { json ->
            json.beginArray()
            resolver.query(Sms.CONTENT_URI, smsColumns, null, null, "${Sms.DATE} ASC")?.use { row ->
                while (row.moveToNext()) {
                    coroutineContext.ensureActive()
                    json.beginObject()
                    json.name("subscriptionId").value(row.getLong(0))
                    json.name("address").value(row.text(1))
                    json.name("body").value(row.getString(2))
                    json.name("date").value(row.getLong(3))
                    json.name("dateSent").value(row.getLong(4))
                    json.name("locked").value(row.getInt(5))
                    json.name("protocol").value(row.getString(6))
                    json.name("read").value(row.getInt(7))
                    json.name("status").value(row.getInt(8))
                    json.name("type").value(row.getInt(9))
                    json.name("serviceCenter").value(row.getString(10))
                    json.name("backupType").value("sms")
                    json.endObject()
                    count()
                }
            }
            resolver.query(Mms.CONTENT_URI, mmsColumns, WHOLE_MMS, null, "${Mms.DATE} ASC")?.use { row ->
                while (row.moveToNext()) {
                    coroutineContext.ensureActive()
                    val id = row.getLong(0)
                    json.beginObject()
                    json.name("creator").value(row.getString(1))
                    json.name("contentType").value(row.getString(2))
                    json.name("deliveryReport").value(row.getInt(3))
                    json.name("date").value(row.getLong(4))
                    json.name("dateSent").value(row.getLong(5))
                    json.name("locked").value(row.getInt(6))
                    json.name("messageType").value(row.getInt(7))
                    json.name("messageBox").value(row.getInt(8))
                    json.name("read").value(row.getInt(9))
                    json.name("readReport").value(row.getInt(10))
                    json.name("seen").value(row.getInt(11))
                    json.name("textOnly").value(row.getInt(12))
                    json.name("status").value(row.getString(13))
                    json.name("subject").value(row.getString(14))
                    json.name("subjectCharSet").value(row.getString(15))
                    json.name("subscriptionId").value(row.getLong(16))
                    json.name("transactionId").value(row.getString(17))
                    json.name("addresses").beginArray()
                    resolver.rows(Mms.Addr.getAddrUriForMessage("$id"), arrayOf(Mms.Addr.ADDRESS, Mms.Addr.TYPE, Mms.Addr.CHARSET)) {
                        json.beginObject()
                        json.name("address").value(it.text(0))
                        json.name("type").value(it.getInt(1))
                        json.name("charset").value(it.getInt(2))
                        json.endObject()
                    }
                    json.endArray()
                    json.name("parts").beginArray()
                    failed += parts(json, id)
                    json.endArray()
                    json.name("backupType").value("mms")
                    json.endObject()
                    count()
                }
            }
            json.endArray()
        }
        return failed
    }

    private fun parts(json: JsonWriter, message: Long): Int {
        var failed = 0
        resolver.rows(Mms.Part.CONTENT_URI, partColumns, "${Mms.Part.MSG_ID} = ?", arrayOf("$message"), "${Mms.Part._ID} ASC") {
            val type = it.text(5).ifEmpty { "application/octet-stream" }
            val isFile = !isText(type) && it.isNull(11)
            val data = if (isFile) file(it.getLong(0)) else null
            if (isFile && data == null) failed++
            json.beginObject()
            json.name("contentDisposition").value(it.getString(1))
            json.name("charset").value(it.getString(2))
            json.name("contentId").value(it.getString(3))
            json.name("contentLocation").value(it.getString(4))
            json.name("contentType").value(type)
            json.name("ctStart").value(it.getString(6))
            json.name("ctType").value(it.getString(7))
            json.name("filename").value(it.getString(8))
            json.name("name").value(it.getString(9))
            json.name("sequenceOrder").value(it.getInt(10))
            json.name("text").value(it.getString(11))
            json.name("data").value(data)
            json.endObject()
        }
        return failed
    }

    // Android itself may have lost the file of an old message. The others are still worth saving.
    private fun file(part: Long): String? = try {
        resolver.openInputStream(Attachment(part, "").uri)?.use { Base64.encodeToString(it.readBytes(), Base64.NO_WRAP) }
    } catch (_: IOException) {
        null
    }

    private fun count(uri: Uri, where: String?) = resolver.query(uri, arrayOf("_id"), where, null, null)?.use { it.count } ?: 0

    private fun count() {
        done++
        if (done % 20 == 0) onCount(done, if (total == 0) 0f else done.toFloat() / total)
    }
}

// What makes two messages the same. Importing a file twice doesn't make everything double.
private data class SmsMark(val date: Long, val type: Int, val address: String, val body: Int)
private data class MmsMark(val date: Long, val box: Int, val sender: String, val text: Int, val files: Int)

// "+358 40 1234567" and "0401234567" are the same person
internal fun tail(address: String): String {
    val number = PhoneNumberUtils.stripSeparators(address)
    return if (canAnswer(address) && number.length >= 9) number.takeLast(9) else address.trim().lowercase()
}

private class Importer(context: Context, private val store: Store, private val sender: Sender, private val onCount: (Int, Float) -> Unit) {
    private val resolver = context.contentResolver
    private val threads = HashMap<Set<String>, Long>()
    private val knownSms = HashSet<SmsMark>()
    private val knownMms = HashSet<MmsMark>()
    private var bytes = 0L
    private var size = 0L
    var done = 0
        private set
    private var known = 0
    private var skipped = 0
    private var failed = 0

    fun outcome() = Outcome(true, done, known, skipped, failed)

    suspend fun read(uri: Uri, own: () -> BackupKey?, password: String?) {
        size = resolver.openAssetFileDescriptor(uri, "r")?.use { it.length } ?: 0
        val file = BufferedInputStream(Counting(resolver.openInputStream(uri) ?: throw IOException("No file")))
        file.use {
            val stream = if (isSealed(it)) BufferedInputStream(unseal(it, own(), password)) else it
            when (firstLetter(stream)) {
                '[' -> {
                    remember()
                    json(stream)
                }
                '<' -> {
                    remember()
                    xml(stream)
                }
                else -> throw IOException("Not a backup")
            }
        }
    }

    // Some programs put invisible marks and spaces before the first letter
    private fun firstLetter(stream: BufferedInputStream): Char? {
        repeat(64) {
            stream.mark(1)
            val next = stream.read()
            if (next == '['.code || next == '<'.code) {
                stream.reset()
                return next.toChar()
            }
            if (next !in listOf(0xEF, 0xBB, 0xBF, 0x20, 0x09, 0x0A, 0x0D)) return null
        }
        return null
    }

    private fun remember() {
        resolver.rows(Sms.CONTENT_URI, arrayOf(Sms.DATE, Sms.TYPE, Sms.ADDRESS, Sms.BODY)) {
            knownSms += SmsMark(it.getLong(0), it.getInt(1), tail(it.text(2)), it.text(3).hashCode())
        }
        for (id in resolver.rows(Mms.CONTENT_URI, arrayOf(Mms._ID), WHOLE_MMS) { it.getLong(0) }) {
            val (date, box) = resolver.rows(Mms.CONTENT_URI, arrayOf(Mms.DATE, Mms.MESSAGE_BOX), "${Mms._ID} = ?", arrayOf("$id")) { it.getLong(0) to it.getInt(1) }.firstOrNull() ?: continue
            val from = resolver.rows(Mms.Addr.getAddrUriForMessage("$id"), arrayOf(Mms.Addr.ADDRESS), "${Mms.Addr.TYPE} = $MMS_FROM") { it.text(0) }.firstOrNull().orEmpty()
            val parts = resolver.rows(Mms.Part.CONTENT_URI, arrayOf(Mms.Part.CONTENT_TYPE, Mms.Part.TEXT), "${Mms.Part.MSG_ID} = ?", arrayOf("$id")) { it.text(0).lowercase() to it.text(1) }
            knownMms += mark(date, box, from, parts)
        }
    }

    private fun mark(date: Long, box: Int, from: String, parts: List<Pair<String, String>>) = MmsMark(
        date, box, tail(from),
        parts.filter { it.first == "text/plain" }.map { it.second }.sorted().hashCode(),
        parts.count { !isText(it.first) },
    )

    // The type of a message in a file: one that was never sent must not look as if it was still on its way
    private fun box(type: Int) = if (type == Sms.MESSAGE_TYPE_OUTBOX || type == Sms.MESSAGE_TYPE_QUEUED) Sms.MESSAGE_TYPE_FAILED else type

    private fun threadOf(addresses: Set<String>) = threads.getOrPut(addresses) { store.threadOf(addresses) }

    private suspend fun json(stream: InputStream) {
        val json = JsonReader(stream.reader())
        json.beginArray()
        while (json.hasNext()) {
            coroutineContext.ensureActive()
            val item = json.readItem()
            guard { if (item["backupType"] == "mms") mms(item) else sms(item) }
        }
        json.endArray()
    }

    private suspend fun xml(stream: InputStream) {
        val xml = Xml.newPullParser()
        // null: the file says itself how it is written
        xml.setInput(stream, null)
        var found = false
        while (xml.next() != XmlPullParser.END_DOCUMENT) {
            coroutineContext.ensureActive()
            if (xml.eventType != XmlPullParser.START_TAG) continue
            when (xml.name) {
                "smses" -> found = true
                "mms" -> skipped++
                "sms" -> {
                    if (!found) throw XmlPullParserException("Not a backup")
                    val item = HashMap<String, Any?>()
                    for ((name, attribute) in listOf(
                        "address" to "address", "body" to "body", "date" to "date", "dateSent" to "date_sent", "locked" to "locked", "protocol" to "protocol",
                        "read" to "read", "status" to "status", "type" to "type", "serviceCenter" to "service_center",
                    )) {
                        item[name] = xml.getAttributeValue(null, attribute)?.takeIf { it != "null" }
                    }
                    guard { sms(item) }
                }
            }
        }
        if (!found) throw XmlPullParserException("Not a backup")
    }

    // One message that is broken doesn't stop the others
    private fun guard(work: () -> Boolean) {
        try {
            if (work()) done++ else known++
        } catch (e: RuntimeException) {
            Log.w("Messages", "A message could not be imported", e)
            failed++
        }
        if ((done + known + failed) % 20 == 0) onCount(done, if (size > 0) (bytes.toFloat() / size).coerceAtMost(1f) else 0f)
    }

    // false: it was there already
    private fun sms(item: Map<String, Any?>): Boolean {
        val address = item.text("address")?.ifBlank { null } ?: UNKNOWN_SENDER
        val body = item.text("body").orEmpty()
        val date = requireNotNull(item.number("date")) { "No date" }
        val type = box(requireNotNull(item.number("type")) { "No type" }.toInt())
        val mark = SmsMark(date, type, tail(address), body.hashCode())
        if (mark in knownSms) return false
        val values = ContentValues().apply {
            put(Sms.ADDRESS, address)
            put(Sms.BODY, body)
            put(Sms.DATE, date)
            put(Sms.DATE_SENT, item.number("dateSent") ?: 0L)
            put(Sms.LOCKED, item.number("locked") ?: 0L)
            put(Sms.PROTOCOL, item.text("protocol"))
            put(Sms.READ, item.number("read") ?: 1L)
            put(Sms.SEEN, 1)
            put(Sms.STATUS, item.number("status") ?: Sms.STATUS_NONE.toLong())
            put(Sms.TYPE, type)
            put(Sms.SERVICE_CENTER, item.text("serviceCenter"))
            put(Sms.THREAD_ID, threadOf(setOf(address)))
            // The SIM of another phone has another number
            put(Sms.SUBSCRIPTION_ID, -1)
        }
        checkNotNull(store.insert(Sms.CONTENT_URI, values)) { "Not taken" }
        // Only now: a second try must be possible if it failed
        knownSms += mark
        return true
    }

    private fun mms(item: Map<String, Any?>): Boolean {
        val date = requireNotNull(item.number("date")) { "No date" }
        val box = box(requireNotNull(item.number("messageBox")) { "No box" }.toInt())
        val addresses = item.items("addresses")
        val parts = item.items("parts")
        val from = addresses.firstOrNull { it.number("type")?.toInt() == MMS_FROM }?.text("address").orEmpty()
        val mark = mark(date, box, from, parts.map { it.text("contentType").orEmpty().lowercase() to it.text("text").orEmpty() })
        if (mark in knownMms) return false
        val values = ContentValues().apply {
            put(Mms.THREAD_ID, threadOf(people(addresses, isReceived = box == Mms.MESSAGE_BOX_INBOX)))
            put(Mms.CREATOR, item.text("creator"))
            put(Mms.CONTENT_TYPE, item.text("contentType"))
            put(Mms.DELIVERY_REPORT, item.number("deliveryReport") ?: 0L)
            put(Mms.DATE, date)
            put(Mms.DATE_SENT, item.number("dateSent") ?: 0L)
            put(Mms.LOCKED, item.number("locked") ?: 0L)
            put(Mms.MESSAGE_TYPE, item.number("messageType") ?: (if (box == Mms.MESSAGE_BOX_INBOX) MMS_RECEIVED else MMS_SENT).toLong())
            put(Mms.MESSAGE_BOX, box)
            put(Mms.READ, item.number("read") ?: 1L)
            put(Mms.READ_REPORT, item.number("readReport") ?: 0L)
            put(Mms.SEEN, 1)
            put(Mms.TEXT_ONLY, item.number("textOnly") ?: 0L)
            put(Mms.STATUS, item.text("status"))
            put(Mms.SUBJECT, item.text("subject"))
            put(Mms.SUBJECT_CHARSET, item.text("subjectCharSet"))
            put(Mms.SUBSCRIPTION_ID, -1)
            put(Mms.TRANSACTION_ID, item.text("transactionId"))
        }
        val id = checkNotNull(store.insert(Mms.CONTENT_URI, values)?.lastPathSegment?.toLongOrNull()) { "Not taken" }
        try {
            parts.forEach { part(id, it) }
            for (address in addresses) {
                val row = ContentValues().apply {
                    put(Mms.Addr.ADDRESS, address.text("address"))
                    put(Mms.Addr.TYPE, address.number("type"))
                    put(Mms.Addr.CHARSET, address.number("charset") ?: MMS_UTF8.toLong())
                }
                store.insert(Mms.Addr.getAddrUriForMessage("$id"), row)
            }
        } catch (e: Exception) {
            // Not half a message: it would count as known the next time
            store.delete(listOf(Key(true, id)))
            throw IllegalStateException(e)
        }
        knownMms += mark
        return true
    }

    private fun part(message: Long, part: Map<String, Any?>) {
        val type = part.text("contentType") ?: "application/octet-stream"
        val values = ContentValues().apply {
            put(Mms.Part.CONTENT_DISPOSITION, part.text("contentDisposition"))
            put(Mms.Part.CHARSET, part.text("charset"))
            put(Mms.Part.CONTENT_ID, part.text("contentId"))
            put(Mms.Part.CONTENT_LOCATION, part.text("contentLocation"))
            put(Mms.Part.CONTENT_TYPE, type)
            put(Mms.Part.CT_START, part.text("ctStart"))
            put(Mms.Part.CT_TYPE, part.text("ctType"))
            put(Mms.Part.FILENAME, part.text("filename"))
            put(Mms.Part.NAME, part.text("name"))
            put(Mms.Part.SEQ, part.number("sequenceOrder") ?: 0L)
            put(Mms.Part.TEXT, part.text("text"))
        }
        val uri = checkNotNull(store.insert(Uri.parse("content://mms/$message/part"), values)) { "Not taken" }
        val data = part.text("data")
        if (data != null) {
            checkNotNull(resolver.openOutputStream(uri)) { "Not taken" }.use { it.write(Base64.decode(data, Base64.DEFAULT)) }
        }
    }

    // Everyone in the conversation but the owner of the phone
    private fun people(addresses: List<Map<String, Any?>>, isReceived: Boolean): Set<String> {
        val all = addresses.mapNotNull { address -> address.text("address")?.takeIf { it.isNotBlank() && it != MMS_SELF }?.let { (address.number("type")?.toInt() ?: 0) to it } }
        val from = all.filter { it.first == MMS_FROM }.map { it.second }
        val to = all.filter { it.first != MMS_FROM }.map { it.second }
        val people = when {
            !isReceived -> to
            // To one: that is the owner
            to.size <= 1 -> from
            else -> from + to.filterNot { number -> own.any { tail(it) == tail(number) } }
        }
        return people.toSet().ifEmpty { setOf(UNKNOWN_SENDER) }
    }

    private val own by lazy { sender.ownNumbers() }

    // How far the file was read
    private inner class Counting(stream: InputStream) : FilterInputStream(stream) {
        override fun read(): Int = super.read().also { if (it >= 0) bytes++ }

        override fun read(b: ByteArray, off: Int, len: Int): Int = super.read(b, off, len).also { if (it > 0) bytes += it }
    }
}

private fun JsonReader.readItem(): Map<String, Any?> {
    val item = HashMap<String, Any?>()
    beginObject()
    while (hasNext()) {
        val name = nextName()
        when (peek()) {
            JsonToken.NULL -> nextNull()
            JsonToken.STRING, JsonToken.NUMBER -> item[name] = nextString()
            JsonToken.BEGIN_ARRAY -> {
                val items = ArrayList<Map<String, Any?>>()
                beginArray()
                while (hasNext()) if (peek() == JsonToken.BEGIN_OBJECT) items.add(readItem()) else skipValue()
                endArray()
                item[name] = items
            }
            else -> skipValue()
        }
    }
    endObject()
    return item
}

private fun Map<String, Any?>.text(name: String) = this[name] as? String

private fun Map<String, Any?>.number(name: String): Long? = text(name)?.trim()?.toLongOrNull()

@Suppress("UNCHECKED_CAST")
private fun Map<String, Any?>.items(name: String) = (this[name] as? List<Map<String, Any?>>).orEmpty()
