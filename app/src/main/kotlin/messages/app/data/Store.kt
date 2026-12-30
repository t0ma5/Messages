// Reads and changes Android's own store of messages. There is no copy of it in this app.
// Everything here waits for the store, so never call it on the main thread.
package messages.app.data

import android.content.ContentResolver
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.net.Uri
import android.provider.BaseColumns
import android.provider.Telephony.Mms
import android.provider.Telephony.Sms
import android.provider.Telephony.TextBasedSmsColumns
import android.provider.Telephony.Threads
import android.text.Html
import android.util.Log
import androidx.core.content.contentValuesOf
import androidx.core.net.toUri
import java.util.concurrent.ConcurrentHashMap

// SMS and MMS are counted separately, so the number alone is not enough
data class Key(val isMms: Boolean, val id: Long)

data class Conversation(
    val id: Long,
    val addresses: List<String>,
    // Empty: a message without words, such as a picture
    val text: String,
    val date: Long,
    val unread: Int = 0,
    val draft: String? = null,
    // The last message could not be sent
    val isFailed: Boolean = false,
    // Something was written to them from here. Only looked up when it matters, otherwise true.
    val isAnswered: Boolean = true,
)

enum class State { RECEIVED, SENDING, SENT, DELIVERED, FAILED }

data class Attachment(val id: Long, val type: String) {
    val uri: Uri get() = ContentUris.withAppendedId(Mms.Part.CONTENT_URI, id)
    val isPicture get() = type.startsWith("image/")
}

data class Message(
    val key: Key,
    val thread: Long,
    val address: String,
    val text: String,
    val date: Long,
    val state: State,
    val isRead: Boolean = true,
    // When it was sent, as told by the sender's side; 0 = unknown
    val sent: Long = 0,
    val sim: Int = -1,
    // Why it was not sent, a number of SmsManager
    val error: Int = 0,
    val attachments: List<Attachment> = emptyList(),
    // Android told that a picture message is waiting, but it isn't loaded
    val isWaiting: Boolean = false,
    // It waited too long: the phone company has deleted it
    val isGone: Boolean = false,
    val isStarred: Boolean = false,
) {
    val isMine get() = state != State.RECEIVED
}

// What is needed to load a picture message. expiry: in seconds, 0 = not told.
class Waiting(val location: String, val transaction: String, val sim: Int, val expiry: Long, val date: Long, val sender: String)

class Page(val messages: List<Message>, val hasMore: Boolean)

class Found(val message: Message, val addresses: List<String>)

// From the standard for MMS, PduHeaders in Android
const val MMS_SENT = 128
const val MMS_WAITING = 130
const val MMS_RECEIVED = 132
const val MMS_FROM = 137
const val MMS_TO = 151

// A status: the message is no longer there
private const val MMS_EXPIRED = 128
const val MMS_UTF8 = 106
const val MMS_SELF = "insert-address-token"

private const val CHUNK = 500
private const val MAX_FOUND = 200
private const val MAX_TEXT = 100_000
private const val STARRED = "${TextBasedSmsColumns.LOCKED} != 0"
private const val SHOWN_SMS = "${Sms.TYPE} != ${Sms.MESSAGE_TYPE_DRAFT}"
private const val SHOWN_MMS = "${Mms.MESSAGE_TYPE} IN ($MMS_SENT, $MMS_WAITING, $MMS_RECEIVED) AND ${Mms.MESSAGE_BOX} != ${Mms.MESSAGE_BOX_DRAFTS}"

private val simpleThreads: Uri = Threads.CONTENT_URI.buildUpon().appendQueryParameter("simple", "true").build()
private val canonicalAddresses: Uri = "content://mms-sms/canonical-addresses".toUri()

fun <T> ContentResolver.rows(uri: Uri, columns: Array<String>?, where: String? = null, args: Array<String>? = null, order: String? = null, read: (Cursor) -> T): List<T> =
    query(uri, columns, where, args, order)?.use { cursor ->
        ArrayList<T>(cursor.count).apply { while (cursor.moveToNext()) add(read(cursor)) }
    }.orEmpty()

fun Cursor.text(column: Int): String = getString(column).orEmpty()

class Store(private val context: Context) {
    private val resolver = context.contentResolver

