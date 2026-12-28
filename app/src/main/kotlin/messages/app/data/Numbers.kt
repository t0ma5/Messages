// Phone numbers in the words of a message
package messages.app.data

import android.content.Context
import android.telephony.PhoneNumberUtils
import android.telephony.TelephonyManager
import android.util.LruCache
import java.util.Locale

// Only with a country ("+358 40 1234567") or with a 0 at the beginning ("040 1234567"). Anything else is too often an
// amount, an order or a code. What can't be a number either: a date (01-12-2026), hours (09-17, 0800-1600), a part of a card or an account.
// [0-9] and not \d: on a phone that finds the digits of all languages, in tests it doesn't.
private val candidates = Regex(
    """(?<![\p{L}\p{N}+#@=_\-€\$£])(?<![^0-9]/)(?<![0-9][.:])(?<!\p{Lu}{2}[0-9]{2} )""" +
        """(?!(?<=(?:^|[^0-9])[0-9]{4}[ \u00A0\-])[0-9]{4}(?![0-9]))""" +
        """(?:\+[1-9][0-9]{0,14}(?:(?: ?\(0\) ?| ?\(|\)[ \-]?|[ \u00A0\u2011.\-])[0-9]{1,15}){0,8}""" +
        """|(?![0-9]{2}[ \-][0-9]{2}[ \-][0-9]{4}(?![0-9]))(?!0[0-9]-[0-9]{2}(?![0-9\-])(?! [0-9]{2} [0-9]{2}))(?!0[0-9][0-5]0-[0-9]{2}[0-5]0(?![0-9]))""" +
        """(?:\(0[0-9]{1,4}\)[ \-]?[0-9]{1,15}|0[0-9]{1,14})(?:[ \u00A0\u2011\-][0-9]{1,15}){0,8})""",
)
private val digits = Regex("[0-9]+")

// More are not looked at: a text made for it could keep the screen busy
private const val MOST = 50

// known: gives the number back as it is dialed, or null if there is no such number.
// Where one ends can't be seen otherwise: "040 1234567 24/7".
fun findNumbers(text: String, known: (String) -> String?): List<Link> {
    val searched = text.take(SEARCHED)
    val found = mutableListOf<Link>()
    var at = 0
    repeat(MOST) {
        val match = candidates.find(searched, at) ?: return found
        val start = match.range.first
        val groups = digits.findAll(match.value).map { it.range }.toList()
        val number = numberIn(text, start, match.value, groups, known)
        if (number != null) found += number
        // After the first digits, as what follows can be a number of its own
        at = if (number != null) number.range.last + 1 else start + groups.first().last + 1
    }
    return found
}

private fun numberIn(text: String, start: Int, value: String, groups: List<IntRange>, known: (String) -> String?): Link? {
    val hasCountry = value.startsWith("+")
    fun size(group: Int) = groups[group].last - groups[group].first + 1
    val possible = groups.indices.reversed().mapNotNull { last ->
        val end = groups[last].last + 1
        val piece = value.substring(0, end)
        val number = if (hasCountry) "+" + piece.replace("(0)", "").filter { it in '0'..'9' } else piece.filter { it in '0'..'9' }
        val count = if (hasCountry) number.length - 1 else number.length
        // Without spaces it could be a code or an order: those are shorter
        val isLongEnough = count >= if (hasCountry) 8 else if (last == 0) 9 else 7
        // One digit too many calls somebody else: "040 1234567 2 times", but "040 123 45 67"
        val belongs = last == 0 || size(last) > 2 || size(last - 1) <= 3
        // So does half a number. Only something short may follow, or another number, or this one was in one piece.
        val isWhole = last == 0 || (last + 1..groups.lastIndex).all { size(it) <= 2 } || count >= 9 && value[groups[last + 1].first] == '0'
        if (isLongEnough && count <= 15 && belongs && isWhole && endsAt(text, start + end)) Link(start until start + end, number, isNumber = true) else null
    }
    for (one in possible) known(one.address)?.let { return Link(one.range, it, isNumber = true) }
    // Android may not know new numbers of other countries. "+1 500 000 000" is an amount.
    return if (hasCountry) possible.firstOrNull { it.address.length > 10 && !it.address.endsWith("000000") } else null
}

private fun endsAt(text: String, end: Int): Boolean {
    val next = text.getOrNull(end) ?: return true
    if (next.isLetterOrDigit() || next in "_@€$£%") return false
    val after = text.getOrNull(end + 1)
    // "040 1234567/050 1234567" are two numbers
    return next !in "/:." || after?.isDigit() != true || next == '/' && after == '0'
}

// Links and numbers in the order of the text. A number in an address belongs to the address.
fun findAll(text: String, known: (String) -> String?): List<Link> {
    val links = findLinks(text)
    val numbers = findNumbers(text, known).filter { number -> links.none { it.range.first <= number.range.last && number.range.first <= it.range.last } }
    return (links + numbers).sortedBy { it.range.first }
}

// Where numbers without a country belong: to the SIM card, not to the network, which is another one while traveling
fun countryOf(context: Context): String =
    context.getSystemService(TelephonyManager::class.java)?.simCountryIso.orEmpty().ifEmpty { Locale.getDefault().country }.ifEmpty { "FI" }.uppercase(Locale.ROOT)

private val answers = LruCache<String, String>(500)

// A number with a country without what is only for calls at home: "+44 (020)" has a 0 too many.
// The first call reads the rules of a country and takes a moment.
fun knownNumber(number: String, country: String): String? {
    val key = "$country $number"
    val answer = answers.get(key) ?: PhoneNumberUtils.formatNumberToE164(number, country).orEmpty().also { answers.put(key, it) }
    return if (answer.isEmpty()) null else if (number.startsWith("+")) answer else number
}
