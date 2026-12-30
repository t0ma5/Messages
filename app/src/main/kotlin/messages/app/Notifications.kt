package messages.app

import android.Manifest.permission.POST_NOTIFICATIONS
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager.PERMISSION_GRANTED
import android.net.Uri
import android.os.Build
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.Person
import androidx.core.app.RemoteInput
import messages.app.data.Message
import messages.app.data.canAnswer
import messages.app.data.findCode
import messages.app.data.readable
import messages.app.ui.plain

private const val MESSAGES = "messages"
private const val PROBLEMS = "problems"

// One for each conversation, with all its unread messages. The number of the conversation is its tag.
class Notifications(private val app: MessagesApp) {
    private val manager = NotificationManagerCompat.from(app)

    init {
        app.getSystemService(NotificationManager::class.java).createNotificationChannels(
            listOf(
                NotificationChannel(MESSAGES, app.getString(R.string.new_messages), NotificationManager.IMPORTANCE_HIGH),
                NotificationChannel(PROBLEMS, app.getString(R.string.not_sent_messages), NotificationManager.IMPORTANCE_HIGH),
            ),
        )
    }

    private val canShow get() = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU || app.checkSelfPermission(POST_NOTIFICATIONS) == PERMISSION_GRANTED

    // Waits for the store: not on the main thread. One after the other: the last one to show something has then also read last.
    @Synchronized
    fun arrived(thread: Long, isSilent: Boolean = false) {
        val people = app.store.addressesOf(thread)
        val isGroup = people.size > 1
        val unread = app.store.unreadMessages(thread, isGroup)
        val newest = unread.lastOrNull() ?: return app.settings.tell(listOf(thread), false)
        if (app.settings.lock) {
            tell(thread, locked(thread, newest.date).from(people, unread), isSilent)
            return
        }
        val names = people.associateWith { app.contacts.nameNow(it) ?: readable(it) }
        val title = names.values.joinToString()

        val style = NotificationCompat.MessagingStyle(Person.Builder().setName(app.getString(R.string.you)).build())
        if (isGroup) style.setConversationTitle(title).setGroupConversation(true)
        for (message in unread) {
            val name = names[message.address] ?: if (message.address.isEmpty()) title else app.contacts.nameNow(message.address) ?: readable(message.address)
            style.addMessage(shown(message), message.date, Person.Builder().setName(name.ifEmpty { app.getString(R.string.unknown) }).build())
        }

        val builder = builder(MESSAGES, thread).setShortcutId(app.shortcuts.publish(thread, people)).setStyle(style).setCategory(NotificationCompat.CATEGORY_MESSAGE).setWhen(newest.date)
            // On the lock screen, if Android is set to hide what is in it
            .setPublicVersion(builder(MESSAGES, thread).setContentTitle(app.getString(R.string.new_message_arrived)).build())
        findCode(newest.text)?.let { code ->
            builder.addAction(action(R.string.copy_code, intent(NotificationReceiver.COPY, thread).putExtra(NotificationReceiver.TEXT, code), thread))
        }
        val address = people.singleOrNull()
        if (address != null && canAnswer(address)) builder.addAction(reply(thread, address))
        builder.addAction(action(R.string.mark_read, intent(NotificationReceiver.READ, thread), thread, NotificationCompat.Action.SEMANTIC_ACTION_MARK_AS_READ))
        // The app lock may have been turned on meanwhile
        tell(thread, (if (app.settings.lock) locked(thread, newest.date) else builder).from(people, unread), isSilent)
    }

    // Do Not Disturb can let favorites or contacts through. Android looks for them by these numbers, not by the names. It shows them nowhere,
    // so they are there with the app lock too.
    private fun NotificationCompat.Builder.from(people: List<String>, unread: List<Message>): NotificationCompat.Builder {
        val senders = unread.map { it.address.ifEmpty { people.singleOrNull().orEmpty() } }.distinct().filter(::canAnswer)
        for (address in senders) addPerson(Person.Builder().setUri(Uri.fromParts("tel", address, null).toString()).build())
        return this
    }

    private fun tell(thread: Long, builder: NotificationCompat.Builder, isSilent: Boolean) {
        if (!canShow) return
        // First, so that it is known even if the phone stops right after
        app.settings.tell(listOf(thread), true)
        show(thread.toString(), builder.setSilent(isSilent).build())
    }

    // The phone was turned on again: those that were there before, without a sound. What was read or swiped away stays away.
    fun restore() {
        for (name in app.settings.told) {
            val thread = name.toLongOrNull() ?: continue
            if (name in app.settings.muted) continue
            try {
                synchronized(this) {
                    // Otherwise a new message was faster
                    if (!isShown(thread)) arrived(thread, isSilent = true)
                }
            } catch (e: RuntimeException) {
                Log.e("Messages", "A notification could not come back", e)
            }
        }
    }

    private fun isShown(thread: Long) = manager.activeNotifications.any { it.tag == thread.toString() }

    // Swiped away. Unless a new one came in the meantime. Can wait for "arrived": not on the main thread.
    @Synchronized
    fun dismissed(thread: Long) {
        if (!isShown(thread)) app.settings.tell(listOf(thread), false)
    }

