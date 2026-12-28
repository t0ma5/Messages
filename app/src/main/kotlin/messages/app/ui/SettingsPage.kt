// What is set once and then left alone
package messages.app.ui

import android.content.Intent
import android.net.Uri
import android.provider.Settings as SystemSettings
import android.telecom.TelecomManager
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.CreateDocument
import androidx.activity.result.contract.ActivityResultContracts.OpenDocument
import androidx.activity.result.contract.ActivityResultContracts.OpenDocumentTree
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import android.content.ActivityNotFoundException
import java.time.LocalDate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import messages.app.MessagesApp
import messages.app.R
import messages.app.data.BackupResult
import messages.app.data.SEALED
import messages.app.data.SHORTEST_PASSWORD

private const val REPOSITORY = "https://github.com/t0ma5/Messages"

private enum class Asked { NEW_PASSWORD, PASSWORD, EXPORT }

@Composable
fun SettingsPage(app: MessagesApp, access: Access, messages: Messages, openLicences: () -> Unit, back: () -> Unit) {
    val settings = app.settings
    val cantOpen = stringResource(R.string.cant_open)
    val needsRole = stringResource(R.string.needs_sms_app)
    // Android asks where, so the app needs no access to files
    val save = rememberLauncherForActivityResult(CreateDocument("application/json")) { uri -> uri?.let { app.backup.save(it) } }
    val saveSealed = rememberLauncherForActivityResult(CreateDocument("application/octet-stream")) { uri -> uri?.let { app.backup.save(it, isSealed = true) } }
    val load = rememberLauncherForActivityResult(OpenDocument()) { uri -> uri?.let { app.backup.load(it) } }

    val folders = rememberLauncherForActivityResult(OpenDocumentTree()) { folder ->
        if (folder != null) {
            app.autoBackup.turnOn(folder)
            backUp(app, messages, always = false)
        }
    }

    val activity = LocalActivity.current
    val lockOn = stringResource(R.string.lock_on)
    val lockOff = stringResource(R.string.lock_off)
    val lockImpossible = stringResource(R.string.lock_impossible)
    var asks by remember { mutableStateOf<Asked?>(null) }
    var isMakingKey by remember { mutableStateOf(false) }

    fun open(intent: Intent) {
        if (!app.open(intent)) messages.show(cantOpen)
    }

    // Without a browser the address can still be typed in elsewhere
    val noBrowser = stringResource(R.string.no_browser, REPOSITORY.removePrefix("https://"))
    fun openPage(address: String) {
        if (!app.open(Intent(Intent.ACTION_VIEW, Uri.parse(address)))) messages.show(noBrowser)
    }

    // A phone without an app for files
    fun choose(launch: () -> Unit) = try {
        launch()
    } catch (_: ActivityNotFoundException) {
        messages.show(cantOpen)
    }

    fun exportOpen() = choose { save.launch("Messages ${LocalDate.now()}.json") }

    fun setPassword(password: String?) {
        asks = null
        isMakingKey = true
        app.scope.launch {
            try {
                withContext(Dispatchers.Default) { app.autoBackup.setPassword(password) }
            } finally {
                isMakingKey = false
            }
            messages.show(app.getString(if (password == null) R.string.password_removed else R.string.password_set))
            // Not only tomorrow
            if (app.autoBackup.isOn) app.autoBackup.run(always = true)
        }
    }

    when (asks) {
        Asked.NEW_PASSWORD -> PasswordBox(
            stringResource(R.string.backup_password), stringResource(R.string.password_text), stringResource(R.string.set_password),
            onCancel = { asks = null }, shortest = SHORTEST_PASSWORD,
        ) { setPassword(it) }
        Asked.PASSWORD -> ActionBox(
            stringResource(R.string.backup_password), stringResource(R.string.password_change_text), { asks = null },
            listOf(
                Action(stringResource(R.string.cancel)) { asks = null },
                Action(stringResource(R.string.remove)) { setPassword(null) },
                Action(stringResource(R.string.change), strong = true) { asks = Asked.NEW_PASSWORD },
            ),
        )
        Asked.EXPORT -> ActionBox(
            stringResource(R.string.export_messages), stringResource(R.string.export_text), { asks = null },
            listOf(
                Action(stringResource(R.string.cancel)) { asks = null },
                Action(stringResource(R.string.without_password)) {
                    asks = null
                    exportOpen()
                },
                Action(stringResource(R.string.with_password), strong = true) {
                    asks = null
                    choose { saveSealed.launch("Messages ${LocalDate.now()}$SEALED") }
                },
            ),
        )
        null -> {}
    }

    ToolScreen(stringResource(R.string.settings), back) {
        BackupRow(app)
        Column(Modifier.page().verticalScroll(rememberScrollState()).navigationBarsPadding().padding(bottom = 32.dp)) {
            Group(R.string.messages)
            Press(stringResource(R.string.notifications), stringResource(R.string.notifications_note)) {
                open(Intent(SystemSettings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(SystemSettings.EXTRA_APP_PACKAGE, app.packageName))
            }
            Setting(R.string.wait_to_send, R.string.wait_note, settings.waitsToSend) { settings.waitsToSend = it }
            Setting(R.string.separate_strangers, R.string.strangers_note, settings.separatesStrangers) {
                settings.separatesStrangers = it
                // Only now it matters who was answered
                app.library.refresh()
                if (it && !access.canReadContacts) access.askContacts()
            }
            Setting(R.string.delivery_reports, R.string.delivery_note, settings.deliveryReports) { settings.deliveryReports = it }
            Press(stringResource(R.string.blocked_numbers), stringResource(R.string.blocked_note)) {
                val intent = app.getSystemService(TelecomManager::class.java)?.createManageBlockedNumbersIntent()
                if (intent == null) messages.show(cantOpen) else open(intent)
            }

            Group(R.string.privacy)
            Setting(R.string.app_lock, R.string.app_lock_note, settings.lock) { on ->
                val turn = {
                    settings.lock = on
                    if (on) app.scope.launch { io { app.notifications.hide() } }
                    messages.show(if (on) lockOn else lockOff)
                }
                when {
                    on -> if (app.lock.isPossible) turn() else messages.show(lockImpossible)
                    // Without a screen lock on the phone there is nothing to ask for
                    !app.lock.isPossible -> turn()
                    activity != null -> app.lock.ask(activity, turn)
                }
            }

            Group(R.string.look)
            Setting(R.string.light_theme, null, settings.light) { settings.light = it }

            Group(R.string.backup)
            if (settings.backupFolder.isEmpty()) {
                Press(stringResource(R.string.backup_on), stringResource(R.string.backup_on_note)) {
                    if (access.canRead) choose { folders.launch(null) } else access.needSmsApp()
                }
            } else {
                Press(stringResource(R.string.backup_folder), app.autoBackup.folderName()) { choose { folders.launch(null) } }
                val last = settings.backupTime
                val state = when {
                    settings.backupFailed -> stringResource(R.string.backup_failed)
                    last == 0L -> stringResource(R.string.backup_never)
                    else -> stringResource(R.string.backup_last, fullTime(last))
                }
                Press(stringResource(R.string.backup_now), state) { backUp(app, messages, always = true) }
                Press(stringResource(R.string.backup_off), stringResource(R.string.backup_off_note)) { app.autoBackup.turnOff() }
            }
            val hasPassword = settings.backupKey.isNotEmpty()
            val passwordNote = when {
                isMakingKey -> R.string.password_busy
                hasPassword -> R.string.password_on
                else -> R.string.password_off
            }
            Press(stringResource(R.string.backup_password), stringResource(passwordNote)) {
                if (!isMakingKey) asks = if (hasPassword) Asked.PASSWORD else Asked.NEW_PASSWORD
            }

            Group(R.string.files)
            Press(stringResource(R.string.export_messages), stringResource(if (hasPassword) R.string.export_note_password else R.string.export_note)) {
                when {
                    !access.canRead -> access.needSmsApp()
                    hasPassword -> asks = Asked.EXPORT
                    else -> exportOpen()
                }
            }
            Press(stringResource(R.string.import_messages), stringResource(R.string.import_note)) {
                // Other apps give these files all kinds of types
                if (access.isSmsApp) {
                    choose { load.launch(arrayOf("*/*")) }
                } else {
                    messages.show(needsRole)
                    access.needSmsApp()
                }
            }

            Group(R.string.about)
            // The browser opens it: this app can't go online, so it can't look by itself either
            val version = remember { app.packageManager.getPackageInfo(app.packageName, 0).versionName.orEmpty() }
            Press(stringResource(R.string.updates), stringResource(R.string.updates_note, version)) {
                openPage("$REPOSITORY/releases/latest")
            }
            Press(stringResource(R.string.licences), stringResource(R.string.licences_note), onClick = openLicences)
            Press(stringResource(R.string.github), REPOSITORY.removePrefix("https://"), R.drawable.ic_github) {
                openPage(REPOSITORY)
            }
        }
    }
}

// One field, and what is typed can be seen: a mistake in it would lock the files for good.
// tried: this one was wrong. shortest: only for a new one.
@Composable
fun PasswordBox(title: String, text: String?, action: String, onCancel: () -> Unit, tried: String? = null, shortest: Int = 1, onDone: (String) -> Unit) {
    var password by remember { mutableStateOf(tried.orEmpty()) }
    var isShort by remember { mutableStateOf(false) }
    val focus = remember { FocusRequester() }
    fun done() {
        isShort = password.trim().length < shortest
        if (!isShort) onDone(password)
    }
    Question(title, text, action, onCancel, ::done) {
        LaunchedEffect(Unit) { focus.requestFocus() }
        LineField(
            password,
            {
                password = it
                isShort = false
            },
            stringResource(R.string.password), Modifier.focusRequester(focus),
            problem = when {
                isShort -> pluralStringResource(R.plurals.password_short, shortest, shortest)
                tried != null && password == tried -> stringResource(R.string.wrong_password)
                else -> null
            },
            // No suggestions, and the keyboard doesn't learn it
            keyboard = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done),
            onDone = ::done,
        )
    }
}

private fun backUp(app: MessagesApp, messages: Messages, always: Boolean) {
    app.scope.launch {
        val text = when (app.autoBackup.run(always)) {
            BackupResult.DONE -> R.string.backup_done
            BackupResult.EMPTY -> R.string.no_messages
            BackupResult.BUSY -> R.string.backup_busy
            BackupResult.FAILED -> R.string.backup_failed
        }
        messages.show(app.getString(text))
    }
}

@Composable
fun LicencesPage(back: () -> Unit) = ToolScreen(stringResource(R.string.licences), back) {
    Text(
        stringResource(R.string.licences_text),
        Modifier.page().verticalScroll(rememberScrollState()).navigationBarsPadding().padding(horizontal = SidePadding, vertical = 12.dp),
        MaterialTheme.colorScheme.onSurface, style = MaterialTheme.typography.bodyMedium,
    )
}
