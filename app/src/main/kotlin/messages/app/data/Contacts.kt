package messages.app.data

import android.Manifest.permission.READ_CONTACTS
import android.content.Context
import android.content.pm.PackageManager.PERMISSION_GRANTED
import android.database.ContentObserver
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.ContactsContract
import android.provider.ContactsContract.CommonDataKinds.Phone
import android.provider.ContactsContract.PhoneLookup
import android.telephony.PhoneNumberUtils
import androidx.compose.runtime.mutableStateMapOf
import java.util.Locale
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class Person(val name: String, val number: String, val kind: String)

// Names from the contacts of the phone. Without access to them there are only numbers.
class Contacts(private val context: Context, private val scope: CoroutineScope) {
    private val resolver = context.contentResolver

    // Empty: looked for, but not in the contacts
    private val names = mutableStateMapOf<String, String>()
    private var isWatching = false
    private var again: Job? = null

    val canRead get() = context.checkSelfPermission(READ_CONTACTS) == PERMISSION_GRANTED

    // The number until the name is known
    fun name(address: String): String = names[address].orEmpty().ifEmpty { readable(address) }

    fun name(addresses: List<String>): String = addresses.joinToString { name(it) }

    fun isKnown(address: String) = !names[address].isNullOrEmpty()

    // On the main thread
    fun load(addresses: Collection<String>) {
        if (!canRead) return
        watch()
        val missing = addresses.toSet().filter { it !in names }
        if (missing.isNotEmpty()) scope.launch { look(missing) }
    }

    private suspend fun look(addresses: Collection<String>) {
        // The first ones are on the screen first
        for (some in addresses.chunked(20)) {
            val found = withContext(Dispatchers.IO) { some.associateWith { nameNow(it).orEmpty() } }
            names.putAll(found)
        }
    }

    private fun watch() {
        if (isWatching) return
        isWatching = true
        resolver.registerContentObserver(
            ContactsContract.Contacts.CONTENT_URI, true,
            object : ContentObserver(Handler(Looper.getMainLooper())) {
                override fun onChange(selfChange: Boolean) {
                    again?.cancel()
                    again = scope.launch { look(names.keys.toList()) }
                }
            },
        )
    }

    // Waits for Android: not on the main thread
    fun nameNow(address: String): String? {
        if (!canRead || address.isBlank()) return null
        return try {
            resolver.rows(Uri.withAppendedPath(PhoneLookup.CONTENT_FILTER_URI, Uri.encode(address)), arrayOf(PhoneLookup.DISPLAY_NAME)) { it.text(0) }
                .firstOrNull { it.isNotBlank() }
        } catch (_: RuntimeException) {
            // Some phones have no contacts app at all
            null
        }
    }

    fun find(words: String): List<Person> {
        if (!canRead) return emptyList()
        val uri = if (words.isBlank()) Phone.CONTENT_URI else Uri.withAppendedPath(Phone.CONTENT_FILTER_URI, Uri.encode(words.trim()))
        return try {
            resolver.rows(uri, arrayOf(Phone.DISPLAY_NAME, Phone.NUMBER, Phone.TYPE, Phone.LABEL), order = "${Phone.SORT_KEY_PRIMARY} ASC") {
                Person(it.text(0), it.text(1), Phone.getTypeLabel(context.resources, it.getInt(2), it.text(3)).toString())
            }.filter { it.number.isNotBlank() }.distinctBy { it.name to PhoneNumberUtils.stripSeparators(it.number) }
        } catch (_: RuntimeException) {
            emptyList()
        }
    }
}

// Only numbers with a country in them can be written out without guessing
fun readable(address: String): String =
    if (address.startsWith("+")) PhoneNumberUtils.formatNumber(address, Locale.getDefault().country.ifEmpty { "FI" }) ?: address else address

// Companies send with a name instead of a number, and nothing can be sent back to that
fun canAnswer(address: String) = address.any { it.isDigit() } && address.none { it.isLetter() }
