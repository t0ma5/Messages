package messages.app

import android.Manifest.permission.READ_SMS
import android.app.Application
import android.app.role.RoleManager
import android.content.pm.PackageManager.PERMISSION_GRANTED
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import messages.app.data.AutoBackup
import messages.app.data.Backup
import messages.app.data.Contacts
import messages.app.data.Library
import messages.app.data.Loader
import messages.app.data.Sender
import messages.app.data.Settings
import messages.app.data.Store

class Returned(val thread: Long, val text: String)

class MessagesApp : Application() {
    // Work that goes on when a screen is left or the phone is rotated
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    lateinit var settings: Settings
        private set
    lateinit var store: Store
        private set
    lateinit var contacts: Contacts
        private set
    lateinit var library: Library
        private set
    lateinit var sender: Sender
        private set
    lateinit var backup: Backup
        private set
    lateinit var autoBackup: AutoBackup
        private set
    lateinit var loader: Loader
        private set
    lateinit var notifications: Notifications
        private set
    lateinit var lock: AppLock
        private set
    lateinit var shortcuts: Shortcuts
        private set

    // The conversation on the screen right now: what arrives there needs no notification
    @Volatile
    var openThread: Long? = null

    // Taken back with "Undo": the page of this conversation puts the text into its field
    var returned by mutableStateOf<Returned?>(null)

    // Only one app at a time may write messages. Never null on phones that can send any.
    val isSmsApp get() = getSystemService(RoleManager::class.java)?.isRoleHeld(RoleManager.ROLE_SMS) == true

    override fun onCreate() {
        super.onCreate()
        settings = Settings(this)
        store = Store(this)
        contacts = Contacts(this, scope)
        library = Library(this, scope, store, contacts, settings)
        sender = Sender(this, store, settings)
        backup = Backup(this, scope, store, library, sender, settings)
        autoBackup = AutoBackup(this, settings, store, backup)
        loader = Loader(this, scope, store, sender)
        loader.onForgotten = { id ->
            withContext(Dispatchers.IO) {
                try {
                    store.threadOfMms(id)?.let { arrived(this@MessagesApp, it) }
                } catch (e: RuntimeException) {
                    Log.e("Messages", "Could not tell about a picture message", e)
                }
            }
        }
        shortcuts = Shortcuts(this)
        notifications = Notifications(this)
        lock = AppLock(this, settings)
        registerActivityLifecycleCallbacks(lock)
        val started = System.currentTimeMillis()
        scope.launch(Dispatchers.IO) {
            // Copies that were made for other apps
            File(cacheDir, SHARED).listFiles()?.forEach { it.delete() }
            // In case the app was stopped right after the lock was turned on
            if (settings.lock) shortcuts.clear()
            try {
                loader.cleanUp()
                autoBackup.cleanUp()
                autoBackup.plan()
            } catch (e: RuntimeException) {
                Log.e("Messages", "Could not prepare", e)
            }
            if (isSmsApp && checkSelfPermission(READ_SMS) == PERMISSION_GRANTED) {
                try {
                    sender.findStale(started)
                } catch (e: RuntimeException) {
                    Log.e("Messages", "Could not look for unsent messages", e)
                }
            }
        }
    }
}

const val SHARED = "shared"
