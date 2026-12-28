package messages.app

import android.content.ContentProvider
import android.content.ContentUris
import android.content.ContentValues
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.Telephony.Mms
import android.provider.Telephony.MmsSms
import android.provider.Telephony.Sms
import androidx.core.content.FileProvider
import java.io.File
import org.robolectric.Robolectric
import org.robolectric.shadows.ShadowLog

// Stands in for Android's store of messages. A real database, so what the app asks for must be right SQL.
class FakeTelephony : ContentProvider() {
    companion object {
        lateinit var db: SQLiteDatabase

        fun install() {
            // The log of the app belongs into the report of a failed test
            ShadowLog.stream = System.out
            // It remembers where the files of the app are, but each test has a folder of its own
            FileProvider::class.java.getDeclaredField("sCache").apply { isAccessible = true }.let { (it.get(null) as MutableMap<*, *>).clear() }
            db = SQLiteDatabase.create(null).apply {
                execSQL("CREATE TABLE addresses (_id INTEGER PRIMARY KEY AUTOINCREMENT, address TEXT)")
                execSQL("CREATE TABLE threads (_id INTEGER PRIMARY KEY AUTOINCREMENT, recipient_ids TEXT, date INTEGER DEFAULT 0, snippet TEXT, snippet_cs INTEGER DEFAULT 0, message_count INTEGER DEFAULT 0)")
                execSQL(
                    "CREATE TABLE sms (_id INTEGER PRIMARY KEY AUTOINCREMENT, thread_id INTEGER, address TEXT, date INTEGER, date_sent INTEGER DEFAULT 0, protocol INTEGER, " +
                        "read INTEGER DEFAULT 0, status INTEGER DEFAULT -1, type INTEGER, reply_path_present INTEGER, subject TEXT, body TEXT, service_center TEXT, " +
                        "locked INTEGER DEFAULT 0, sub_id INTEGER DEFAULT -1, error_code INTEGER DEFAULT -1, creator TEXT, seen INTEGER DEFAULT 0)",
                )
                execSQL(
                    "CREATE TABLE pdu (_id INTEGER PRIMARY KEY AUTOINCREMENT, thread_id INTEGER, date INTEGER, date_sent INTEGER DEFAULT 0, msg_box INTEGER, read INTEGER DEFAULT 0, " +
                        "sub TEXT, sub_cs INTEGER, ct_t TEXT, ct_l TEXT, exp INTEGER, m_cls TEXT, m_type INTEGER, v INTEGER, m_size INTEGER, rr INTEGER, d_rpt INTEGER, " +
                        "st INTEGER, tr_id TEXT, m_id TEXT, locked INTEGER DEFAULT 0, sub_id INTEGER DEFAULT -1, seen INTEGER DEFAULT 0, creator TEXT, text_only INTEGER DEFAULT 0)",
                )
                execSQL("CREATE TABLE addr (_id INTEGER PRIMARY KEY AUTOINCREMENT, msg_id INTEGER, address TEXT, type INTEGER, charset INTEGER)")
                execSQL(
                    "CREATE TABLE part (_id INTEGER PRIMARY KEY AUTOINCREMENT, mid INTEGER, seq INTEGER DEFAULT 0, ct TEXT, name TEXT, chset INTEGER, cd TEXT, fn TEXT, " +
                        "cid TEXT, cl TEXT, ctt_s INTEGER, ctt_t TEXT, _data TEXT, text TEXT)",
                )
            }
            for (authority in listOf("sms", "mms", "mms-sms")) Robolectric.buildContentProvider(FakeTelephony::class.java).create(authority)
        }

        fun threadOf(addresses: Collection<String>): Long {
            val ids = addresses.map { address ->
                db.rawQuery("SELECT _id FROM addresses WHERE address = ?", arrayOf(address)).use { if (it.moveToFirst()) it.getLong(0) else null }
                    ?: db.insert("addresses", null, ContentValues().apply { put("address", address) })
            }.sorted().joinToString(" ")
            return db.rawQuery("SELECT _id FROM threads WHERE recipient_ids = ?", arrayOf(ids)).use { if (it.moveToFirst()) it.getLong(0) else null }
                ?: db.insert("threads", null, ContentValues().apply { put("recipient_ids", ids) })
        }

        fun sms(address: String, body: String, date: Long, type: Int = Sms.MESSAGE_TYPE_INBOX, read: Boolean = true, status: Int = Sms.STATUS_NONE): Long =
            db.insert("sms", null, ContentValues().apply {
                put("thread_id", threadOf(listOf(address)))
                put("address", address)
                put("body", body)
                put("date", date)
                put("type", type)
                put("status", status)
                put("read", if (read) 1 else 0)
            }).also { refresh(threadOf(listOf(address))) }

        // As Android has it: drafts are not counted but shown, dates are in whole seconds, and it is only written when
        // Android thinks of it
        fun refresh(thread: Long? = null) {
            db.execSQL(
                "UPDATE threads SET message_count = (SELECT COUNT(*) FROM sms WHERE thread_id = threads._id AND type != 3) + (SELECT COUNT(*) FROM pdu WHERE thread_id = threads._id), " +
                    "date = MAX(IFNULL((SELECT MAX(date) FROM sms WHERE thread_id = threads._id), 0) / 1000, IFNULL((SELECT MAX(date) FROM pdu WHERE thread_id = threads._id), 0)) * 1000, " +
                    "snippet = (SELECT words FROM (SELECT date / 1000 AS at, body AS words, thread_id FROM sms UNION ALL SELECT date, sub, thread_id FROM pdu) " +
                    "WHERE thread_id = threads._id ORDER BY at DESC LIMIT 1)" + if (thread == null) "" else " WHERE _id = $thread",
            )
        }

        private fun removeEmpty() = db.execSQL("DELETE FROM threads WHERE _id NOT IN (SELECT thread_id FROM sms) AND _id NOT IN (SELECT thread_id FROM pdu)")

        fun mms(people: List<String>, from: String, text: String, date: Long): Long {
            val id = db.insert("pdu", null, ContentValues().apply {
                put("thread_id", threadOf(people))
                put("date", date / 1000)
                put("msg_box", Mms.MESSAGE_BOX_INBOX)
                put("m_type", 132)
                put("read", 1)
            })
            db.insert("addr", null, ContentValues().apply { put("msg_id", id); put("address", from); put("type", 137) })
            db.insert("part", null, ContentValues().apply { put("mid", id); put("ct", "text/plain"); put("text", text) })
            refresh(threadOf(people))
            return id
        }

        fun count(table: String): Int = db.rawQuery("SELECT COUNT(*) FROM $table", null).use { it.moveToFirst(); it.getInt(0) }

        fun column(table: String, id: Long, column: String): String? =
            db.rawQuery("SELECT $column FROM $table WHERE _id = $id", null).use { if (it.moveToFirst()) it.getString(0) else null }
    }

