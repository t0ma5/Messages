// Which page is shown, and what all pages share
package messages.app.ui

import android.content.res.Resources
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.LifecycleStartEffect
import messages.app.MessagesApp
import messages.app.R
import messages.app.Start
import messages.app.data.Outcome
import messages.app.data.Shelf

sealed interface Place {
    data object Home : Place

    data object Unread : Place

    data object Archive : Place

    data object Strangers : Place

    // text: to put into the field, date: the message to show
    data class Chat(val thread: Long, val text: String = "", val date: Long? = null) : Place

    data class New(val to: List<String> = emptyList(), val text: String = "") : Place

    data class Find(val thread: Long? = null) : Place

    data object Starred : Place

    data object Settings : Place

    data object Licences : Place
}

private val PlaceSaver = listSaver<List<Place>, String>(
    save = { places ->
        places.map {
            when (it) {
                Place.Home -> "home"
                Place.Unread -> "unread"
                Place.Archive -> "archive"
                Place.Strangers -> "strangers"
                // The text is in the draft by now
                is Place.Chat -> "chat ${it.thread}"
                is Place.New -> "new"
                is Place.Find -> "find ${it.thread ?: ""}"
                Place.Starred -> "starred"
                Place.Settings -> "settings"
                Place.Licences -> "licences"
            }
        }
    },
    restore = { names ->
        names.map { name ->
            val thread = name.substringAfter(' ', "").toLongOrNull()
            when (name.substringBefore(' ')) {
                "unread" -> Place.Unread
                "archive" -> Place.Archive
                "strangers" -> Place.Strangers
                "chat" -> if (thread == null) Place.Home else Place.Chat(thread)
                "new" -> Place.New()
                "find" -> Place.Find(thread)
                "starred" -> Place.Starred
                "settings" -> Place.Settings
                "licences" -> Place.Licences
                else -> Place.Home
            }
        }
    },
)

@Composable
fun AppScreens(app: MessagesApp, start: Start?, onStarted: (Start) -> Unit) {
    val access = rememberAccess(app)
    val messages = rememberMessages()
    val resources = LocalResources.current
    val saved = rememberSaveableStateHolder()
    var places by rememberSaveable(stateSaver = PlaceSaver) { mutableStateOf(listOf<Place>(Place.Home)) }

    // Without the text: it can be long
    fun keyOf(index: Int) = "$index " + when (val place = places[index]) {
        is Place.Chat -> "chat ${place.thread} ${place.date}"
        is Place.New -> "new"
        else -> "$place"
    }

    // What was typed or chosen on a page that is closed must not turn up on the next one
    fun change(next: List<Place>) {
        for (index in places.indices) if (places[index] != next.getOrNull(index)) saved.removeState(keyOf(index))
        places = next
    }

    fun open(place: Place) {
        // Not twice on top of each other when pressed twice
        if (places.last() != place) change(places + place)
    }
    fun back() {
        if (places.size > 1) change(places.dropLast(1))
    }

    LaunchedEffect(start, access.canRead) {
        if (start == null || !access.canRead) return@LaunchedEffect
        val to = start.request?.to.orEmpty()
        val place = when {
            // Not if the conversation is gone meanwhile: the shared text would be lost
            start.thread != null && (start.request == null || !io { app.store.addressesOf(start.thread) }.isNullOrEmpty()) ->
                Place.Chat(start.thread, start.request?.text.orEmpty())
            // One person: the conversation with what was said before
            to.size == 1 -> io { app.store.threadOf(to) }?.let { Place.Chat(it, start.request?.text.orEmpty()) } ?: Place.New(to, start.request?.text.orEmpty())
            else -> Place.New(to, start.request?.text.orEmpty())
        }
        change(listOf(Place.Home, place))
        onStarted(start)
    }

    // The app is left: "Undo" can't be pressed any more
    LifecycleStartEffect(messages) {
        messages.isLeft = false
        onStopOrDispose {
            messages.isLeft = true
            messages.clear()
        }
    }

    val outcome = app.backup.outcome
    LaunchedEffect(outcome) {
        if (outcome != null) {
            messages.show(resources.tell(outcome))
            app.backup.outcome = null
        }
    }

    app.backup.asks?.let { asks ->
        PasswordBox(
            stringResource(R.string.import_password), null, stringResource(R.string.open),
            onCancel = { app.backup.asks = null },
            tried = asks.tried,
        ) { app.backup.load(asks.uri, it) }
    }

    Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        val place = places.last()
        BackHandler(places.size > 1) { back() }
        // Pages below keep where they were scrolled to
        saved.SaveableStateProvider(keyOf(places.lastIndex)) {
            when (place) {
                Place.Home -> ConversationPage(app, access, messages, Shelf.LIST, ::open, ::back)
                Place.Unread -> ConversationPage(app, access, messages, Shelf.LIST, ::open, ::back, onlyUnread = true)
                Place.Archive -> ConversationPage(app, access, messages, Shelf.ARCHIVE, ::open, ::back)
                Place.Strangers -> ConversationPage(app, access, messages, Shelf.STRANGERS, ::open, ::back)
                is Place.Chat -> ChatPage(app, access, messages, place, ::open, { change(places.dropLast(1) + it) }, ::back)
                is Place.New -> NewPage(app, access, messages, place, { change(places.dropLast(1) + it) }, ::back)
                is Place.Find -> FindPage(app, place.thread, ::open, ::back)
                Place.Starred -> StarredPage(app, ::open, ::back)
                Place.Settings -> SettingsPage(app, access, messages, { open(Place.Licences) }, ::back)
                Place.Licences -> LicencesPage(::back)
            }
        }
        MessageBar(messages, Modifier.align(Alignment.BottomCenter))
    }
}

fun Resources.tell(outcome: Outcome): String = when {
    !outcome.isImport -> when {
        outcome.isCancelled -> getString(R.string.export_cancelled)
        outcome.isBroken -> getString(R.string.export_failed)
        outcome.failed > 0 -> getString(R.string.exported_some, outcome.done, outcome.failed)
        else -> getQuantityString(R.plurals.exported, outcome.done, outcome.done)
    }
    outcome.isCancelled -> getString(R.string.import_stopped)
    outcome.isBroken && outcome.done == 0 -> getString(R.string.import_broken)
    else -> listOfNotNull(
        getQuantityString(R.plurals.imported, outcome.done, outcome.done),
        if (outcome.known > 0) getString(R.string.imported_known, outcome.known) else null,
        if (outcome.skipped > 0) getString(R.string.imported_skipped, outcome.skipped) else null,
        if (outcome.failed > 0) getString(R.string.imported_failed, outcome.failed) else null,
        if (outcome.isBroken) getString(R.string.import_broken) else null,
    ).joinToString(". ")
}