    // withAnswered: also look which ones were written to
    fun conversations(withAnswered: Boolean = false): List<Conversation> {
        val answered = if (withAnswered) answered("") else null
        val addresses = resolver.rows(canonicalAddresses, null) {
            it.getLong(it.getColumnIndexOrThrow(BaseColumns._ID)) to it.text(it.getColumnIndexOrThrow("address"))
        }.toMap()
        val unread = unread()
        val drafts = drafts()
        val failed = resolver.rows(Sms.CONTENT_URI, arrayOf(Sms.THREAD_ID, Sms.DATE), "${Sms.TYPE} = ${Sms.MESSAGE_TYPE_FAILED}") {
            it.getLong(0) to it.getLong(1)
        }.groupingBy { it.first }.fold(0L) { newest, row -> maxOf(newest, row.second) }

        val columns = arrayOf(Threads._ID, Threads.DATE, Threads.RECIPIENT_IDS, Threads.SNIPPET, Threads.SNIPPET_CHARSET, Threads.MESSAGE_COUNT)
        return resolver.rows(simpleThreads, columns) { row ->
            val id = row.getLong(0)
            val draft = drafts[id]
            val people = row.text(2).split(' ').mapNotNull { it.toLongOrNull() }.mapNotNull { addresses[it] }.filter { it.isNotEmpty() }
            // Drafts are not counted by Android
            if ((row.getInt(5) == 0 && draft == null) || people.isEmpty()) return@rows null
            val date = row.getLong(1)
            val text = decode(row.text(3), row.getInt(4))
            Conversation(
                id, people,
                text.ifEmpty { if (row.getInt(5) > 0) lastMmsText(id) else "" },
                maxOf(date, draft?.second ?: 0),
                unread[id] ?: 0,
                draft?.first,
                // Android writes the date of a conversation in whole seconds
                isFailed = (failed[id] ?: 0) >= date - 1_000,
                isAnswered = answered == null || id in answered,
            )
        }.filterNotNull().sortedByDescending { it.date }
    }

    private fun answered(where: String): Set<Long> {
        val sms = resolver.rows(Sms.CONTENT_URI, arrayOf(Sms.THREAD_ID), "${Sms.TYPE} NOT IN (${Sms.MESSAGE_TYPE_INBOX}, ${Sms.MESSAGE_TYPE_DRAFT})$where") { it.getLong(0) }
        val mms = resolver.rows(Mms.CONTENT_URI, arrayOf(Mms.THREAD_ID), "${Mms.MESSAGE_BOX} IN (${Mms.MESSAGE_BOX_SENT}, ${Mms.MESSAGE_BOX_OUTBOX})$where") { it.getLong(0) }
        return (sms + mms).toSet()
    }

    fun isAnswered(thread: Long): Boolean = answered(" AND thread_id = $thread").isNotEmpty()

    private fun unread(): Map<Long, Int> {
        val sms = resolver.rows(Sms.CONTENT_URI, arrayOf(Sms.THREAD_ID), "${Sms.READ} = 0 AND ${Sms.TYPE} = ${Sms.MESSAGE_TYPE_INBOX}") { it.getLong(0) }
        val mms = resolver.rows(Mms.CONTENT_URI, arrayOf(Mms.THREAD_ID), "${Mms.READ} = 0 AND ${Mms.MESSAGE_BOX} = ${Mms.MESSAGE_BOX_INBOX}") { it.getLong(0) }
        return (sms + mms).groupingBy { it }.eachCount()
    }

    private fun drafts(): Map<Long, Pair<String, Long>> =
        resolver.rows(Sms.CONTENT_URI, arrayOf(Sms.THREAD_ID, Sms.BODY, Sms.DATE), "${Sms.TYPE} = ${Sms.MESSAGE_TYPE_DRAFT}", order = "${Sms.DATE} ASC") {
            it.getLong(0) to (it.text(1) to it.getLong(2))
        }.filter { it.second.first.isNotBlank() }.toMap()

    // Android only keeps the subject of an MMS for the list
    private fun lastMmsText(thread: Long): String {
        val id = resolver.rows(Mms.CONTENT_URI, arrayOf(Mms._ID), "${Mms.THREAD_ID} = ?", arrayOf("$thread"), "${Mms.DATE} DESC LIMIT 1") { it.getLong(0) }.firstOrNull()
        return if (id == null) "" else parts(listOf(id))[id]?.first.orEmpty()
    }

    fun addressesOf(thread: Long): List<String> {
        val ids = resolver.rows(simpleThreads, arrayOf(Threads.RECIPIENT_IDS), "${Threads._ID} = ?", arrayOf("$thread")) { it.text(0) }.firstOrNull().orEmpty()
            .split(' ').mapNotNull { it.toLongOrNull() }
        if (ids.isEmpty()) return emptyList()
        return resolver.rows(canonicalAddresses, null, "${BaseColumns._ID} IN (${ids.joinToString()})") { it.text(it.getColumnIndexOrThrow("address")) }
            .filter { it.isNotEmpty() }
    }

    fun threadOf(addresses: Collection<String>): Long = Threads.getOrCreateThreadId(context, addresses.toSet())

