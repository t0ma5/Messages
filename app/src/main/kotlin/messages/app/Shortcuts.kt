package messages.app

import android.app.Person
import android.content.Context
import android.content.Intent
import android.content.pm.ShortcutInfo
import android.content.pm.ShortcutManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.drawable.Icon
import android.util.Log
import messages.app.data.Store
import messages.app.data.canAnswer
import messages.app.data.readable

// As in res/xml/shortcuts.xml
private const val SHARE = "messages.app.SHARE"

// The size of an app icon with its margin, and of the letter in it
private const val ICON = 108
private const val LETTER = 34f

// Tells Android who the user writes with. It then treats their notifications as conversations, which it mutes less often,
// and shows the people in its share menu and when the icon of the app is held. Android keeps their names for that,
// so there is nothing while the app lock is on. All of it waits for Android: not on the main thread.
class Shortcuts(private val app: MessagesApp) {
    private val manager get() = app.getSystemService(ShortcutManager::class.java)

    // The number of the shortcut for a notification. null: there is none, and the notification works without it.
    @Synchronized
    fun publish(thread: Long, people: List<String> = app.store.addressesOf(thread)): String? {
        if (app.settings.lock || people.isEmpty()) return null
        return try {
            val name = people.joinToString { app.contacts.nameNow(it) ?: readable(it) }.ifBlank { app.getString(R.string.unknown) }
            val icon = iconOf(name)
            val open = Intent(app, MainActivity::class.java).setAction(Intent.ACTION_VIEW).putExtra(EXTRA_THREAD, thread)
            val shortcut = ShortcutInfo.Builder(app, "$thread").setShortLabel(name).setIcon(icon).setIntent(open).setLongLived(true)
                .setPersons(people.map { Person.Builder().setName(app.contacts.nameNow(it) ?: readable(it)).build() }.toTypedArray())
            // Only those who can be written to belong in the share menu
            if (people.size == 1 && canAnswer(people[0])) shortcut.setCategories(setOf(SHARE))
            // When there are too many, Android drops the one that was used least
            manager?.pushDynamicShortcut(shortcut.build()) ?: return null
            "$thread"
        } catch (e: RuntimeException) {
            Log.w("Messages", "Android didn't take the conversation", e)
            null
        }
    }

    // The app lock was turned on
    @Synchronized
    fun clear() {
        try {
            val manager = manager ?: return
            val all = manager.known()
            manager.removeAllDynamicShortcuts()
            manager.removeLongLivedShortcuts(all)
        } catch (e: RuntimeException) {
            Log.e("Messages", "The people could not be taken back", e)
        }
    }

    // The first letter, or the icon of the app for a number
    private fun iconOf(name: String): Icon {
        val first = name.trim().codePointAt(0)
        if (!Character.isLetter(first)) return Icon.createWithResource(app, R.mipmap.ic_launcher)
        val scale = app.resources.displayMetrics.density
        val size = (ICON * scale).toInt()
        val image = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val pen = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(0xE6, 0xE6, 0xE6)
            textSize = LETTER * scale
            textAlign = Paint.Align.CENTER
            typeface = app.resources.getFont(R.font.montserrat_medium)
        }
        val canvas = Canvas(image)
        canvas.drawColor(Color.rgb(0x11, 0x11, 0x11))
        canvas.drawText(String(Character.toChars(Character.toUpperCase(first))), size / 2f, size / 2f - (pen.ascent() + pen.descent()) / 2, pen)
        return Icon.createWithAdaptiveBitmap(image)
    }
}

// Deleted conversations, also those that lost their messages one by one. Not on the main thread.
fun forgetEmpty(context: Context, store: Store) {
    try {
        val manager = context.getSystemService(ShortcutManager::class.java) ?: return
        val gone = manager.known().filter { id -> id.toLongOrNull()?.let(store::isEmpty) == true }
        if (gone.isEmpty()) return
        manager.removeDynamicShortcuts(gone)
        manager.removeLongLivedShortcuts(gone)
    } catch (e: RuntimeException) {
        Log.e("Messages", "The people could not be taken back", e)
    }
}

// Android also keeps those that a notification has used
private fun ShortcutManager.known(): List<String> = getShortcuts(ShortcutManager.FLAG_MATCH_DYNAMIC or ShortcutManager.FLAG_MATCH_CACHED).map { it.id }
