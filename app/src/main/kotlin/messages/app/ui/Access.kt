// Becoming the SMS app of the phone, and what else Android must allow
package messages.app.ui

import android.Manifest.permission.POST_NOTIFICATIONS
import android.Manifest.permission.READ_CONTACTS
import android.Manifest.permission.READ_PHONE_STATE
import android.Manifest.permission.READ_SMS
import android.app.Activity
import android.app.role.RoleManager
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager.PERMISSION_GRANTED
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.RequestMultiplePermissions
import androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import androidx.core.app.NotificationManagerCompat
import androidx.lifecycle.compose.LifecycleResumeEffect
import messages.app.MessagesApp
import messages.app.R

class Access(private val app: MessagesApp) {
    // Everything here can change while the app is in the background, so it is looked at again each time
    var isSmsApp by mutableStateOf(app.isSmsApp)
        private set
    var canRead by mutableStateOf(app.library.canRead)
        private set
    var canReadContacts by mutableStateOf(app.contacts.canRead)
        private set
    var canNotify by mutableStateOf(true)
        private set
    var isRefused by mutableStateOf(false)
    internal var askRole: () -> Unit = {}
    internal var ask: (Array<String>) -> Unit = {}

    fun look() {
        isSmsApp = app.isSmsApp
        canRead = app.library.canRead
        canReadContacts = app.contacts.canRead
        canNotify = NotificationManagerCompat.from(app).areNotificationsEnabled()
        app.library.refresh()
    }

    // true if it can go on now, otherwise Android asks
    fun needSmsApp(): Boolean {
        if (!isSmsApp) askRole()
        return isSmsApp
    }

    fun askToRead() = ask(arrayOf(READ_SMS, READ_CONTACTS))

    fun askContacts() = ask(arrayOf(READ_CONTACTS))

    internal fun askRest() {
        val wanted = listOfNotNull(READ_SMS, READ_CONTACTS, READ_PHONE_STATE, if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) POST_NOTIFICATIONS else null)
        // With the role Android usually gives them all
        val missing = wanted.filter { app.checkSelfPermission(it) != PERMISSION_GRANTED }
        if (missing.isNotEmpty()) ask(missing.toTypedArray())
    }
}

@Composable
fun rememberAccess(app: MessagesApp): Access {
    val access = remember(app) { Access(app) }
    val permissions = rememberLauncherForActivityResult(RequestMultiplePermissions()) { answers ->
        access.look()
        // Refused before, or restricted: Android doesn't even show the question then
        if (answers[READ_SMS] == false) access.isRefused = true
    }
    val role = rememberLauncherForActivityResult(StartActivityForResult()) { result ->
        access.look()
        if (access.isSmsApp) access.askRest() else if (result.resultCode != Activity.RESULT_OK) access.isRefused = true
    }
    access.ask = { permissions.launch(it) }
    access.askRole = {
        val manager = app.getSystemService(RoleManager::class.java)
        if (manager != null && manager.isRoleAvailable(RoleManager.ROLE_SMS)) {
            role.launch(manager.createRequestRoleIntent(RoleManager.ROLE_SMS))
        } else {
            access.isRefused = true
        }
    }
    LifecycleResumeEffect(access) {
        access.look()
        onPauseOrDispose { }
    }
    if (access.isRefused) {
        Question(stringResource(R.string.refused_title), stringResource(R.string.refused_text), stringResource(R.string.app_info), { access.isRefused = false }, {
            access.isRefused = false
            app.open(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", app.packageName, null)))
        })
    }
    return access
}

// false: there is no app for it
fun Context.open(intent: Intent): Boolean = try {
    startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    true
} catch (_: ActivityNotFoundException) {
    false
} catch (_: SecurityException) {
    false
}
