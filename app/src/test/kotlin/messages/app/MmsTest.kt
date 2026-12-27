package messages.app

import android.Manifest.permission.READ_SMS
import android.app.Activity
import android.telephony.SmsManager
import androidx.test.core.app.ApplicationProvider
import java.io.ByteArrayOutputStream
import java.io.File
import messages.app.data.MmsNotice
import messages.app.data.confirmation
import messages.app.data.parseMms
import messages.app.data.parseNotice
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

private const val ANNA = "+358401111111"
private const val BEN = "+358402222222"
private const val ME = "+358409999999"

// Loading picture messages, from the notice to the pictures in the store
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], shadows = [FakeSms::class])
class MmsTest {
    private lateinit var app: MessagesApp
    private val picture = ByteArray(300) { it.toByte() }

    @Before
    fun start() {
        FakeTelephony.install()
        app = ApplicationProvider.getApplicationContext()
        shadowOf(app).grantPermissions(READ_SMS)
    }

    private fun bytes(vararg values: Int) = ByteArray(values.size) { values[it].toByte() }

    private fun text(words: String) = words.toByteArray() + 0

    // 7 bits in each byte
    private fun varied(number: Int) = if (number < 0x80) bytes(number) else bytes(number shr 7 or 0x80, number and 0x7F)

    private fun part(headers: ByteArray, data: ByteArray) = varied(headers.size) + varied(data.size) + headers + data

    // As a phone company sends it: a plan of the page, words and a picture
    private fun message(to: List<String> = listOf(ME), id: String = "m1@company"): ByteArray = ByteArrayOutputStream().apply {
        write(bytes(0x8C, 0x84, 0x98) + text("T9"))
        write(bytes(0x8D, 0x92, 0x8B) + text(id))
        write(bytes(0x85, 4, 0x65, 0x53, 0xF1, 0x00))
        val from = bytes(0x80) + text("$ANNA/TYPE=PLMN")
        write(bytes(0x89, from.size) + from)
        for (number in to) write(bytes(0x97) + text("$number/TYPE=PLMN"))
        val subject = bytes(0xEA) + text("Yötä")
        write(bytes(0x96, subject.size) + subject)
        write(bytes(0x99, 0x80))
        val content = bytes(0xB3, 0x89) + text("application/smil") + bytes(0x8A) + text("<plan>")
        write(bytes(0x84, content.size) + content)
        write(3)
        write(part(text("application/smil") + bytes(0xC0) + text("\"<plan>"), "<smil/>".toByteArray()))
        write(part(bytes(3, 0x83, 0x81, 0xEA) + bytes(0x8E) + text("words.txt"), "Hyvää huomenta 😀".toByteArray()))
        write(part(bytes(0x9E, 0xC0) + text("\"<p1>") + bytes(0x8E) + text("lake.jpg"), picture))
    }.toByteArray()

    private fun notice(): MmsNotice = parseNotice(bytes(0x8C, 0x82, 0x98) + text("T1") + bytes(0x8D, 0x92, 0x83) + text("http://x/1"))!!

    @Test
    fun `a message is taken apart`() {
        val message = parseMms(message())!!
        assertEquals(ANNA, message.from)
        assertEquals(listOf(ME), message.to)
        assertEquals("Yötä", message.subject)
        assertEquals("m1@company", message.id)
        assertEquals("T9", message.transaction)
        assertEquals(0x6553F100L, message.date)
        assertTrue(message.isComplete)
        assertEquals(listOf("application/smil", "text/plain", "image/jpeg"), message.parts.map { it.type })
        assertEquals("Hyvää huomenta 😀", message.parts[1].text)
        assertEquals("lake.jpg", message.parts[2].name)
        assertArrayEquals(picture, message.parts[2].data)
    }

    @Test
    fun `a broken message doesn't crash, and what is there is kept`() {
        val whole = message()
        for (length in whole.indices) parseMms(whole.copyOf(length))
        for (i in whole.indices) for (value in listOf(0, 1, 31, 127, 128, 255)) parseMms(whole.copyOf().also { it[i] = value.toByte() })
        assertNull(parseMms(ByteArray(0)))
        val cut = parseMms(whole.copyOf(whole.size - 100))!!
        assertFalse(cut.isComplete)
        assertEquals(200, cut.parts.last().data.size)
    }

    @Test
    fun `not more parts than a phone can take`() {
        val small = part(bytes(0x9E), bytes(1))
        val inner = varied(150) + ByteArray(150 * small.size) { small[it % small.size] }
        val data = bytes(0x8C, 0x84, 0x98) + text("T9") + bytes(0x8D, 0x92, 0x84, 0xA3, 3) + part(bytes(0xA3), inner) + part(bytes(0xA3), inner) + part(bytes(0xA3), inner)
        assertEquals(50, parseMms(data)!!.parts.size)
    }

    @Test
    fun `half a message is replaced, and one that was cut off is asked for again`() {
        val id = waiting()
        val whole = message()
        val first = load(id)
        File(app.cacheDir, "mms/$first").writeBytes(whole.copyOf(whole.size - 100))
        assertFalse(app.loader.loaded(id, first, Activity.RESULT_OK, 200, isAuto = true)!!.isLoaded)
        assertNotNull(app.store.waiting(id))
        // The phone stopped while it was being saved
        FakeTelephony.db.execSQL("INSERT INTO pdu (thread_id, date, msg_box, m_type, ct_l, tr_id) VALUES (1, 1, 1, 132, 'http://x/1', 'T1')")
        val second = load(id)
        File(app.cacheDir, "mms/$second").writeBytes(whole)
        val arrival = app.loader.loaded(id, second, Activity.RESULT_OK, 200, isAuto = true)!!
        assertTrue(arrival.isLoaded)
        assertEquals(1, FakeTelephony.count("pdu"))
        assertEquals(1, app.store.messages(arrival.thread, 10, false).messages.single().attachments.size)
    }

