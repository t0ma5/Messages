// What can be found in the words of a message: codes to log in, and links
package messages.app.data

import kotlin.math.abs

// Whole words, in the languages such messages often come in
private val codeWords = Regex(
    """(?i)(?<!\p{L})(code|codes|passcode|otp|pin|tan|password|verification|koodi|koodisi|tunnusluku|vahvistuskoodi|salasana|kod|koden|kode|koden|código|codigo|codice|codul|kód|kods|kodas|код|пароль)(?!\p{L})""",
)

// 4 to 8 digits, "123 456", "123-456", or capitals with digits such as "7K2P9Q". Also "G-123456".
private val candidates = Regex(
    """(?<![\p{L}\d+.,:/€\$£\-])(?:[A-Z]-)?(\d{3}[ \-]\d{3}|\d{4,8}|(?=[A-Z]*\d)(?=\d*[A-Z])[A-Z\d]{5,8})(?![\p{L}\d]|[\-.,:/]\d|\s?(?:€|\$|£|%|(?i:eur|euro|euros|usd|gbp|sek|nok|dkk|kr)(?!\p{L})))""",
)

// Written for browsers: "@example.com #123456"
private val webCode = Regex("""^@\S+ #([A-Za-z\d]{4,10})""", RegexOption.MULTILINE)

private const val NEAR = 60

// null if it isn't sure: no button is better than one that copies an amount or a phone number
fun findCode(whole: String): String? {
    // Someone liked a message with a code: that one was told already
    if (findReaction(whole) != null) return null
    val text = whole.take(SEARCHED)
    webCode.find(text)?.let { return it.groupValues[1] }
    val words = codeWords.findAll(text).map { it.range }.toList()
    if (words.isEmpty()) return null
    return candidates.findAll(text)
        .map { found -> found.groupValues[1] to words.minOf { distance(it, found.range) } }
        .filter { it.second <= NEAR }
        .minByOrNull { it.second }
        ?.first?.filter { it.isLetterOrDigit() }
}

private fun distance(a: IntRange, b: IntRange) = if (a.last < b.first) abs(b.first - a.last) else abs(a.first - b.last)

// isNumber: a phone number, ready to be dialed
class Link(val range: IntRange, val address: String, val isNumber: Boolean = false)

// With http, with www, or a name with something after a slash. "ok.so" is not a link.
private val links = Regex("""(?i)(?<![\w@.])(?:https?://|www\.|(?:[a-z\d\-]+\.)+[a-z]{2,}/)[^\s<>"]*""")

// Only near the beginning: a long text made for it could keep the search busy for seconds
internal const val SEARCHED = 3_000

fun findLinks(text: String): List<Link> = links.findAll(text.take(SEARCHED)).mapNotNull { found ->
    // The end of a sentence is not part of it
    var shown = found.value.trimEnd('.', ',', ';', ':', '!', '?', '\'', '…')
    if (shown.endsWith(")") && '(' !in shown) shown = shown.dropLast(1)
    val address = if (shown.startsWith("http", ignoreCase = true) && "://" in shown) shown else "https://$shown"
    if (address.substringAfter("://").isEmpty()) null else Link(found.range.first until found.range.first + shown.length, address)
}.toList()
