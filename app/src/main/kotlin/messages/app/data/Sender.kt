package messages.app.data

import android.Manifest.permission.READ_PHONE_STATE
import android.annotation.SuppressLint
import android.app.Activity
import android.app.PendingIntent
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager.PERMISSION_GRANTED
import android.net.Uri
import android.os.Build
import android.provider.Telephony.Sms
import android.telephony.PhoneNumberUtils
import android.telephony.SmsManager
import android.telephony.SubscriptionManager
import android.util.Log
import androidx.core.content.contentValuesOf
import messages.app.DeliveredReceiver
import messages.app.SentReceiver

class Sim(val id: Int, val slot: Int, val name: String)

// isAccepted: false if Android refused at once. The message is saved as "Not sent" then.
class Handed(val uri: Uri, val isAccepted: Boolean)

// The same as "generic failure" of SmsManager: Android didn't even take the message
private const val ERROR_NOT_ACCEPTED = 1

// How long the phone may try before a message counts as not sent
private const val STALE = 10 * 60 * 1000L

// Sends SMS. Each message is saved before it goes out, so nothing that was written gets lost.
// Everything here waits for the store: not on the main thread.
class Sender(private val context: Context, private val store: Store, private val settings: Settings) {
    private val resolver = context.contentResolver

    // Empty without access to the state of the phone; Android's standard SIM is used then
    @SuppressLint("MissingPermission")
    fun sims(): List<Sim> {
        if (context.checkSelfPermission(READ_PHONE_STATE) != PERMISSION_GRANTED) return emptyList()
        val manager = context.getSystemService(SubscriptionManager::class.java) ?: return emptyList()
        return try {
            manager.activeSubscriptionInfoList.orEmpty().map { Sim(it.subscriptionId, it.simSlotIndex + 1, it.displayName?.toString().orEmpty()) }.sortedBy { it.slot }
        } catch (_: RuntimeException) {
            emptyList()
        }
    }

    // The one that was used last with these people, if it is still in the phone
    fun simFor(thread: Long): Int {
        val sims = sims().map { it.id }
        val last = store.lastSim(thread)
        val standard = SubscriptionManager.getDefaultSmsSubscriptionId()
        return when {
            last in sims -> last
            standard in sims || sims.isEmpty() -> standard
            else -> sims.first()
        }
    }

    // null: Android didn't let the message be saved, so it was not sent either
    fun send(address: String, text: String, sim: Int): Handed? {
        val now = System.currentTimeMillis()
        val values = contentValuesOf(
            Sms.ADDRESS to address,
            Sms.BODY to text,
            Sms.DATE to now,
            Sms.READ to 1,
            Sms.SEEN to 1,
            Sms.TYPE to Sms.MESSAGE_TYPE_OUTBOX,
            Sms.THREAD_ID to store.threadOf(listOf(address)),
            Sms.SUBSCRIPTION_ID to sim,
        )
        val uri = store.insert(Sms.CONTENT_URI, values)?.lastPathSegment?.toLongOrNull()?.let { ContentUris.withAppendedId(Sms.CONTENT_URI, it) } ?: return null
        return Handed(uri, handOver(uri, address, text, sim, now))
    }

    // Only a message that failed, and only once, however often it is pressed
    fun again(message: Message, sim: Int) {
        val uri = ContentUris.withAppendedId(Sms.CONTENT_URI, message.key.id)
        val now = System.currentTimeMillis()
        val values = contentValuesOf(Sms.TYPE to Sms.MESSAGE_TYPE_OUTBOX, Sms.ERROR_CODE to 0, Sms.DATE to now, Sms.SUBSCRIPTION_ID to sim)
        if (resolver.update(uri, values, "${Sms.TYPE} = ${Sms.MESSAGE_TYPE_FAILED}", null) == 1) {
            handOver(uri, message.address, message.text, sim, now)
        }
    }

