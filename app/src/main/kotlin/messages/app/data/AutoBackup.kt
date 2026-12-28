// A file with all messages in a folder of the user's choice, once a day if something changed
package messages.app.data

import android.app.job.JobInfo
import android.app.job.JobScheduler
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.util.Log
import androidx.core.net.toUri
import java.io.File
import java.io.IOException
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import messages.app.BackupJob

private const val JOB = 1
private const val DAY = 24 * 60 * 60 * 1000L

// With pictures in them the files are large
const val KEEP_BACKUPS = 5

// What a file with a password is called. It is no JSON, so other apps shouldn't try to read it as such.
const val SEALED = ".backup"

// Only files with such a name are ever removed. Some storage apps add " (1)", another ending or the same once more.
private val BackupName = Regex("""messages-backup-\d{4}-\d{2}-\d{2}-\d{6}( ?\(\d+\))?(\.json|\.backup|\.bin){1,2}""")

private fun stem(name: String) = name.removeSuffix(".json").removeSuffix(SEALED)

// A file in the folder
class Stored(val name: String, val id: String) {
    // Some storage apps change the name, others give a new number once the file is uploaded
    fun isSame(made: Stored) = id == made.id || (made.name.isNotEmpty() && name.startsWith(stem(made.name)))
}

// Which files are too old. Only those made here: another phone may use the same folder.
// Never the one that was just made: if the clock is wrong, its name can be the oldest.
fun tooOld(files: List<Stored>, made: Set<String>, justMade: Stored): List<Stored> =
    files.filter { file -> BackupName.matches(file.name) && made.any { file.name.startsWith(stem(it)) } }.sortedByDescending { it.name }.drop(KEEP_BACKUPS).filterNot { it.isSame(justMade) }

// EMPTY: there are no messages, so nothing was written. BUSY: messages are being imported right now.
enum class BackupResult { DONE, EMPTY, BUSY, FAILED }

class AutoBackup(private val context: Context, private val settings: Settings, private val store: Store, private val backup: Backup) {
    private val resolver = context.contentResolver
    private val one = Mutex()

    val isOn get() = settings.backupFolder.isNotEmpty()

    // "Documents/Messages", as far as the folder tells
    fun folderName(): String {
        val path = DocumentsContract.getTreeDocumentId(settings.backupFolder.toUri())
        return path.substringAfter(':').ifEmpty { path.substringBefore(':') }
    }

    fun turnOn(folder: Uri) {
        val both = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        resolver.takePersistableUriPermission(folder, both)
        val before = settings.backupFolder
        if (before.isNotEmpty() && before != folder.toString()) giveBack(before.toUri())
        settings.backupFolder = folder.toString()
        settings.backupMark = ""
        settings.backupFile = ""
        settings.backupName = ""
        settings.backupTime = 0
        settings.backupFailed = false
        plan()
    }

    fun turnOff() {
        if (isOn) giveBack(settings.backupFolder.toUri())
        settings.backupFolder = ""
        settings.backupFailed = false
        context.getSystemService(JobScheduler::class.java).cancel(JOB)
    }

