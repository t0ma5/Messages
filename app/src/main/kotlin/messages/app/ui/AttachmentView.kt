// Pictures and other files of received messages. They come from strangers: nothing in them is trusted.
package messages.app.ui

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.util.Log
import android.webkit.MimeTypeMap
import androidx.compose.foundation.Image
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import java.io.File
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import messages.app.MessagesApp
import messages.app.R
import messages.app.SHARED
import messages.app.data.Attachment

private const val LARGEST_SIDE = 1024

@Composable
fun AttachmentView(app: MessagesApp, attachment: Attachment, onOpened: (Boolean) -> Unit) {
    val scope = rememberCoroutineScope()
    val open = { scope.launch { onOpened(show(app, attachment)) }; Unit }
    val picture by produceState<Bitmap?>(null, attachment.id) { if (attachment.isPicture) value = withContext(Dispatchers.IO) { read(app, attachment) } }
    val bitmap = picture
    if (bitmap != null) {
        Image(bitmap.asImageBitmap(), stringResource(R.string.picture), Modifier.heightIn(max = 320.dp).clickable(role = Role.Button, onClick = open))
        return
    }
    val name = when {
        attachment.isPicture -> R.string.picture
        attachment.type.startsWith("video/") -> R.string.video
        attachment.type.startsWith("audio/") -> R.string.sound
        isContact(attachment.type) -> R.string.contact
        else -> R.string.file
    }
    Box(
        Modifier.border(1.dp, MaterialTheme.colorScheme.outlineVariant).clickable(role = Role.Button, onClick = open).heightIn(min = 48.dp).padding(horizontal = 18.dp),
        Alignment.Center,
    ) { Caps(stringResource(name)) }
}

private fun isContact(type: String) = type == "text/x-vcard" || type == "text/vcard"

private fun read(app: MessagesApp, attachment: Attachment): Bitmap? = try {
    ImageDecoder.decodeBitmap(ImageDecoder.createSource(app.contentResolver, attachment.uri)) { decoder, info, _ ->
        // A small file can hold a huge picture
        val side = maxOf(info.size.width, info.size.height)
        if (side > LARGEST_SIDE) {
            val part = LARGEST_SIDE.toFloat() / side
            decoder.setTargetSize((info.size.width * part).toInt().coerceAtLeast(1), (info.size.height * part).toInt().coerceAtLeast(1))
        }
    }
} catch (e: IOException) {
    Log.w("Messages", "A picture can't be read", e)
    null
} catch (e: RuntimeException) {
    Log.w("Messages", "A picture can't be read", e)
    null
} catch (e: OutOfMemoryError) {
    Log.w("Messages", "A picture is too large", e)
    null
}

// Other apps can't look into Android's store of messages, so they get a copy
private suspend fun show(app: MessagesApp, attachment: Attachment): Boolean {
    val type = attachment.type
    // Never an app or anything else that can be run
    val isHarmless = type.startsWith("image/") || type.startsWith("video/") || type.startsWith("audio/") || isContact(type) || type == "application/pdf"
    if (!isHarmless) return false
    val uri = withContext(Dispatchers.IO) {
        try {
            val folder = File(app.cacheDir, SHARED).apply { mkdirs() }
            // Not the name in the message: that could lead anywhere
            val end = MimeTypeMap.getSingleton().getExtensionFromMimeType(type) ?: "bin"
            val file = File(folder, "message-${attachment.id}.$end")
            val stream = app.contentResolver.openInputStream(attachment.uri) ?: return@withContext null
            stream.use { from -> file.outputStream().use { from.copyTo(it) } }
            FileProvider.getUriForFile(app, "${app.packageName}.files", file)
        } catch (e: IOException) {
            Log.w("Messages", "An attachment can't be read", e)
            null
        } catch (e: RuntimeException) {
            Log.w("Messages", "An attachment can't be read", e)
            null
        }
    } ?: return false
    return app.open(Intent(Intent.ACTION_VIEW).setDataAndType(uri, type).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
}
