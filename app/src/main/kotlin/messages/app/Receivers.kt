// What Android tells this app: a message has arrived, was sent, was delivered; a button of a notification was pressed
package messages.app

import android.app.Service
import android.content.BroadcastReceiver
import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.PersistableBundle
import android.provider.Telephony.Sms
import android.telephony.SmsManager
import android.telephony.SmsMessage
import android.telephony.SubscriptionManager
import android.util.Log
import android.widget.Toast
import androidx.core.app.RemoteInput
import androidx.core.content.contentValuesOf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import messages.app.data.Key
import messages.app.data.UNKNOWN_SENDER
import messages.app.data.findCode
import messages.app.data.findReaction
import messages.app.data.parseNotice

// Android gives a receiver about 10 seconds and keeps the app alive until then
private fun BroadcastReceiver.work(context: Context, block: suspend (MessagesApp) -> Unit) {
    val pending = goAsync()
    val app = context.applicationContext as MessagesApp
    app.scope.launch(Dispatchers.IO) {
        try {
            block(app)
        } catch (e: RuntimeException) {
            Log.e("Messages", "A receiver failed", e)
        } finally {
            pending.finish()
        }
    }
}

private fun simOf(intent: Intent) = intent.getIntExtra(SubscriptionManager.EXTRA_SUBSCRIPTION_INDEX, intent.getIntExtra("subscription", -1))

class SmsReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Sms.Intents.SMS_DELIVER_ACTION) return
        work(context) { app -> receive(app, Sms.Intents.getMessagesFromIntent(intent).orEmpty().filterNotNull(), simOf(intent)) }
    }

    private suspend fun receive(app: MessagesApp, parts: List<SmsMessage>, sim: Int) {
        val first = parts.firstOrNull() ?: return
        // Also one without a sender is kept
        val address = first.displayOriginatingAddress.orEmpty().ifBlank { UNKNOWN_SENDER }
        val text = parts.joinToString("") { it.displayMessageBody.orEmpty() }
        // Without a conversation: Android finds the right one or makes it
        val values = contentValuesOf(
            Sms.ADDRESS to address,
            Sms.BODY to text,
            Sms.DATE to System.currentTimeMillis(),
            Sms.DATE_SENT to first.timestampMillis,
            Sms.READ to 0,
            Sms.SEEN to 0,
            Sms.PROTOCOL to first.protocolIdentifier,
            Sms.REPLY_PATH_PRESENT to if (first.isReplyPathPresent) 1 else 0,
            Sms.SERVICE_CENTER to first.serviceCenterAddress,
            Sms.SUBSCRIPTION_ID to sim,
        )
        if (!first.pseudoSubject.isNullOrEmpty()) values.put(Sms.SUBJECT, first.pseudoSubject)

        // Saved first, everything else after that
        var saved: Uri? = null
        for (attempt in 1..3) {
            saved = try {
                app.store.insert(Sms.Inbox.CONTENT_URI, values)
            } catch (e: RuntimeException) {
                Log.e("Messages", "A message could not be saved, try $attempt", e)
                null
            }
            if (saved != null) break
            delay(500)
        }
        val message = saved?.lastPathSegment?.toLongOrNull()?.let(app.store::sms)
        if (message == null) {
            // The only place left where it can still be read
            app.notifications.unsaved(address, text)
            return
        }
        arrived(app, message.thread, isReaction = findReaction(message.text) != null)
    }
}

// Out of the archive, and a notification unless it is muted or open already. Without a sound for a reaction ("👍 to: ...").
suspend fun arrived(app: MessagesApp, thread: Long, isReaction: Boolean = false) {
    app.settings.archive(listOf(thread), false)
    app.library.refreshSafely()
    if (app.openThread != thread && thread.toString() !in app.settings.muted && !isQuiet(app, thread)) app.notifications.arrived(thread, isSilent = isReaction)
}

