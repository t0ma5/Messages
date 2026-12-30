// Search in all conversations, or in one
package messages.app.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import java.time.LocalDate
import kotlinx.coroutines.delay
import kotlinx.coroutines.job
import messages.app.MessagesApp
import messages.app.R
import messages.app.data.Found
import messages.app.data.places

@Composable
fun FindPage(app: MessagesApp, thread: Long?, open: (Place) -> Unit, back: () -> Unit) {
    var words by rememberSaveable { mutableStateOf("") }
    // null: nothing was looked for yet
    var found by remember { mutableStateOf<List<Found>?>(null) }
    val asked = words.trim()
    LaunchedEffect(asked) {
        if (asked.isEmpty()) {
            found = null
            return@LaunchedEffect
        }
        // Not for each letter of someone who types fast
        delay(150)
        val job = coroutineContext.job
        val read = io { app.store.find(asked, thread) { job.isActive } }.orEmpty()
        app.contacts.load(read.flatMap { it.addresses })
        found = read
    }
    // Names and numbers of conversations, only when all of them are searched
    val conversations = if (asked.isEmpty() || thread != null) emptyList() else {
        val number = asked.filter { it.isDigit() }
        app.library.all.orEmpty().filter { conversation ->
            conversation.addresses.any { address ->
                places(app.contacts.name(address), asked).isNotEmpty() || (number.length >= 3 && address.filter { it.isDigit() }.contains(number))
            }
        }
    }
    val today = LocalDate.now()
    val mark = mark()
    Column(Modifier.fillMaxSize().statusBarsPadding().besideCutout()) {
        SearchRow(words, { words = it }, stringResource(R.string.search), stringResource(R.string.close_search), back)
        val messages = found?.filterNot { app.library.isHidden(it.message) }
        if (asked.isNotEmpty() && messages?.isEmpty() == true && conversations.isEmpty()) {
            Empty(stringResource(R.string.nothing_found))
        } else if (asked.isNotEmpty()) {
            LazyColumn(Modifier.page(), contentPadding = WindowInsets.navigationBars.union(WindowInsets.ime).asPaddingValues()) {
                items(conversations, { "name ${it.id}" }) { conversation ->
                    Column(Modifier.fillMaxWidth()) {
                        HorizontalDivider(Modifier.padding(horizontal = SidePadding), color = MaterialTheme.colorScheme.outlineVariant)
                        Row(Modifier.clickable { open(Place.Chat(conversation.id)) }.fillMaxWidth().padding(horizontal = SidePadding, vertical = 14.dp)) {
                            Name(app.contacts.name(conversation.addresses), asked, mark, 2)
                        }
                    }
                }
                items(messages.orEmpty(), { "${it.message.key.isMms} ${it.message.key.id}" }) { one -> FoundRow(app, one, asked, today, open) }
            }
        }
    }
}

// Bright and a little heavier: a gray behind it would make it harder to read
@Composable
private fun mark() = SpanStyle(MaterialTheme.colorScheme.onSurface, fontWeight = FontWeight.Medium)

// One message out of a conversation. A press opens it there. words: marked in it, or empty.
@Composable
fun FoundRow(app: MessagesApp, one: Found, words: String, today: LocalDate, open: (Place) -> Unit) {
    val message = one.message
    val mark = mark()
    val text = message.text.ifEmpty { stringResource(R.string.picture_message) }
    Column(Modifier.fillMaxWidth()) {
        HorizontalDivider(Modifier.padding(horizontal = SidePadding), color = MaterialTheme.colorScheme.outlineVariant)
        Row(
            Modifier.clickable { open(Place.Chat(message.thread, date = message.date)) }.fillMaxWidth().padding(horizontal = SidePadding, vertical = 14.dp),
            Arrangement.spacedBy(14.dp),
        ) {
            Column(Modifier.weight(1f), Arrangement.spacedBy(4.dp)) {
                Name(app.contacts.name(one.addresses), words, mark, 1)
                Text(
                    remember(text, words, mark) { marked(around(text, words), words, mark) },
                    color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall,
                )
            }
            Caps(
                shortTime(message.date, today, stringResource(R.string.yesterday)), Modifier.padding(top = 4.dp),
                MaterialTheme.typography.labelSmall, MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

// Names are bright already, so the rest of one with something found in it turns quiet
@Composable
private fun Name(name: String, words: String, look: SpanStyle, lines: Int) {
    val colors = MaterialTheme.colorScheme
    Text(
        remember(name, words, look) { marked(name, words, look) },
        color = if (places(name, words).isNotEmpty()) colors.onSurfaceVariant else colors.onSurface,
        maxLines = lines, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleMedium,
    )
}

// The part of the text around the first place
private fun around(text: String, words: String): String {
    val line = text.replace('\n', ' ')
    val first = places(line, words).firstOrNull()?.first ?: 0
    return if (first > 40) "…" + line.substring(first - 30) else line
}

// All places in it marked
private fun marked(text: String, words: String, look: SpanStyle): AnnotatedString = buildAnnotatedString {
    var at = 0
    for (place in places(text, words)) {
        append(text.substring(at, place.first))
        withStyle(look) { append(text.substring(place)) }
        at = place.last + 1
    }
    append(text.substring(at))
}
