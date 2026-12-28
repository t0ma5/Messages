package messages.app

import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import messages.app.data.BackupKey
import messages.app.data.NeedsPassword
import messages.app.data.SealedOutput
import messages.app.data.isSealed
import messages.app.data.unseal
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

// Few rounds: the slowness is not what is tested here
class SealedTest {
    private val block = 64 * 1024
    private val head = 45
    private val key = BackupKey.of("a good password", ByteArray(16) { 7 }, 10)

    private fun seal(data: ByteArray, key: BackupKey = this.key) = ByteArrayOutputStream().also { out ->
        SealedOutput(out, key).use { sealed ->
            // In odd pieces, and one letter alone
            var at = 0
            while (at < data.size) {
                val size = minOf(if (at == 0) 1 else 10_007, data.size - at)
                if (size == 1) sealed.write(data[at].toInt()) else sealed.write(data, at, size)
                at += size
            }
        }
    }.toByteArray()

    private fun open(file: ByteArray, own: BackupKey? = null, password: String? = "a good password") = unseal(file.inputStream(), own, password).use { it.readBytes() }

    private fun data(size: Int) = ByteArray(size) { (it * 31 + it / 251).toByte() }

    @Test
    fun `comes back as it was, whatever its size`() {
        for (size in listOf(0, 1, 100, block - 1, block, block + 1, 2 * block, 3 * block + 5)) {
            val file = seal(data(size))
            val blocks = maxOf(1, (size + block - 1) / block)
            assertEquals(head + size + 16 * blocks, file.size)
            assertArrayEquals(data(size), open(file))
        }
    }

    @Test
    fun `the same data never looks the same twice`() = assertFalse(seal(data(100)).contentEquals(seal(data(100))))

    @Test
    fun `needs the right password, or the key of this phone`() {
        val file = seal(data(100))
        assertThrows(NeedsPassword::class.java) { open(file, password = null) }
        assertThrows(NeedsPassword::class.java) { open(file, password = "a bad password") }
        assertThrows(NeedsPassword::class.java) { open(file, own = BackupKey.of("a good password", ByteArray(16) { 8 }, 10), password = null) }
        assertArrayEquals(data(100), open(file, own = BackupKey.read(key.asText()), password = null))
        assertArrayEquals(data(100), open(file, password = " a good password "))
    }

    @Test
    fun `damaged, cut off or put together in another way`() {
        val file = seal(data(3 * block + 5))
        val whole = block + 16
        fun fails(bytes: ByteArray) = assertThrows(IOException::class.java) { open(bytes) }
        for (at in listOf(0, 10, 20, 40, head, head + 5, head + whole + 5, file.size - 1)) {
            // The first letters say what it is, the caller looks at those
            if (at >= 9) fails(file.copyOf().also { it[at] = (it[at].toInt() xor 1).toByte() })
        }
        for (size in listOf(5, head - 1, head, head + 10, head + whole, head + 2 * whole, head + 3 * whole, file.size - 1)) fails(file.copyOf(size))
        fails(file + 0)
        val first = file.copyOfRange(head, head + whole)
        val second = file.copyOfRange(head + whole, head + 2 * whole)
        fails(file.copyOf(head) + second + first + file.copyOfRange(head + 2 * whole, file.size))
        fails(file.copyOf(head) + first + file.copyOfRange(head + 2 * whole, file.size))
    }

    @Test
    fun `a file can't ask for hours of work`() {
        val file = seal(data(10))
        for (at in 9..12) file[at] = 0x7F
        val e = assertThrows(IOException::class.java) { open(file) }
        assertFalse(e is NeedsPassword)
    }

    @Test
    fun `is known by its first letters`() {
        fun look(bytes: ByteArray): Boolean {
            val stream = BufferedInputStream(bytes.inputStream())
            val answer = isSealed(stream)
            // Nothing is missing after that
            assertArrayEquals(bytes, stream.readBytes())
            return answer
        }
        assertTrue(look(seal(data(10))))
        assertFalse(look("[]".toByteArray()))
        assertFalse(look(ByteArray(0)))
        assertFalse(look("MESSAGES are here".toByteArray()))
    }

    @Test
    fun `without a password there is no key, and a damaged one is not ignored`() {
        assertNull(BackupKey.read(""))
        assertThrows(RuntimeException::class.java) { BackupKey.read("x") }
    }
}
