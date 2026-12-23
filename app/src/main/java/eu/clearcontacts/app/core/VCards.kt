package eu.clearcontacts.app.core

import java.io.InputStream
import java.io.OutputStream
import java.util.Locale

/**
 * What a Safety copy knows about a Raw contact beyond its rows; [linkGroup] is the same for all parts of a Link.
 * [photoIncomplete] tells that there was a photo of which the card holds only the thumbnail, or nothing at all.
 * Any file can carry such lines, so this is not to be trusted: use it only for the app's own Safety copies.
 */
data class CardMeta(val account: AccountRef?, val starred: Boolean, val linkGroup: String?, val rawId: Long?, val photoIncomplete: Boolean = false)

/**
 * One vCard as data rows, all with the id 0. [meta] is what the file claims, whoever wrote it; see [CardMeta].
 * [photoDropped] tells that the card holds a photo that is no picture clearcontacts knows; a mere link to one does not count.
 * [hasSkipped] tells that it holds something else that clearcontacts has no place for, such as groups or a link to a photo.
 */
data class Card(val rows: List<DataRow>, val meta: CardMeta?, val photoDropped: Boolean = false, val hasSkipped: Boolean = false)

/**
 * [broken] is the number of cards that were cut off, are far too large, could not be read or hold nothing that
 * clearcontacts can use.
 */
data class ParseResult(val cards: List<Card>, val broken: Int)

/** Contacts as vCard files. Rows that a vCard has no place for, such as groups and those of other apps, are not written. */
object VCards {
    /**
     * Reads versions 2.1, 3.0 and 4.0, also mixed. Bad content never throws, only [input] itself can.
     * Unknown properties are skipped, and so are photos that are only linked to; see [Card.hasSkipped].
     *
     * All cards are in memory at once, with their photos; the other [read] avoids that.
     */
    fun read(input: InputStream): ParseResult {
        val cards = mutableListOf<Card>()
        val broken = read(input) { cards += it }
        return ParseResult(cards, broken)
    }

    /**
     * Like the other [read], but hands each card to [onCard] as soon as it is read and returns the number of
     * broken ones. What [onCard] throws ends the reading and reaches the caller.
     */
    fun read(input: InputStream, onCard: (Card) -> Unit): Int = readCards(input, onCard)

    /**
     * Writes one card of version 3.0 for each of [raws], one after the other, and leaves [out] open, so that
     * several calls can fill one file. Of a photo its blob is written, so it has to be the whole one.
     *
     * [withMeta] is for Safety copies only: it adds lines with the Account, the Favorite, the id and the
     * [linkGroup], and a mark if the whole photo [isPhotoIncomplete] or missing. Without it, a Raw contact that has nothing to write is left out. Returns how many were written.
     */
    fun write(
        raws: List<RawContact>,
        out: OutputStream,
        withMeta: Boolean,
        linkGroup: (RawContact) -> String? = { null },
        isPhotoIncomplete: (RawContact) -> Boolean = { false },
    ): Int = writeCards(raws, out, withMeta, linkGroup, isPhotoIncomplete)
}

/** Names of the lines that only Safety copies have. */
internal object MetaLines {
    const val PREFIX = "X-CLEARCONTACTS-"

    /**
     * In every card, for a later version of the app that writes copies in another way. Copies from before there was this
     * line are of version 1 as well. Whatever changes, copies of version 1 have to stay readable: see safety-copy-1.vcf.
     */
    const val VERSION = "${PREFIX}VERSION"
    const val VERSION_NOW = "1"
    const val ACCOUNT = "${PREFIX}ACCOUNT"
    const val STARRED = "${PREFIX}STARRED"
    const val LINK = "${PREFIX}LINK"
    const val RAW_ID = "${PREFIX}RAWID"

    /** Only there if the photo is not the whole one. */
    const val PHOTO = "${PREFIX}PHOTO"
    const val PHOTO_INCOMPLETE = "INCOMPLETE"
}

/**
 * How a vCard names Android's type [number] (data2) of a row: by the TYPE [words] or, if there are none,
 * by an Apple [label].
 */
internal class RowType(val number: Int, val words: List<String>, val label: String? = null) {
    constructor(number: Int, word: String, label: String? = null) : this(number, listOf(word), label)

    private val plainWords = words.map(::plainWord)

    /** Whether [found], all as [plainWord], name this type. */
    fun isNamedBy(found: Set<String>): Boolean =
        plainWords.isNotEmpty() && found.containsAll(plainWords) || label != null && plainWord(label) in found
}

private val SYNONYMS = mapOf("MOBILE" to "CELL", "IPHONE" to "CELL", "TEXTPHONE" to "TTYTDD", "TELEX" to "TLX", "MMS" to "MSG")

/** [word] in the form in which types are compared. */
internal fun plainWord(word: String): String {
    val plain = word.uppercase(Locale.ROOT).removePrefix("X-").filter { it.isLetterOrDigit() }
    return SYNONYMS[plain] ?: plain
}

private fun labelled(number: Int, label: String) = RowType(number, emptyList(), label)

private val PLACES = listOf(RowType(2, "WORK"), RowType(1, "HOME"), labelled(3, "Other"))

