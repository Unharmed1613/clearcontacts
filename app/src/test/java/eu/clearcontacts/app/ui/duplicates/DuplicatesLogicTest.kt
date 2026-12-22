package eu.clearcontacts.app.ui.duplicates

import android.os.TransactionTooLargeException
import eu.clearcontacts.app.R
import eu.clearcontacts.app.core.AccountRef
import eu.clearcontacts.app.core.DataRow
import eu.clearcontacts.app.core.MergeObstacle
import eu.clearcontacts.app.core.MimeTypes
import eu.clearcontacts.app.core.RawContact
import eu.clearcontacts.app.core.mergePlan
import eu.clearcontacts.app.data.BulkChangeRunningException
import eu.clearcontacts.app.data.NoSafetyCopyException
import eu.clearcontacts.app.data.WriteResult
import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DuplicatesLogicTest {
    private var nextId = 1L

    private fun row(mimeType: String, vararg values: Pair<Int, String>) = DataRow(nextId++, mimeType, mapOf(*values))
    private fun raw(vararg rows: DataRow) = RawContact(nextId++, AccountRef(null, null), null, 1, false, rows.toList())

    private val keep = raw(
        row(MimeTypes.NAME, 1 to "Anna Muster"), row(MimeTypes.PHONE, 1 to "0421 1"), row(MimeTypes.EMAIL, 1 to "a@example.org"),
        row(MimeTypes.WEBSITE, 1 to "example.org"), row(MimeTypes.NOTE, 1 to "Eins\n\n[clearcontacts]\nKunde: 1"),
    )
    private val remove = raw(
        row(MimeTypes.NAME, 1 to "Anna Beispiel"), row(MimeTypes.PHONE, 1 to "0421 2"), row(MimeTypes.NOTE, 1 to "[clearcontacts]\nGröße: 40"),
        row(MimeTypes.GROUP, 1 to "4"), row("vnd.example/x", 1 to "7"),
    )
    private val plan = mergePlan(keep, remove, "49")

    @Test
    fun `the preview marks what comes from the other contact`() {
        val preview = mergePreview(plan, emptyMap())

        assertEquals(listOf("0421 2", "40"), preview.lines.filter { it.isNew }.map { it.value })
        assertEquals("a field keeps its label", "Größe", preview.lines.single { it.value == "40" }.label)
        assertEquals("what was there is not new", listOf("0421 1", "a@example.org", "example.org", "1", "Eins"), preview.lines.filter { !it.isNew }.map { it.value })
    }

    @Test
    fun `the preview counts what has no text to show and names what is lost`() {
        val preview = mergePreview(plan, emptyMap())
        assertEquals(1 to 1, preview.newGroups to preview.newOther)
        assertEquals(listOf(remove.rows.first()), preview.notTaken)

        val other = mergePreview(plan, mapOf(MimeTypes.NAME to remove.rows.first()))
        assertEquals(listOf(keep.rows.first()), other.notTaken)
        assertEquals("Anna Beispiel", other.merged.rows.first().values[1])
    }

    @Test
    fun `a name shows its phonetic parts and a label only if it is the user's own`() {
        assertEquals("Anna Muster\nÄnna", nameText(row(MimeTypes.NAME, 1 to "Anna Muster", 7 to "Änna")))
        assertEquals("Boot", ownLabel(row(MimeTypes.PHONE, 1 to "1", 2 to "0", 3 to "Boot")))
        assertNull(ownLabel(row(MimeTypes.PHONE, 1 to "1", 2 to "2", 3 to "left over")))
    }

    @Test
    fun `each reason for not merging has its own words`() {
        fun failed(cause: Exception) = mergeProblem(WriteResult.Failed(cause))
        assertEquals(R.string.merge_no_copy, failed(NoSafetyCopyException(IOException())))
        assertEquals(R.string.merge_other_running, failed(BulkChangeRunningException()))
        assertEquals(R.string.merge_too_large, failed(TransactionTooLargeException()))
        assertEquals(R.string.save_no_access, failed(SecurityException()))
        assertEquals(R.string.merge_failed, failed(IOException()))
        assertEquals(MergeObstacle.entries.size, MergeObstacle.entries.map(::obstacleText).toSet().size)
    }
}
