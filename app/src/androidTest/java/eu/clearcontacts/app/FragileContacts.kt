package eu.clearcontacts.app

import android.content.ContentProvider
import android.content.ContentResolver
import android.content.ContentValues
import android.content.Context
import android.content.ContextWrapper
import android.database.Cursor
import android.database.CursorWrapper
import android.database.sqlite.SQLiteException
import android.net.Uri
import android.os.Build
import androidx.test.platform.app.InstrumentationRegistry
import eu.clearcontacts.app.core.Contact
import eu.clearcontacts.app.data.ContactRead
import eu.clearcontacts.app.data.ContactReader
import kotlinx.coroutines.CoroutineScope
import org.junit.Assume.assumeTrue

/** The Contact that was found, or null. */
val ContactRead.contact: Contact? get() = (this as? ContactRead.Found)?.contact

/** Hands reads on to Android's contacts, or fails as [failure] says. */
class FragileContacts : ContentProvider() {
    enum class Failure {
        NONE,

        /** As a broken database. */
        THROWS,

        /** As if the contacts provider died in the middle: the cursor just ends early. */
        CUT_OFF,

        /** The same, but only for the second query of a read, which is for the names. */
        NAMES_CUT_OFF,
    }

    @Volatile
    var failure = Failure.NONE
    private val target = InstrumentationRegistry.getInstrumentation().targetContext

    /** A reader that sees the contacts through this. */
    fun reader(scope: CoroutineScope): ContactReader {
        assumeTrue("Needs ContentResolver.wrap", Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q)
        val fragile = object : ContextWrapper(target) {
            override fun getApplicationContext(): Context = this
            override fun getContentResolver(): ContentResolver = ContentResolver.wrap(this@FragileContacts)
        }
        return ContactReader(fragile, scope)
    }

    override fun onCreate() = true

    override fun query(uri: Uri, projection: Array<String>?, selection: String?, args: Array<String>?, order: String?): Cursor? {
        if (failure == Failure.THROWS) throw SQLiteException("broken")
        val cursor = target.contentResolver.query(uri, projection, selection, args, order) ?: return null
        val cutOff = failure == Failure.CUT_OFF || failure == Failure.NAMES_CUT_OFF && uri.pathSegments.firstOrNull() == "contacts"
        return if (cutOff) CutOff(cursor) else cursor
    }

    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, args: Array<String>?) = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<String>?) = 0

    private class CutOff(cursor: Cursor) : CursorWrapper(cursor) {
        // What Android's cursor does if it cannot get any more rows.
        override fun moveToNext(): Boolean {
            super.moveToPosition(-1)
            return false
        }
    }
}
