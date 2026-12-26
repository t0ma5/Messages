package messages.app

import android.content.Intent
import android.net.Uri
import android.provider.Telephony.Sms
import java.io.ByteArrayOutputStream
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import messages.app.data.canAnswer
import messages.app.data.escapeLike
import messages.app.data.findCode
import messages.app.data.findLinks
import messages.app.data.parseNotice
import messages.app.ui.dayName
import messages.app.ui.shortTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

// What needs no store and no screen
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = android.app.Application::class)
class WordsTest {
    @Test
    fun `codes are found`() {
        assertEquals("482913", findCode("Your code is 482913."))
        assertEquals("482913", findCode("482 913 is your verification code"))
        assertEquals("123456", findCode("G-123456 is your Google verification code."))
        assertEquals("7K2P9Q", findCode("Vahvistuskoodi: 7K2P9Q"))
        assertEquals("004512", findCode("Your code is\n\n@example.com #004512"))
        // The one next to the word, not the first one
        assertEquals("9921", findCode("Order 55512 is ready. PIN 9921"))
    }

    @Test
    fun `other numbers are not codes`() {
        assertNull(findCode("See you at 1830, bring 2000 candles"))
        assertNull(findCode("Your code gives you 1500 € off"))
        assertNull(findCode("Code? Call +358401234567"))
        assertNull(findCode("The opinion of 1234 people"))
        assertNull(findCode(""))
    }

    @Test
    fun `links end where they should`() {
        fun links(text: String) = findLinks(text).map { it.address }
        assertEquals(listOf("https://example.com/a?b=1"), links("Look: https://example.com/a?b=1."))
        assertEquals(listOf("https://www.example.com"), links("(www.example.com)"))
        assertEquals(listOf("https://posti.fi/x1"), links("Track posti.fi/x1, please"))
        assertTrue(links("I am ok.So are you. me@example.com").isEmpty())
        for (link in findLinks("a https://b.fi/c d")) assertEquals("https://b.fi/c", "a https://b.fi/c d".substring(link.range))
    }

    @Test
    fun `search words mean themselves`() = assertEquals("100\\% a\\_b \\\\", escapeLike("100% a_b \\"))

    @Test
    fun `names can't be answered`() {
        assertTrue(canAnswer("+358 40 1234567"))
        assertTrue(canAnswer("16400"))
        assertFalse(canAnswer("Posti"))
        assertFalse(canAnswer("DHL24"))
        assertFalse(canAnswer(""))
    }

    @Test
    fun `days and times`() {
        val today = LocalDate.of(2026, 12, 26)
        fun name(day: LocalDate) = dayName(day, today, "Today", "Yesterday")
        assertEquals("Today", name(today))
        assertEquals("Yesterday", name(today.minusDays(1)))
        assertEquals("Saturday, 21 November", name(LocalDate.of(2026, 11, 21)))
        assertEquals("21 November 2025", name(LocalDate.of(2025, 11, 21)))
        fun short(time: LocalDateTime) = shortTime(time.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli(), today, "Yesterday")
        assertEquals("9:05", short(today.atTime(9, 5)))
        assertEquals("Yesterday", short(today.minusDays(1).atTime(9, 5)))
        assertEquals("21 Nov", short(LocalDateTime.of(2026, 11, 21, 9, 5)))
    }

    @Test
    fun `other apps fill in who and what`() {
        fun request(address: String) = readRequest(Intent(Intent.ACTION_SENDTO, Uri.parse(address)))
        assertEquals(Request(listOf("+358401234567"), ""), request("smsto:+358401234567"))
        assertEquals(Request(listOf("+358401234567"), "Hi & bye"), request("sms:%2B358401234567?body=Hi%20%26%20bye"))
        assertEquals(Request(listOf("1", "2", "3"), ""), request("smsto:1;2,3,1"))
        assertEquals(Request(emptyList(), "Text"), readRequest(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, "Text")))
        assertNull(readRequest(Intent(Intent.ACTION_MAIN)))
    }

    @Test
    fun `delivery reports of both kinds of networks`() {
        assertEquals(Sms.STATUS_COMPLETE, simpleStatus(0, "3gpp"))
        assertEquals(Sms.STATUS_PENDING, simpleStatus(0x20, "3gpp"))
        assertEquals(Sms.STATUS_FAILED, simpleStatus(0x46, "3gpp"))
        assertEquals(Sms.STATUS_COMPLETE, simpleStatus(0x02 shl 16, "3gpp2"))
        assertEquals(Sms.STATUS_FAILED, simpleStatus(0x03 shl 24, "3gpp2"))
    }

    private fun text(words: String) = words.toByteArray() + 0

    // As a phone company sends it: type, transaction, version, from, subject, class, size, expiry, location
    private fun notice(): ByteArray {
        val from = byteArrayOf(0x80.toByte()) + text("+358401234567/TYPE=PLMN")
        val subject = byteArrayOf(0xEA.toByte()) + text("Hyvää yötä")
        return ByteArrayOutputStream().apply {
            write(byteArrayOf(0x8C.toByte(), 0x82.toByte(), 0x98.toByte()) + text("T123"))
            write(byteArrayOf(0x8D.toByte(), 0x92.toByte()))
            write(byteArrayOf(0x89.toByte(), from.size.toByte()) + from)
            write(byteArrayOf(0x96.toByte(), subject.size.toByte()) + subject)
            write(byteArrayOf(0x8A.toByte(), 0x80.toByte()))
            write(byteArrayOf(0x8E.toByte(), 2, 0x40, 0))
            write(byteArrayOf(0x88.toByte(), 5, 0x81.toByte(), 3, 0x03, 0xF4.toByte(), 0x80.toByte()))
            write(byteArrayOf(0x83.toByte()) + text("http://mms.example.com/T123"))
        }.toByteArray()
    }

    @Test
    fun `notice of a waiting picture message`() {
        val notice = parseNotice(notice())!!
        assertEquals("+358401234567", notice.from)
        assertEquals("Hyvää yötä", notice.subject)
        assertEquals("T123", notice.transaction)
        assertEquals("http://mms.example.com/T123", notice.location)
        assertEquals(0x4000L, notice.size)
        assertEquals(0x12, notice.version)
        assertEquals(1_000 + 259_200L, notice.expires(1_000_000))
    }

    @Test
    fun `a broken notice doesn't crash`() {
        val whole = notice()
        for (length in 0 until whole.size) parseNotice(whole.copyOf(length))
        for (i in whole.indices) for (value in listOf(0, 31, 127, 128, 255)) parseNotice(whole.copyOf().also { it[i] = value.toByte() })
        assertNull(parseNotice(ByteArray(0)))
        assertNotNull(parseNotice(whole))
    }
}
