package messages.app

import android.Manifest.permission.READ_CONTACTS
import android.Manifest.permission.READ_SMS
import android.app.Activity
import android.net.Uri
import android.os.Looper
import android.provider.ContactsContract
import android.provider.Telephony.Sms
import androidx.test.core.app.ApplicationProvider
import java.io.File
import java.time.Duration
import kotlinx.coroutines.runBlocking
import messages.app.data.BackupResult
import messages.app.data.Key
import messages.app.data.MMS_WAITING
import messages.app.data.Outcome
import messages.app.data.Shelf
import messages.app.data.State
import messages.app.data.parseNotice
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

private const val ANNA = "+358401111111"
private const val BEN = "+358402222222"

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], shadows = [FakeSms::class])
class StoreTest {
    private lateinit var app: MessagesApp
    private val now = System.currentTimeMillis()

    @Before
    fun start() {
        FakeTelephony.install()
        app = ApplicationProvider.getApplicationContext()
        shadowOf(app).grantPermissions(READ_SMS)
    }

    private fun waitFor(condition: () -> Boolean) {
        val end = System.currentTimeMillis() + 10_000
        while (!condition()) {
            assertTrue("Took too long", System.currentTimeMillis() < end)
            // The clock stands still in tests, and the app waits a moment before it reads the list again
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(50))
            Thread.sleep(10)
        }
    }

    @Test
    fun `conversations with unread, drafts and failed ones`() {
        FakeTelephony.sms(ANNA, "Old", now - 9000)
        FakeTelephony.sms(ANNA, "New", now - 5000, read = false)
        FakeTelephony.sms(BEN, "Lost", now - 3000, Sms.MESSAGE_TYPE_FAILED)
        FakeTelephony.sms("Posti", "Unfinished", now, Sms.MESSAGE_TYPE_DRAFT)
        val (draft, ben, anna) = app.store.conversations()
        assertEquals("Unfinished", draft.draft)
        assertTrue(ben.isFailed)
        assertEquals(listOf(ANNA), anna.addresses)
        assertEquals("New", anna.text)
        assertEquals(1, anna.unread)
        assertFalse(anna.isFailed)
        app.store.markRead(anna.id)
        assertEquals(0, app.store.conversations().last().unread)
    }

    @Test
    fun `sms and mms are in one row, page by page`() {
        for (i in 0 until 5) FakeTelephony.sms(ANNA, "Text $i", now - 60_000 * i)
        FakeTelephony.mms(listOf(ANNA), ANNA, "Picture words", now - 90_000)
        val thread = FakeTelephony.threadOf(listOf(ANNA))
        val all = app.store.messages(thread, 10, isGroup = false)
        assertEquals(listOf("Text 0", "Text 1", "Picture words", "Text 2", "Text 3", "Text 4"), all.messages.map { it.text })
        assertFalse(all.hasMore)
        val some = app.store.messages(thread, 3, isGroup = false)
        assertEquals(3, some.messages.size)
        assertTrue(some.hasMore)
    }

    @Test
    fun `search takes signs as they are and knows large umlauts`() {
        FakeTelephony.sms(ANNA, "Äiti soitti", now - 3000)
        FakeTelephony.sms(ANNA, "100% sure", now - 2000)
        FakeTelephony.sms(ANNA, "1000 times", now - 1000)
        FakeTelephony.mms(listOf(BEN), BEN, "It is äiti", now)
        assertEquals(setOf("Äiti soitti", "It is äiti"), app.store.find("äiti", null).map { it.message.text }.toSet())
        assertEquals(listOf("100% sure"), app.store.find("100%", null).map { it.message.text })
        assertTrue(app.store.find("äiti", FakeTelephony.threadOf(listOf(BEN))).single().message.key.isMms)
        // With or without the accents, on either side
        assertEquals(2, app.store.find("AITI", null).size)
        FakeTelephony.sms(ANNA, "Jose [came] *late*?", now)
        for (words in listOf("josé", "[came]", "*late*?")) assertEquals(1, app.store.find(words, null).size)
        assertTrue(app.store.find("came*", null).isEmpty())
        // The accent as a sign of its own
        FakeTelephony.sms(BEN, "Jose\u0301 Maria", now)
        assertEquals(1, app.store.find("jose maria", null).size)
        // Nobody waits for it any more
        assertTrue(app.store.find("aiti", null) { false }.isEmpty())
    }

    @Test
    fun `what arrives after deleting stays`() {
        FakeTelephony.sms(ANNA, "One", now - 2000)
        FakeTelephony.sms(ANNA, "Two", now - 1000)
        val thread = FakeTelephony.threadOf(listOf(ANNA))
        val late = FakeTelephony.sms(ANNA, "Late", now + 5000, read = false)
        val keys = app.store.keysOf(listOf(thread), now)
        assertEquals(2, keys.size)
        app.store.delete(keys)
        assertEquals(1, FakeTelephony.count("sms"))
        assertNotNull(app.store.sms(late))
        assertFalse(app.store.isEmpty(thread))
    }

    @Test
    fun `undo keeps the messages, finish deletes them and forgets the marks`() {
        FakeTelephony.sms(ANNA, "One", now)
        val thread = FakeTelephony.threadOf(listOf(ANNA))
        app.settings.pin(listOf(thread), true)
        app.library.refresh()
        waitFor { app.library.conversations(Shelf.LIST)?.size == 1 }

        val first = app.library.removeConversations(listOf(thread))
        assertEquals(0, app.library.conversations(Shelf.LIST)?.size)
        app.library.undo(first)
        app.library.finish(first)
        assertEquals(1, app.library.conversations(Shelf.LIST)?.size)
        assertEquals(1, FakeTelephony.count("sms"))

        app.library.finish(app.library.removeConversations(listOf(thread)))
        waitFor { FakeTelephony.count("sms") == 0 && app.settings.pinned.isEmpty() }
        waitFor { app.library.all?.isEmpty() == true }
    }

    @Test
    fun `drafts are changed, not collected`() {
        val thread = FakeTelephony.threadOf(listOf(ANNA))
        app.store.noteDraft(thread, "One")
        assertEquals("One", app.store.draft(thread))
        app.store.saveDraft(thread, ANNA)
        app.store.noteDraft(thread, "Two")
        app.store.saveDraft(thread, ANNA)
        assertEquals("Two", app.store.draft(thread))
        assertEquals(1, FakeTelephony.count("sms"))
        app.store.noteDraft(thread, " ")
        app.store.saveDraft(thread, ANNA)
        assertEquals(0, FakeTelephony.count("sms"))
        // Android has removed the empty conversation, so the next draft needs a new one
        app.store.noteDraft(thread, "Three")
        app.store.saveDraft(thread, ANNA)
        assertEquals("Three", app.store.conversations().single().draft)
    }

    @Test
    fun `the list doesn't show deleted words`() {
        FakeTelephony.sms(ANNA, "One", now - 9000)
        FakeTelephony.sms(ANNA, "Two", now - 6000)
        val three = FakeTelephony.sms(ANNA, "Three", now - 3000)
        app.store.delete(listOf(Key(false, three)))
        assertEquals("Two", app.store.conversations().single().text)
        FakeTelephony.sms(ANNA, "Four", now - 2000)
        FakeTelephony.sms(ANNA, "Five", now - 1000)
        app.store.delete(app.store.messages(1, 2, false).messages.map { it.key })
        assertEquals("Two", app.store.conversations().single().text)
    }

    @Test
    fun `a message is saved before it is sent, and each part counts`() {
        val uri = app.sender.send(ANNA, "Hello", -1)!!.uri
        val id = uri.lastPathSegment!!.toLong()
        val time = app.store.sms(id)!!.date
        assertEquals(State.SENDING, app.store.sms(id)!!.state)
        app.sender.sent(uri, Activity.RESULT_OK, isLast = false, time = time)
        assertEquals(State.SENDING, app.store.sms(id)!!.state)
        app.sender.sent(uri, Activity.RESULT_OK, isLast = true, time = time)
        assertEquals(State.SENT, app.store.sms(id)!!.state)
        app.sender.delivered(uri, Sms.STATUS_COMPLETE)
        assertEquals(State.DELIVERED, app.store.sms(id)!!.state)
    }

    @Test
    fun `one failed part fails the message, whatever comes after`() {
        val uri = app.sender.send(ANNA, "Hello", -1)!!.uri
        val id = uri.lastPathSegment!!.toLong()
        val time = app.store.sms(id)!!.date
        assertTrue(app.sender.sent(uri, 4, isLast = false, time = time))
        assertFalse(app.sender.sent(uri, 4, isLast = false, time = time))
        app.sender.sent(uri, Activity.RESULT_OK, isLast = true, time = time)
        val message = app.store.sms(id)!!
        assertEquals(State.FAILED, message.state)
        assertEquals(4, message.error)
        Thread.sleep(5)
        app.sender.again(message, -1)
        assertEquals(State.SENDING, app.store.sms(id)!!.state)
        // A late report about the first try
        assertFalse(app.sender.sent(uri, 4, isLast = false, time = time))
        assertEquals(State.SENDING, app.store.sms(id)!!.state)
    }

    @Test
    fun `a message the phone forgot counts as not sent, unless it was`() {
        val id = FakeTelephony.sms(ANNA, "Old", now - 3_600_000, Sms.MESSAGE_TYPE_OUTBOX)
        val fresh = FakeTelephony.sms(ANNA, "Fresh", now, Sms.MESSAGE_TYPE_OUTBOX)
        app.sender.findStale()
        assertEquals(State.FAILED, app.store.sms(id)!!.state)
        assertEquals(State.SENDING, app.store.sms(fresh)!!.state)
        app.sender.sent(Uri.parse("content://sms/$id"), Activity.RESULT_OK, isLast = true, time = now - 3_600_000)
        assertEquals(State.SENT, app.store.sms(id)!!.state)
    }

    @Test
    fun `a waiting message goes out, or comes back, never both`() {
        val sent = app.sender.queue(ANNA, "One", -1)!!
        val id = sent.lastPathSegment!!.toLong()
        assertEquals("${Sms.MESSAGE_TYPE_QUEUED}", FakeTelephony.column("sms", id, "type"))
        assertTrue(app.sender.release(sent)!!.isAccepted)
        assertEquals("${Sms.MESSAGE_TYPE_OUTBOX}", FakeTelephony.column("sms", id, "type"))
        assertNull(app.sender.release(sent))
        assertFalse(app.sender.takeBack(sent))
        assertNotNull(app.store.sms(id))

        val back = app.sender.queue(ANNA, "Two", -1)!!
        assertTrue(app.sender.takeBack(back))
        assertNull(app.sender.release(back))
        assertEquals(1, FakeTelephony.count("sms"))

        // The phone stopped while it was waiting
        val left = app.sender.queue(ANNA, "Three", -1)!!
        app.sender.findStale(System.currentTimeMillis() + 1)
        assertEquals(State.FAILED, app.store.sms(left.lastPathSegment!!.toLong())!!.state)
    }

    @Test
    fun `marked as unread is only the last one that was received`() {
        FakeTelephony.sms(ANNA, "One", now - 9000)
        FakeTelephony.sms(ANNA, "Two", now - 6000)
        FakeTelephony.sms(ANNA, "Mine", now - 3000, Sms.MESSAGE_TYPE_SENT)
        FakeTelephony.sms(BEN, "Mine too", now, Sms.MESSAGE_TYPE_SENT)
        val thread = FakeTelephony.threadOf(listOf(ANNA))
        assertTrue(app.store.markUnread(thread))
        assertEquals(listOf("Two"), app.store.unreadMessages(thread, false).map { it.text })
        assertFalse(app.store.markUnread(FakeTelephony.threadOf(listOf(BEN))))
    }

    @Test
    fun `who is unknown and was never answered has another list`() {
        Robolectric.buildContentProvider(FakeContacts::class.java).create(ContactsContract.AUTHORITY)
        shadowOf(app).grantPermissions(READ_CONTACTS)
        val emma = "+447700900142"
        FakeTelephony.sms(emma, "I am in the contacts", now - 5000)
        FakeTelephony.sms(ANNA, "Known because of the answer", now - 4000)
        FakeTelephony.sms(ANNA, "Hi", now - 3000, Sms.MESSAGE_TYPE_SENT)
        FakeTelephony.sms(BEN, "You have won", now - 2000)
        fun shelf(shelf: Shelf) = app.library.conversations(shelf).orEmpty().map { it.addresses.single() }
        app.library.refresh()
        waitFor { shelf(Shelf.LIST).size == 3 }

        app.settings.separatesStrangers = true
        app.library.refresh()
        waitFor { shelf(Shelf.STRANGERS) == listOf(BEN) }
        assertEquals(listOf(ANNA, emma), shelf(Shelf.LIST))
        val ben = FakeTelephony.threadOf(listOf(BEN))
        app.settings.archive(listOf(ben), true)
        assertEquals(listOf(BEN), shelf(Shelf.ARCHIVE))
        app.settings.archive(listOf(ben), false)
        app.settings.trust(listOf(ben), true)
        assertTrue(shelf(Shelf.STRANGERS).isEmpty())
        assertEquals(3, shelf(Shelf.LIST).size)
    }

    @Test
    fun `the backup sees when something came or went`() {
        val empty = app.store.mark()
        val id = FakeTelephony.sms(ANNA, "One", now, read = false)
        val one = app.store.mark()
        assertNotEquals(empty, one)
        app.store.markRead(FakeTelephony.threadOf(listOf(ANNA)))
        assertEquals(one, app.store.mark())
        FakeTelephony.sms(ANNA, "Two", now)
        app.store.delete(listOf(Key(false, id)))
        assertNotEquals(one, app.store.mark())
    }

    @Test
    fun `the same notice twice is one message`() {
        val data = byteArrayOf(0x8C.toByte(), 0x82.toByte(), 0x98.toByte()) + "T1".toByteArray() + byteArrayOf(0, 0x83.toByte()) + "http://x/1".toByteArray() + 0
        val notice = parseNotice(data)!!
        assertNotNull(app.store.saveWaiting(notice, -1, now))
        assertNull(app.store.saveWaiting(notice, -1, now))
        assertEquals("$MMS_WAITING", FakeTelephony.column("pdu", 1, "m_type"))
        assertTrue(app.store.messages(app.store.threadOfMms(1)!!, 10, false).messages.single().isWaiting)
    }

    private fun run(work: () -> Unit): Outcome {
        work()
        waitFor { app.backup.outcome != null }
        return app.backup.outcome!!.also { app.backup.outcome = null }
    }

    @Test
    fun `stars are in Android's store and in a backup`() {
        val sms = Key(false, FakeTelephony.sms(ANNA, "The door code", 1_700_000_000_000))
        val mms = Key(true, FakeTelephony.mms(listOf(ANNA, BEN), BEN, "The address", 1_700_000_100_000))
        FakeTelephony.sms(ANNA, "Nothing special", 1_700_000_200_000)
        assertFalse(app.store.hasStarred())
        val before = app.store.mark()
        assertTrue(app.store.star(sms, true))
        assertTrue(app.store.star(mms, true))
        assertTrue(app.store.hasStarred())
        // So that the next automatic backup has them
        assertNotEquals(before, app.store.mark())
        assertEquals(listOf(mms, sms), app.store.starred().map { it.message.key })
        assertEquals(listOf("The address", "The door code"), app.store.starred().map { it.message.text })
        assertTrue(app.store.starred().all { it.message.isStarred })
        assertEquals(listOf(ANNA, BEN), app.store.starred().first().addresses)

        val file = Uri.fromFile(File(app.cacheDir, "stars.json").apply { createNewFile() })
        assertEquals(Outcome(false, 3), run { app.backup.save(file) })
        app.store.delete(listOf(sms, mms))
        assertFalse(app.store.hasStarred())
        assertEquals(Outcome(true, 2, known = 1), run { app.backup.load(file) })
        assertEquals(listOf("The address", "The door code"), app.store.starred().map { it.message.text })
        for (one in app.store.starred()) assertTrue(app.store.star(one.message.key, false))
        assertTrue(app.store.starred().isEmpty())
        // Gone meanwhile
        assertFalse(app.store.star(Key(false, 9_999), true))
    }

    @Test
    fun `export and import give the same messages back, once`() {
        FakeTelephony.sms(ANNA, "Line 1\nLine 2 \"quoted\" \\ 😀", now - 5000)
        FakeTelephony.sms(BEN, "Sent", now - 4000, Sms.MESSAGE_TYPE_SENT)
        val picture = FakeTelephony.mms(listOf(ANNA), ANNA, "With words", now - 3000)
        val part = app.contentResolver.insert(Uri.parse("content://mms/$picture/part"), android.content.ContentValues().apply { put("ct", "image/png") })!!
        app.contentResolver.openOutputStream(part)!!.use { it.write(byteArrayOf(1, 2, 3)) }
        // A contact card is a file, although its type begins with "text"
        val card = app.contentResolver.insert(Uri.parse("content://mms/$picture/part"), android.content.ContentValues().apply { put("ct", "text/x-vcard") })!!
        app.contentResolver.openOutputStream(card)!!.use { it.write("BEGIN:VCARD".toByteArray()) }
        val before = app.store.conversations().associate { it.addresses to app.store.messages(it.id, 10, false).messages.map { m -> Triple(m.text, m.date, m.state) } }

        val file = Uri.fromFile(File(app.cacheDir, "backup.json").apply { createNewFile() })
        assertEquals(Outcome(false, 3), run { app.backup.save(file) })
        assertEquals(Outcome(true, 0, known = 3), run { app.backup.load(file) })

        for (table in listOf("sms", "pdu", "part", "addr")) FakeTelephony.db.delete(table, null, null)
        assertEquals(Outcome(true, 3), run { app.backup.load(file) })
        assertEquals(before, app.store.conversations().associate { it.addresses to app.store.messages(it.id, 10, false).messages.map { m -> Triple(m.text, m.date, m.state) } })
        val files = app.store.messages(FakeTelephony.threadOf(listOf(ANNA)), 10, false).messages.first { it.key.isMms }.attachments
        assertEquals("BEGIN:VCARD", app.contentResolver.openInputStream(files.single { it.type == "text/x-vcard" }.uri)!!.use { it.readBytes() }.decodeToString())
        val image = files.single { it.isPicture }
        assertEquals(listOf<Byte>(1, 2, 3), app.contentResolver.openInputStream(image.uri)!!.use { it.readBytes() }.toList())
    }

    @Test
    fun `a file with a password`() {
        FakeTelephony.sms(ANNA, "Very secret", now - 5000)
        app.autoBackup.setPassword("correct horsé ")
        val file = File(app.cacheDir, "test.backup").apply { createNewFile() }
        val uri = Uri.fromFile(file)
        assertEquals(Outcome(false, 1), run { app.backup.save(uri, isSealed = true) })
        assertFalse(file.readBytes().toString(Charsets.ISO_8859_1).contains("secret"))
        // The password itself is not kept
        assertFalse("horse" in app.settings.backupKey)
        // This phone needs no password for its own files
        assertEquals(Outcome(true, 0, known = 1), run { app.backup.load(uri) })

        // Another phone
        app.autoBackup.setPassword(null)
        FakeTelephony.db.delete("sms", null, null)
        app.backup.load(uri)
        waitFor { app.backup.asks != null && app.backup.progress == null }
        assertNull(app.backup.asks!!.tried)
        app.backup.load(uri, "wrong horse")
        waitFor { app.backup.asks?.tried == "wrong horse" && app.backup.progress == null }
        assertNull(app.backup.outcome)
        assertEquals(0, FakeTelephony.count("sms"))
        // The accent as a sign of its own
        assertEquals(Outcome(true, 1), run { app.backup.load(uri, "correct horse\u0301") })
        assertNull(app.backup.asks)
    }

    @Test
    fun `automatic backup into a folder, without and with a password`() {
        fun backUp(always: Boolean = false) = runBlocking { app.autoBackup.run(always) }
        FakeTelephony.sms(ANNA, "Very secret", now - 5000)
        FakeFolder.install()
        app.settings.backupFolder = FakeFolder.TREE
        assertEquals(BackupResult.DONE, backUp())
        val open = FakeFolder.files.entries.single()
        assertTrue(open.key.endsWith(".json"))
        assertTrue("Very secret" in open.value.readText())
        // Nothing has changed
        backUp()
        assertEquals(1, FakeFolder.files.size)

        // The next one comes although no message did
        app.autoBackup.setPassword("correct horse")
        assertEquals(BackupResult.DONE, backUp())
        val sealed = FakeFolder.files.entries.single { it.key.endsWith(".backup") }
        assertEquals("application/octet-stream", FakeFolder.types[sealed.key])
        assertFalse("secret" in sealed.value.readText(Charsets.ISO_8859_1))
        assertEquals(2, FakeFolder.files.size)
        assertFalse(app.settings.backupFailed)
        // Nothing readable is left behind on the way
        assertTrue(app.cacheDir.listFiles().orEmpty().none { it.name.startsWith("backup") })

        FakeTelephony.db.delete("sms", null, null)
        assertEquals(Outcome(true, 1), run { app.backup.load(Uri.fromFile(sealed.value)) })

        // Never without a password because the key is damaged
        app.settings.backupKey = "x"
        assertEquals(BackupResult.FAILED, backUp(always = true))
        assertEquals(2, FakeFolder.files.size)
    }

    @Test
    fun `the XML of other apps, and files that are none`() {
        val file = File(app.cacheDir, "backup.xml")
        file.writeText(
            """<?xml version='1.0' encoding='UTF-8' standalone='yes' ?>
            <smses count="2">
              <sms protocol="0" address="$ANNA" date="1700000000000" type="1" subject="null" body="Hi &amp; bye" service_center="null" read="1" status="-1" locked="0" date_sent="1699999999000" />
              <sms address="$ANNA" type="1" body="No date" />
              <mms date="1700000000000"><parts><part ct="text/plain" text="x" /></parts></mms>
            </smses>""",
        )
        assertEquals(Outcome(true, 1, skipped = 1, failed = 1), run { app.backup.load(Uri.fromFile(file)) })
        assertEquals("Hi & bye", app.store.sms(1)!!.text)
        file.writeText("hello")
        assertTrue(run { app.backup.load(Uri.fromFile(file)) }.isBroken)
        file.writeText("[{\"backupType\":\"sms\",")
        assertTrue(run { app.backup.load(Uri.fromFile(file)) }.isBroken)
    }

    @Test
    fun `many messages`() {
        FakeTelephony.db.beginTransaction()
        for (i in 0 until 50_000) FakeTelephony.db.execSQL("INSERT INTO sms (thread_id, address, body, date, type, read) VALUES (1, '$ANNA', 'Text $i', ${now - i * 1000L}, 1, 1)")
        FakeTelephony.db.setTransactionSuccessful()
        FakeTelephony.db.endTransaction()
        val begin = System.nanoTime()
        assertEquals(200, app.store.messages(1, 200, false).messages.size)
        assertTrue("Reading one page must not depend on how many there are", System.nanoTime() - begin < 2_000_000_000)
        assertEquals(Key(false, 1), app.store.messages(1, 1, false).messages.single().key)
        // The slowest search: nothing is found, and every text has other letters in it
        FakeTelephony.db.execSQL("UPDATE sms SET body = body || ' hyvää yötä, nähdään huomenna taas samassa paikassa kello kuusi'")
        val asked = System.nanoTime()
        assertTrue(app.store.find("zebra", null).isEmpty())
        val took = (System.nanoTime() - asked) / 1_000_000
        println("Search in 50,000 messages: $took ms")
        assertTrue("Search took $took ms", took < 3_000)
    }
}