    // The conversation that takes the place of one Android has removed; null if it is still there.
    // Not just threadOf: there can be two for numbers that look alike, and it may answer with the other one.
    fun newThread(thread: Long, address: String): Long? = if (addressesOf(thread).isEmpty()) threadOf(listOf(address)) else null

    // The newest messages of a conversation, newest first
    fun messages(thread: Long, limit: Int, isGroup: Boolean): Page {
        val args = arrayOf("$thread")
        val sms = sms("${Sms.THREAD_ID} = ? AND ${Sms.TYPE} != ${Sms.MESSAGE_TYPE_DRAFT}", args, "${Sms.DATE} DESC, ${Sms._ID} DESC LIMIT $limit")
        val mms = mms("${Mms.THREAD_ID} = ?", args, "${Mms.DATE} DESC, ${Mms._ID} DESC LIMIT $limit", withSender = isGroup)
        val all = (sms + mms).sortedWith(compareByDescending<Message> { it.date }.thenByDescending { it.key.id })
        return Page(all.take(limit), all.size > limit || sms.size == limit || mms.size == limit)
    }

    // How many messages must be read so that the one of this date is among them
    fun placeOf(thread: Long, date: Long): Int {
        val sms = resolver.rows(Sms.CONTENT_URI, arrayOf(Sms._ID), "${Sms.THREAD_ID} = ? AND ${Sms.DATE} >= ?", arrayOf("$thread", "$date")) { }
        val mms = resolver.rows(Mms.CONTENT_URI, arrayOf(Mms._ID), "${Mms.THREAD_ID} = ? AND ${Mms.DATE} >= ?", arrayOf("$thread", "${date / 1000}")) { }
        return sms.size + mms.size
    }

    fun unreadMessages(thread: Long, isGroup: Boolean): List<Message> {
        val args = arrayOf("$thread")
        val sms = sms("${Sms.THREAD_ID} = ? AND ${Sms.READ} = 0 AND ${Sms.TYPE} = ${Sms.MESSAGE_TYPE_INBOX}", args, "${Sms.DATE} DESC LIMIT 10")
        val mms = mms("${Mms.THREAD_ID} = ? AND ${Mms.READ} = 0 AND ${Mms.MESSAGE_BOX} = ${Mms.MESSAGE_BOX_INBOX}", args, "${Mms.DATE} DESC LIMIT 10", isGroup)
        return (sms + mms).sortedBy { it.date }.takeLast(10)
    }

    fun sms(id: Long): Message? = sms("${Sms._ID} = ?", arrayOf("$id"), null).firstOrNull()

    fun threadOfMms(id: Long): Long? = resolver.rows(Mms.CONTENT_URI, arrayOf(Mms.THREAD_ID), "${Mms._ID} = ?", arrayOf("$id")) { it.getLong(0) }.firstOrNull()

    // The SIM that was used last in a conversation
    fun lastSim(thread: Long): Int =
        resolver.rows(Sms.CONTENT_URI, arrayOf(Sms.SUBSCRIPTION_ID), "${Sms.THREAD_ID} = ? AND ${Sms.TYPE} != ${Sms.MESSAGE_TYPE_DRAFT}", arrayOf("$thread"), "${Sms.DATE} DESC LIMIT 1") {
            if (it.isNull(0)) -1 else it.getInt(0)
        }.firstOrNull() ?: -1

    private fun sms(where: String, args: Array<String>?, order: String?): List<Message> {
        val columns = arrayOf(Sms._ID, Sms.THREAD_ID, Sms.ADDRESS, Sms.BODY, Sms.DATE, Sms.TYPE, Sms.READ, Sms.DATE_SENT, Sms.SUBSCRIPTION_ID, Sms.STATUS, Sms.ERROR_CODE, Sms.LOCKED)
        return resolver.rows(Sms.CONTENT_URI, columns, where, args, order) {
            Message(
                Key(false, it.getLong(0)), it.getLong(1), it.text(2), it.text(3), it.getLong(4),
                stateOf(it.getInt(5), if (it.isNull(9)) Sms.STATUS_NONE else it.getInt(9)),
                it.getInt(6) != 0, it.getLong(7), if (it.isNull(8)) -1 else it.getInt(8), it.getInt(10),
                isStarred = it.getInt(11) != 0,
            )
        }
    }

    private fun stateOf(type: Int, status: Int) = when (type) {
        Sms.MESSAGE_TYPE_SENT -> if (status == Sms.STATUS_COMPLETE) State.DELIVERED else State.SENT
        Sms.MESSAGE_TYPE_OUTBOX, Sms.MESSAGE_TYPE_QUEUED -> State.SENDING
        Sms.MESSAGE_TYPE_FAILED -> State.FAILED
        else -> State.RECEIVED
    }

