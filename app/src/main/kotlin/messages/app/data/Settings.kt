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

    // What Android has no place for: numbers of conversations, as text
    var pinned by Saved<Set<String>>(store, "pinned", emptySet())
        private set
    var muted by Saved<Set<String>>(store, "muted", emptySet())
        private set
    var archived by Saved<Set<String>>(store, "archived", emptySet())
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

    fun forget(threads: Collection<Long>) {
        pin(threads, false)
        mute(threads, false)
        archive(threads, false)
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
            // A copy: the set of the store must not be changed
            is Set<*> -> store.getStringSet(name, null)?.toSet() ?: default
            else -> error("Can't read $name")
        } as T
    } catch (_: ClassCastException) {
        default
    }
}
