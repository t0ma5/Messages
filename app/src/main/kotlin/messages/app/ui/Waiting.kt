// Messages that wait a few seconds before they go out, and how reactions of iPhones are written
package messages.app.ui

import android.content.res.Resources
import android.net.Uri
import kotlinx.coroutines.launch
import messages.app.MessagesApp
import messages.app.R
import messages.app.data.Thing
import messages.app.data.findReaction

// The messages are saved already. They go out when "Undo" is gone, for whatever reason: time, another message, or the app was left.
// onBack: they were taken back. onGone: they are on their way.
fun Messages.showSending(app: MessagesApp, text: String, uris: List<Uri>, onBack: suspend () -> Unit, onGone: () -> Unit = {}) = show(
    text,
    {
        app.scope.launch {
            val count = uris.count { io { app.sender.takeBack(it) } == true }
            if (count > 0) onBack() else show(app.getString(R.string.too_late))
        }
    },
    {
        app.scope.launch {
            for (uri in uris) io {
                val message = uri.lastPathSegment?.toLongOrNull()?.let(app.store::sms)
                // Deleted while it was waiting: then it must not go out
                if (message != null && app.library.isHidden(message.key, message.thread)) app.sender.giveUp(uri) else app.sender.release(uri)
            }
            onGone()
        }
    },
)

// Waits for the store: not on the main thread
fun MessagesApp.addToDraft(address: String, text: String) {
    val thread = store.threadOf(listOf(address))
    store.noteDraft(thread, listOf(store.draft(thread).orEmpty(), text).filter { it.isNotEmpty() }.joinToString("\n"))
    store.saveDraft(thread, address)
}

// "👍 to: See you at six" instead of: Liked “See you at six”. Everything else stays as it is.
fun Resources.plain(text: String): String {
    val reaction = findReaction(text) ?: return text
    val what = reaction.text ?: getString(
        when (reaction.thing) {
            Thing.PICTURE -> R.string.a_picture
            Thing.VIDEO -> R.string.a_video
            else -> R.string.a_file
        },
    )
    return getString(if (reaction.isRemoved) R.string.reaction_removed else R.string.reaction, reaction.sign, what)
}
