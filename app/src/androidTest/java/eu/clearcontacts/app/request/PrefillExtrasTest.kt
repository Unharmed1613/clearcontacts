package eu.clearcontacts.app.request

import android.content.ContentValues
import android.os.BadParcelableException
import android.os.Bundle
import android.os.Parcel
import android.os.Parcelable
import android.provider.ContactsContract.CommonDataKinds.Event
import android.provider.ContactsContract.CommonDataKinds.Phone
import android.provider.ContactsContract.CommonDataKinds.Website
import android.provider.ContactsContract.Data
import android.provider.ContactsContract.Intents.Insert
import android.text.SpannableString
import androidx.test.ext.junit.runners.AndroidJUnit4
import eu.clearcontacts.app.core.DataRow
import eu.clearcontacts.app.core.MimeTypes
import eu.clearcontacts.app.core.Prefill
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Reads what other apps may send. Touches no contacts. */
@RunWith(AndroidJUnit4::class)
class PrefillExtrasTest {
    /** Can be written, but whoever reads it fails, as with a class that only the other app has. */
    class Unreadable : Parcelable {
        override fun describeContents() = 0
        override fun writeToParcel(dest: Parcel, flags: Int) = dest.writeInt(1)

        companion object {
            @JvmField
            val CREATOR = object : Parcelable.Creator<Unreadable> {
                override fun createFromParcel(source: Parcel): Unreadable = throw BadParcelableException("test")
                override fun newArray(size: Int) = arrayOfNulls<Unreadable>(size)
            }
        }
    }

    private fun prefill(fill: Bundle.() -> Unit) = prefillOf(Bundle().apply(fill))
    private fun phone(number: String, type: String, label: String? = null) =
        DataRow(0, MimeTypes.PHONE, listOfNotNull(1 to number, 2 to type, label?.let { 3 to it }).toMap())

    @Test
    fun allThreeNumbersComeWithTheirTypes() {
        val prefill = prefill {
            putString(Insert.PHONE, "0421 1")
            putInt(Insert.PHONE_TYPE, Phone.TYPE_WORK)
            putString(Insert.SECONDARY_PHONE, "0421 2")
            putInt(Insert.SECONDARY_PHONE_TYPE, Phone.TYPE_HOME)
            putString(Insert.TERTIARY_PHONE, "0421 3")
        }

        assertEquals(Prefill(listOf(phone("0421 1", "3"), phone("0421 2", "1"), phone("0421 3", "2"))), prefill)
    }

    @Test
    fun aTypeInWordsIsAnOwnLabel() {
        val prefill = prefill {
            putString(Insert.PHONE, "0421 1")
            putString(Insert.PHONE_TYPE, "Ferienhaus")
        }

        assertEquals(Prefill(listOf(phone("0421 1", "0", "Ferienhaus"))), prefill)
    }

    @Test
    fun formattedTextIsTaken() {
        val prefill = prefill {
            putCharSequence(Insert.NAME, SpannableString("Anna Muster"))
            putCharSequence(Insert.PHONE, SpannableString(" 0421 1 "))
        }

        assertEquals(Prefill(listOf(DataRow(0, MimeTypes.NAME, mapOf(1 to "Anna Muster")), phone("0421 1", "2"))), prefill)
    }

    @Test
    fun companyAndPositionAreOneRow() {
        val prefill = prefill {
            putString(Insert.COMPANY, "Probe GmbH")
            putString(Insert.JOB_TITLE, "Leiterin")
        }

        assertEquals(Prefill(listOf(DataRow(0, MimeTypes.ORGANIZATION, mapOf(1 to "Probe GmbH", 4 to "Leiterin")))), prefill)
    }

    @Test
    fun dataRowsAreTaken() {
        fun values(mimeType: String, value: String, type: Int) = ContentValues().apply {
            put(Data.MIMETYPE, mimeType)
            put(Data.DATA1, value)
            put(Data.DATA2, type)
        }
        val prefill = prefill {
            putParcelableArrayList(
                Insert.DATA,
                arrayListOf(
                    values(Phone.CONTENT_ITEM_TYPE, "0421 1", Phone.TYPE_WORK),
                    values(Website.CONTENT_ITEM_TYPE, "example.org", Website.TYPE_OTHER),
                    values(Event.CONTENT_ITEM_TYPE, "1985-05-03", Event.TYPE_BIRTHDAY),
                ),
            )
        }

        assertEquals(
            Prefill(
                listOf(
                    phone("0421 1", "3"),
                    DataRow(0, MimeTypes.WEBSITE, mapOf(1 to "example.org", 2 to "7")),
                    DataRow(0, MimeTypes.EVENT, mapOf(1 to "1985-05-03", 2 to "3")),
                ),
            ),
            prefill,
        )
    }

    @Test
    fun whatIsNoTextIsLeftOutAndTold() {
        val prefill = prefill {
            putIntArray(Insert.PHONE, intArrayOf(1))
            putString(Insert.EMAIL, "a@example.org")
            putString(Insert.DATA, "no list")
        }

        assertEquals(Prefill(listOf(DataRow(0, MimeTypes.EMAIL, mapOf(1 to "a@example.org", 2 to "1"))), isIncomplete = true), prefill)
    }

    @Test
    fun whatTheFormHasNoPlaceForIsTold() {
        assertEquals(Prefill(emptyList(), isIncomplete = true), prefill { putString(Insert.IM_HANDLE, "anna") })
    }

    @Test
    fun anUnreadableObjectDoesNotCrash() {
        val parcel = Parcel.obtain()
        val sent = try {
            parcel.writeBundle(Bundle().apply { putParcelable(Insert.NAME, Unreadable()) })
            parcel.setDataPosition(0)
            parcel.readBundle(Unreadable::class.java.classLoader)!!
        } finally {
            parcel.recycle()
        }

        assertTrue(prefillOf(sent).isIncomplete)
    }

    @Test
    fun nothingGivesNothing() {
        assertEquals(Prefill(emptyList()), prefillOf(null))
        assertEquals(Prefill(emptyList()), prefillOf(Bundle()))
        assertEquals(Prefill(emptyList()), prefill { putString(Insert.PHONE, " ") })
    }
}