// From someone nobody knows, if those have a list of their own. A code to log in is still told: it is waited for.
private fun isQuiet(app: MessagesApp, thread: Long): Boolean {
    if (!app.settings.separatesStrangers || thread.toString() in app.settings.trusted) return false
    val people = app.store.addressesOf(thread)
    if (people.isEmpty() || !people.all(app.contacts::isStrangerNow) || app.store.isAnswered(thread)) return false
    return app.store.unreadMessages(thread, isGroup = false).lastOrNull()?.let { findCode(it.text) } == null
}

private suspend fun messages.app.data.Library.refreshSafely() = withContext(Dispatchers.Main) { refresh() }

// The notice that a picture message is waiting. Nobody is told before it is loaded, or can't be.
class MmsReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val data = intent.getByteArrayExtra("data") ?: return
        work(context) { app ->
            val notice = parseNotice(data) ?: return@work
            val sim = simOf(intent)
            val id = app.store.saveWaiting(notice, sim, System.currentTimeMillis())?.lastPathSegment?.toLongOrNull()
            if (id == null) {
                // The company says it again, so it is worth another try. The user knows of it already.
                app.store.findWaiting(notice)?.let { if (!app.loader.isRoaming(sim)) app.loader.load(it, isAuto = true) }
                if (!app.store.isKnown(notice)) app.notifications.unsaved(notice.from.ifEmpty { UNKNOWN_SENDER }, app.getString(R.string.picture_message))
                return@work
            }
            val thread = app.store.threadOfMms(id) ?: return@work
            if (app.loader.isRoaming(sim) || !app.loader.load(id, isAuto = true)) arrived(app, thread) else app.library.refreshSafely()
        }
    }
}

// Android has loaded a picture message, or has given up
class LoadedReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val id = intent.data?.lastPathSegment?.toLongOrNull() ?: return
        val name = intent.getStringExtra(FILE) ?: return
        val result = resultCode
        val http = intent.getIntExtra(SmsManager.EXTRA_MMS_HTTP_STATUS, 0)
        val isAuto = intent.getBooleanExtra(IS_AUTO, false)
        work(context) { app ->
            val arrival = app.loader.loaded(id, name, result, http, isAuto) ?: return@work
            // As a group message it can be in another conversation than its notice was
            if (arrival.before != null && arrival.before != arrival.thread) app.notifications.cancel(arrival.before)
            // Who has pressed "Load" sees on the page that it didn't work
            val message = arrival.id?.let { app.store.unreadMessages(arrival.thread, isGroup = false).firstOrNull { one -> one.key == Key(true, it) } }
            val isReaction = message != null && message.attachments.isEmpty() && findReaction(message.text) != null
            if (arrival.isLoaded || isAuto) arrived(app, arrival.thread, isReaction) else app.library.refreshSafely()
        }
    }

    companion object {
        const val FILE = "file"
        const val IS_AUTO = "auto"
    }
}

class SentReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val uri = intent.data ?: return
        val result = resultCode
        work(context) { app ->
            if (app.sender.sent(uri, result, intent.getBooleanExtra(IS_LAST, true), intent.getLongExtra(TIME, 0))) {
                val message = uri.lastPathSegment?.toLongOrNull()?.let(app.store::sms)
                if (message != null && app.openThread != message.thread) app.notifications.notSent(message)
            }
        }
    }

    companion object {
        const val IS_LAST = "last"
        const val TIME = "time"
    }
}

class DeliveredReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val uri = intent.data ?: return
        val report = intent.getByteArrayExtra("pdu") ?: return
        val format = intent.getStringExtra("format")
        work(context) { app ->
            val status = SmsMessage.createFromPdu(report, format)?.status ?: return@work
            app.sender.delivered(uri, simpleStatus(status, format))
        }
    }
}

