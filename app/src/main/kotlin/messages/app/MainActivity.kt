package messages.app

import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import messages.app.ui.AppScreens
import messages.app.ui.AppTheme

// What the app was opened with. A new one each time, so the same conversation can be opened twice.
class Start(val thread: Long?, val request: Request?)

private const val WAITS = "waits"

class MainActivity : ComponentActivity() {
    val app get() = application as MessagesApp
    private var start by mutableStateOf<Start?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setBars(app.settings.light)
        // Put together again by Android: what it was opened with is long done, unless it was still locked
        if (savedInstanceState == null || savedInstanceState.getBoolean(WAITS)) read(intent)
        setContent {
            LaunchedEffect(app.settings.light) { setBars(app.settings.light) }
            AppTheme(app.settings.light) {
                LockGate(app.lock) {
                    // Only once: after the next unlocking the page that was open stays open
                    AppScreens(app, start) { if (start === it) start = null }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        read(intent)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean(WAITS, start != null)
    }

    override fun onStart() {
        super.onStart()
        app.library.refresh()
    }

    private fun read(intent: Intent) {
        // Opened from the list of recent apps: that was then
        if (intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0) return
        // Someone from the share menu, see Shortcuts
        val chosen = if (intent.action == Intent.ACTION_SEND) intent.getStringExtra(Intent.EXTRA_SHORTCUT_ID)?.toLongOrNull() else null
        val thread = chosen ?: intent.getLongExtra(EXTRA_THREAD, -1).takeIf { it >= 0 }
        val request = readRequest(intent)
        if (thread != null || request != null) start = Start(thread, request)
    }

    private fun setBars(light: Boolean) {
        val transparent = Color.TRANSPARENT
        val style = if (light) SystemBarStyle.light(transparent, transparent) else SystemBarStyle.dark(transparent)
        enableEdgeToEdge(style, style)
    }
}
