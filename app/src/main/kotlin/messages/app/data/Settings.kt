package messages.app.data

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.edit
import kotlin.properties.ReadWriteProperty
import kotlin.reflect.KProperty

// Kept on disk; the screens that read a value are drawn again when it changes
class Settings(context: Context) {
    private val store = context.getSharedPreferences("settings", Context.MODE_PRIVATE)

    var light by Saved(store, "light", false)
    var deliveryReports by Saved(store, "deliveryReports", false)

    // A few seconds with "Undo" before a message goes out
    var waitsToSend by Saved(store, "waitsToSend", false)

    // People who are not in the contacts and never got a message from here have a list of their own
    var separatesStrangers by Saved(store, "separatesStrangers", false)

    // See AppLock
    var lock by Saved(store, "lock", false)

    // Made from the password for backups, see BackupKey. Empty: there is none.
    var backupKey by Saved(store, "backupKey", "")

    // The automatic backup, see AutoBackup. An empty folder: it is off.
    var backupFolder by Saved(store, "backupFolder", "")
    var backupMark by Saved(store, "backupMark", "")
    var backupFile by Saved(store, "backupFile", "")
    var backupName by Saved(store, "backupName", "")
    var backupNames by Saved<Set<String>>(store, "backupNames", emptySet())
    var backupTime by Saved(store, "backupTime", 0L)
    var backupFailed by Saved(store, "backupFailed", false)

    // What Android has no place for: numbers of conversations, as text
    var pinned by Saved<Set<String>>(store, "pinned", emptySet())
        private set
    var muted by Saved<Set<String>>(store, "muted", emptySet())
        private set
    var archived by Saved<Set<String>>(store, "archived", emptySet())
        private set

    // Moved out of the list of strangers by hand
    var trusted by Saved<Set<String>>(store, "trusted", emptySet())
        private set

    // Have a notification right now. Android forgets those when the phone is turned off.
    var told by Saved<Set<String>>(store, "told", emptySet())
        private set

    // Also called while a message arrives, so two threads could change the same set
    @Synchronized
    fun pin(threads: Collection<Long>, on: Boolean) {
        pinned = pinned.with(threads, on)
    }

    @Synchronized
    fun mute(threads: Collection<Long>, on: Boolean) {
        muted = muted.with(threads, on)
    }

    @Synchronized
    fun archive(threads: Collection<Long>, on: Boolean) {
        archived = archived.with(threads, on)
    }

    @Synchronized
    fun trust(threads: Collection<Long>, on: Boolean) {
        trusted = trusted.with(threads, on)
    }

    @Synchronized
    fun tell(threads: Collection<Long>, on: Boolean) {
        told = told.with(threads, on)
    }

    // Everything that was changed is on the disk after this. Not on the main thread.
    fun writeNow() {
        store.edit(commit = true) { }
    }

    fun forget(threads: Collection<Long>) {
        pin(threads, false)
        mute(threads, false)
        archive(threads, false)
        trust(threads, false)
        tell(threads, false)
    }

    private fun Set<String>.with(threads: Collection<Long>, on: Boolean): Set<String> {
        val names = threads.map { it.toString() }.toSet()
        return if (on) this + names else this - names
    }
}

class Saved<T : Any>(private val store: SharedPreferences, private val name: String, default: T) : ReadWriteProperty<Any?, T> {
    private var value by mutableStateOf(read(default))

    override fun getValue(thisRef: Any?, property: KProperty<*>): T = value

    override fun setValue(thisRef: Any?, property: KProperty<*>, value: T) {
        if (value == this.value) return
        this.value = value
        store.edit {
            when (value) {
                is Boolean -> putBoolean(name, value)
                is String -> putString(name, value)
                is Long -> putLong(name, value)
                is Set<*> -> putStringSet(name, value.map { it.toString() }.toSet())
                else -> error("Can't save $name")
            }
        }
    }

    // A value of another type can only come from another version of the app: it counts as missing
    @Suppress("UNCHECKED_CAST")
    private fun read(default: T): T = try {
        when (default) {
            is Boolean -> store.getBoolean(name, default)
            is String -> store.getString(name, null) ?: default
            is Long -> store.getLong(name, default)
            // A copy: the set of the store must not be changed
            is Set<*> -> store.getStringSet(name, null)?.toSet() ?: default
            else -> error("Can't read $name")
        } as T
    } catch (_: ClassCastException) {
        default
    }
}
