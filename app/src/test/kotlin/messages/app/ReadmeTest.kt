package messages.app

import android.Manifest.permission.READ_CONTACTS
import android.Manifest.permission.READ_SMS
import android.app.role.RoleManager
import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.database.MatrixCursor
import android.graphics.Bitmap
import android.graphics.Canvas
import android.net.Uri
import android.os.Looper
import android.provider.ContactsContract
import android.provider.Telephony.Sms
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import java.io.File
import java.time.Duration
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

// Numbers that are kept free for films and books, so they belong to nobody
private const val EMMA = "+447700900142"
private const val OSCAR = "+447700900187"
private const val MUM = "+447700900115"
private const val LEO = "+447700900163"

private val people = mapOf(EMMA to "Emma", OSCAR to "Oscar", MUM to "Mum", LEO to "Leo")

// The contacts of the phone, only for looking up a name
class FakeContacts : ContentProvider() {
    override fun onCreate() = true

    override fun query(uri: Uri, projection: Array<String>?, selection: String?, selectionArgs: Array<String>?, sortOrder: String?): Cursor {
        val cursor = MatrixCursor(projection ?: arrayOf(ContactsContract.PhoneLookup.DISPLAY_NAME))
        val name = people[uri.lastPathSegment]
        if (uri.pathSegments.firstOrNull() == "phone_lookup" && name != null) cursor.addRow(cursor.columnNames.map { name })
        return cursor
    }

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null

    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<String>?) = 0

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<String>?) = 0

    override fun getType(uri: Uri): String? = null
}

// Makes the pages for docs/pictures/make.py: the real app, with made-up people and messages
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], shadows = [FakeSms::class], qualifiers = "w360dp-h740dp-xhdpi")
class ReadmeTest {
    @get:Rule(order = 0)
    val phone = object : ExternalResource() {
        override fun before() {
            FakeTelephony.install()
            Robolectric.buildContentProvider(FakeContacts::class.java).create(ContactsContract.AUTHORITY)
            val app = ApplicationProvider.getApplicationContext<MessagesApp>()
            shadowOf(app).grantPermissions(READ_SMS, READ_CONTACTS)
            shadowOf(app.getSystemService(RoleManager::class.java)).addHeldRole(RoleManager.ROLE_SMS)

            val minute = 60_000L
            val day = 1440 * minute
            val now = System.currentTimeMillis()
            fun got(from: String, text: String, ago: Long, read: Boolean = true) = FakeTelephony.sms(from, text, now - ago, read = read)
            fun wrote(to: String, text: String, ago: Long) = FakeTelephony.sms(to, text, now - ago, Sms.MESSAGE_TYPE_SENT, status = Sms.STATUS_COMPLETE)

            got(EMMA, "Are we still on for the lake on Saturday?", day + 42 * minute)
            wrote(EMMA, "Yes! I'll bring the tent and the small stove", day + 40 * minute)
            got(EMMA, "Perfect. Then I'll take care of the food", day + 38 * minute)
            wrote(EMMA, "Which train do we take?", 9 * minute)
            got(EMMA, "The one at 9:12, platform 4", 6 * minute)
            got(EMMA, "The way from the station: https://example.com/lake", 5 * minute, read = false)
            got(OSCAR, "Got the tickets, see you at the door", 48 * minute, read = false)
            got("Library", "The book you reserved is ready. Code 482913", day + 90 * minute)
            wrote(MUM, "Landed safely, call you tonight", 2 * day)
            got(LEO, "The bike is fixed. You can pick it up whenever you like", 3 * day)
            FakeTelephony.mms(listOf(EMMA, OSCAR), OSCAR, "Who has the board game?", now - 4 * day)
            got("Dentist", "See you on Tuesday at 10:30", 6 * day)
            wrote("+447700900129", "The last train goes at 23:40", 8 * day)
        }
    }

    @get:Rule(order = 1)
    val rule = createAndroidComposeRule<MainActivity>()

    private fun waitForText(text: String) = rule.waitUntil(20_000) {
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(50))
        rule.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty()
    }

    private fun picture(name: String) {
        rule.waitForIdle()
        val file = File(System.getProperty("screenshots")!!, "readme-$name.png").apply { parentFile!!.mkdirs() }
        rule.runOnUiThread {
            val view = rule.activity.window.decorView
            val image = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
            view.draw(Canvas(image))
            file.outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
    }

    @Test
    fun `list and conversation`() {
        waitForText("Leo")
        picture("list")
        rule.onNodeWithText("The way from the station", substring = true).performClick()
        waitForText("Which train")
        picture("conversation")
    }

    @Test
    fun `search in the light theme`() {
        rule.runOnUiThread { (rule.activity.application as MessagesApp).settings.light = true }
        waitForText("Leo")
        rule.onNodeWithContentDescription("Search").performClick()
        rule.onNode(hasSetTextAction()).performTextInput("train")
        waitForText("Which train")
        picture("search")
    }
}