    private fun mms(where: String, args: Array<String>?, order: String?, withSender: Boolean): List<Message> {
        val columns = arrayOf(Mms._ID, Mms.THREAD_ID, Mms.DATE, Mms.MESSAGE_BOX, Mms.READ, Mms.SUBJECT, Mms.SUBJECT_CHARSET, Mms.SUBSCRIPTION_ID, Mms.MESSAGE_TYPE, Mms.DATE_SENT, Mms.STATUS, Mms.LOCKED)
        val messages = resolver.rows(Mms.CONTENT_URI, columns, "($where) AND $SHOWN_MMS", args, order) {
            Message(
                Key(true, it.getLong(0)), it.getLong(1), "", decode(it.text(5), it.getInt(6)), it.getLong(2) * 1000,
                when (it.getInt(3)) {
                    Mms.MESSAGE_BOX_SENT -> State.SENT
                    Mms.MESSAGE_BOX_OUTBOX -> State.SENDING
                    Mms.MESSAGE_BOX_FAILED -> State.FAILED
                    else -> State.RECEIVED
                },
                it.getInt(4) != 0, it.getLong(9) * 1000, if (it.isNull(7)) -1 else it.getInt(7),
                isWaiting = it.getInt(8) == MMS_WAITING,
                isGone = it.getInt(8) == MMS_WAITING && it.getInt(10) == MMS_EXPIRED,
                isStarred = it.getInt(11) != 0,
            )
        }
        val parts = parts(messages.map { it.key.id })
        return messages.map { message ->
            val (text, attachments) = parts[message.key.id] ?: ("" to emptyList())
            message.copy(
                address = if (withSender && !message.isMine) senderOf(message.key.id) else "",
                text = listOf(message.text, text).filter { it.isNotBlank() }.distinct().joinToString("\n"),
                attachments = attachments,
            )
        }
    }

    // The words and the files of picture messages
    private fun parts(ids: List<Long>): Map<Long, Pair<String, List<Attachment>>> {
        val texts = HashMap<Long, MutableList<String>>()
        val files = HashMap<Long, MutableList<Attachment>>()
        for (some in ids.chunked(CHUNK)) {
            val columns = arrayOf(Mms.Part._ID, Mms.Part.MSG_ID, Mms.Part.CONTENT_TYPE, Mms.Part.TEXT)
            resolver.rows(Mms.Part.CONTENT_URI, columns, "${Mms.Part.MSG_ID} IN (${some.joinToString()})", order = "${Mms.Part._ID} ASC") {
                val message = it.getLong(1)
                val type = it.text(2).lowercase()
                when {
                    type == "application/smil" -> {}
                    type == "text/plain" -> texts.getOrPut(message) { ArrayList() }.add(it.text(3).take(MAX_TEXT))
                    else -> files.getOrPut(message) { ArrayList() }.add(Attachment(it.getLong(0), type))
                }
            }
        }
        return ids.associateWith { id -> texts[id].orEmpty().filter { it.isNotBlank() }.joinToString("\n") to files[id].orEmpty() }
    }

    private fun senderOf(mms: Long): String =
        resolver.rows(Mms.Addr.getAddrUriForMessage("$mms"), arrayOf(Mms.Addr.ADDRESS), "${Mms.Addr.TYPE} = $MMS_FROM") { it.text(0) }
            .firstOrNull { it != MMS_SELF }.orEmpty()

    // A star is what Android calls "locked": a mark for messages to keep. It has a place in its store and in backups.
    fun star(key: Key, on: Boolean): Boolean {
        val uri = ContentUris.withAppendedId(if (key.isMms) Mms.CONTENT_URI else Sms.CONTENT_URI, key.id)
        return resolver.update(uri, contentValuesOf(TextBasedSmsColumns.LOCKED to if (on) 1 else 0), null, null) > 0
    }

    fun starred(): List<Found> {
        val sms = sms("$STARRED AND $SHOWN_SMS", null, null)
        val mms = mms(STARRED, null, null, withSender = false)
        return (sms + mms).sortedByDescending { it.date }.withAddresses()
    }

    fun hasStarred(): Boolean =
        resolver.rows(Sms.CONTENT_URI, arrayOf(Sms._ID), "$STARRED AND $SHOWN_SMS", order = "${Sms._ID} LIMIT 1") { }.isNotEmpty() ||
            resolver.rows(Mms.CONTENT_URI, arrayOf(Mms._ID), "$STARRED AND $SHOWN_MMS", order = "${Mms._ID} LIMIT 1") { }.isNotEmpty()

