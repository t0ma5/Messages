package messages.app.data

import android.Manifest.permission.READ_SMS
import android.content.Context
import android.content.pm.PackageManager.PERMISSION_GRANTED
import android.database.ContentObserver
import android.os.Handler
import android.os.Looper
import android.provider.Telephony
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import messages.app.forgetPeople

// What was deleted, but can still come back. threads: whole conversations, with the time they were deleted.
class Removal(val threads: Map<Long, Long>) {
    var keys by mutableStateOf<Set<Key>>(emptySet())
    var isUndone = false
    internal var search: Job? = null
}

// Where a conversation is shown
enum class Shelf { LIST, ARCHIVE, STRANGERS }

// The list of conversations, read again when anything in Android's store changes. All of it on the main thread.
class Library(private val context: Context, private val scope: CoroutineScope, private val store: Store, private val contacts: Contacts, private val settings: Settings) {
    // null = not read yet
    var all by mutableStateOf<List<Conversation>?>(null)
        private set

    // Goes up with each change, so that an open conversation is read again
    var version by mutableIntStateOf(0)
        private set

    // Whether any message has a star
    var hasStarred by mutableStateOf(false)
        private set
    private var removals by mutableStateOf<List<Removal>>(emptyList())
    private val changes = Channel<Unit>(Channel.CONFLATED)
    private var isWatching = false

    // While thousands of messages are put in, each of them would start this
    var isPaused = false

    val canRead get() = context.checkSelfPermission(READ_SMS) == PERMISSION_GRANTED

    init {
        scope.launch {
            for (change in changes) {
                read()
                // Several changes come at once
                delay(150)
            }
        }
    }

    fun refresh() {
        if (!canRead) return
        if (!isWatching) {
            isWatching = true
            context.contentResolver.registerContentObserver(
                Telephony.MmsSms.CONTENT_URI, true,
                object : ContentObserver(Handler(Looper.getMainLooper())) {
                    override fun onChange(selfChange: Boolean) {
                        changes.trySend(Unit)
                    }
                },
            )
        }
        changes.trySend(Unit)
    }

    private suspend fun read() {
        if (isPaused || !canRead) return
        // An open conversation doesn't wait for the whole list
        version++
        val read = try {
            settings.separatesStrangers.let { on -> withContext(Dispatchers.IO) { store.conversations(on) to store.hasStarred() } }
        } catch (e: RuntimeException) {
            // Access can be taken away at any moment. What was read before stays on the screen.
            Log.e("Messages", "The list could not be read", e)
            return
        }
        all = read.first
        hasStarred = read.second
        contacts.load(read.first.flatMap { it.addresses })
    }

    // Without what was just deleted, pinned ones first
    fun conversations(shelf: Shelf): List<Conversation>? {
        val pinned = settings.pinned
        return all
            ?.filter { shelfOf(it) == shelf && !isHidden(it) }
            ?.sortedByDescending { it.id.toString() in pinned }
    }

    fun shelfOf(conversation: Conversation): Shelf = when {
        conversation.id.toString() in settings.archived -> Shelf.ARCHIVE
        isStranger(conversation) -> Shelf.STRANGERS
        else -> Shelf.LIST
    }

    // Nobody in it is in the contacts, and nothing was ever written to them
    private fun isStranger(conversation: Conversation) =
        settings.separatesStrangers && !conversation.isAnswered && conversation.draft == null && conversation.id.toString() !in settings.trusted &&
            conversation.addresses.all(contacts::isStranger)

    private fun isHidden(conversation: Conversation) = removals.any { removal -> removal.threads[conversation.id]?.let { conversation.date <= it } == true }

    fun isHidden(message: Message) = removals.any { message.key in it.keys }

    // Also when its whole conversation was deleted just now
    fun isHidden(key: Key, thread: Long) = removals.any { key in it.keys || thread in it.threads }

    // Gone from the screen at once. "finish" deletes it, "undo" brings it back.
    fun remove(keys: Set<Key>): Removal = Removal(emptyMap()).also {
        it.keys = keys
        removals += it
    }

    fun removeConversations(threads: Collection<Long>): Removal {
        val now = System.currentTimeMillis()
        // A message can carry a date in the future, if a clock was wrong
        val dates = all.orEmpty().associate { it.id to it.date }
        val removal = Removal(threads.associateWith { maxOf(now, dates[it] ?: 0) })
        removals += removal
        removal.search = scope.launch {
            try {
                removal.keys = withContext(Dispatchers.IO) { store.keysOf(threads, now) }
            } catch (e: RuntimeException) {
                // Nothing is known, so nothing will be deleted
                Log.e("Messages", "The messages to delete could not be read", e)
            }
        }
        return removal
    }

    fun undo(removal: Removal) {
        removal.isUndone = true
        removals -= removal
    }

    fun finish(removal: Removal) {
        if (removal.isUndone || removal !in removals) return
        scope.launch {
            try {
                removal.search?.join()
                withContext(Dispatchers.IO) {
                    store.delete(removal.keys)
                    val gone = removal.threads.keys.filter { store.isEmpty(it) }
                    settings.forget(gone)
                    forgetPeople(context, gone)
                }
                // First the new list, then show it: otherwise the deleted ones would come back for a moment
                read()
            } catch (e: RuntimeException) {
                Log.e("Messages", "Could not delete", e)
            } finally {
                removals -= removal
            }
        }
    }

    suspend fun markUnread(thread: Long): Boolean = try {
        withContext(Dispatchers.IO) { store.markUnread(thread) }
    } catch (e: RuntimeException) {
        Log.e("Messages", "Could not mark as unread", e)
        false
    }

    fun markRead(threads: Collection<Long>) {
        scope.launch(Dispatchers.IO) {
            try {
                threads.forEach(store::markRead)
            } catch (e: RuntimeException) {
                Log.e("Messages", "Could not mark as read", e)
            }
        }
    }
}
