// Backups with a password. Nobody can read or change them without it, and nobody can help who has forgotten it.
//
// The file: "MESSAGES", version (1 byte), rounds (4), salt of the password (16), salt of the file (16), then blocks of 64 kB, each with
// AES-256-GCM. The key of the file is HMAC-SHA256(key of the password, everything before the blocks), the key of the password is
// PBKDF2-HMAC-SHA256. The nonce of a block is 1 for the last one or 0 (4 bytes), then its number (8). So blocks can't be left out, moved or cut off.
package messages.app.data

import java.io.FilterOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.security.GeneralSecurityException
import java.security.SecureRandom
import java.text.Normalizer
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

private val BEGIN = "MESSAGES".toByteArray() + 1
private const val SALT = 16
private val HEAD = BEGIN.size + 4 + 2 * SALT
private const val BLOCK = 64 * 1024
private const val TAG = 16

// Slow on purpose, a second or a few: someone who guesses needs that for each try
private const val ROUNDS = 600_000

// A file made to keep the phone busy could ask for any number
private const val MOST_ROUNDS = 2_000_000

const val SHORTEST_PASSWORD = 8

// None was given, or a wrong one
class NeedsPassword : IOException("Needs a password")

private fun random(size: Int) = ByteArray(size).also { SecureRandom().nextBytes(it) }

// Made from the password. Only this is kept on the phone, so the backup can be written without asking, but not the password itself.
class BackupKey private constructor(private val salt: ByteArray, private val rounds: Int, private val bytes: ByteArray) {
    fun isFor(salt: ByteArray, rounds: Int) = this.rounds == rounds && this.salt.contentEquals(salt)

    fun begin(): ByteArray = ByteBuffer.allocate(HEAD).put(BEGIN).putInt(rounds).put(salt).put(random(SALT)).array()

    fun ofFile(begin: ByteArray): SecretKeySpec {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(bytes, "HmacSHA256"))
        return SecretKeySpec(mac.doFinal(begin), "AES")
    }

    fun asText(): String = listOf("$rounds", Base64.getEncoder().encodeToString(salt), Base64.getEncoder().encodeToString(bytes)).joinToString(":")

    companion object {
        // Takes a second or a few: not on the main thread
        fun of(password: String, salt: ByteArray = random(SALT), rounds: Int = ROUNDS): BackupKey {
            // Keyboards write the same letter in different ways, and add a space that nobody sees
            val letters = Normalizer.normalize(password.trim(), Normalizer.Form.NFC).toCharArray()
            val bytes = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(PBEKeySpec(letters, salt, rounds, 256)).encoded
            return BackupKey(salt, rounds, bytes)
        }

        // null: there is no password. Fails if the text is damaged: a backup without a password would be a surprise.
        fun read(text: String): BackupKey? {
            if (text.isEmpty()) return null
            val (rounds, salt, bytes) = text.split(':')
            return BackupKey(Base64.getDecoder().decode(salt), rounds.toInt(), Base64.getDecoder().decode(bytes))
        }
    }
}

private fun cipher(mode: Int, key: SecretKeySpec, number: Long, isLast: Boolean): Cipher {
    val nonce = ByteBuffer.allocate(12).putInt(if (isLast) 1 else 0).putLong(number).array()
    return Cipher.getInstance("AES/GCM/NoPadding").apply { init(mode, key, GCMParameterSpec(TAG * 8, nonce)) }
}

// Closing it writes the last block
class SealedOutput(out: OutputStream, key: BackupKey) : FilterOutputStream(out) {
    private val file: SecretKeySpec
    private val block = ByteArray(BLOCK)
    private var size = 0
    private var number = 0L
    private var isClosed = false

    init {
        val begin = key.begin()
        file = key.ofFile(begin)
        out.write(begin)
    }

    override fun write(b: Int) = write(byteArrayOf(b.toByte()), 0, 1)

    override fun write(b: ByteArray, off: Int, len: Int) {
        var at = off
        while (at < off + len) {
            // Only now that more comes: the last one is marked
            if (size == BLOCK) seal(isLast = false)
            val count = minOf(BLOCK - size, off + len - at)
            b.copyInto(block, size, at, at + count)
            size += count
            at += count
        }
    }

    private fun seal(isLast: Boolean) {
        out.write(cipher(Cipher.ENCRYPT_MODE, file, number++, isLast).doFinal(block, 0, size))
        size = 0
    }

    override fun close() {
        if (isClosed) return
        isClosed = true
        out.use { seal(isLast = true) }
    }
}

private class SealedInput(private val from: InputStream, private val file: SecretKeySpec) : InputStream() {
    private var next = block()
    private var open = ByteArray(0)
    private var at = 0
    private var number = 0L

    fun openNext(): Boolean {
        if (next.isEmpty()) return false
        val now = next
        next = block()
        open = cipher(Cipher.DECRYPT_MODE, file, number++, isLast = next.isEmpty()).doFinal(now)
        at = 0
        return true
    }

    private fun block(): ByteArray {
        val bytes = ByteArray(BLOCK + TAG)
        return bytes.copyOf(from.fill(bytes))
    }

    override fun read(): Int {
        val one = ByteArray(1)
        return if (read(one, 0, 1) < 0) -1 else one[0].toInt() and 0xFF
    }

    override fun read(b: ByteArray, off: Int, len: Int): Int {
        if (len == 0) return 0
        while (at == open.size) {
            val isMore = try {
                openNext()
            } catch (e: GeneralSecurityException) {
                throw IOException("Damaged", e)
            }
            if (!isMore) return -1
        }
        val count = minOf(len, open.size - at)
        open.copyInto(b, off, at, at + count)
        at += count
        return count
    }

    override fun close() = from.close()
}

// As much as there is, and how much that was
private fun InputStream.fill(bytes: ByteArray): Int {
    var size = 0
    while (size < bytes.size) {
        val count = read(bytes, size, bytes.size - size)
        if (count < 0) break
        size += count
    }
    return size
}

// Looks without taking anything out of it. The stream must be able to go back.
fun isSealed(stream: InputStream): Boolean {
    val bytes = ByteArray(BEGIN.size)
    stream.mark(bytes.size)
    val size = stream.fill(bytes)
    stream.reset()
    return size == bytes.size && bytes.contentEquals(BEGIN)
}

// own: the key of this phone, enough for the files that were made here. Fails at once if the password is wrong.
fun unseal(stream: InputStream, own: BackupKey?, password: String?): InputStream {
    val begin = ByteArray(HEAD)
    if (stream.fill(begin) < HEAD) throw IOException("Too short")
    val rounds = ByteBuffer.wrap(begin).getInt(BEGIN.size)
    if (rounds !in 1..MOST_ROUNDS) throw IOException("Not a backup")
    val salt = begin.copyOfRange(BEGIN.size + 4, BEGIN.size + 4 + SALT)
    val key = when {
        password != null -> BackupKey.of(password, salt, rounds)
        own?.isFor(salt, rounds) == true -> own
        else -> throw NeedsPassword()
    }
    val open = SealedInput(stream, key.ofFile(begin))
    val isRight = try {
        open.openNext()
    } catch (_: GeneralSecurityException) {
        false
    }
    if (!isRight) {
        // The key of this phone is the right one for sure
        if (password == null) throw IOException("Damaged")
        throw NeedsPassword()
    }
    return open
}