    private fun List<Message>.withAddresses(): List<Found> {
        val addresses = HashMap<Long, List<String>>()
        return map { Found(it, addresses.getOrPut(it.thread) { addressesOf(it.thread) }) }
    }

    // isWanted: false once something else is looked for
    fun find(words: String, thread: Long?, isWanted: () -> Boolean = { true }): List<Found> {
        val simple = simple(words)
        if (simple.isEmpty()) return emptyList()
        val inThread = if (thread == null) "" else " AND thread_id = $thread"
        val sms = found(Sms.CONTENT_URI, Sms._ID, Sms.BODY, "${Sms.TYPE} != ${Sms.MESSAGE_TYPE_DRAFT}$inThread", "${Sms.DATE} DESC", simple, MAX_FOUND, isWanted)
            .chunked(CHUNK).flatMap { sms("${Sms._ID} IN (${it.joinToString()})", null, null) }
        val mms = found(Mms.Part.CONTENT_URI, Mms.Part.MSG_ID, Mms.Part.TEXT, "${Mms.Part.CONTENT_TYPE} = 'text/plain'", null, simple, Int.MAX_VALUE, isWanted)
            .chunked(CHUNK).flatMap { mms("${Mms._ID} IN (${it.joinToString()})$inThread", null, null, withSender = false) }
        return (sms + mms).sortedByDescending { it.date }.take(MAX_FOUND).withAddresses()
    }

    // SQLite is fast, but only knows that A and a are the same letter. So it looks through everything, and the app itself through
    // the texts that have other letters than those of English.
    private fun found(uri: Uri, id: String, text: String, where: String, order: String?, simple: String, most: Int, isWanted: () -> Boolean): Set<Long> {
        val limit = if (most == Int.MAX_VALUE) "" else " LIMIT $most"
        val found = LinkedHashSet(resolver.rows(uri, arrayOf(id), "$where AND $text LIKE ? ESCAPE '\\'", arrayOf("%${escapeLike(simple)}%"), order?.plus(limit)) { it.getLong(0) })
        var more = 0
        resolver.query(uri, arrayOf(id, text), "$where AND $text GLOB ?", arrayOf(OTHER_LETTERS), order)?.use {
            while (more < most && isWanted() && it.moveToNext()) {
                if (places(it.text(1), simple).isNotEmpty() && found.add(it.getLong(0))) more++
            }
        }
        return found
    }

    fun markRead(thread: Long) {
        val values = contentValuesOf(TextBasedSmsColumns.READ to 1, TextBasedSmsColumns.SEEN to 1)
        resolver.update(Sms.CONTENT_URI, values, "${Sms.THREAD_ID} = ? AND ${Sms.READ} = 0", arrayOf("$thread"))
        resolver.update(Mms.CONTENT_URI, values, "${Mms.THREAD_ID} = ? AND ${Mms.READ} = 0", arrayOf("$thread"))
    }

    // Only the last message that was received: the others were read. false if there is none.
    fun markUnread(thread: Long): Boolean {
        val args = arrayOf("$thread")
        val sms = resolver.rows(Sms.CONTENT_URI, arrayOf(Sms._ID, Sms.DATE), "${Sms.THREAD_ID} = ? AND ${Sms.TYPE} = ${Sms.MESSAGE_TYPE_INBOX}", args, "${Sms.DATE} DESC LIMIT 1") {
            it.getLong(1) to ContentUris.withAppendedId(Sms.CONTENT_URI, it.getLong(0))
        }
        val mms = resolver.rows(Mms.CONTENT_URI, arrayOf(Mms._ID, Mms.DATE), "${Mms.THREAD_ID} = ? AND ${Mms.MESSAGE_BOX} = ${Mms.MESSAGE_BOX_INBOX}", args, "${Mms.DATE} DESC LIMIT 1") {
            it.getLong(1) * 1000 to ContentUris.withAppendedId(Mms.CONTENT_URI, it.getLong(0))
        }
        val last = (sms + mms).maxByOrNull { it.first }?.second ?: return false
        return resolver.update(last, contentValuesOf(TextBasedSmsColumns.READ to 0), null, null) > 0
    }

    // Everything in these conversations. Not what arrives after "time" and nobody has seen yet.
    fun keysOf(threads: Collection<Long>, time: Long): Set<Key> {
        val within = "thread_id IN (${threads.joinToString()})"
        val sms = resolver.rows(Sms.CONTENT_URI, arrayOf(Sms._ID), "$within AND NOT (${Sms.DATE} > $time AND ${Sms.READ} = 0)") { Key(false, it.getLong(0)) }
        val mms = resolver.rows(Mms.CONTENT_URI, arrayOf(Mms._ID), "$within AND NOT (${Mms.DATE} > ${time / 1000} AND ${Mms.READ} = 0)") { Key(true, it.getLong(0)) }
        return (sms + mms).toSet()
    }