/** The types of each kind of row. The first one that fits counts, so those that say more come first. */
internal val ROW_TYPES: Map<String, List<RowType>> = mapOf(
    MimeTypes.PHONE to listOf(
        RowType(4, listOf("WORK", "FAX")), RowType(5, listOf("HOME", "FAX")), RowType(18, listOf("WORK", "PAGER")), RowType(17, listOf("WORK", "CELL")),
        RowType(13, "FAX"), RowType(6, "PAGER"), RowType(2, "CELL"), RowType(12, "MAIN"), RowType(9, "CAR"),
        RowType(8, "X-CALLBACK"), RowType(10, "X-COMPANY-MAIN"), RowType(14, "X-RADIO"), RowType(16, "X-TTY-TDD"), RowType(19, "X-ASSISTANT"),
        RowType(3, "WORK"), RowType(1, "HOME"), RowType(11, "ISDN"), RowType(15, "TLX"), RowType(20, "MSG"), RowType(7, "VOICE", "Other"),
    ),
    MimeTypes.EMAIL to PLACES + RowType(4, "CELL"),
    MimeTypes.ADDRESS to PLACES,
    MimeTypes.MESSENGER to PLACES,
    MimeTypes.SIP to PLACES,
    MimeTypes.ORGANIZATION to listOf(RowType(1, "WORK"), labelled(2, "Other")),
    MimeTypes.WEBSITE to listOf(
        labelled(1, "HomePage"), RowType(2, "X-BLOG"), RowType(3, "X-PROFILE"), RowType(4, "HOME"), RowType(5, "WORK"), RowType(6, "X-FTP"),
        labelled(7, "Other"),
    ),
    MimeTypes.NICKNAME to listOf(
        RowType(1, "X-DEFAULT"), labelled(2, "Other"), RowType(3, "X-MAIDEN-NAME"), RowType(4, "X-SHORT-NAME"), RowType(5, "X-INITIALS"),
    ),
    MimeTypes.RELATION to listOf(
        labelled(1, "Assistant"), labelled(2, "Brother"), labelled(3, "Child"), RowType(4, "X-DOMESTIC-PARTNER"), labelled(5, "Father"),
        labelled(6, "Friend"), labelled(7, "Manager"), labelled(8, "Mother"), labelled(9, "Parent"), labelled(10, "Partner"),
        RowType(11, "X-REFERRED-BY"), RowType(12, "X-RELATIVE"), labelled(13, "Sister"), labelled(14, "Spouse"),
    ),
    // Birthdays have a property of their own.
    MimeTypes.EVENT to listOf(labelled(1, "Anniversary"), labelled(2, "Other")),
)

/**
 * A messenger that Android knows by a [number] (data5): what Apple calls it, the [scheme] of its addresses
 * and the [lines] that hold them in files of other apps.
 */
internal class Messenger(val number: Int, val service: String, val scheme: String, vararg val lines: String)

/** The number of a messenger that is only known by a name (data6). */
internal const val CUSTOM_MESSENGER = "-1"

/** Apple's scheme for messengers without one of their own. */
internal const val NO_SCHEME = "x-apple"

/** Jabber stands before Google Talk, which shares its scheme. */
internal val MESSENGERS = listOf(
    Messenger(0, "AIM", "aim", "X-AIM"),
    Messenger(1, "MSN", "msnim", "X-MSN"),
    Messenger(2, "Yahoo", "ymsgr", "X-YAHOO"),
    Messenger(3, "Skype", "skype", "X-SKYPE-USERNAME", "X-SKYPE"),
    Messenger(4, "QQ", NO_SCHEME, "X-QQ"),
    Messenger(6, "ICQ", "icq", "X-ICQ"),
    Messenger(7, "Jabber", "xmpp", "X-JABBER"),
    Messenger(5, "GoogleTalk", "xmpp", "X-GOOGLE-TALK", "X-GTALK"),
    Messenger(8, "NetMeeting", NO_SCHEME, "X-NETMEETING"),
)

/**
 * The date in [text] as other apps understand it: with hyphens, and without a year if that is not known or is
 * [placeholderYear]. A text that is no date stays as it is.
 */
internal fun eventDate(text: String, placeholderYear: String? = null): String {
    val date = parseWritten(text) ?: return text
    return when {
        date.year == null || date.year == placeholderYear?.trim()?.toIntOrNull() -> date.copy(year = null).stored()
        // May have a time as well.
        text.trim()[4] == '-' -> text
        else -> date.stored()
    }
}

/** Whether [fullName] is only what stands in for a missing name in the line FN, which every card needs. */
internal fun isStandIn(fullName: String, rows: List<DataRow>): Boolean {
    // A card has its own line breaks.
    fun plain(text: String) = text.replace("\r\n", "\n").replace('\r', '\n')
    return fullName.isBlank() || standIns(rows).any { plain(it) == plain(fullName) }
}

/** What can stand in for a missing name, the best first. */
internal fun standIns(rows: List<DataRow>): List<String> =
    listOf(MimeTypes.ORGANIZATION, MimeTypes.NICKNAME, MimeTypes.EMAIL, MimeTypes.PHONE)
        .flatMap { kind -> rows.filter { it.mimeType == kind }.mapNotNull { it.values[1] } }
        .filter { it.isNotBlank() }