    @Test
    fun `an error of the company is no message`() {
        // "Message not found"
        assertNull(parseMms(bytes(0x8C, 0x84, 0x98) + text("T9") + bytes(0x8D, 0x92, 0x99, 0xE2, 0x84, 0xB3, 0)))
    }

    @Test
    fun `the answer to the company`() {
        assertArrayEquals(bytes(0x8C, 0x83, 0x98) + text("T1") + bytes(0x8D, 0x92, 0x95, 0x81), confirmation("T1", isLater = false))
        assertArrayEquals(bytes(0x8C, 0x85, 0x98) + text("T1") + bytes(0x8D, 0x92), confirmation("T1", isLater = true))
    }

    private fun shadow() = shadowOf(app.sender.manager(-1))

    // Returns the name of the file that Android would write into
    private fun load(id: Long): String {
        assertTrue(app.loader.load(id, isAuto = true))
        val params = shadow().lastDownloadedMultimediaMessageParams
        assertEquals("http://x/1", params.locationUrl)
        assertTrue(id in app.loader.loading)
        return params.contentUri.lastPathSegment!!
    }

    private fun waiting(): Long = app.store.saveWaiting(notice(), -1, System.currentTimeMillis())!!.lastPathSegment!!.toLong()

    @Test
    fun `loaded, saved once, and the company is told`() {
        val id = waiting()
        val name = load(id)
        // Not twice at the same time
        shadow().clearLastDownloadedMultimediaMessageParams()
        assertTrue(app.loader.load(id, isAuto = true))
        assertNull(shadow().lastDownloadedMultimediaMessageParams)

        val file = File(app.cacheDir, "mms/$name")
        file.writeBytes(message())
        val arrival = app.loader.loaded(id, name, Activity.RESULT_OK, 200, isAuto = true)!!
        assertTrue(arrival.isLoaded)
        assertFalse(file.exists())
        assertTrue(app.loader.loading.isEmpty())
        val saved = app.store.messages(arrival.thread, 10, false).messages.single()
        assertFalse(saved.isWaiting)
        assertFalse(saved.isRead)
        assertEquals("Yötä\nHyvää huomenta 😀", saved.text)
        val attachment = saved.attachments.single()
        assertEquals("image/jpeg", attachment.type)
        assertArrayEquals(picture, app.contentResolver.openInputStream(attachment.uri)!!.use { it.readBytes() })
        assertEquals(listOf(ANNA), app.store.addressesOf(arrival.thread))
        assertNotNull(shadow().lastSentMultimediaMessageParams)

        // Android tells it twice, or the company sends its notice again
        assertNull(app.loader.loaded(id, name, Activity.RESULT_OK, 200, isAuto = true))
        assertNull(app.store.saveWaiting(notice(), -1, System.currentTimeMillis()))
        assertNull(app.store.findWaiting(notice()))
        assertEquals(1, FakeTelephony.count("pdu"))
    }

    @Test
    fun `what didn't load can be tried again, what is gone can't`() {
        val id = waiting()
        val first = app.loader.loaded(id, load(id), SmsManager.MMS_ERROR_NO_DATA_NETWORK, 0, isAuto = true)!!
        assertFalse(first.isLoaded)
        assertTrue(id in app.loader.failed)
        assertTrue(app.store.messages(first.thread, 10, false).messages.single().isWaiting)
        assertEquals(id, app.store.findWaiting(notice()))

        // A file that is none
        val name = load(id)
        assertFalse(id in app.loader.failed)
        File(app.cacheDir, "mms/$name").writeText("<html>Sorry</html>")
        assertFalse(app.loader.loaded(id, name, Activity.RESULT_OK, 200, isAuto = true)!!.isLoaded)
        assertFalse(app.store.messages(first.thread, 10, false).messages.single().isGone)

        app.loader.loaded(id, load(id), SmsManager.MMS_ERROR_HTTP_FAILURE, 404, isAuto = true)
        assertTrue(app.store.messages(first.thread, 10, false).messages.single().isGone)
        assertNull(shadow().lastSentMultimediaMessageParams)
    }

    @Test
    fun `a message to several is a group, without me`() {
        val id = waiting()
        val saved = app.store.saveLoaded(id, app.store.waiting(id)!!, parseMms(message(to = listOf(ME, BEN)))!!, own = listOf("0409999999"))!!
        val thread = app.store.threadOfMms(saved)!!
        assertEquals(setOf(ANNA, BEN), app.store.addressesOf(thread).toSet())
        assertEquals(ANNA, app.store.messages(thread, 10, isGroup = true).messages.single().address)
        assertNull(app.store.waiting(id))
    }

    @Test
    fun `the same message under another notice is saved once`() {
        val first = waiting()
        app.store.saveLoaded(first, app.store.waiting(first)!!, parseMms(message())!!, emptyList())
        val other = parseNotice(bytes(0x8C, 0x82, 0x98) + text("T2") + bytes(0x8D, 0x92, 0x83) + text("http://x/2"))!!
        val second = app.store.saveWaiting(other, -1, System.currentTimeMillis())!!.lastPathSegment!!.toLong()
        app.store.saveLoaded(second, app.store.waiting(second)!!, parseMms(message())!!, emptyList())
        assertEquals(1, FakeTelephony.count("pdu"))
    }
}