    fun delete(keys: Collection<Key>) {
        // With the number in the address Android brings the conversation up to date by itself. With a list of numbers it
        // looks for the conversations of rows that are gone by then, and the list would go on showing deleted words.
        val single = keys.singleOrNull()
        if (single != null && !single.isMms) {
            resolver.delete(ContentUris.withAppendedId(Sms.CONTENT_URI, single.id), null, null)
            return
        }
        for ((isMms, some) in keys.groupBy({ it.isMms }, { it.id })) {
            for (ids in some.chunked(CHUNK)) {
                resolver.delete(if (isMms) Mms.CONTENT_URI else Sms.CONTENT_URI, "${BaseColumns._ID} IN (${ids.joinToString()})", null)
            }
        }
        if (keys.isNotEmpty()) repairDates()
    }

    fun isEmpty(thread: Long): Boolean =
        resolver.rows(Sms.CONTENT_URI, arrayOf(Sms._ID), "${Sms.THREAD_ID} = ?", arrayOf("$thread"), "${Sms._ID} LIMIT 1") { }.isEmpty() &&
            resolver.rows(Mms.CONTENT_URI, arrayOf(Mms._ID), "${Mms.THREAD_ID} = ?", arrayOf("$thread"), "${Mms._ID} LIMIT 1") { }.isEmpty()

    // What was written last, until it is in Android's store. A page that opens meanwhile must not read the old one.
    private val written = ConcurrentHashMap<Long, String>()

    // On any thread
    fun noteDraft(thread: Long, text: String) {
        written[thread] = text
    }

    fun draft(thread: Long): String = written[thread] ?: draftRows(thread).firstOrNull()?.second.orEmpty()

    // Saves what was noted last, whichever call comes first
    @Synchronized
    fun saveDraft(thread: Long, address: String) {
        val text = written[thread] ?: return
        saveDraft(thread, address, text)
        written.remove(thread, text)
    }

    private fun saveDraft(page: Long, address: String, text: String) {
        // Android removes conversations without messages, so the one of the page may be gone by now
        val thread = if (text.isBlank()) page else newThread(page, address) ?: page
        val old = draftRows(thread)
        if (text.isBlank()) {
            if (old.isNotEmpty()) delete(old.map { Key(false, it.first) })
            return
        }
        if (old.firstOrNull()?.second == text) return
        val values = contentValuesOf(Sms.BODY to text, Sms.DATE to System.currentTimeMillis())
        if (old.isNotEmpty()) {
            resolver.update(ContentUris.withAppendedId(Sms.CONTENT_URI, old.first().first), values, null, null)
        } else {
            values.put(Sms.ADDRESS, address)
            values.put(Sms.THREAD_ID, thread)
            values.put(Sms.READ, 1)
            values.put(Sms.SEEN, 1)
            resolver.insert(Sms.Draft.CONTENT_URI, values)
        }
    }

    private fun draftRows(thread: Long): List<Pair<Long, String>> =
        resolver.rows(Sms.CONTENT_URI, arrayOf(Sms._ID, Sms.BODY), "${Sms.THREAD_ID} = ? AND ${Sms.TYPE} = ${Sms.MESSAGE_TYPE_DRAFT}", arrayOf("$thread"), "${Sms.DATE} DESC") {
            it.getLong(0) to it.text(1)
        }

    // null if Android didn't take it. Apps that are not the SMS app get the number 0 instead of an error.
    fun insert(uri: Uri, values: ContentValues): Uri? = resolver.insert(uri, values)?.takeIf { it.lastPathSegment != "0" }

    // Android writes "now" as the date of a conversation when an old message is put in, and keeps the last words after
    // some ways of deleting. This makes it look again, although nothing is deleted.
    fun repairDates() {
        resolver.delete(Threads.CONTENT_URI, "1 = 0", null)
    }

    private fun rowsOf(notice: MmsNotice, where: String) =
        resolver.rows(Mms.CONTENT_URI, arrayOf(Mms._ID), "${Mms.CONTENT_LOCATION} = ? AND ${Mms.TRANSACTION_ID} = ?$where", arrayOf(notice.location, notice.transaction)) { it.getLong(0) }

    fun isKnown(notice: MmsNotice) = rowsOf(notice, "").isNotEmpty()

    // The number of a message that is still waiting, if its notice came before
    fun findWaiting(notice: MmsNotice): Long? = rowsOf(notice, " AND ${Mms.MESSAGE_TYPE} = $MMS_WAITING").firstOrNull()