    // Not from whom, and no buttons: they would work without unlocking
    private fun locked(thread: Long, date: Long) =
        builder(MESSAGES, thread).setContentTitle(app.getString(R.string.new_message_arrived)).setCategory(NotificationCompat.CATEGORY_MESSAGE).setWhen(date)

    private fun shown(message: Message) = when {
        message.isWaiting -> listOf(app.getString(if (message.isGone) R.string.picture_gone else R.string.picture_waiting), message.text).filter { it.isNotEmpty() }.joinToString(": ")
        message.text.isEmpty() -> app.getString(R.string.picture_message)
        else -> app.resources.plain(message.text)
    }

    fun notSent(message: Message) {
        if (app.settings.lock) {
            show("problem ${message.thread}", lockedProblem(message.thread).build())
            return
        }
        val name = app.contacts.nameNow(message.address) ?: readable(message.address)
        problem("problem ${message.thread}", message.thread, app.getString(R.string.not_sent_to, name), message.text)
    }

    private fun lockedProblem(thread: Long?) = builder(PROBLEMS, thread).setContentTitle(app.getString(R.string.one_not_sent))

    // An answer that Android didn't take. Its words are nowhere else, so they are shown even if the app is locked.
    fun unsent(thread: Long, address: String, text: String) {
        cancel(thread)
        problem("unsent ${System.nanoTime()}", thread, app.getString(R.string.not_sent_to, app.contacts.nameNow(address) ?: readable(address)), text, isOnlyCopy = true)
    }

    // A message that arrived but couldn't be saved. Each one stays for itself. Shown even if the app is locked, as above.
    fun unsaved(address: String, text: String) =
        problem("unsaved ${System.nanoTime()}", null, app.getString(R.string.not_saved_from, app.contacts.nameNow(address) ?: readable(address)), text, isOnlyCopy = true)

    // isOnlyCopy: opening it doesn't take it away, only the user does
    private fun problem(tag: String, thread: Long?, title: String, text: String, isOnlyCopy: Boolean = false) =
        show(tag, builder(PROBLEMS, thread).setAutoCancel(!isOnlyCopy).setContentTitle(title).setContentText(text).setStyle(NotificationCompat.BigTextStyle().bigText(text)).build())

    fun cancel(thread: Long) {
        app.settings.tell(listOf(thread), false)
        manager.cancel(thread.toString(), 0)
    }

    // The conversation was opened
    fun opened(thread: Long) {
        cancel(thread)
        manager.cancel("problem $thread", 0)
    }

    // The app lock was turned on: what is there already tells too much. Something is still waiting, so it only loses its words, without a sound.
    fun hide() {
        app.shortcuts.clear()
        for (shown in manager.activeNotifications) {
            val tag = shown.tag ?: continue
            val thread = tag.removePrefix("problem ").toLongOrNull() ?: continue
            val builder = if (tag.startsWith("problem ")) lockedProblem(thread) else locked(thread, shown.notification.`when`)
            show(tag, builder.setSilent(true).build())
        }
    }

    @SuppressLint("MissingPermission")
    private fun show(tag: String, notification: Notification) {
        if (canShow) manager.notify(tag, 0, notification)
    }

    private fun builder(channel: String, thread: Long?): NotificationCompat.Builder {
        val open = Intent(app, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        if (thread != null) open.setData(address(thread)).putExtra(EXTRA_THREAD, thread)
        // Android tells when it is swiped away, but not when the phone is turned off
        val gone = if (thread == null || channel != MESSAGES) null else
            PendingIntent.getBroadcast(app, thread.toInt(), intent(NotificationReceiver.GONE, thread), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        return NotificationCompat.Builder(app, channel)
            .setDeleteIntent(gone)
            .setSmallIcon(R.drawable.ic_notification)
            .setAutoCancel(true)
            .setContentIntent(PendingIntent.getActivity(app, 0, open, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE))
    }

    // Without it Android would think that the buttons of two conversations are the same
    private fun address(thread: Long) = Uri.fromParts("conversation", "$thread", null)

    private fun intent(name: String, thread: Long) = Intent(name, address(thread), app, NotificationReceiver::class.java).putExtra(EXTRA_THREAD, thread)

    private fun action(text: Int, intent: Intent, thread: Long, meaning: Int = NotificationCompat.Action.SEMANTIC_ACTION_NONE) = NotificationCompat.Action.Builder(
        0, app.getString(text), PendingIntent.getBroadcast(app, thread.toInt(), intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE),
    ).setSemanticAction(meaning).setShowsUserInterface(false).build()

    private fun reply(thread: Long, address: String): NotificationCompat.Action {
        val intent = intent(NotificationReceiver.REPLY, thread).putExtra(NotificationReceiver.ADDRESS, address)
        // Android writes the answer into this one, so it must be possible to change it. It can only go to this app.
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0
        return NotificationCompat.Action.Builder(0, app.getString(R.string.reply), PendingIntent.getBroadcast(app, thread.toInt(), intent, flags))
            .addRemoteInput(RemoteInput.Builder(NotificationReceiver.TEXT).setLabel(app.getString(R.string.reply)).build())
            .setSemanticAction(NotificationCompat.Action.SEMANTIC_ACTION_REPLY)
            .setShowsUserInterface(false)
            // Android would guess answers from the words of the message
            .setAllowGeneratedReplies(false)
            .build()
    }
}
