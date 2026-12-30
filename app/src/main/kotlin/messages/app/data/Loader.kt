package messages.app.data

import android.app.Activity
import android.app.PendingIntent
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Telephony.Mms
import android.telephony.SmsManager
import android.telephony.TelephonyManager
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.FileProvider
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import messages.app.LoadedReceiver

private const val FOLDER = "mms"
private const val DAY = 24 * 60 * 60 * 1000L

// Android gives up by itself long before that
private const val TOO_LONG = 5 * 60 * 1000L

// thread: where something can be seen now. isLoaded: false if the message is still waiting. before: where its notice was.
// id: the number of the loaded message.
class Arrival(val thread: Long, val isLoaded: Boolean, val before: Long? = null, val id: Long? = null)

// Loads picture messages. Android itself gets them from the phone company and puts them into a file of this app, so this
// app doesn't have to go online. load and loaded wait for the store: not on the main thread.
class Loader(private val context: Context, private val scope: CoroutineScope, private val store: Store, private val sender: Sender) {
    // On their way right now, and those that didn't come. Not kept on disk: after a new start they can be loaded again.
    var loading by mutableStateOf<Set<Long>>(emptySet())
        private set
    var failed by mutableStateOf<Set<Long>>(emptySet())
        private set

    // End a load that Android has forgotten
    private val timers = HashMap<Long, Job>()

    // Told when that was one that began by itself: nobody knows of the message yet
    var onForgotten: suspend (Long) -> Unit = {}

    // Their end was missing. The next time what is there is better than nothing.
    private val cut = HashSet<Long>()

    private val folder get() = File(context.cacheDir, FOLDER).apply { mkdirs() }

    // Abroad it can be expensive, so it is only loaded when asked for
    fun isRoaming(sim: Int): Boolean = try {
        val manager = context.getSystemService(TelephonyManager::class.java)
        (if (sim >= 0) manager.createForSubscriptionId(sim) else manager).isNetworkRoaming
    } catch (_: RuntimeException) {
        false
    }

    // isAuto: as soon as the notice came. false if Android didn't even begin.
    fun load(id: Long, isAuto: Boolean): Boolean {
        val waiting = store.waiting(id) ?: return false
        if (!begin(id)) return true
        try {
            val manager = sender.manager(waiting.sim)
            val file = File.createTempFile("load", ".mms", folder)
            val adds = config(manager)?.getBoolean(SmsManager.MMS_CONFIG_APPEND_TRANSACTION_ID) == true
            val location = if (adds && waiting.location.endsWith("=")) waiting.location + waiting.transaction else waiting.location
            val intent = Intent(context, LoadedReceiver::class.java).setData(ContentUris.withAppendedId(Mms.CONTENT_URI, id))
                .putExtra(LoadedReceiver.FILE, file.name).putExtra(LoadedReceiver.IS_AUTO, isAuto)
            // Android writes the reason into it if it fails. It can only go to this app.
            val flags = PendingIntent.FLAG_UPDATE_CURRENT or if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0
            manager.downloadMultimediaMessage(context, location, uriOf(file), null, PendingIntent.getBroadcast(context, 0, intent, flags))
        } catch (e: Exception) {
            Log.e("Messages", "A picture message can't be loaded", e)
            end(id, isLoaded = false)
            return false
        }
        watch(id, isAuto)
        return true
    }

    // Android is done. null: the message is here already, or was deleted meanwhile.
    @Synchronized
    fun loaded(id: Long, name: String, result: Int, http: Int, isAuto: Boolean): Arrival? {
        // Only the name counts, never a way to somewhere else
        val file = File(folder, File(name).name)
        var isLoaded = false
        try {
            val waiting = store.waiting(id) ?: return null
            val before = store.threadOfMms(id)
            val message = (if (result == Activity.RESULT_OK) parseMms(file.readBytes()) else null)?.takeIf { it.isComplete || !cut.add(id) }
            val saved = if (message == null) null else store.saveLoaded(id, waiting, message, sender.ownNumbers())
            if (message == null || saved == null) {
                Log.w("Messages", "A picture message didn't come: $result, $http")
                val isOver = waiting.expiry > 0 && waiting.expiry < System.currentTimeMillis() / 1000
                // The phone company says that it has no such message any more
                if (result != Activity.RESULT_OK && (http == 404 || http == 410 || isOver)) store.markGone(id)
                return store.threadOfMms(id)?.let { Arrival(it, false) }
            }
            isLoaded = true
            confirm(waiting, message, isAuto)
            return store.threadOfMms(saved)?.let { Arrival(it, true, before, saved) }
        } catch (e: IOException) {
            Log.e("Messages", "A picture message can't be read", e)
            return store.threadOfMms(id)?.let { Arrival(it, false) }
        } finally {
            file.delete()
            end(id, isLoaded)
        }
    }

    private fun confirm(waiting: Waiting, message: MmsFile, isAuto: Boolean) {
        val transaction = if (isAuto) waiting.transaction else message.transaction
        if (transaction.isEmpty()) return
        try {
            val manager = sender.manager(waiting.sim)
            val file = File.createTempFile("confirm", ".mms", folder)
            file.writeBytes(confirmation(transaction, isLater = !isAuto))
            // Some companies want it where the message was, the others where all messages are sent
            val toPlace = isAuto && config(manager)?.getBoolean(SmsManager.MMS_CONFIG_NOTIFY_WAP_MMSC_ENABLED) == true
            manager.sendMultimediaMessage(context, uriOf(file), if (toPlace) waiting.location else null, null, null)
        } catch (e: Exception) {
            // The message is safe. At worst its notice comes again, and is recognized.
            Log.w("Messages", "The phone company was not told", e)
        }
    }

    private fun config(manager: SmsManager): Bundle? = try {
        manager.carrierConfigValues
    } catch (_: RuntimeException) {
        null
    }

    private fun uriOf(file: File): Uri = FileProvider.getUriForFile(context, "${context.packageName}.files", file)

    @Synchronized
    private fun begin(id: Long): Boolean {
        if (id in loading) return false
        loading += id
        failed -= id
        return true
    }

    // Android may have answered already
    @Synchronized
    private fun watch(id: Long, isAuto: Boolean) {
        if (id !in loading) return
        timers[id] = scope.launch {
            delay(TOO_LONG)
            // On its own, as "end" stops this
            if (isAuto) scope.launch { onForgotten(id) }
            end(id, isLoaded = false)
        }
    }

    @Synchronized
    private fun end(id: Long, isLoaded: Boolean) {
        timers.remove(id)?.cancel()
        loading -= id
        if (!isLoaded) failed += id
    }

    // Files of a load that never came to an end
    fun cleanUp() {
        val old = System.currentTimeMillis() - DAY
        folder.listFiles()?.filter { it.lastModified() < old }?.forEach { it.delete() }
    }
}
