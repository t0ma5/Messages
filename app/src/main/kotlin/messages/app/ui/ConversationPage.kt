// The first page, the archive and the unknown senders: lists of conversations
package messages.app.ui

import android.content.Intent
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import java.time.LocalDate
import kotlinx.coroutines.launch
import messages.app.MessagesApp
import messages.app.R
import messages.app.data.Conversation
import messages.app.data.Removal
import messages.app.data.Shelf

@Composable
fun ConversationPage(app: MessagesApp, access: Access, messages: Messages, shelf: Shelf, open: (Place) -> Unit, back: () -> Unit, onlyUnread: Boolean = false) {
    val settings = app.settings
    val resources = LocalResources.current
    // null: nothing is being selected
    var chosen by remember { mutableStateOf<Set<Long>?>(null) }
    val isArchive = shelf == Shelf.ARCHIVE
    val scope = rememberCoroutineScope()
    val list = app.library.conversations(shelf)?.let { all -> if (onlyUnread) all.filter { it.unread > 0 } else all }
    // One that is gone meanwhile can't stay selected
    val selected = chosen?.let { some -> list.orEmpty().map { it.id }.filter { it in some } }
    val archived = stringResource(R.string.archived)
    val unarchived = stringResource(R.string.unarchived)
    val trusted = stringResource(R.string.trusted)
    val nothingReceived = stringResource(R.string.nothing_received)

    fun trust(threads: List<Long>) {
        settings.trust(threads, true)
        chosen = null
        messages.show(trusted, { settings.trust(threads, false) })
    }
    fun markRead(threads: List<Long>) {
        threads.forEach(app.notifications::cancel)
        app.library.markRead(threads)
    }
    fun markUnread(threads: List<Long>) {
        scope.launch {
            val count = threads.count { app.library.markUnread(it) }
            if (count == 0) messages.show(nothingReceived)
        }
    }
    fun archive(threads: List<Long>) {
        settings.archive(threads, !isArchive)
        chosen = null
        messages.show(if (isArchive) unarchived else archived, { settings.archive(threads, isArchive) })
    }
    // false: Android has to be asked first
    fun delete(threads: List<Long>): Boolean {
        if (!access.needSmsApp()) return false
        chosen = null
        messages.showRemoval(app, app.library.removeConversations(threads), resources.getQuantityString(R.plurals.conversations_deleted, threads.size, threads.size))
        return true
    }

    BackHandler(selected != null) { chosen = null }
    Column(Modifier.fillMaxSize().statusBarsPadding().besideCutout()) {
        if (selected != null) {
            SelectionRow(pluralStringResource(R.plurals.selected, selected.size, selected.size), stringResource(R.string.cancel), { chosen = null }) {
                if (selected.isNotEmpty()) {
                    IconAction(R.drawable.ic_delete, stringResource(R.string.delete), { delete(selected) })
                    MenuAction(R.drawable.ic_more, stringResource(R.string.menu)) {
                        listOfNotNull(
                            if (shelf == Shelf.STRANGERS) Choice(R.string.trust) { trust(selected) } else null,
                            Choice(if (isArchive) R.string.from_archive else R.string.to_archive) { archive(selected) },
                            Choice(R.string.mark_read) {
                                if (access.needSmsApp()) {
                                    markRead(selected)
                                    chosen = null
                                }
                            },
                            Choice(R.string.mark_unread) {
                                if (access.needSmsApp()) {
                                    markUnread(selected)
                                    chosen = null
                                }
                            },
                            selected.all { "$it" in settings.pinned }.let { on ->
                                Choice(R.string.pin, on) {
                                    settings.pin(selected, !on)
                                    chosen = null
                                }
                            },
                            selected.all { "$it" in settings.muted }.let { on ->
                                Choice(R.string.mute, on) {
                                    settings.mute(selected, !on)
                                    chosen = null
                                }
                            },
                        )
                    }
                }
            }
        } else if (shelf != Shelf.LIST || onlyUnread) {
            TopRow {
                IconAction(R.drawable.ic_back, stringResource(R.string.back), back, Modifier.padding(start = 6.dp))
                Caps(stringResource(if (onlyUnread) R.string.only_unread else if (isArchive) R.string.archive else R.string.strangers), Modifier.weight(1f).padding(start = 6.dp), MaterialTheme.typography.labelLarge)
                if (!list.isNullOrEmpty()) IconAction(R.drawable.ic_check, stringResource(R.string.select), { chosen = emptySet() })
            }
        } else {
            TitleRow(stringResource(R.string.app_name)) {
                if (access.canRead) {
                    IconAction(R.drawable.ic_search, stringResource(R.string.search), { open(Place.Find()) })
                    IconAction(R.drawable.ic_add, stringResource(R.string.new_message), { if (access.needSmsApp()) open(Place.New()) })
                }
                MenuAction(R.drawable.ic_more, stringResource(R.string.menu)) {
                    listOfNotNull(
                        if (list.isNullOrEmpty()) null else Choice(R.string.select) { chosen = emptySet() },
                        if (list.orEmpty().any { it.unread > 0 }) Choice(R.string.only_unread) { open(Place.Unread) } else null,
                        if (access.canRead && app.library.hasStarred) Choice(R.string.starred) { open(Place.Starred) } else null,
                        if (access.canRead) Choice(R.string.archive) { open(Place.Archive) } else null,
                        if (access.canRead && settings.separatesStrangers) Choice(R.string.strangers) { open(Place.Strangers) } else null,
                        Choice(R.string.settings) { open(Place.Settings) },
                    )
                }
            }
        }
        BackupRow(app)
        if (access.canRead && selected == null) {
            if (!access.isSmsApp) {
                Notice(stringResource(R.string.not_sms_app), Action(stringResource(R.string.change)) { access.needSmsApp() })
            } else if (!access.canNotify) {
                Notice(stringResource(R.string.no_notifications), Action(stringResource(R.string.turn_on)) {
                    app.open(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, app.packageName))
                })
            }
        }
        if (shelf == Shelf.LIST && !onlyUnread && selected == null && access.canRead) {
            // Nobody is told when they write, so this is the only sign of it
            val count = app.library.conversations(Shelf.STRANGERS).orEmpty().sumOf { it.unread }
            if (count > 0) ListRow(stringResource(R.string.strangers), { open(Place.Strangers) }, Modifier.page(), info = pluralStringResource(R.plurals.unread, count, count))
        }
        when {
            !access.canRead -> EmptyStart(
                stringResource(R.string.start_text),
                Action(stringResource(R.string.make_sms_app)) { access.needSmsApp() },
                Action(stringResource(R.string.only_look)) { access.askToRead() },
            )
            // Still reading: that is short
            list == null -> {}
            list.isEmpty() && onlyUnread -> Empty(stringResource(R.string.no_unread))
            list.isEmpty() && isArchive -> Empty(stringResource(R.string.empty_archive))
            list.isEmpty() && shelf == Shelf.STRANGERS -> Empty(stringResource(R.string.no_strangers))
            list.isEmpty() -> EmptyStart(stringResource(R.string.no_messages), Action(stringResource(R.string.new_message)) { if (access.needSmsApp()) open(Place.New()) })
            else -> Conversations(app, list, selected, { id ->
                val now = chosen
                if (now == null) {
                    open(Place.Chat(id))
                } else {
                    chosen = if (id in now) now - id else now + id
                }
            }, { id -> chosen = chosen.orEmpty() + id }, { id -> delete(listOf(id)) }) { conversation ->
                if (access.needSmsApp()) {
                    val threads = listOf(conversation.id)
                    if (conversation.unread > 0) markRead(threads) else markUnread(threads)
                }
            }
        }
    }
}

