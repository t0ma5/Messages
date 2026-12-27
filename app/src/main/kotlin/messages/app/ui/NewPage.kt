// A new message: first to whom. One person opens the conversation, several each get a message of their own.
package messages.app.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import android.telephony.PhoneNumberUtils
import android.telephony.SubscriptionManager
import kotlinx.coroutines.launch
import messages.app.MessagesApp
import messages.app.R
import messages.app.data.Person
import messages.app.data.Sim
import messages.app.data.canAnswer

@Composable
fun NewPage(app: MessagesApp, access: Access, messages: Messages, place: Place.New, replace: (Place) -> Unit, back: () -> Unit) {
    val scope = rememberCoroutineScope()
    val resources = LocalResources.current
    var words by rememberSaveable { mutableStateOf("") }
    var people by remember { mutableStateOf(emptyList<Person>()) }
    // null: a press opens the conversation
    var chosen by rememberSaveable { mutableStateOf(if (place.to.size > 1) place.to else null) }
    var text by rememberSaveable { mutableStateOf(place.text) }
    var sims by remember { mutableStateOf(emptyList<Sim>()) }
    var sim by rememberSaveable { mutableIntStateOf(-1) }
    val sendFailed = stringResource(R.string.send_failed)
    val focus = remember { FocusRequester() }
    var isOpen by remember { mutableStateOf(true) }
    DisposableEffect(Unit) { onDispose { isOpen = false } }

    LaunchedEffect(words, access.canReadContacts) { people = io { app.contacts.find(words) }.orEmpty() }
    LaunchedEffect(Unit) {
        app.contacts.load(place.to)
        focus.requestFocus()
        sims = io { app.sender.sims() }.orEmpty()
        val standard = SubscriptionManager.getDefaultSmsSubscriptionId()
        if (sim == -1) sim = if (sims.isEmpty() || sims.any { it.id == standard }) standard else sims.first().id
    }

    fun choose(address: String) {
        val number = PhoneNumberUtils.stripSeparators(address)
        val several = chosen
        if (several == null) {
            scope.launch { io { app.store.threadOf(listOf(number)) }?.let { replace(Place.Chat(it, text)) } }
        } else {
            app.contacts.load(listOf(number))
            chosen = if (number in several) several - number else several + number
            words = ""
        }
    }

    fun send(to: List<String>) {
        if (!access.needSmsApp()) return
        val message = text
        text = ""
        app.scope.launch {
            val waits = app.settings.waitsToSend
            val uris = to.associateWith { io { if (waits) app.sender.queue(it, message, sim) else app.sender.send(it, message, sim)?.uri } }
            val failed = to.filter { uris[it] == null }
            if (failed.size == to.size) {
                text = message
                messages.show(sendFailed)
                return@launch
            }
            val sent = to.size - failed.size
            val note = if (failed.isEmpty()) resources.getQuantityString(R.plurals.sent_to, sent, sent) else resources.getString(R.string.sent_to_some, sent, failed.size)
            if (waits) {
                // The page stays until they are gone, so that "Undo" has a place to put the text
                messages.showSending(app, note, uris.values.filterNotNull(), {
                    if (isOpen) {
                        chosen = to
                        // What was written meanwhile stays. It is there already if some couldn't be reached.
                        text = when (text) {
                            "", message -> message
                            else -> "$message\n$text"
                        }
                    } else {
                        for (address in to - failed.toSet()) io { app.addToDraft(address, message) }
                    }
                }, { if (isOpen && failed.isEmpty() && text.isEmpty()) back() })
            } else {
                messages.show(note)
            }
            if (failed.isEmpty()) {
                if (isOpen && !waits) back()
            } else {
                // The others have it already
                chosen = failed
                text = message
            }
        }
    }

    Column(Modifier.fillMaxSize().statusBarsPadding().besideCutout().windowInsetsPadding(WindowInsets.navigationBars.union(WindowInsets.ime))) {
        TopRow {
            IconAction(R.drawable.ic_back, stringResource(R.string.back), back, Modifier.padding(start = 6.dp))
            val label = stringResource(R.string.name_or_number)
            PlainField(words, { words = it }, label, Modifier.weight(1f).padding(start = 6.dp).focusRequester(focus), label)
            if (chosen == null) {
                Box(Modifier.clickable(role = Role.Button) { chosen = emptyList() }.heightIn(min = 48.dp).padding(horizontal = 14.dp), Alignment.Center) { Caps(stringResource(R.string.several)) }
            }
        }
        val several = chosen
        if (several != null) {
            Text(
                stringResource(R.string.several_note), Modifier.page().padding(horizontal = SidePadding, vertical = 6.dp),
                MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall,
            )
            FlowRow(Modifier.page().padding(horizontal = SidePadding - 8.dp)) {
                for (number in several) {
                    Box(Modifier.clickable(role = Role.Button, onClickLabel = stringResource(R.string.delete)) { chosen = several - number }.heightIn(min = 48.dp).padding(horizontal = 8.dp), Alignment.Center) {
                        Text("${app.contacts.name(number)}  ×", color = MaterialTheme.colorScheme.onSurface, style = MaterialTheme.typography.bodyMedium)
                    }
                }
            }
        }
        if (!access.canReadContacts) Notice(stringResource(R.string.contacts_note), Action(stringResource(R.string.allow_contacts)) { access.askContacts() })
        val isNumber = canAnswer(words) && words.count { it.isDigit() } >= 3
        LazyColumn(Modifier.weight(1f).page()) {
            if (isNumber) {
                item("number") { ListRow(stringResource(R.string.send_to, words.trim()), { choose(words) }) }
            }
            if (people.isEmpty() && !isNumber && words.isNotBlank()) {
                item("note") {
                    Text(
                        stringResource(R.string.not_a_number), Modifier.fillMaxWidth().padding(SidePadding),
                        MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium,
                    )
                }
            }
            items(people) { person ->
                ListRow(person.name, { choose(person.number) }, note = person.number, info = person.kind, selected = several?.contains(PhoneNumberUtils.stripSeparators(person.number)))
            }
        }
        if (!several.isNullOrEmpty()) WritingRow(text, { text = it }, sims, sim, { sim = it }) { send(several) }
    }
}
