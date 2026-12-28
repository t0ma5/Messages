// Asks for the fingerprint, the face or the PIN of the phone before the messages are shown. It hides them from someone who
// holds the unlocked phone. It is no encryption: apps that may read SMS still can.
package messages.app

import android.app.Activity
import android.app.Application
import android.app.KeyguardManager
import android.hardware.biometrics.BiometricManager.Authenticators
import android.hardware.biometrics.BiometricPrompt
import android.os.Build
import android.os.Bundle
import android.os.CancellationSignal
import android.os.SystemClock
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.withResumed
import messages.app.data.Settings
import messages.app.ui.Caps
import messages.app.ui.LineButton

// Choosing a folder or a file leaves the app for a moment and must not lock it
private const val LOCK_AFTER = 60_000L

class AppLock(private val app: Application, private val settings: Settings) : Application.ActivityLifecycleCallbacks {
    private var shown = 0
    private var leftAt = 0L

    // Without a screen lock on the phone nobody could open it again
    val isPossible get() = app.getSystemService(KeyguardManager::class.java).isDeviceSecure
    val isOn get() = settings.lock

    // Also after Android has ended the app
    var isLocked by mutableStateOf(settings.lock && isPossible)
        private set

    // Another one in tests: there is no finger there
    var ask: (Activity, () -> Unit) -> Unit = ::askForUnlock

    fun unlock(activity: Activity) {
        // The screen lock of the phone was taken away meanwhile, which needs the PIN too
        if (isPossible) ask(activity) { isLocked = false } else isLocked = false
    }

    // time: since the phone was started
    fun comeBack(time: Long = SystemClock.elapsedRealtime()) {
        if (isOn && isPossible && leftAt > 0 && time - leftAt > LOCK_AFTER) isLocked = true
    }

    override fun onActivityStarted(activity: Activity) {
        if (shown++ == 0) comeBack()
    }

    override fun onActivityStopped(activity: Activity) {
        if (--shown == 0) leftAt = SystemClock.elapsedRealtime()
    }

    override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
    override fun onActivityResumed(activity: Activity) = Unit
    override fun onActivityPaused(activity: Activity) = Unit
    override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
    override fun onActivityDestroyed(activity: Activity) = Unit
}

private fun askForUnlock(activity: Activity, onUnlock: () -> Unit) {
    BiometricPrompt.Builder(activity)
        .setTitle(activity.getString(R.string.unlock_title))
        .setAllowedAuthenticators(Authenticators.BIOMETRIC_WEAK or Authenticators.DEVICE_CREDENTIAL)
        .build()
        .authenticate(CancellationSignal(), activity.mainExecutor, object : BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult?) = onUnlock()
        })
}

// What was open is still there after unlocking
@Composable
fun LockGate(lock: AppLock, content: @Composable () -> Unit) {
    val activity = LocalActivity.current
    val state = rememberSaveableStateHolder()
    LaunchedEffect(lock.isOn) {
        // The picture in the list of recent apps
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            activity?.setRecentsScreenshotEnabled(!lock.isOn)
        } else {
            activity?.window?.setFlags(if (lock.isOn) WindowManager.LayoutParams.FLAG_SECURE else 0, WindowManager.LayoutParams.FLAG_SECURE)
        }
    }
    if (lock.isLocked) {
        LockPage(lock)
    } else {
        state.SaveableStateProvider("app") { content() }
    }
}

@Composable
private fun LockPage(lock: AppLock) {
    val activity = LocalActivity.current as ComponentActivity
    LaunchedEffect(Unit) { activity.lifecycle.withResumed { lock.unlock(activity) } }
    Column(
        Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background),
        Arrangement.spacedBy(24.dp, Alignment.CenterVertically),
        Alignment.CenterHorizontally,
    ) {
        Caps(stringResource(R.string.locked), color = MaterialTheme.colorScheme.onSurfaceVariant)
        LineButton(stringResource(R.string.unlock), { lock.unlock(activity) }, strong = true)
    }
}
