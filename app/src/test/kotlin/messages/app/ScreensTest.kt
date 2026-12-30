package messages.app

import android.Manifest.permission.POST_NOTIFICATIONS
import android.Manifest.permission.READ_CONTACTS
import android.Manifest.permission.READ_SMS
import android.app.KeyguardManager
import android.app.Notification
import android.app.NotificationManager
import android.app.Person
import android.app.role.RoleManager
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.ShortcutManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.net.Uri
import android.os.Looper
import android.provider.ContactsContract
import android.provider.Telephony.Sms
import android.view.inspector.WindowInspector
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performFirstLinkClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeRight
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.time.Duration
import messages.app.data.parseNotice
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

private const val ANNA = "+358401111111"
private const val BEN = "+358402222222"

// Runs the real app without a phone, and saves pictures of it in build/screenshots
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], shadows = [FakeSms::class], qualifiers = "w360dp-h740dp-xhdpi")
class ScreensTest {
    private val now = System.currentTimeMillis()

    // The app reads the messages as soon as it starts, so they must be there before
    @get:Rule(order = 0)
    val phone = object : ExternalResource() {
        override fun before() {
            FakeTelephony.install()
            val app = ApplicationProvider.getApplicationContext<MessagesApp>()
            shadowOf(app).grantPermissions(READ_SMS, READ_CONTACTS)
            shadowOf(app.getSystemService(RoleManager::class.java)).apply {
                addAvailableRole(RoleManager.ROLE_SMS)
                addHeldRole(RoleManager.ROLE_SMS)
            }
            val day = 86_400_000L
            FakeTelephony.sms(ANNA, "Are you coming at six?", now - day - 120_000)
            FakeTelephony.sms(ANNA, "Yes, bringing cake", now - day - 60_000, Sms.MESSAGE_TYPE_SENT, status = Sms.STATUS_COMPLETE)
            FakeTelephony.sms(ANNA, "Great. The way there: https://example.com/map", now - 60_000, read = false)
            FakeTelephony.sms(BEN, "See you", now - 3 * day, Sms.MESSAGE_TYPE_FAILED)
            FakeTelephony.sms("Posti", "Your parcel is here. Code 482913", now - 5 * day)
            FakeTelephony.mms(listOf(ANNA, BEN), BEN, "Hello both of you", now - 6 * day)
        }
    }

    @get:Rule(order = 1)
    val rule = createAndroidComposeRule<MainActivity>()

    private val app get() = rule.activity.application as MessagesApp