    fun waiting(id: Long): Waiting? = resolver.rows(
        Mms.CONTENT_URI, arrayOf(Mms.CONTENT_LOCATION, Mms.TRANSACTION_ID, Mms.SUBSCRIPTION_ID, Mms.EXPIRY, Mms.DATE),
        "${Mms._ID} = ? AND ${Mms.MESSAGE_TYPE} = $MMS_WAITING", arrayOf("$id"),
    ) { Waiting(it.text(0), it.text(1), if (it.isNull(2)) -1 else it.getInt(2), it.getLong(3), it.getLong(4), senderOf(id)) }.firstOrNull()

    fun markGone(id: Long) {
        resolver.update(ContentUris.withAppendedId(Mms.CONTENT_URI, id), contentValuesOf(Mms.STATUS to MMS_EXPIRED), null, null)
    }

    // Puts a loaded message in the place of its notice. Returns its number, or null if Android didn't take it: the notice stays.
    fun saveLoaded(notice: Long, waiting: Waiting, message: MmsFile, own: List<String>): Long? {
        val sender = message.from.ifEmpty { waiting.sender }.ifEmpty { UNKNOWN_SENDER }
        // Some companies don't make sure that each number is only used once
        val same = if (message.id.isEmpty()) emptyList() else
            resolver.rows(
                Mms.CONTENT_URI, arrayOf(Mms._ID), "${Mms.MESSAGE_ID} = ? AND ${Mms.DATE_SENT} = ${message.date} AND ${Mms.MESSAGE_TYPE} = $MMS_RECEIVED", arrayOf(message.id),
            ) { it.getLong(0) }.filter { tail(senderOf(it)) == tail(sender) }
        val id = same.firstOrNull() ?: insertLoaded(waiting, message, sender, own) ?: return null
        // Only now: until here it could still be loaded again
        delete(listOf(Key(true, notice)))
        return id
    }

    private fun insertLoaded(waiting: Waiting, message: MmsFile, sender: String, own: List<String>): Long? {
        // Half a message, if the phone stopped while it was being saved
        val half = resolver.rows(
            Mms.CONTENT_URI, arrayOf(Mms._ID),
            "${Mms.CONTENT_LOCATION} = ? AND ${Mms.TRANSACTION_ID} = ? AND ${Mms.MESSAGE_TYPE} = $MMS_RECEIVED AND ${Mms.MESSAGE_ID} IS NULL", arrayOf(waiting.location, waiting.transaction),
        ) { Key(true, it.getLong(0)) }
        if (half.isNotEmpty()) delete(half)
        // To one: that is the owner of the phone. To several: a group, without the owner if the SIM card knows its number.
        val others = if (message.to.size <= 1) emptyList() else message.to.filterNot { number -> own.any { tail(it) == tail(number) } }
        val people = (listOf(sender) + others).distinctBy(::tail)
        val values = contentValuesOf(
            Mms.THREAD_ID to threadOf(people),
            Mms.MESSAGE_TYPE to MMS_RECEIVED,
            Mms.MESSAGE_BOX to Mms.MESSAGE_BOX_INBOX,
            // When the notice came, so that it stays in its place also if it is loaded much later
            Mms.DATE to waiting.date,
            Mms.DATE_SENT to message.date,
            Mms.READ to 0,
            Mms.SEEN to 0,
            // Those of the notice: if the same one comes again, it is recognized
            Mms.CONTENT_LOCATION to waiting.location,
            Mms.TRANSACTION_ID to waiting.transaction,
            Mms.MMS_VERSION to message.version,
            Mms.CONTENT_TYPE to "application/vnd.wap.multipart.related",
            Mms.MESSAGE_SIZE to message.parts.sumOf { it.data.size.toLong() },
            Mms.TEXT_ONLY to if (message.parts.all { isText(it.type) }) 1 else 0,
            Mms.SUBSCRIPTION_ID to waiting.sim,
        )
        putSubject(values, message.subject)
        val id = insert(Mms.Inbox.CONTENT_URI, values)?.lastPathSegment?.toLongOrNull() ?: return null
        try {
            message.parts.forEachIndexed { i, part -> insertPart(id, i, part) }
            insertAddress(id, sender, MMS_FROM)
            for (number in message.to) insertAddress(id, number, MMS_TO)
            // Last: a message with a number is a whole one
            check(resolver.update(ContentUris.withAppendedId(Mms.CONTENT_URI, id), contentValuesOf(Mms.MESSAGE_ID to message.id), null, null) == 1) { "Not taken" }
        } catch (e: Exception) {
            // Not half a message
            Log.e("Messages", "A picture message could not be saved", e)
            delete(listOf(Key(true, id)))
            return null
        }
        return id
    }

