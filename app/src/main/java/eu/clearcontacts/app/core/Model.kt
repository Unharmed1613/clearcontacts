package eu.clearcontacts.app.core

import kotlinx.serialization.json.Json

/** MIME types of ContactsContract.Data rows and the values that tell event rows apart. */
internal object MimeTypes {
    private const val PREFIX = "vnd.android.cursor.item/"
    const val NAME = "${PREFIX}name"
    const val PHONE = "${PREFIX}phone_v2"
    const val EMAIL = "${PREFIX}email_v2"
    const val ADDRESS = "${PREFIX}postal-address_v2"
    const val ORGANIZATION = "${PREFIX}organization"
    const val WEBSITE = "${PREFIX}website"
    const val NOTE = "${PREFIX}note"
    const val EVENT = "${PREFIX}contact_event"
    const val NICKNAME = "${PREFIX}nickname"
    const val RELATION = "${PREFIX}relation"
    const val MESSENGER = "${PREFIX}im"
    const val SIP = "${PREFIX}sip_address"
    const val PHOTO = "${PREFIX}photo"

    /** Column 1 is the id of the group, which belongs to one Account. */
    const val GROUP = "${PREFIX}group_membership"

    /** Value of data2 that marks an event row as a birthday. */
    const val EVENT_TYPE_BIRTHDAY = "3"
}

/** The Account a Raw contact belongs to; name and type are null for the Device account on most phones. */
data class AccountRef(val name: String?, val type: String?, val dataSet: String? = null) {
    /** This Account as text for the settings. JSON keeps a missing value apart from any name. */
    val key: String get() = Json.encodeToString(listOf(name, type, dataSet))
}

/** One row of ContactsContract.Data; values holds data1..data14 that are not null. */
data class DataRow(
    val id: Long,
    val mimeType: String,
    val values: Map<Int, String>,
    val isPrimary: Boolean = false,
    val blob: ByteArray? = null,
    /** Whether it is the default one of its kind in the whole Contact, not only in its Raw contact. */
    val isSuperPrimary: Boolean = false,
    /** Whether the row holds more than this: another app keeps something in it that is no text. It cannot be written anew. */
    val isPartial: Boolean = false,
    /** Whether only a sync may change the row. No app can write that, so it is missing in every copy; only read for merging and moving. */
    val isReadOnly: Boolean = false,
    /** The SIM card that is always used to call this number; null if Android asks or takes the usual one. */
    val preferredSim: PreferredSim? = null,
) {
    // Written out because a data class compares arrays by reference.
    override fun equals(other: Any?): Boolean = this === other ||
        other is DataRow && id == other.id && mimeType == other.mimeType && values == other.values &&
        isPrimary == other.isPrimary && isSuperPrimary == other.isSuperPrimary && isPartial == other.isPartial &&
        isReadOnly == other.isReadOnly && preferredSim == other.preferredSim && blob.contentEquals(other.blob)

    override fun hashCode(): Int {
        var result = id.hashCode()
        result = 31 * result + mimeType.hashCode()
        result = 31 * result + values.hashCode()
        result = 31 * result + isPrimary.hashCode()
        result = 31 * result + isSuperPrimary.hashCode()
        result = 31 * result + isPartial.hashCode()
        result = 31 * result + isReadOnly.hashCode()
        result = 31 * result + preferredSim.hashCode()
        return 31 * result + blob.contentHashCode()
    }
}

/** What Android knows a SIM card by: the [component] that calls with it, and the [id] that has there. */
data class PreferredSim(val component: String?, val id: String?)

data class RawContact(
    val id: Long,
    val account: AccountRef,
    val sourceId: String?,
    val version: Int,
    val starred: Boolean,
    val rows: List<DataRow>,
    /** What other apps can set for calls from this Contact. Only read for merging. */
    val calls: CallOptions = CallOptions(),
    /** False if Android has not told which rows are locked; see [DataRow.isReadOnly]. */
    val knowsLocks: Boolean = true,
)

/** The own [ringtone] of a Contact, if it has one, and whether its calls go [toVoicemail] at once. */
data class CallOptions(val ringtone: String? = null, val toVoicemail: Boolean = false)

data class Contact(
    val id: Long,
    val lookupKey: String,
    val displayName: String?,
    val displayNameAlt: String?,
    val photoUri: String?,
    val raws: List<RawContact>,
    /** The Raw contact that Android takes the name from; 0 if it was not asked for. */
    val nameRawId: Long = 0,
) {
    /** The one of [raws] whose name the user sees, as far as that is known. */
    val namedAfter: RawContact
        get() = raws.firstOrNull { it.id == nameRawId }
            ?: raws.firstOrNull { raw -> raw.rows.any { it.mimeType == MimeTypes.NAME && it.values[1] == displayName } }
            ?: raws.first()

    val phones: List<DataRow> get() = rows(MimeTypes.PHONE)
    val emails: List<DataRow> get() = rows(MimeTypes.EMAIL)
    val addresses: List<DataRow> get() = rows(MimeTypes.ADDRESS)
    val organizations: List<DataRow> get() = rows(MimeTypes.ORGANIZATION)
    val websites: List<DataRow> get() = rows(MimeTypes.WEBSITE)
    val notes: List<DataRow> get() = rows(MimeTypes.NOTE)
    val birthday: DataRow? get() = rows(MimeTypes.EVENT).firstOrNull { it.values[2] == MimeTypes.EVENT_TYPE_BIRTHDAY }
    val isStarred: Boolean get() = raws.any { it.starred }

    private fun rows(mimeType: String): List<DataRow> = raws.flatMap { raw -> raw.rows.filter { it.mimeType == mimeType } }
}

/** One change to the rows of a [RawContact]. */
sealed interface RowChange {
    /** Adds [row]; its id is ignored. */
    data class Insert(val row: DataRow) : RowChange

    /** Brings the row with this id to the state of [row]. */
    data class Update(val row: DataRow) : RowChange
    data class Delete(val rowId: Long) : RowChange
}
