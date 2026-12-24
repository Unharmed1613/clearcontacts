package eu.clearcontacts.app.ui.duplicates

import android.os.TransactionTooLargeException
import eu.clearcontacts.app.R
import eu.clearcontacts.app.core.AccountRef
import eu.clearcontacts.app.core.Contact
import eu.clearcontacts.app.core.DataRow
import eu.clearcontacts.app.core.MergeObstacle
import eu.clearcontacts.app.core.MimeTypes
import eu.clearcontacts.app.core.RawContact
import eu.clearcontacts.app.core.mergePlan
import eu.clearcontacts.app.data.BulkChangeRunningException
import eu.clearcontacts.app.data.NoSafetyCopyException
import eu.clearcontacts.app.data.NoTrashException
import eu.clearcontacts.app.data.PairRead
import eu.clearcontacts.app.data.UnreadablePairException
import eu.clearcontacts.app.data.WriteResult
import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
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
    fun `details of a company are shown as what they are`() {
        val company = row(MimeTypes.ORGANIZATION, 1 to "Firma", 4 to "Chefin")
        val more = row(MimeTypes.ORGANIZATION, 1 to "Firma", 6 to "Leitet alles", 9 to "Raum 7")
        val office = row(MimeTypes.ORGANIZATION, 7 to "FRM", 8 to "Fürma")
        val filled = mergePreview(mergePlan(raw(company, row(MimeTypes.PHONE, 1 to "1"), row(MimeTypes.PHONE, 1 to "2")), raw(more, office), "49"), emptyMap())

        fun texts(isNew: Boolean) = filled.lines.filter { it.isNew == isNew && it.row.mimeType == MimeTypes.ORGANIZATION }.map { it.labelText to it.value }
        assertEquals(listOf(null to "Firma\nChefin"), texts(isNew = false))
        assertEquals(
            listOf(R.string.company_task to "Leitet alles", R.string.company_office to "Raum 7", R.string.company_symbol to "FRM", R.string.company_phonetic to "Fürma"),
            texts(isNew = true),
        )
        assertEquals("not an entry of another app", 0, filled.newOther)
    }

    @Test
    fun `what a lost row holds beside its text is shown`() {
        assertEquals(listOf("x"), otherTexts(row(MimeTypes.PHONE, 1 to "0421 1", 2 to "2", 4 to "+494211", 9 to "x")))
        assertEquals(listOf("Dr."), otherTexts(row(MimeTypes.NAME, 1 to "Anna Muster", 2 to "Anna", 3 to "Muster", 4 to "Dr.", 10 to "1")))
        assertEquals(emptyList<String>(), otherTexts(row(MimeTypes.ORGANIZATION, 1 to "Firma", 4 to "Chefin")))
    }

    @Test
    fun `a name shows its phonetic parts and a label only if it is the user's own`() {
        assertEquals("Anna Muster\nÄnna", nameText(row(MimeTypes.NAME, 1 to "Anna Muster", 7 to "Änna")))
        assertEquals("Boot", ownLabel(row(MimeTypes.PHONE, 1 to "1", 2 to "0", 3 to "Boot")))
        assertNull(ownLabel(row(MimeTypes.PHONE, 1 to "1", 2 to "2", 3 to "left over")))
    }

    @Test
    fun `says that the trash was the problem`() {
        assertEquals(R.string.merge_no_trash, mergeProblem(WriteResult.Failed(NoTrashException(IOException()))))
    }

    @Test
    fun `each reason for not merging has its own words`() {
        fun failed(cause: Exception) = mergeProblem(WriteResult.Failed(cause))
        assertEquals(R.string.merge_no_copy, failed(NoSafetyCopyException(IOException())))
        assertEquals(R.string.merge_other_running, failed(BulkChangeRunningException()))
        assertEquals(R.string.pair_unreadable, failed(UnreadablePairException()))
        assertEquals(R.string.merge_too_large, failed(TransactionTooLargeException()))
        assertEquals(R.string.save_no_access, failed(SecurityException()))
        assertEquals(R.string.merge_failed, failed(IOException()))
        assertEquals(MergeObstacle.entries.size, MergeObstacle.entries.map(::obstacleText).toSet().size)
    }

    @Test
    fun `what linking costs is only said if both have a default of the same kind`() {
        fun contact(vararg defaults: String) = raw(*defaults.map { row(it, 1 to "x").copy(isSuperPrimary = true) }.toTypedArray(), row(MimeTypes.PHONE, 1 to "0421 9"))
            .let { Contact(it.id, null, null, null, listOf(raw(), it)) }
        fun hint(a: Contact, b: Contact) = linkHint(PairRead.Found(a, b, null, null, emptyList()))

        val usual = listOf(R.string.pair_link_hint)
        assertEquals(usual, hint(contact(), contact()))
        assertEquals(usual, hint(contact(MimeTypes.PHONE), contact()))
        assertEquals(usual, hint(contact(MimeTypes.PHONE), contact(MimeTypes.EMAIL)))
        assertEquals(listOf(R.string.pair_link_hint_short, R.string.pair_link_default_number), hint(contact(MimeTypes.PHONE), contact(MimeTypes.PHONE, MimeTypes.EMAIL)))
        assertEquals(
            listOf(R.string.pair_link_hint_short, R.string.pair_link_default_number, R.string.pair_link_default_email),
            hint(contact(MimeTypes.PHONE, MimeTypes.EMAIL), contact(MimeTypes.PHONE, MimeTypes.EMAIL)),
        )
    }

    @Test
    fun `that all accounts are hidden is known`() {
        val contacts = listOf(Contact(1, "Anna", null, null, listOf(keep)), Contact(2, "Anna", null, null, listOf(remove)))
        val device = setOf(keep.account.key)

        assertTrue(foundIn(contacts, device, "49").allHidden)
        assertFalse(foundIn(contacts, emptySet(), "49").allHidden)
        assertFalse("there are none", foundIn(emptyList(), device, "49").allHidden)
    }
}