    private class Target(val table: String, val where: String? = null)

    private fun target(uri: Uri): Target {
        val path = uri.pathSegments
        val id = uri.lastPathSegment?.toLongOrNull()
        return when (uri.authority) {
            "sms" -> Target("sms", id?.let { "_id = $it" })
            "mms" -> when {
                path.firstOrNull() == "part" -> Target("part", id?.let { "_id = $it" })
                path.lastOrNull() == "part" -> Target("part", "mid = ${path[0]}")
                path.lastOrNull() == "addr" -> Target("addr", "msg_id = ${path[0]}")
                else -> Target("pdu", id?.let { "_id = $it" })
            }
            else -> when (path.firstOrNull()) {
                "canonical-addresses" -> Target("addresses")
                "conversations" -> Target("threads")
                else -> error("Unknown: $uri")
            }
        }
    }

    private fun both(a: String?, b: String?) = listOfNotNull(a, b).joinToString(" AND ") { "($it)" }.ifEmpty { null }

    private fun changed() = context!!.contentResolver.notifyChange(MmsSms.CONTENT_URI, null)

    override fun onCreate() = true

    override fun query(uri: Uri, projection: Array<String>?, selection: String?, selectionArgs: Array<String>?, sortOrder: String?): Cursor {
        // Android's own function for finding or making a conversation asks here
        if (uri.pathSegments.firstOrNull() == "threadID") {
            return db.rawQuery("SELECT ${threadOf(uri.getQueryParameters("recipient"))} AS _id", null)
        }
        val target = target(uri)
        return db.query(target.table, projection, both(target.where, selection), selectionArgs, null, null, sortOrder)
    }

    override fun insert(uri: Uri, values: ContentValues?): Uri {
        val row = ContentValues(values)
        val target = target(uri)
        when (target.table) {
            "sms" -> {
                if (!row.containsKey("thread_id")) row.put("thread_id", threadOf(listOf(row.getAsString("address"))))
                if (uri.lastPathSegment == "inbox") row.put("type", Sms.MESSAGE_TYPE_INBOX)
                if (uri.lastPathSegment == "draft") row.put("type", Sms.MESSAGE_TYPE_DRAFT)
            }
            "part" -> row.put("mid", uri.pathSegments[0].toLong())
            "addr" -> row.put("msg_id", uri.pathSegments[0].toLong())
        }
        val id = db.insertOrThrow(target.table, null, row)
        if (target.table == "sms" || target.table == "pdu") refresh(row.getAsLong("thread_id"))
        changed()
        return ContentUris.withAppendedId(if (target.table == "part") Mms.Part.CONTENT_URI else Uri.parse("content://${uri.authority}"), id)
    }

    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<String>?): Int {
        val target = target(uri)
        return db.update(target.table, values, both(target.where, selection), selectionArgs).also { changed() }
    }

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<String>?): Int {
        // "Look again at all conversations"
        if (uri.authority == "mms-sms") {
            removeEmpty()
            refresh()
            changed()
            return 0
        }
        val target = target(uri)
        val count = db.delete(target.table, both(target.where, selection), selectionArgs)
        removeEmpty()
        // Only with the number in the address does Android find the conversation again
        if (target.where != null) refresh()
        changed()
        return count
    }

    private fun file(uri: Uri) = File(context!!.filesDir, "part-${uri.lastPathSegment}")

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor = ParcelFileDescriptor.open(file(uri), ParcelFileDescriptor.parseMode(mode))

    override fun getType(uri: Uri): String? = null
}
