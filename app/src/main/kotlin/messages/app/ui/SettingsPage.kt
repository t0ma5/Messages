// What is set once and then left alone
package messages.app.ui

import android.content.Intent
import android.net.Uri
import android.provider.Settings as SystemSettings
import android.telecom.TelecomManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.CreateDocument
import androidx.activity.result.contract.ActivityResultContracts.OpenDocument
import androidx.activity.result.contract.ActivityResultContracts.OpenDocumentTree
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import android.content.ActivityNotFoundException
import java.time.LocalDate
import kotlinx.coroutines.launch
import messages.app.MessagesApp
import messages.app.R
import messages.app.data.BackupResult

private const val REPOSITORY = "https://github.com/t0ma5/Messages"

@Composable
fun SettingsPage(app: MessagesApp, access: Access, messages: Messages, openLicences: () -> Unit, back: () -> Unit) {
    val settings = app.settings
    val cantOpen = stringResource(R.string.cant_open)
    val needsRole = stringResource(R.string.needs_sms_app)
    // Android asks where, so the app needs no access to files
    val save = rememberLauncherForActivityResult(CreateDocument("application/json")) { uri -> uri?.let(app.backup::save) }
    val load = rememberLauncherForActivityResult(OpenDocument()) { uri -> uri?.let(app.backup::load) }

    val folders = rememberLauncherForActivityResult(OpenDocumentTree()) { folder ->
        if (folder != null) {
            app.autoBackup.turnOn(folder)
            backUp(app, messages, always = false)
        }
    }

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

            Group(R.string.files)
            Press(stringResource(R.string.export_messages), stringResource(R.string.export_note)) {
                if (access.canRead) choose { save.launch("Messages ${LocalDate.now()}.json") } else access.needSmsApp()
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