    private fun waitFor(condition: () -> Boolean) = rule.waitUntil(20_000) {
        // The clock stands still in tests, and the app waits a moment before it reads the list again
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(50))
        condition()
    }

    private fun waitForText(text: String) = waitFor { rule.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty() }

    private fun picture(name: String): Bitmap {
        rule.waitForIdle()
        lateinit var image: Bitmap
        val file = File(System.getProperty("screenshots")!!, "$name.png").apply { parentFile!!.mkdirs() }
        rule.runOnUiThread {
            // The window in front, for example a menu
            val view = WindowInspector.getGlobalWindowViews().last { it.width > 0 && it.height > 0 }
            image = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
            view.draw(Canvas(image))
            file.outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
        return image
    }

    // How light the pixels of the menu icon and the bar around it are
    private fun menuIcon(name: String): List<Int> {
        val area = rule.onNodeWithContentDescription("Menu").fetchSemanticsNode().boundsInRoot
        val image = picture(name)
        return (area.left.toInt() until area.right.toInt()).flatMap { x ->
            (area.top.toInt() until area.bottom.toInt()).map { y -> Color.red(image.getPixel(x, y)) }
        }
    }

    @Test
    fun `icons can be seen on the bars, dark and light`() {
        waitForText("Great. The way")
        // Material draws them black if the theme doesn't say otherwise
        assertTrue(menuIcon("icons-dark").any { it > 200 })
        rule.runOnUiThread { app.settings.light = true }
        assertTrue(menuIcon("icons-light").any { it < 60 })
    }

    @Test
    fun `list, conversation, light and large`() {
        waitForText("Great. The way")
        picture("list")
        rule.onNodeWithText("Great. The way", substring = true).performClick()
        waitForText("Yes, bringing cake")
        // What is on the screen counts as read
        waitFor { app.library.all?.none { it.unread > 0 } == true }
        picture("conversation")
        rule.runOnUiThread { app.settings.light = true }
        picture("conversation-light")
        rule.runOnUiThread { app.settings.light = false }
        RuntimeEnvironment.setFontScale(2f)
        picture("conversation-large")
    }

    @Test
    fun `write and send`() {
        waitForText("Great. The way")
        rule.onNodeWithText("Great. The way", substring = true).performClick()
        waitForText("Yes, bringing cake")
        rule.onNode(hasSetTextAction()).performTextInput("On my way")
        rule.onNodeWithText("Send").performClick()
        waitForText("On my way")
        waitFor { FakeTelephony.count("sms WHERE type = ${Sms.MESSAGE_TYPE_OUTBOX}") == 1 }
        picture("sending")
    }

    @Test
    fun `select, delete and undo`() {
        waitForText("Great. The way")
        val before = FakeTelephony.count("sms")
        rule.onNodeWithText("Great. The way", substring = true).performTouchInput { longClick() }
        rule.onNodeWithText("1 selected").assertExists()
        picture("select")
        rule.onNodeWithContentDescription("Delete").performClick()
        rule.waitForIdle()
        rule.onNodeWithText("Great. The way", substring = true).assertDoesNotExist()
        rule.onNodeWithText("Undo").performClick()
        waitForText("Great. The way")
        assertEquals(before, FakeTelephony.count("sms"))
    }

    @Test
    fun `swipe to delete, but not by a short flick`() {
        waitForText("Great. The way")
        val before = FakeTelephony.count("sms")
        val row = rule.onNodeWithText("Great. The way", substring = true)
        row.performTouchInput { swipeLeft(startX = width * 0.7f, endX = width * 0.45f, durationMillis = 40) }
        rule.waitForIdle()
        row.assertExists()
        rule.onNodeWithText("Undo").assertDoesNotExist()
        row.performTouchInput {
            down(centerRight)
            repeat(10) { moveBy(Offset(-width * 0.05f, 0f)) }
        }
        picture("swipe")
        row.performTouchInput { up() }
        waitForText("Conversation deleted")
        row.assertDoesNotExist()
        rule.onNodeWithText("Undo").performClick()
        waitForText("Great. The way")
        assertEquals(before, FakeTelephony.count("sms"))
    }

    @Test
    fun `swipe to mark as unread, and as read again`() {
        waitForText("Your parcel")
        val row = rule.onNodeWithText("Your parcel", substring = true)
        fun unread() = app.library.all.orEmpty().first { it.addresses == listOf("Posti") }.unread
        assertEquals(0, unread())
        row.performTouchInput { swipeRight() }
        waitFor { unread() == 1 }
        rule.waitForIdle()
        row.performTouchInput { swipeRight() }
        waitFor { unread() == 0 }
    }

    @Test
    fun `wait before sending, with undo`() {
        rule.runOnUiThread { app.settings.waitsToSend = true }
        waitForText("Great. The way")
        rule.onNodeWithText("Great. The way", substring = true).performClick()
        waitForText("Yes, bringing cake")
        rule.onNode(hasSetTextAction()).performTextInput("On my way")
        rule.onNodeWithText("Send").performClick()
        waitForText("Sending in a few seconds")
        assertEquals(1, FakeTelephony.count("sms WHERE type = ${Sms.MESSAGE_TYPE_QUEUED}"))
        picture("wait")
        rule.onNodeWithText("Undo").performClick()
        // Back in the field, and nothing was sent
        waitFor { rule.onAllNodes(hasSetTextAction() and hasText("On my way")).fetchSemanticsNodes().isNotEmpty() }
        assertEquals(0, FakeTelephony.count("sms WHERE body = 'On my way' AND type != ${Sms.MESSAGE_TYPE_DRAFT}"))

        rule.onNodeWithText("Send").performClick()
        waitForText("Sending in a few seconds")
        rule.mainClock.advanceTimeBy(6_000)
        waitFor { FakeTelephony.count("sms WHERE type = ${Sms.MESSAGE_TYPE_OUTBOX}") == 1 }
    }

    @Test
    fun `unknown senders have a page of their own`() {
        Robolectric.buildContentProvider(FakeContacts::class.java).create(ContactsContract.AUTHORITY)
        waitForText("Your parcel")
        FakeTelephony.sms("+358405555555", "You have won", now, read = false)
        rule.runOnUiThread {
            app.settings.separatesStrangers = true
            app.library.refresh()
        }
        waitForText("Unknown senders")
        waitFor { rule.onAllNodesWithText("You have won").fetchSemanticsNodes().isEmpty() }
        // Answered before
        rule.onNodeWithText("Great. The way", substring = true).assertExists()
        picture("strangers-hint")
        rule.onNodeWithText("Unknown senders").performClick()
        waitForText("You have won")
        picture("strangers")
    }

    @Test
    fun `only unread ones`() {
        waitForText("Great. The way")
        rule.onNodeWithContentDescription("Menu").performClick()
        picture("menu")
        rule.onNodeWithText("Unread").performClick()
        waitFor { rule.onAllNodesWithText("Your parcel", substring = true).fetchSemanticsNodes().isEmpty() }
        rule.onNodeWithText("Great. The way", substring = true).assertExists()
        picture("unread")
        // Read now, so it is gone from there
        rule.onNodeWithText("Great. The way", substring = true).performClick()
        waitForText("Yes, bringing cake")
        waitFor { app.library.all?.none { it.unread > 0 } == true }
        rule.onNodeWithContentDescription("Back").performClick()
        waitForText("Nothing unread")
        rule.onNodeWithContentDescription("Back").performClick()
        waitForText("Your parcel")
        rule.onNodeWithContentDescription("Menu").performClick()
        rule.onNodeWithText("Unread").assertDoesNotExist()
    }

    @Test
    fun `a phone number in a message`() {
        FakeTelephony.sms(ANNA, "Ask Leo: +44 7700 900163", now - 30_000)
        rule.runOnUiThread { app.library.refresh() }
        waitForText("Ask Leo")
        rule.onNodeWithText("Ask Leo", substring = true).performClick()
        waitForText("Yes, bringing cake")
        rule.onNodeWithText("Ask Leo", substring = true, useUnmergedTree = true).performFirstLinkClick()
        waitForText("Phone number")
        picture("number")
        rule.onNodeWithText("Call").performClick()
        // The phone app with the number in it, not a call
        val intent = shadowOf(app).nextStartedActivity
        assertEquals(Intent.ACTION_DIAL, intent.action)
        assertEquals("+447700900163", intent.data!!.schemeSpecificPart)
        rule.onNodeWithText("Phone number").assertDoesNotExist()

        rule.onNodeWithText("Ask Leo", substring = true, useUnmergedTree = true).performFirstLinkClick()
        rule.onNodeWithText("Write").performClick()
        // A conversation of its own, still empty
        waitFor { rule.onAllNodesWithText("Ask Leo", substring = true).fetchSemanticsNodes().isEmpty() }
        waitForText("Write a message")
        rule.onNodeWithContentDescription("Back").performClick()
        waitForText("Ask Leo")
    }

    @Test
    fun `a picture message that waits`() {
        val data = byteArrayOf(0x8C.toByte(), 0x82.toByte(), 0x98.toByte()) + "T1".toByteArray() + byteArrayOf(0, 0x83.toByte()) + "http://x/1".toByteArray() + 0
        app.store.saveWaiting(parseNotice(data)!!, -1, now)
        waitForText("Picture message")
        rule.onNodeWithText("Picture message").performClick()
        waitForText("Picture message, not loaded yet")
        picture("picture-waiting")
        rule.onNodeWithText("Load").performClick()
        waitForText("Loading a picture message")
    }

    @Test
    fun `search opens the message`() {
        waitForText("Great. The way")
        rule.onNodeWithContentDescription("Search").performClick()
        rule.onNode(hasSetTextAction()).performTextInput("cake")
        waitForText("Yes, bringing cake")
        picture("search")
        rule.onNodeWithText("Yes, bringing cake").performClick()
        waitForText("Are you coming")
    }

    @Test
    fun `a sender without a number, a group, settings`() {
        waitForText("Your parcel")
        rule.onNodeWithText("Your parcel", substring = true).performClick()
        waitForText("You can't answer this sender")
        picture("company")
        rule.onNodeWithContentDescription("Back").performClick()
        waitForText("Hello both of you")
        rule.onNodeWithText("Hello both of you").performClick()
        waitForText("Write to one person")
        picture("group")
        rule.onNodeWithContentDescription("Back").performClick()
        rule.onNodeWithContentDescription("Menu").performClick()
        rule.onNodeWithText("Settings").performClick()
        waitForText("Delivery reports")
        rule.onNodeWithText("Automatic backup").assertExists()
        picture("settings")
    }

    @Test
    fun `search without accents`() {
        FakeTelephony.sms(ANNA, "Café at nine", now - 30_000)
        rule.runOnUiThread { app.library.refresh() }
        waitForText("Café at nine")
        rule.onNodeWithContentDescription("Search").performClick()
        rule.onNode(hasSetTextAction()).performTextInput("cafe")
        waitForText("Café at nine")
        picture("search-accents")
    }

    @Test
    fun `the app lock`() {
        waitForText("Great. The way")
        shadowOf(app.getSystemService(KeyguardManager::class.java)).setIsDeviceSecure(true)
        // The one of Android needs a finger
        var asked = 0
        var open: () -> Unit = {}
        rule.runOnUiThread {
            app.lock.ask = { _, onUnlock ->
                asked++
                open = onUnlock
            }
            app.settings.lock = true
        }
        rule.onNodeWithText("Great. The way", substring = true).performClick()
        waitForText("Yes, bringing cake")
        waitFor { FakeTelephony.count("sms WHERE read = 0") == 0 }

        // A short time away
        rule.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(30))
        rule.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        waitForText("Yes, bringing cake")
        assertEquals(0, asked)

        rule.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(90))
        // It must not count as read, or as open, behind the lock
        FakeTelephony.sms(ANNA, "Behind the lock", now, read = false)
        rule.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        waitForText("Unlock")
        rule.onNodeWithText("Yes, bringing cake").assertDoesNotExist()
        waitFor { asked == 1 }
        assertNull(app.openThread)
        assertEquals(1, FakeTelephony.count("sms WHERE read = 0"))
        picture("locked")
        rule.onNodeWithText("Unlock").performClick()
        assertEquals(2, asked)
        rule.runOnUiThread { open() }
        waitForText("Yes, bringing cake")
        waitForText("Behind the lock")
    }

    @Test
    fun `locked notifications say nothing`() {
        waitForText("Great. The way")
        shadowOf(app).grantPermissions(POST_NOTIFICATIONS)
        val manager = app.getSystemService(NotificationManager::class.java)
        val anna = FakeTelephony.threadOf(listOf(ANNA))
        fun shown() = manager.activeNotifications.map { it.notification }
        app.notifications.arrived(anna)
        assertTrue(shown().single().actions.isNotEmpty())
        app.notifications.unsaved(ANNA, "Only here")
        rule.runOnUiThread { app.settings.lock = true }
        app.notifications.hide()
        // The one with the only copy keeps its words
        val only = manager.activeNotifications.single { it.tag.startsWith("unsaved") }
        assertEquals("Only here", only.notification.extras.getCharSequence(Notification.EXTRA_TEXT).toString())
        manager.cancel(only.tag, only.id)
        assertNull(shown().single().actions)
        app.notifications.arrived(anna)
        app.notifications.notSent(app.store.messages(FakeTelephony.threadOf(listOf(BEN)), 1, false).messages.single())
        assertEquals(setOf("New message", "A message was not sent"), shown().map { it.extras.getCharSequence(Notification.EXTRA_TITLE).toString() }.toSet())
        for (one in shown()) {
            assertNull(one.actions)
            assertNull(one.extras.getCharSequence(Notification.EXTRA_TEXT))
            assertNull(one.extras.getParcelableArray(Notification.EXTRA_MESSAGES))
        }
    }

    @Test
    fun `notifications come back after a restart, without a sound`() {
        waitForText("Great. The way")
        shadowOf(app).grantPermissions(POST_NOTIFICATIONS)
        val manager = app.getSystemService(NotificationManager::class.java)
        val anna = FakeTelephony.threadOf(listOf(ANNA))
        fun shown() = manager.activeNotifications.map { it.notification }
        fun isSilent(one: Notification) = one.groupAlertBehavior == Notification.GROUP_ALERT_SUMMARY && one.group != null
        app.notifications.arrived(anna)
        assertFalse(isSilent(shown().single()))
        assertNotNull(shown().single().deleteIntent)

        // Android forgets them without telling
        manager.cancelAll()
        app.notifications.restore()
        assertTrue(isSilent(shown().single()))
        assertTrue(shown().single().actions.isNotEmpty())
        // There already: it stays as it is
        app.notifications.arrived(anna)
        app.notifications.restore()
        assertFalse(isSilent(shown().single()))

        // Still there, so it was a new one
        app.notifications.dismissed(anna)
        assertEquals(setOf("$anna"), app.settings.told)
        rule.runOnUiThread { app.settings.mute(listOf(anna), true) }
        manager.cancelAll()
        app.notifications.restore()
        assertTrue(shown().isEmpty())
        rule.runOnUiThread { app.settings.mute(listOf(anna), false) }

        // Swiped away
        app.notifications.dismissed(anna)
        app.notifications.restore()
        assertTrue(shown().isEmpty())

        // Read on another way
        app.notifications.arrived(anna)
        manager.cancelAll()
        app.store.markRead(anna)
        app.notifications.restore()
        assertTrue(shown().isEmpty())
    }

    @Test
    fun `a reaction makes no sound`() {
        waitForText("Great. The way")
        shadowOf(app).grantPermissions(POST_NOTIFICATIONS)
        val manager = app.getSystemService(NotificationManager::class.java)
        val ben = FakeTelephony.threadOf(listOf(BEN))
        FakeTelephony.sms(BEN, "Liked “See you”", now, read = false)
        app.notifications.arrived(ben, isSilent = true)
        val quiet = manager.activeNotifications.single().notification
        assertEquals(Notification.GROUP_ALERT_SUMMARY, quiet.groupAlertBehavior)
        FakeTelephony.sms(BEN, "Are you there?", now + 1, read = false)
        app.notifications.arrived(ben)
        assertEquals(Notification.GROUP_ALERT_ALL, manager.activeNotifications.single().notification.groupAlertBehavior)
    }

    @Test
    fun `copy the newest code in a conversation`() {
        FakeTelephony.sms("Posti", "Your new code is 739205", now - 1_000)
        FakeTelephony.sms("Posti", "Thank you for using Posti", now)
        rule.runOnUiThread { app.library.refresh() }
        waitForText("Thank you for using")
        rule.onNodeWithText("Thank you for using", substring = true).performClick()
        waitForText("Copy code")
        picture("code")
        // Only one, although the older message has a code too
        rule.onNodeWithText("Copy code").performClick()
        val clip = app.getSystemService(ClipboardManager::class.java).primaryClip!!
        assertEquals("739205", clip.getItemAt(0).text.toString())
        assertTrue(clip.description.extras.getBoolean(ClipDescription.EXTRA_IS_SENSITIVE))
    }

    @Test
    fun `Android knows the people, but not while the app is locked`() {
        waitForText("Great. The way")
        shadowOf(app).grantPermissions(POST_NOTIFICATIONS)
        val people = app.getSystemService(ShortcutManager::class.java)
        val notes = app.getSystemService(NotificationManager::class.java)
        val anna = FakeTelephony.threadOf(listOf(ANNA))
        app.notifications.arrived(anna)
        assertEquals("$anna", notes.activeNotifications.single().notification.shortcutId)
        val shortcut = people.dynamicShortcuts.single()
        assertEquals("$anna", shortcut.id)
        assertTrue(shortcut.shortLabel.toString().startsWith("+358"))
        assertEquals(1, shortcut.categories!!.size)

        // Android looks for favorites by the number, for Do Not Disturb
        fun numbers() = notes.activeNotifications.single().notification.extras.getParcelableArrayList(Notification.EXTRA_PEOPLE_LIST, Person::class.java)!!.map { Uri.parse(it.uri).schemeSpecificPart }
        assertEquals(listOf(ANNA), numbers())

        // Nobody can write to a name or to a whole group
        for (some in listOf(listOf("Posti"), listOf(ANNA, BEN))) {
            val thread = FakeTelephony.threadOf(some)
            assertEquals("$thread", app.shortcuts.publish(thread))
            assertTrue(people.dynamicShortcuts.single { it.id == "$thread" }.categories.isNullOrEmpty())
        }

        // In a group only the one who wrote last: a favorite must not let the others through
        val group = FakeTelephony.threadOf(listOf(ANNA, BEN))
        FakeTelephony.mms(listOf(ANNA, BEN), ANNA, "First", now - 20_000)
        FakeTelephony.mms(listOf(ANNA, BEN), BEN, "Second", now - 10_000)
        FakeTelephony.db.execSQL("UPDATE pdu SET read = 0")
        app.notifications.cancel(anna)
        app.notifications.arrived(group)
        assertEquals(listOf(BEN), numbers())
        app.notifications.cancel(group)
        app.notifications.arrived(anna)

        // The last message of a conversation is deleted
        val posti = FakeTelephony.threadOf(listOf("Posti"))
        rule.runOnUiThread { app.library.finish(app.library.remove(setOf(app.store.messages(posti, 1, false).messages.single().key))) }
        waitFor { people.dynamicShortcuts.none { it.id == "$posti" } }
        assertEquals(2, people.dynamicShortcuts.size)

        rule.runOnUiThread { app.settings.lock = true }
        app.notifications.hide()
        assertTrue(people.dynamicShortcuts.isEmpty())
        assertNull(notes.activeNotifications.single().notification.shortcutId)
        app.notifications.arrived(anna)
        // Other apps can read a notification, so the number is not in it either
        assertFalse(notes.activeNotifications.single().notification.extras.containsKey(Notification.EXTRA_PEOPLE_LIST))
        assertNull(app.shortcuts.publish(anna))
        assertTrue(people.dynamicShortcuts.isEmpty())
    }

    @Test
    fun `a star for a message`() {
        waitForText("Great. The way")
        rule.onNodeWithContentDescription("Menu").performClick()
        rule.onNodeWithText("Starred").assertDoesNotExist()
        rule.onNodeWithText("Settings").performClick()
        rule.onNodeWithContentDescription("Back").performClick()

        rule.onNodeWithText("Great. The way", substring = true).performClick()
        waitForText("Are you coming at six?")
        fun star(entry: String) {
            rule.onNodeWithText("Are you coming at six?").performTouchInput { longClick() }
            rule.onNodeWithText(entry).performClick()
        }
        star("Star")
        waitForText("· Starred")
        picture("starred-message")
        rule.onNodeWithContentDescription("Back").performClick()
        waitFor { app.library.hasStarred }
        rule.onNodeWithContentDescription("Menu").performClick()
        rule.onNodeWithText("Starred").performClick()
        waitForText("Are you coming at six?")
        picture("starred")

        // Opens the message in its conversation. Without a star it is gone from the page.
        rule.onNodeWithText("Are you coming at six?").performClick()
        waitForText("Yes, bringing cake")
        // On: with a dot
        star("Star  •")
        waitFor { rule.onAllNodesWithText("· Starred", substring = true).fetchSemanticsNodes().isEmpty() }
        rule.onNodeWithContentDescription("Back").performClick()
        waitForText("Nothing starred")
    }

    @Test
    fun `text shared to a person`() {
        waitForText("Great. The way")
        fun share(thread: Long, text: String) = rule.runOnUiThread {
            val intent = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text).putExtra(Intent.EXTRA_SHORTCUT_ID, "$thread")
            val first = rule.activity.intent
            InstrumentationRegistry.getInstrumentation().callActivityOnNewIntent(rule.activity, intent)
            // The test finds the page by what it was opened with. Otherwise it waits forever for it to close.
            rule.activity.intent = first
        }
        share(FakeTelephony.threadOf(listOf(ANNA)), "Look at this")
        waitForText("Yes, bringing cake")
        waitForText("Look at this")
        // Only in the field, not sent
        rule.onNode(hasSetTextAction() and hasText("Look at this")).assertExists()

        // The conversation is gone: the text is not
        share(9_999, "Still here")
        waitFor { rule.onAllNodesWithContentDescription("Name or number").fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithContentDescription("Name or number").performTextInput("0401234567")
        waitForText("Send to")
        rule.onNodeWithText("Send to", substring = true).performClick()
        waitForText("Still here")
    }

    @Test
    fun `a password for backups`() {
        waitForText("Great. The way")
        rule.onNodeWithContentDescription("Menu").performClick()
        rule.onNodeWithText("Settings").performClick()
        waitForText("App lock")
        picture("settings-top")
        rule.onNodeWithText("Password for backups").performScrollTo()
        picture("settings-backup")
        rule.onNodeWithText("Password for backups").performClick()
        rule.onNode(hasSetTextAction()).performTextInput("short")
        rule.onNodeWithText("Set password").performClick()
        waitForText("At least 8 characters")
        picture("password")
        rule.onNode(hasSetTextAction()).performTextInput(" but longer now")
        rule.onNodeWithText("Set password").performClick()
        waitFor { app.settings.backupKey.isNotEmpty() }
        waitForText("On. New files can only be opened with it")
        // The message at the bottom lies over what is pressed next
        waitForText("New backups need the password")
        rule.mainClock.advanceTimeBy(10_000)
        waitFor { rule.onAllNodesWithText("New backups need the password").fetchSemanticsNodes().isEmpty() }
        rule.onNodeWithText("Export messages").performScrollTo().performClick()
        waitForText("With password")
        picture("export")
        rule.onNodeWithText("Cancel").performClick()
        rule.onNodeWithText("Password for backups").performScrollTo().performClick()
        rule.onNodeWithText("Remove").performClick()
        waitFor { app.settings.backupKey.isEmpty() }
    }

    @Test
    fun `new message`() {
        waitForText("Great. The way")
        rule.onNodeWithContentDescription("New message").performClick()
        rule.onNode(hasSetTextAction()).performTextInput("0403333333")
        waitForText("Send to 0403333333")
        picture("new")
        rule.onNodeWithText("Send to 0403333333").performClick()
        waitFor { rule.onAllNodesWithText("Write a message").fetchSemanticsNodes().isNotEmpty() }
    }
}
