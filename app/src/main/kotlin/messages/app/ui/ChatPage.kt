// One conversation
package messages.app.ui

import android.content.Intent
import android.net.Uri
import android.provider.BlockedNumberContract
import android.provider.BlockedNumberContract.BlockedNumbers
import android.provider.ContactsContract
import android.telephony.SmsManager
import android.telephony.SmsMessage
import android.util.Log
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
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
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.HorizontalDivider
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
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withLink
import androidx.compose.ui.unit.dp
import androidx.core.content.contentValuesOf
import androidx.lifecycle.compose.LifecycleResumeEffect
import java.time.LocalDate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import messages.app.MessagesApp
import messages.app.R
import messages.app.Returned
import messages.app.copy
import messages.app.data.Key
import messages.app.data.Message
import messages.app.data.Page
import messages.app.data.Shelf
import messages.app.data.Sim
import messages.app.data.shortName
import messages.app.data.State
import messages.app.data.Link
import messages.app.data.canAnswer
import messages.app.data.countryOf
import messages.app.data.findAll
import messages.app.data.findCode
import messages.app.data.knownNumber
import messages.app.data.readable

private const val STEP = 200

// Pictures and files of one message that are shown at first
private const val MANY = 5

// Messages closer together than this have one time below them
private const val TOGETHER = 5 * 60 * 1000L

@Composable
fun ChatPage(app: MessagesApp, access: Access, messages: Messages, place: Place.Chat, open: (Place) -> Unit, replace: (Place) -> Unit, back: () -> Unit) {
    val thread = place.thread
    val scope = rememberCoroutineScope()
    var people by remember { mutableStateOf<List<String>?>(null) }
    var page by remember { mutableStateOf<Page?>(null) }
    var codes by remember { mutableStateOf<Map<Key, String>>(emptyMap()) }
    var limit by rememberSaveable { mutableIntStateOf(STEP) }
    // The message a search has found, until it is on the screen
    var target by rememberSaveable { mutableStateOf(place.date) }
    val list = rememberLazyListState()
    val country = remember { countryOf(app) }
    // Deleted from its own menu: what is in the field must not become a draft that brings it back
    val closing = remember { Closing() }

    LaunchedEffect(thread) {
        val date = place.date
        // So that the first number on the screen doesn't hold it up
        launch { io { knownNumber("0401234567", country) } }
        val (found, needed) = io { app.store.addressesOf(thread) to if (date == null) 0 else app.store.placeOf(thread, date) } ?: (emptyList<String>() to 0)
        app.contacts.load(found)
        limit = maxOf(limit, needed + 20)
        people = found
    }
    LaunchedEffect(thread, limit, people) {
        val isGroup = (people ?: return@LaunchedEffect).size > 1
        snapshotFlow { app.library.version }.conflate().collect {
            io { app.store.messages(thread, limit, isGroup).let { it to codesIn(it.messages) } }?.let { (read, found) ->
                app.contacts.load(read.messages.map { it.address }.filter { it.isNotEmpty() })
                codes = found
                page = read
            }
        }
    }

    // On the screen: no notifications for it, and what is there counts as read
    var isOnScreen by remember { mutableStateOf(false) }
    LifecycleResumeEffect(thread) {
        // Locked: this page is about to go away, and nobody sees it
        if (!app.lock.isLocked) {
            app.openThread = thread
            isOnScreen = true
            app.notifications.opened(thread)
        }
        onPauseOrDispose {
            isOnScreen = false
            if (app.openThread == thread) app.openThread = null
        }
    }
    val shown = page?.messages?.filterNot(app.library::isHidden)
    val hasUnread = shown?.any { !it.isRead && !it.isMine } == true
    LaunchedEffect(hasUnread, isOnScreen, access.isSmsApp) {
        if (hasUnread && isOnScreen && access.isSmsApp) app.library.markRead(listOf(thread))
    }

    LaunchedEffect(list) {
        snapshotFlow { (list.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0) to list.layoutInfo.totalItemsCount }.distinctUntilChanged().collect { (last, count) ->
            if (count > 0 && last > count - 20 && page?.hasMore == true && limit <= count + STEP / 2) limit += STEP
        }
    }
    // Only the newest one has a button: the others don't work any more
    val withCode = shown?.firstOrNull { it.key in codes }?.key
    val newest = shown?.firstOrNull()
    LaunchedEffect(newest?.key) {
        // Whoever reads older messages isn't torn away from them, unless they have just written something
        if (newest != null && target == null && (list.firstVisibleItemIndex <= 2 || newest.state == State.SENDING)) list.scrollToItem(0)
    }
    LaunchedEffect(shown != null, target) {
        val date = target ?: return@LaunchedEffect
        val index = shown?.indexOfFirst { it.date <= date } ?: return@LaunchedEffect
        if (index >= 0) list.scrollToItem(index)
        target = null
    }

    Column(Modifier.fillMaxSize().statusBarsPadding().besideCutout().windowInsetsPadding(WindowInsets.navigationBars.union(WindowInsets.ime))) {
        ChatTitle(app, access, messages, thread, people.orEmpty(), open) {
            closing.isDeleted = it
            back()
        }
        if (shown == null) {
            Box(Modifier.weight(1f))
        } else {
            LazyColumn(Modifier.weight(1f).page().align(Alignment.CenterHorizontally), list, PaddingValues(horizontal = SidePadding, vertical = 12.dp), reverseLayout = true) {
                itemsIndexed(shown, { _, message -> "${message.key.isMms} ${message.key.id}" }) { i, message ->
                    MessageItem(app, access, messages, message, country, open, newer = shown.getOrNull(i - 1), older = shown.getOrNull(i + 1), isGroup = people.orEmpty().size > 1, code = if (message.key == withCode) codes[message.key] else null)
                }
            }
        }
        val all = people
        when {
            all == null -> {}
            all.size > 1 -> GroupNote(app, all) { address ->
                scope.launch { io { app.store.threadOf(listOf(address)) }?.let { open(Place.Chat(it)) } }
            }
            all.size == 1 && canAnswer(all[0]) -> Writing(app, access, messages, thread, all[0], place.text, closing) { now, text ->
                replace(Place.Chat(now, text))
            }
            else -> Text(
                stringResource(R.string.cant_answer), Modifier.page().align(Alignment.CenterHorizontally).padding(horizontal = SidePadding, vertical = 18.dp),
                MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium,
            )
        }
    }
}

