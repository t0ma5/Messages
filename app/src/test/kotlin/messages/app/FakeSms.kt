package messages.app

import android.telephony.SmsManager
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadows.ShadowSmsManager

// The tests have no phone that could tell how a text is split, and Android's own function fails without one
@Implements(SmsManager::class)
class FakeSms : ShadowSmsManager() {
    @Implementation
    fun divideMessage(text: String): ArrayList<String> = ArrayList(text.chunked(160))
}
