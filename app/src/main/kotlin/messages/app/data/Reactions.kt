// iPhones send a reaction as a message of its own: Liked “See you at six”
package messages.app.data

// text: what was reacted to, null if it is a picture or something else without words
class Reaction(val sign: String, val text: String?, val thing: Thing, val isRemoved: Boolean)

enum class Thing { TEXT, PICTURE, VIDEO, OTHER }

private val signs = mapOf(
    "loved" to "❤️", "liked" to "👍", "disliked" to "👎", "laughed at" to "😂", "emphasized" to "‼️", "emphasised" to "‼️", "questioned" to "❓",
)

private val removed = mapOf(
    "a heart" to "❤️", "a like" to "👍", "a dislike" to "👎", "a laugh" to "😂", "an exclamation" to "‼️", "an exclamation mark" to "‼️", "a question mark" to "❓",
)

private const val WHAT = """(?:[“"„](.*)[”"“]|(an image|a photo|a picture|a movie|a video|an attachment|an audio message|a sticker|a contact|a location))\s*$"""

// Only whole messages that look exactly like this, so nothing anybody wrote is changed by mistake
private val given = Regex("""^(Loved|Liked|Disliked|Laughed at|Emphasi[sz]ed|Questioned) $WHAT""", RegexOption.DOT_MATCHES_ALL)
private val givenOther = Regex("""^Reacted (\S{1,16}) to $WHAT""", RegexOption.DOT_MATCHES_ALL)
private val taken = Regex("""^Removed (a heart|a like|a dislike|a laugh|an exclamation mark|an exclamation|a question mark) from $WHAT""", RegexOption.DOT_MATCHES_ALL)
private val takenOther = Regex("""^Removed (?:a |an )?(\S{1,16})(?: reaction)? from $WHAT""", RegexOption.DOT_MATCHES_ALL)

fun findReaction(text: String): Reaction? {
    given.find(text)?.let { return reaction(it, signs[it.groupValues[1].lowercase()], false) }
    givenOther.find(text)?.let { return reaction(it, sign(it.groupValues[1]), false) }
    taken.find(text)?.let { return reaction(it, removed[it.groupValues[1]], true) }
    return takenOther.find(text)?.let { reaction(it, sign(it.groupValues[1]), true) }
}

// A word is not a sign
private fun sign(text: String) = text.takeIf { sign -> sign.none { it.code < 0x80 && it.isLetterOrDigit() } }

private fun reaction(found: MatchResult, sign: String?, isRemoved: Boolean): Reaction? {
    if (sign == null) return null
    val thing = when (found.groupValues[3]) {
        "" -> Thing.TEXT
        "an image", "a photo", "a picture" -> Thing.PICTURE
        "a movie", "a video" -> Thing.VIDEO
        else -> Thing.OTHER
    }
    return Reaction(sign, if (thing == Thing.TEXT) found.groupValues[2] else null, thing, isRemoved)
}