// Not further back: who looks for a code has just got it
private const val RECENT = 20

private fun codesIn(messages: List<Message>): Map<Key, String> =
    messages.take(RECENT).filter { !it.isMine }.mapNotNull { message -> findCode(message.text)?.let { message.key to it } }.toMap()

private class Closing {
    var isDeleted = false
}

// null if Android refused
suspend fun <T> io(work: () -> T): T? = withContext(Dispatchers.IO) {
    try {
        work()
    } catch (e: RuntimeException) {
        Log.e("Messages", "Android refused", e)
        null
    }
}

@Composable
private fun ChatTitle(app: MessagesApp, access: Access, messages: Messages, thread: Long, people: List<String>, open: (Place) -> Unit, back: (isDeleted: Boolean) -> Unit) {
    val settings = app.settings
    val scope = rememberCoroutineScope()
    val colors = MaterialTheme.colorScheme
    val address = people.singleOrNull()
    val name = app.contacts.name(people)
    var isBlocked by remember { mutableStateOf(false) }
    LaunchedEffect(address, access.isSmsApp) {
        if (address != null && access.isSmsApp) isBlocked = io { BlockedNumberContract.isBlocked(app, address) } == true
    }
    val cantOpen = stringResource(R.string.cant_open)
    val archived = stringResource(R.string.archived)
    val trusted = stringResource(R.string.trusted)
    val blocked = stringResource(R.string.blocked)
    val unblocked = stringResource(R.string.unblocked)
    val blockFailed = stringResource(R.string.block_failed)
    val deleted = pluralStringResource(R.plurals.conversations_deleted, 1, 1)

    // Asked in the menu and by "Undo"
    fun block(number: String, on: Boolean, text: String, withUndo: Boolean) {
        scope.launch {
            val isDone = io {
                if (on) {
                    app.contentResolver.insert(BlockedNumbers.CONTENT_URI, contentValuesOf(BlockedNumbers.COLUMN_ORIGINAL_NUMBER to number)) != null
                } else {
                    BlockedNumberContract.unblock(app, number) > 0
                }
            } == true
            if (isDone) isBlocked = on
            messages.show(if (isDone) text else blockFailed, if (isDone && withUndo) ({ block(number, false, unblocked, false) }) else null)
        }
    }

    TopRow {
        IconAction(R.drawable.ic_back, stringResource(R.string.back), { back(false) }, Modifier.padding(start = 6.dp))
        Column(Modifier.weight(1f).padding(start = 6.dp, end = 8.dp, top = 6.dp, bottom = 6.dp)) {
            // A name, so no capitals
            Text(name, Modifier.semantics { heading() }, colors.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleMedium)
            if (address != null && app.contacts.isKnown(address)) {
                Text(readable(address), color = colors.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall)
            }
        }
        if (address != null && canAnswer(address)) {
            IconAction(R.drawable.ic_call, stringResource(R.string.call), {
                // The phone app opens with the number in it, it doesn't call by itself
                if (!app.open(Intent(Intent.ACTION_DIAL, Uri.fromParts("tel", address, null)))) messages.show(cantOpen)
            })
        }
        MenuAction(R.drawable.ic_more, stringResource(R.string.menu)) {
            val id = "$thread"
            listOfNotNull(
                Choice(R.string.search) { open(Place.Find(thread)) },
                (id in settings.pinned).let { on -> Choice(R.string.pin, on) { settings.pin(listOf(thread), !on) } },
                (id in settings.muted).let { on -> Choice(R.string.mute, on) { settings.mute(listOf(thread), !on) } },
                (id in settings.archived).let { on ->
                    Choice(if (on) R.string.from_archive else R.string.to_archive) {
                        settings.archive(listOf(thread), !on)
                        if (!on) {
                            messages.show(archived, { settings.archive(listOf(thread), false) })
                            back(false)
                        }
                    }
                },
                if (app.library.all?.firstOrNull { it.id == thread }?.let(app.library::shelfOf) == Shelf.STRANGERS) Choice(R.string.trust) {
                    settings.trust(listOf(thread), true)
                    messages.show(trusted, { settings.trust(listOf(thread), false) })
                } else null,
                if (address != null && canAnswer(address) && !app.contacts.isKnown(address)) Choice(R.string.add_contact) {
                    val intent = Intent(Intent.ACTION_INSERT_OR_EDIT).setType(ContactsContract.Contacts.CONTENT_ITEM_TYPE).putExtra(ContactsContract.Intents.Insert.PHONE, address)
                    if (!app.open(intent)) messages.show(cantOpen)
                } else null,
                if (address != null) Choice(if (isBlocked) R.string.unblock else R.string.block) {
                    if (access.needSmsApp()) block(address, !isBlocked, if (isBlocked) unblocked else blocked, withUndo = !isBlocked)
                } else null,
                Choice(R.string.delete, divider = true) {
                    if (access.needSmsApp()) {
                        messages.showRemoval(app, app.library.removeConversations(listOf(thread)), deleted)
                        back(true)
                    }
                },
            )
        }
    }
}