@Composable
private fun Conversations(
    app: MessagesApp, list: List<Conversation>, selected: List<Long>?,
    onClick: (Long) -> Unit, onLongClick: (Long) -> Unit, onDelete: (Long) -> Boolean, onMark: (Conversation) -> Unit,
) {
    val state = rememberLazyListState()
    val today = LocalDate.now()
    val first = list.first().id
    // A new message comes in above the first row. Whoever was at the top wants to see it.
    LaunchedEffect(first) { if (state.firstVisibleItemIndex <= 1) state.scrollToItem(0) }
    LazyColumn(Modifier.page(), state, WindowInsets.navigationBars.asPaddingValues()) {
        items(list, { it.id }) { conversation ->
            val delete = stringResource(R.string.delete)
            val mark = stringResource(if (conversation.unread > 0) R.string.mark_read else R.string.mark_unread)
            SwipeRow(selected == null, delete, { onDelete(conversation.id) }, mark, { onMark(conversation) }) {
                val actions = listOf(
                    CustomAccessibilityAction(delete) { onDelete(conversation.id) },
                    CustomAccessibilityAction(mark) {
                        onMark(conversation)
                        true
                    },
                )
                ConversationRow(app, conversation, today, selected?.contains(conversation.id), actions, { onClick(conversation.id) }, { onLongClick(conversation.id) })
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ConversationRow(app: MessagesApp, conversation: Conversation, today: LocalDate, selected: Boolean?, actions: List<CustomAccessibilityAction>, onClick: () -> Unit, onLongClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val isUnread = conversation.unread > 0
    val id = conversation.id.toString()
    val react = if (selected != null) {
        Modifier.toggleable(selected, role = Role.Checkbox) { onClick() }
    } else {
        Modifier.combinedClickable(onLongClickLabel = stringResource(R.string.select), onLongClick = onLongClick, onClick = onClick)
    }
    // At most one of these: the most important
    val state = when {
        conversation.isFailed -> stringResource(R.string.not_sent)
        isUnread -> pluralStringResource(R.plurals.unread, conversation.unread, conversation.unread)
        conversation.draft != null -> stringResource(R.string.draft)
        id in app.settings.muted -> stringResource(R.string.muted)
        id in app.settings.pinned -> stringResource(R.string.pinned)
        else -> null
    }
    Column(Modifier.fillMaxWidth()) {
        HorizontalDivider(Modifier.padding(horizontal = SidePadding), color = colors.outlineVariant)
        Row(react.semantics { if (selected == null) customActions = actions }.fillMaxWidth().padding(horizontal = SidePadding, vertical = 14.dp), Arrangement.spacedBy(14.dp)) {
            if (selected != null) Square(selected, Modifier.padding(top = 3.dp))
            Column(Modifier.weight(1f), Arrangement.spacedBy(4.dp)) {
                Text(
                    app.contacts.name(conversation.addresses), color = colors.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.titleMedium, fontWeight = if (isUnread) FontWeight.SemiBold else FontWeight.Medium,
                )
                Text(
                    // Line breaks would leave one word in the only line there is
                    (conversation.draft ?: LocalResources.current.plain(conversation.text)).ifEmpty { stringResource(R.string.picture_message) }.replace('\n', ' '),
                    color = if (isUnread) colors.onSurface else colors.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            Column(Modifier.padding(top = 4.dp), Arrangement.spacedBy(8.dp), Alignment.End) {
                Caps(shortTime(conversation.date, today, stringResource(R.string.yesterday)), style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant)
                if (state != null) {
                    val color = if (conversation.isFailed) colors.error else if (isUnread) colors.onSurface else colors.onSurfaceVariant
                    Caps(state, style = MaterialTheme.typography.labelSmall, color = color)
                }
            }
        }
    }
}

// Deleted when "Undo" is gone
fun Messages.showRemoval(app: MessagesApp, removal: Removal, text: String) =
    show(text, { app.library.undo(removal) }, { app.library.finish(removal) })

@Composable
fun BackupRow(app: MessagesApp) {
    val progress = app.backup.progress ?: return
    val text = stringResource(if (progress.isImport) R.string.importing else R.string.exporting, progress.count)
    JobRow(text, (progress.part * 1000).toInt(), 1000, stringResource(R.string.cancel), app.backup::cancel)
}