    private fun giveBack(folder: Uri) {
        try {
            resolver.releasePersistableUriPermission(folder, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        } catch (_: SecurityException) {
            // Android took it back already
        }
    }

    // null: from now on without a password. The files that are there stay as they are.
    // Making the key takes a second or a few: not on the main thread.
    fun setPassword(password: String?) {
        settings.backupKey = password?.let { BackupKey.of(it).asText() }.orEmpty()
        // The next one is written even if no message came or went
        settings.backupMark = ""
        settings.writeNow()
    }

    // Also at each start of the app: a job can get lost, for example when the app was stopped in the settings
    fun plan() {
        val scheduler = context.getSystemService(JobScheduler::class.java)
        if (!isOn || scheduler.getPendingJob(JOB) != null) return
        scheduler.schedule(JobInfo.Builder(JOB, ComponentName(context, BackupJob::class.java)).setPeriodic(DAY).setPersisted(true).build())
    }

    // What is left if the phone stopped during a backup
    fun cleanUp() {
        val old = System.currentTimeMillis() - DAY
        context.cacheDir.listFiles()?.filter { it.name.startsWith("backup") && it.name.endsWith(".json") && it.lastModified() < old }?.forEach { it.delete() }
    }

    // always: also if nothing changed
    suspend fun run(always: Boolean = false): BackupResult = one.withLock {
        val folder = settings.backupFolder
        if (folder.isEmpty()) return@withLock BackupResult.EMPTY
        // Half of what is being imported is no backup
        if (backup.progress != null) return@withLock BackupResult.BUSY
        try {
            val result = withContext(Dispatchers.IO) { save(folder.toUri(), always) }
            if (settings.backupFolder == folder) settings.backupFailed = false
            result
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // The folder is gone, the card was taken out, access to messages was taken away
            Log.w("Messages", "No backup", e)
            // Another folder may have been chosen meanwhile
            if (settings.backupFolder == folder) settings.backupFailed = true
            BackupResult.FAILED
        }
    }

    private suspend fun save(tree: Uri, always: Boolean): BackupResult {
        // Taken before reading: what arrives meanwhile is new the next time
        val mark = store.mark()
        val sealed = settings.backupKey
        val key = BackupKey.read(sealed)
        // The user may have deleted the last one
        val last = Stored(settings.backupName, settings.backupFile)
        val isThere = list(tree).any { it.isSame(last) }
        if (always || mark != settings.backupMark || !isThere) {
            val whole = File.createTempFile("backup", ".json", context.cacheDir)
            try {
                val writer = Exporter(context, key)
                writer.write(Uri.fromFile(whole))
                // An empty list is more likely a mistake than a wish. It must not push out the good files.
                if (writer.done == 0) return BackupResult.EMPTY
                val folder = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
                val name = "messages-backup-" + LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd-HHmmss", Locale.ROOT)) + if (key == null) ".json" else SEALED
                val file = DocumentsContract.createDocument(resolver, folder, if (key == null) "application/json" else "application/octet-stream", name) ?: throw IOException("No new file")
                copy(whole, file)
                val made = Stored(name, DocumentsContract.getDocumentId(file))
                // The password was changed meanwhile: the next one is due at once
                settings.backupMark = if (settings.backupKey == sealed) mark else ""
                settings.backupFile = made.id
                settings.backupName = made.name
                // Only now that the new one is complete
                settings.backupNames = (settings.backupNames + name).sortedDescending().take(50).toSet() + name
                for (old in tooOld(list(tree), settings.backupNames, made)) {
                    try {
                        DocumentsContract.deleteDocument(resolver, DocumentsContract.buildDocumentUriUsingTree(tree, old.id))
                    } catch (e: Exception) {
                        // The new one is safe all the same. Another try comes with the next one.
                        Log.w("Messages", "An old backup is left", e)
                    }
                }
            } finally {
                whole.delete()
            }
        }
        settings.backupTime = System.currentTimeMillis()
        return BackupResult.DONE
    }

    private fun copy(from: File, to: Uri) {
        var isComplete = false
        try {
            val out = resolver.openOutputStream(to, "w") ?: throw IOException("Can't write")
            val written = out.use { from.inputStream().use { input -> input.copyTo(it) } }
            if (written != from.length()) throw IOException("Only $written bytes")
            isComplete = true
        } finally {
            // Half a file would count as one of those that are kept
            if (!isComplete) {
                try {
                    DocumentsContract.deleteDocument(resolver, to)
                } catch (e: Exception) {
                    Log.w("Messages", "Half a backup is left", e)
                }
            }
        }
    }

    private fun list(tree: Uri): List<Stored> {
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
        return resolver.rows(children, arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME)) { Stored(it.text(1), it.text(0)) }
    }
}
