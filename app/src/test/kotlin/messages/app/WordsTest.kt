package messages.app

import android.content.Intent
import android.net.Uri
import android.provider.Telephony.Sms
import java.io.ByteArrayOutputStream
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import messages.app.data.Sim
import messages.app.data.Stored
import messages.app.data.Thing
import messages.app.data.canAnswer
import messages.app.data.escapeLike
import messages.app.data.findCode
import messages.app.data.findLinks
import messages.app.data.findReaction
import messages.app.data.parseNotice
import messages.app.data.places
import messages.app.data.shortName
import messages.app.data.simple
import messages.app.data.tooOld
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
    fun `search signs mean themselves`() {
        assertEquals("100\\% a\\_b \\\\", escapeLike("100% a_b \\"))
        assertEquals("", simple("\u0301"))
        assertEquals("o o", simple("Ǿ ø"))
    }

    @Test
    fun `letters with and without accents are the same`() {
        fun found(text: String, words: String) = places(text, words).map { text.substring(it) }
        assertEquals(listOf("José"), found("Hi José", "jose"))
        assertEquals(listOf("Jose"), found("Hi Jose", "José"))
        // The accent as a sign of its own belongs to the letter before it
        assertEquals(listOf("Jose\u0301"), found("Jose\u0301 is here", "jose"))
        assertEquals(listOf("Äi", "äi"), found("Äiti, äiti", "ai"))
        assertEquals(listOf("Łód"), found("Łódź", "lod"))
        assertEquals(listOf("Ёл"), found("Ёлка", "ел"))
        // In Japanese it is another letter
        assertTrue(found("が", "か").isEmpty())
        assertEquals(listOf("각"), found("😀각", "각"))
        assertTrue(found("abc", "abcd").isEmpty())
        assertTrue(found("abc", "").isEmpty())
    }

    @Test
    fun `SIM cards by name, or by number if the names are no help`() {
        fun names(vararg names: String) = names.mapIndexed { i, name -> Sim(i + 7, i + 1, name) }.let { all -> all.map { shortName(it, all) } }
        assertEquals(listOf("Work", "Elisa"), names(" Work ", "Elisa"))
        assertEquals(listOf("Prepaid c…", "Home"), names("Prepaid card for trips", "Home"))
        assertEquals(listOf(null, null), names("Elisa", "elisa"))
        assertEquals(listOf(null, null), names("Work", " "))
        // Only different where it is cut off
        assertEquals(listOf(null, null), names("Telephone company one", "Telephone company two"))
    }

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

    private fun told(text: String) = findReaction(text)?.let { listOf(it.sign, it.text, it.thing, it.isRemoved) }

    @Test
    fun `reactions of iPhones`() {
        assertEquals(listOf("👍", "See you at six", Thing.TEXT, false), told("Liked “See you at six”"))
        assertEquals(listOf("😂", "Line 1\nLine 2", Thing.TEXT, false), told("Laughed at “Line 1\nLine 2”"))
        assertEquals(listOf("❤️", null, Thing.PICTURE, false), told("Loved an image"))
        assertEquals(listOf("🎉", "Done", Thing.TEXT, false), told("Reacted 🎉 to “Done”"))
        assertEquals(listOf("❤️", "Done", Thing.TEXT, true), told("Removed a heart from “Done”"))
        assertEquals(listOf("‼️", "Done", Thing.TEXT, false), told("Emphasized \"Done\""))
    }

    @Test
    fun `other words are not reactions`() {
        for (text in listOf("Liked it a lot", "Loved “Dune”, you should see it", "I liked “Dune”", "Reacted badly to “Dune”", "Removed him from “Friends”", "Liked", "")) assertNull(text, told(text))
    }

    @Test
    fun `old backups go, the new one and other files stay`() {
        fun name(day: Int) = "messages-backup-2026-12-%02d-101500.json".format(day)
        val files = (1..7).map { Stored(name(it), "$it") } + Stored("messages-backup-old.json", "a") + Stored("photo.jpg", "b")
        val made = files.map { it.name }.toSet()
        assertEquals(setOf("1", "2"), tooOld(files, made, files[6]).map { it.id }.toSet())
        // With a password now, and a storage app that adds an ending
        val sealed = Stored("messages-backup-2026-12-08-101500.backup", "8")
        val renamed = Stored("messages-backup-2026-12-08-101500.backup.bin", "9")
        assertTrue(renamed.isSame(sealed))
        assertEquals(setOf("1", "2", "3"), tooOld(files + renamed, made + sealed.name, sealed).map { it.id }.toSet())
        // Another phone uses the same folder
        assertTrue(tooOld(files, setOf(name(7)), files[6]).isEmpty())
        // The clock was wrong
        assertEquals(setOf("2"), tooOld(files, made, files[0]).map { it.id }.toSet())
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
