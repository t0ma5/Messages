package messages.app

import android.content.Intent
import android.net.Uri

const val EXTRA_THREAD = "thread"

// What another app wants: write to someone, or send a text to somebody who is still to be chosen.
// It only fills in the fields. Nothing is ever sent without a press on "Send".
data class Request(val to: List<String>, val text: String)

// No one writes an SMS this long, and Android can only keep so much when the app is in the background
private const val LONGEST = 10_000

private val schemes = setOf("sms", "smsto", "mms", "mmsto")

fun readRequest(intent: Intent): Request? {
    val data = intent.data
    val isNumber = data?.scheme?.lowercase() in schemes
    if (!isNumber && intent.action != Intent.ACTION_SEND) return null
    val address = data?.takeIf { isNumber }?.schemeSpecificPart.orEmpty()
    val text = intent.getStringExtra("sms_body")
        ?: intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString()
        ?: data?.takeIf { isNumber }?.let(::bodyOf)
        ?: ""
    // "smsto:+358401234567,+358501234567?body=Hello"; some apps put a semicolon in between
    val to = address.substringBefore('?').split(',', ';').map { it.trim().trimStart('/') }.filter { it.isNotEmpty() && it.length < 100 }.distinct()
    return Request(to.take(100), text.take(LONGEST))
}

// Such an address has no real query for Android, so its own functions for that don't work
private fun bodyOf(uri: Uri): String? =
    uri.encodedSchemeSpecificPart.substringAfter('?', "").split('&').firstOrNull { it.startsWith("body=", ignoreCase = true) }
        ?.substringAfter('=')?.let(Uri::decode)
