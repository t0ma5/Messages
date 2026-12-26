package messages.app

import android.Manifest.permission.READ_SMS
import android.app.Application
import android.app.role.RoleManager
import android.content.pm.PackageManager.PERMISSION_GRANTED
import android.util.Log
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import messages.app.data.Backup
import messages.app.data.Contacts
import messages.app.data.Library
import messages.app.data.Sender
import messages.app.data.Settings
import messages.app.data.Store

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
    lateinit var notifications: Notifications
        private set

    // The conversation on the screen right now: what arrives there needs no notification
    @Volatile
    var openThread: Long? = null

    // Only one app at a time may write messages. Never null on phones that can send any.
    val isSmsApp get() = getSystemService(RoleManager::class.java)?.isRoleHeld(RoleManager.ROLE_SMS) == true

    override fun onCreate() {
        super.onCreate()
        settings = Settings(this)
        store = Store(this)
        contacts = Contacts(this, scope)
        library = Library(this, scope, store, contacts, settings)
        sender = Sender(this, store, settings)
        backup = Backup(this, scope, store, library, sender)
        notifications = Notifications(this)
        scope.launch(Dispatchers.IO) {
            // Copies that were made for other apps
            File(cacheDir, SHARED).listFiles()?.forEach { it.delete() }
            if (isSmsApp && checkSelfPermission(READ_SMS) == PERMISSION_GRANTED) {
                try {
                    sender.findStale()
                } catch (e: RuntimeException) {
                    Log.e("Messages", "Could not look for unsent messages", e)
                }
            }
        }
    }
}

const val SHARED = "shared"