    // time: tells one try from the next. A late report about the first must not count for the second.
    private fun handOver(uri: Uri, address: String, text: String, sim: Int, time: Long): Boolean {
        return try {
            val manager = manager(sim)
            val parts = manager.divideMessage(text)
            val reports = settings.deliveryReports
            if (reports) resolver.update(uri, contentValuesOf(Sms.STATUS to Sms.STATUS_PENDING), null, null)
            val sent = ArrayList<PendingIntent?>()
            val delivered = ArrayList<PendingIntent?>()
            for (part in parts.indices) {
                val isLast = part == parts.lastIndex
                sent += PendingIntent.getBroadcast(
                    context, part,
                    Intent(context, SentReceiver::class.java).setData(uri).setIdentifier("$time").putExtra(SentReceiver.IS_LAST, isLast).putExtra(SentReceiver.TIME, time),
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                )
                // Android writes the report into this one, so it must be possible to change it. It can only go to this app.
                delivered += if (!reports || !isLast) null else PendingIntent.getBroadcast(
                    context, part,
                    Intent(context, DeliveredReceiver::class.java).setData(uri),
                    PendingIntent.FLAG_UPDATE_CURRENT or if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0,
                )
            }
            manager.sendMultipartTextMessage(PhoneNumberUtils.stripSeparators(address), null, parts, sent, delivered)
            true
        } catch (e: RuntimeException) {
            // No SIM, no access, a number that isn't one
            Log.e("Messages", "Android didn't take the message", e)
            failed(uri, ERROR_NOT_ACCEPTED, time)
            false
        }
    }

    @Suppress("DEPRECATION")
    private fun manager(sim: Int): SmsManager {
        val isKnown = SubscriptionManager.isValidSubscriptionId(sim)
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return if (isKnown) SmsManager.getSmsManagerForSubscriptionId(sim) else SmsManager.getDefault()
        val manager = context.getSystemService(SmsManager::class.java)
        return if (isKnown) manager.createForSubscriptionId(sim) else manager
    }

    // The parts of a long message are told one by one. If one failed, the message failed, whatever comes after.
    // Returns true if it has failed just now.
    fun sent(uri: Uri, result: Int, isLast: Boolean, time: Long): Boolean {
        if (result != Activity.RESULT_OK) return failed(uri, result, time)
        if (isLast) {
            // Also one that seemed to take too long: that has no reason
            val waiting = "${Sms.TYPE} IN (${Sms.MESSAGE_TYPE_OUTBOX}, ${Sms.MESSAGE_TYPE_FAILED}) AND ${isOpen(time)}"
            resolver.update(uri, contentValuesOf(Sms.TYPE to Sms.MESSAGE_TYPE_SENT, Sms.DATE_SENT to System.currentTimeMillis()), waiting, null)
        }
        return false
    }

    private fun isOpen(time: Long) = "${Sms.DATE} = $time AND (${Sms.ERROR_CODE} IS NULL OR ${Sms.ERROR_CODE} = 0)"

    private fun failed(uri: Uri, reason: Int, time: Long): Boolean =
        resolver.update(uri, contentValuesOf(Sms.TYPE to Sms.MESSAGE_TYPE_FAILED, Sms.ERROR_CODE to reason), isOpen(time), null) > 0

    fun delivered(uri: Uri, status: Int) {
        resolver.update(uri, contentValuesOf(Sms.STATUS to status), null, null)
    }

    // The phone stopped before it knew whether a message went out. It is never sent again by itself: it could arrive twice.
    fun findStale() {
        resolver.update(
            Sms.CONTENT_URI, contentValuesOf(Sms.TYPE to Sms.MESSAGE_TYPE_FAILED),
            "${Sms.TYPE} IN (${Sms.MESSAGE_TYPE_OUTBOX}, ${Sms.MESSAGE_TYPE_QUEUED}) AND ${Sms.DATE} < ${System.currentTimeMillis() - STALE}", null,
        )
    }
}