    private fun insertPart(message: Long, place: Int, part: MmsPart) {
        val isText = isText(part.type)
        // Nothing here can show a page, but its words
        val isPage = part.type == "text/html"
        val values = contentValuesOf(Mms.Part.CONTENT_TYPE to if (isPage) "text/plain" else part.type, Mms.Part.SEQ to if (part.type == "application/smil") -1 else place)
        if (part.name.isNotEmpty()) values.put(Mms.Part.NAME, part.name)
        if (part.id.isNotEmpty()) values.put(Mms.Part.CONTENT_ID, part.id)
        if (part.location.isNotEmpty()) values.put(Mms.Part.CONTENT_LOCATION, part.location)
        if (isText) {
            values.put(Mms.Part.CHARSET, MMS_UTF8)
            // More than Android takes at once would make the whole message fail
            val text = part.text.take(MAX_TEXT)
            values.put(Mms.Part.TEXT, if (isPage) Html.fromHtml(text, Html.FROM_HTML_MODE_COMPACT).toString().trim() else text)
        }
        val uri = checkNotNull(insert("content://mms/$message/part".toUri(), values)) { "Not taken" }
        if (!isText) checkNotNull(resolver.openOutputStream(uri)) { "Not taken" }.use { it.write(part.data) }
    }

    private fun insertAddress(message: Long, address: String, type: Int) {
        resolver.insert(Mms.Addr.getAddrUriForMessage("$message"), contentValuesOf(Mms.Addr.ADDRESS to address, Mms.Addr.TYPE to type, Mms.Addr.CHARSET to MMS_UTF8))
    }

    private fun putSubject(values: ContentValues, subject: String) {
        if (subject.isEmpty()) return
        values.put(Mms.SUBJECT, String(subject.toByteArray(Charsets.UTF_8), Charsets.ISO_8859_1))
        values.put(Mms.SUBJECT_CHARSET, MMS_UTF8)
    }

    // Changes when messages come or go, one that was on its way was sent, or a star was set. Not when one is read.
    fun mark(): String = listOf(Sms.CONTENT_URI, Mms.CONTENT_URI).joinToString(" ") { uri ->
        val ids = resolver.rows(uri, arrayOf(BaseColumns._ID)) { it.getLong(0) }
        val starred = resolver.rows(uri, arrayOf(BaseColumns._ID), STARRED, order = "${BaseColumns._ID} ASC") { it.getLong(0) }
        "${ids.size} ${ids.maxOrNull() ?: 0} ${starred.hashCode()}"
    } + " " + resolver.rows(
        Sms.CONTENT_URI, arrayOf(Sms._ID), "${Sms.TYPE} IN (${Sms.MESSAGE_TYPE_OUTBOX}, ${Sms.MESSAGE_TYPE_FAILED}, ${Sms.MESSAGE_TYPE_QUEUED})",
    ) { it.getLong(0) }.size

    // A notice that a picture message is waiting at the phone company
    fun saveWaiting(notice: MmsNotice, sim: Int, now: Long): Uri? {
        val sender = notice.from.ifEmpty { UNKNOWN_SENDER }
        // Some companies tell the same thing again and again until the message is loaded
        if (rowsOf(notice, "").isNotEmpty()) return null
        val values = contentValuesOf(
            Mms.THREAD_ID to threadOf(listOf(sender)),
            Mms.MESSAGE_TYPE to MMS_WAITING,
            Mms.MESSAGE_BOX to Mms.MESSAGE_BOX_INBOX,
            Mms.DATE to now / 1000,
            Mms.READ to 0,
            Mms.SEEN to 0,
            Mms.CONTENT_LOCATION to notice.location,
            Mms.TRANSACTION_ID to notice.transaction,
            Mms.MMS_VERSION to notice.version,
            Mms.MESSAGE_SIZE to notice.size,
            Mms.EXPIRY to notice.expires(now),
            Mms.SUBSCRIPTION_ID to sim,
        )
        putSubject(values, notice.subject)
        val uri = insert(Mms.Inbox.CONTENT_URI, values) ?: return null
        insertAddress(uri.lastPathSegment!!.toLong(), sender, MMS_FROM)
        return uri
    }
}

// What Android's own code uses when nothing is known about the sender
const val UNKNOWN_SENDER = "Unknown"

// % and _ mean "anything" to SQLite
fun escapeLike(words: String) = words.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_")

// For GLOB: something in it that is not one of the 127 signs of ASCII
private const val OTHER_LETTERS = "*[^\u0001-\u007F]*"

// Subjects of MMS are kept as if each byte was a letter
fun decode(text: String, charset: Int): String = if (charset == MMS_UTF8) String(text.toByteArray(Charsets.ISO_8859_1), Charsets.UTF_8) else text