// Two kinds of networks tell it in two ways
fun simpleStatus(status: Int, format: String?): Int = if (format == SmsMessage.FORMAT_3GPP2) {
    when (status shr 24 and 0x03) {
        0 -> if (status shr 16 and 0x3F == 0x02) Sms.STATUS_COMPLETE else Sms.STATUS_PENDING
        3 -> Sms.STATUS_FAILED
        else -> Sms.STATUS_PENDING
    }
} else {
    when {
        status < Sms.STATUS_PENDING -> Sms.STATUS_COMPLETE
        status < Sms.STATUS_FAILED -> Sms.STATUS_PENDING
        else -> Sms.STATUS_FAILED
    }
}

// An answer that was not written on a page of this app. If it isn't sent, only a notification can tell.
private fun answer(app: MessagesApp, address: String, text: String, thread: Long) {
    val handed = try {
        app.sender.send(address, text, app.sender.simFor(thread))
    } catch (e: RuntimeException) {
        Log.e("Messages", "An answer could not be saved", e)
        null
    }
    app.notifications.cancel(thread)
    if (handed == null) {
        app.notifications.unsent(thread, address, text)
    } else if (!handed.isAccepted) {
        handed.uri.lastPathSegment?.toLongOrNull()?.let(app.store::sms)?.let(app.notifications::notSent)
    }
}

class NotificationReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val thread = intent.getLongExtra(EXTRA_THREAD, -1)
        when (intent.action) {
            READ -> work(context) { app ->
                app.notifications.cancel(thread)
                app.store.markRead(thread)
            }
            REPLY -> {
                val text = RemoteInput.getResultsFromIntent(intent)?.getCharSequence(TEXT)?.toString()
                val address = intent.getStringExtra(ADDRESS)
                if (text.isNullOrBlank() || address == null) return
                work(context) { app ->
                    // Sent first: if marking fails, what was written is safe already
                    answer(app, address, text, thread)
                    app.store.markRead(thread)
                }
            }
            GONE -> work(context) { app -> app.notifications.dismissed(thread) }
            COPY -> {
                val code = intent.getStringExtra(TEXT) ?: return
                copy(context, code, isSecret = true)
                work(context) { app ->
                    app.notifications.cancel(thread)
                    app.store.markRead(thread)
                }
            }
        }
    }

    companion object {
        const val READ = "messages.app.READ"
        const val REPLY = "messages.app.REPLY"
        const val COPY = "messages.app.COPY"
        const val GONE = "messages.app.GONE"
        const val TEXT = "text"
        const val ADDRESS = "address"
    }
}

fun copy(context: Context, text: String, isSecret: Boolean = false) {
    val clip = ClipData.newPlainText(context.getString(R.string.message), text)
    if (isSecret && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        // Android then doesn't show it on the screen
        clip.description.extras = PersistableBundle().apply { putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true) }
    }
    context.getSystemService(ClipboardManager::class.java).setPrimaryClip(clip)
    // From Android 13 on, Android says so itself
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) Toast.makeText(context, R.string.copied, Toast.LENGTH_SHORT).show()
}

// The phone was turned on again
class StartReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED) return
        work(context) { app -> if (app.isSmsApp) app.notifications.restore() }
    }
}

// "I can't talk now": the phone app gives the number and the words
class AnswerService : Service() {
    override fun onBind(intent: Intent?) = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val app = application as MessagesApp
        val text = intent?.getStringExtra(Intent.EXTRA_TEXT)
        val request = intent?.let(::readRequest)
        app.scope.launch(Dispatchers.IO) {
            try {
                if (intent?.action == android.telephony.TelephonyManager.ACTION_RESPOND_VIA_MESSAGE && !text.isNullOrBlank()) {
                    for (address in request?.to.orEmpty()) answer(app, address, text, app.store.threadOf(listOf(address)))
                }
            } catch (e: RuntimeException) {
                Log.e("Messages", "The answer to a call was not sent", e)
            } finally {
                stopSelf(startId)
            }
        }
        return START_NOT_STICKY
    }
}