@Composable
private fun MessageItem(app: MessagesApp, access: Access, messages: Messages, message: Message, country: String, open: (Place) -> Unit, newer: Message?, older: Message?, isGroup: Boolean, code: String?) {
    val colors = MaterialTheme.colorScheme
    val today = LocalDate.now()
    val day = timeOf(message.date).toLocalDate()
    val isFirstOfDay = older == null || timeOf(older.date).toLocalDate() != day
    val hasSameSender = { other: Message -> other.isMine == message.isMine && other.address == message.address }
    val isLast = newer == null || !hasSameSender(newer) || newer.date - message.date > TOGETHER || newer.state != message.state
    var showsTime by remember { mutableStateOf(false) }

    Column(Modifier.fillMaxWidth().padding(bottom = if (isLast) 12.dp else 4.dp)) {
        if (isFirstOfDay) {
            Caps(
                dayName(day, today, stringResource(R.string.today), stringResource(R.string.yesterday)),
                Modifier.align(Alignment.CenterHorizontally).padding(top = 16.dp, bottom = 12.dp).semantics { heading() },
                MaterialTheme.typography.labelSmall, colors.onSurfaceVariant,
            )
        }
        if (isGroup && !message.isMine && (older == null || isFirstOfDay || !hasSameSender(older))) {
            Text(app.contacts.name(message.address), Modifier.padding(top = 4.dp, bottom = 2.dp), colors.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
        }
        Column(Modifier.fillMaxWidth(0.84f).align(if (message.isMine) Alignment.End else Alignment.Start), horizontalAlignment = if (message.isMine) Alignment.End else Alignment.Start) {
            Bubble(app, access, messages, message, country, open) { showsTime = !showsTime }
            if (code != null) LineButton(stringResource(R.string.copy_code), { copy(app, code, isSecret = true) }, Modifier.padding(vertical = 6.dp))
            if (isLast || showsTime || message.isStarred || message.state == State.FAILED || message.state == State.SENDING) StateRow(app, access, message)
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun Bubble(app: MessagesApp, access: Access, messages: Messages, message: Message, country: String, open: (Place) -> Unit, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    var showsMenu by remember { mutableStateOf(false) }
    var showsDetails by remember { mutableStateOf(false) }
    var selecting by remember { mutableStateOf(false) }
    var link by remember { mutableStateOf<Link?>(null) }
    val scope = rememberCoroutineScope()
    val deleted = stringResource(R.string.message_deleted)
    val notStarred = stringResource(R.string.not_starred)
    val cantOpen = stringResource(R.string.cant_open)
    val spoken = "${if (message.isMine) stringResource(R.string.you) else app.contacts.name(message.address)}, ${clock(message.date)}"
    // The border tells whose it is, together with the side
    val frame = if (message.isMine) Modifier.border(1.dp, colors.outline).padding(horizontal = 14.dp, vertical = 10.dp) else Modifier.padding(vertical = 4.dp)
    Box {
        Column(
            Modifier
                .combinedClickable(onLongClickLabel = stringResource(R.string.menu), onLongClick = { showsMenu = true }, onClick = onClick)
                .semantics { stateDescription = spoken }
                .then(frame),
            Arrangement.spacedBy(8.dp),
        ) {
            if (message.isWaiting) Waiting(app, access, message)
            // Many large pictures at once could fill the memory
            var most by remember { mutableIntStateOf(MANY) }
            for (attachment in message.attachments.take(most)) AttachmentView(app, attachment) { if (!it) messages.show(cantOpen) }
            val more = message.attachments.size - most
            if (more > 0) LineButton(stringResource(R.string.show_more, more), { most += MANY })
            if (message.text.isNotEmpty()) {
                val shown = LocalResources.current.plain(message.text)
                Text(remember(shown) { withLinks(shown, country) { link = it } }, color = colors.onSurface, style = MaterialTheme.typography.bodyLarge)
            } else if (message.attachments.isEmpty() && !message.isWaiting) {
                Text(stringResource(R.string.picture_message), color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodyLarge)
            }
        }
        ChoiceMenu(showsMenu, { showsMenu = false }) {
            val hasText = message.text.isNotEmpty()
            listOfNotNull(
                if (hasText) Choice(R.string.copy) { copy(app, message.text) } else null,
                if (hasText) Choice(R.string.select_text) { selecting = true } else null,
                if (hasText) Choice(R.string.share) {
                    val intent = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, message.text)
                    app.open(Intent.createChooser(intent, null))
                } else null,
                Choice(R.string.star, message.isStarred) {
                    if (access.needSmsApp()) scope.launch { if (io { app.store.star(message.key, !message.isStarred) } != true) messages.show(notStarred) }
                },
                Choice(R.string.details) { showsDetails = true },
                Choice(R.string.delete, divider = true) {
                    if (access.needSmsApp()) messages.showRemoval(app, app.library.remove(setOf(message.key)), deleted)
                },
            )
        }
    }
    link?.takeIf { it.isNumber }?.let { NumberBox(app, access, messages, it.address, message.thread, open) { link = null } }
    link?.takeIf { !it.isNumber }?.address?.let { address ->
        // Most fraud comes by SMS, so the whole address is shown before anything opens
        ActionBox(stringResource(R.string.open_link), null, { link = null }, listOf(
            Action(stringResource(R.string.copy)) {
                copy(app, address)
                link = null
            },
            Action(stringResource(R.string.open), strong = true) {
                if (!app.open(Intent(Intent.ACTION_VIEW, Uri.parse(address)))) messages.show(cantOpen)
                link = null
            },
        )) { Code(address) }
    }
    if (selecting) {
        ActionBox(stringResource(R.string.message), null, { selecting = false }, listOf(Action(stringResource(R.string.close)) { selecting = false })) {
            SelectionContainer { Text(message.text, color = colors.onSurface, style = MaterialTheme.typography.bodyLarge) }
        }
    }
    if (showsDetails) {
        var sim by remember { mutableStateOf<Sim?>(null) }
        LaunchedEffect(message.key) { sim = io { app.sender.sims().firstOrNull { it.id == message.sim } } }
        val lines = listOfNotNull(
            if (message.address.isEmpty()) null else stringResource(if (message.isMine) R.string.to else R.string.from) to readable(message.address),
            if (message.sent > 0) stringResource(R.string.sent) to fullTime(message.sent) else null,
            if (!message.isMine) stringResource(R.string.received) to fullTime(message.date) else if (message.sent <= 0) stringResource(R.string.message) to fullTime(message.date) else null,
            sim?.let { stringResource(R.string.sim, it.slot) to it.name },
            // Android writes -1 if there is none
            if (message.error > 0) stringResource(R.string.error_number) to "${message.error}" else null,
        )
        ActionBox(stringResource(R.string.details), null, { showsDetails = false }, listOf(Action(stringResource(R.string.close)) { showsDetails = false })) {
            for ((what, text) in lines) {
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Caps(what, style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant)
                    Text(text, color = colors.onSurface, style = MaterialTheme.typography.bodyMedium)
                }
            }
        }
    }
}

// What can be done with a number in a message. It is shown first: numbers of others can be expensive.
@Composable
private fun NumberBox(app: MessagesApp, access: Access, messages: Messages, number: String, from: Long, open: (Place) -> Unit, onClose: () -> Unit) {
    val scope = rememberCoroutineScope()
    val cantOpen = stringResource(R.string.cant_open)
    val cantWrite = stringResource(R.string.cant_write)
    LaunchedEffect(number) { app.contacts.load(listOf(number)) }
    ActionBox(if (app.contacts.isKnown(number)) app.contacts.name(number) else stringResource(R.string.phone_number), null, onClose, listOf(
        Action(stringResource(R.string.copy)) {
            copy(app, number)
            onClose()
        },
        Action(stringResource(R.string.write)) {
            if (access.needSmsApp()) scope.launch {
                val thread = io { app.store.threadOf(listOf(number)) }
                onClose()
                // The number of the one who wrote it: already there
                if (thread == null) messages.show(cantWrite) else if (thread != from) open(Place.Chat(thread))
            }
        },
        Action(stringResource(R.string.call), strong = true) {
            // The phone app opens with the number in it, it doesn't call by itself
            if (!app.open(Intent(Intent.ACTION_DIAL, Uri.fromParts("tel", number, null)))) messages.show(cantOpen)
            onClose()
        },
    )) { Code(readable(number)) }
}

// A picture message that is still at the phone company
@Composable
private fun Waiting(app: MessagesApp, access: Access, message: Message) {
    val scope = rememberCoroutineScope()
    val id = message.key.id
    val isLoading = id in app.loader.loading
    val text = when {
        isLoading -> R.string.picture_loading
        message.isGone -> R.string.picture_gone
        id in app.loader.failed -> R.string.picture_failed
        else -> R.string.picture_waiting
    }
    Text(stringResource(text), color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyLarge)
    if (!isLoading && !message.isGone) {
        LineButton(stringResource(R.string.load), { if (access.needSmsApp()) scope.launch { io { app.loader.load(id, isAuto = false) } } })
    }
}

private fun withLinks(text: String, country: String, onLink: (Link) -> Unit) = buildAnnotatedString {
    val look = TextLinkStyles(SpanStyle(textDecoration = TextDecoration.Underline))
    var at = 0
    for (link in findAll(text) { knownNumber(it, country) }) {
        append(text.substring(at, link.range.first))
        withLink(LinkAnnotation.Clickable("link", look) { onLink(link) }) { append(text.substring(link.range)) }
        at = link.range.last + 1
    }
    append(text.substring(at))
}

@Composable
private fun StateRow(app: MessagesApp, access: Access, message: Message) {
    val colors = MaterialTheme.colorScheme
    val scope = rememberCoroutineScope()
    val starred = if (message.isStarred) stringResource(R.string.starred) else null
    if (message.state != State.FAILED) {
        val state = when (message.state) {
            State.SENDING -> stringResource(R.string.sending)
            State.SENT -> stringResource(R.string.sent)
            State.DELIVERED -> stringResource(R.string.delivered)
            else -> null
        }
        Caps(listOfNotNull(clock(message.date), state, starred).joinToString(" · "), Modifier.padding(top = 4.dp), MaterialTheme.typography.labelSmall, colors.onSurfaceVariant)
        return
    }
    val reason = when (message.error) {
        SmsManager.RESULT_ERROR_RADIO_OFF -> stringResource(R.string.airplane_mode)
        SmsManager.RESULT_ERROR_NO_SERVICE -> stringResource(R.string.no_signal)
        else -> null
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Caps(listOfNotNull(stringResource(R.string.not_sent), reason, starred).joinToString(" · "), style = MaterialTheme.typography.labelSmall, color = colors.error)
        // A picture message of another app can't be sent from here
        if (!message.key.isMms) {
            Box(
                Modifier.clickable(role = Role.Button) {
                    if (access.needSmsApp()) scope.launch { io { app.sender.again(message, app.sender.simFor(message.thread)) } }
                }.heightIn(min = 48.dp).padding(start = 14.dp),
                Alignment.Center,
            ) { Caps(stringResource(R.string.try_again), style = MaterialTheme.typography.labelSmall) }
        }
    }
}

@Composable
private fun GroupNote(app: MessagesApp, people: List<String>, onChoose: (String) -> Unit) {
    var isChoosing by remember { mutableStateOf(false) }
    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
    Column(Modifier.page().padding(horizontal = SidePadding, vertical = 14.dp), Arrangement.spacedBy(12.dp)) {
        Text(stringResource(R.string.group_note), color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
        LineButton(stringResource(R.string.write_to_one), { isChoosing = true })
    }
    if (isChoosing) {
        ActionBox(stringResource(R.string.write_to_one), null, { isChoosing = false }, listOf(Action(stringResource(R.string.cancel)) { isChoosing = false })) {
            Column {
                for (address in people.filter(::canAnswer)) {
                    BoxRow(app.contacts.name(address), null) {
                        isChoosing = false
                        onChoose(address)
                    }
                }
            }
        }
    }
}

@Composable
private fun Writing(app: MessagesApp, access: Access, messages: Messages, thread: Long, address: String, given: String, closing: Closing, onMoved: (Long, String) -> Unit) {
    val scope = rememberCoroutineScope()
    var text by rememberSaveable { mutableStateOf(given) }
    // Until the draft was read, an empty field doesn't mean that there is none
    var isReady by remember { mutableStateOf(false) }
    var isGivenUsed by rememberSaveable { mutableStateOf(false) }
    var sims by remember { mutableStateOf(emptyList<Sim>()) }
    var sim by rememberSaveable { mutableIntStateOf(-1) }
    val sendFailed = stringResource(R.string.send_failed)
    val sendingSoon = stringResource(R.string.sending_soon)

    val returned = app.returned
    LaunchedEffect(returned) {
        if (returned != null && returned.thread == thread) {
            text = if (text.isEmpty()) returned.text else "${returned.text}\n$text"
            app.returned = null
        }
    }

    LaunchedEffect(thread) {
        val before = text
        val draft = io { app.store.draft(thread) }
        // The draft is what was written last, also on another page of this conversation. Not if someone types already.
        if (draft != null && text == before && (access.isSmsApp || text.isEmpty())) {
            // What another app wants to be written comes after what was written already
            text = if (isGivenUsed || given == draft) draft else listOf(draft, given).filter { it.isNotEmpty() }.joinToString("\n")
        }
        isGivenUsed = true
        isReady = true
        sims = io { app.sender.sims() }.orEmpty()
        if (sim == -1) sim = io { app.sender.simFor(thread) } ?: -1
    }
    val current by rememberUpdatedState(text)
    val canSave by rememberUpdatedState(isReady && access.isSmsApp)
    LifecycleResumeEffect(thread) {
        onPauseOrDispose {
            if (canSave && !closing.isDeleted) {
                app.store.noteDraft(thread, current)
                // Goes on although this page is closed
                app.scope.launch { io { app.store.saveDraft(thread, address) } }
            }
        }
    }
    val moved by rememberUpdatedState(onMoved)
    var isShown by remember { mutableStateOf(true) }
    DisposableEffect(Unit) { onDispose { isShown = false } }
    LifecycleResumeEffect(address) {
        // Android removes a conversation without messages and makes a new one for the next message
        val look = scope.launch {
            val now = io { app.store.newThread(thread, address) }
            if (now != null) moved(now, text)
        }
        onPauseOrDispose { look.cancel() }
    }

    WritingRow(text, { text = it }, sims, sim, { sim = it }) {
        if (access.needSmsApp()) {
            val message = text
            // At once, so that a second press doesn't send it twice
            text = ""
            app.store.noteDraft(thread, "")
            app.scope.launch {
                val waits = app.settings.waitsToSend
                val uri = io { if (waits) app.sender.queue(address, message, sim) else app.sender.send(address, message, sim)?.uri }
                if (uri == null) {
                    // Nothing was saved, so it goes back into the field, and into the draft if this page is closed by now
                    text = if (text.isEmpty()) message else "$message\n$text"
                    app.store.noteDraft(thread, text)
                    messages.show(sendFailed)
                }
                val now = io { uri?.lastPathSegment?.toLongOrNull()?.let(app.store::sms)?.thread }
                if (waits && uri != null) messages.showSending(app, sendingSoon, listOf(uri), {
                    val place = now ?: thread
                    // Back into the field, or into the draft if the conversation isn't open any more
                    if (app.openThread == place) {
                        app.returned = Returned(place, message)
                    } else {
                        io { app.addToDraft(address, message) }
                    }
                })
                io { app.store.saveDraft(thread, address) }
                if (uri != null) io { app.shortcuts.publish(now ?: thread) }
                if (now != null && now != thread && isShown) moved(now, text)
            }
        }
    }
}

@Composable
fun WritingRow(text: String, onText: (String) -> Unit, sims: List<Sim>, sim: Int, onSim: (Int) -> Unit, onSend: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val style = MaterialTheme.typography.bodyLarge
    val label = stringResource(R.string.write_message)
    // A long text costs as much as several messages
    val count = remember(text) { if (text.isEmpty()) 0 else SmsMessage.calculateLength(text, false)[0] }
    HorizontalDivider(color = colors.outlineVariant)
    Row(Modifier.page().padding(start = SidePadding, end = 6.dp), verticalAlignment = Alignment.Bottom) {
        BasicTextField(
            text, onText,
            Modifier.weight(1f).heightIn(min = 60.dp).padding(vertical = 18.dp).semantics { if (text.isEmpty()) contentDescription = label },
            textStyle = style.copy(color = colors.onSurface),
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
            maxLines = 6,
            cursorBrush = SolidColor(colors.onSurface),
            decorationBox = { field ->
                Box {
                    if (text.isEmpty()) Text(label, color = colors.onSurfaceVariant, style = style)
                    field()
                }
            },
        )
        Column(Modifier.padding(vertical = 6.dp), horizontalAlignment = Alignment.End) {
            if (count > 1) {
                Caps(pluralStringResource(R.plurals.sms_count, count, count), Modifier.padding(horizontal = 14.dp), MaterialTheme.typography.labelSmall, colors.onSurfaceVariant)
            }
            Row {
                val chosen = sims.firstOrNull { it.id == sim }
                if (sims.size > 1 && chosen != null) {
                    val spoken = stringResource(R.string.sim_label, chosen.slot, chosen.name)
                    Box(
                        Modifier.clickable(role = Role.Button) { onSim(sims[(sims.indexOf(chosen) + 1) % sims.size].id) }
                            .semantics(mergeDescendants = true) { contentDescription = spoken }.heightIn(min = 48.dp).padding(horizontal = 14.dp),
                        Alignment.Center,
                    ) { Caps(shortName(chosen, sims) ?: stringResource(R.string.sim, chosen.slot), color = colors.onSurfaceVariant) }
                }
                if (text.isNotBlank()) {
                    Box(Modifier.clickable(role = Role.Button, onClick = onSend).heightIn(min = 48.dp).padding(horizontal = 14.dp), Alignment.Center) {
                        Caps(stringResource(R.string.send))
                    }
                }
            }
        }
    }
}
