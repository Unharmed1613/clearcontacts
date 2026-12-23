package eu.clearcontacts.app.ui.safety

import eu.clearcontacts.app.core.AccountRef
import eu.clearcontacts.app.core.Card
import eu.clearcontacts.app.core.CardMeta
import eu.clearcontacts.app.core.DataRow
import eu.clearcontacts.app.core.Difference
import eu.clearcontacts.app.core.LinkChange
import eu.clearcontacts.app.core.MimeTypes
import eu.clearcontacts.app.core.RawContact
import eu.clearcontacts.app.core.RowChange
import eu.clearcontacts.app.data.AccountInfo
import eu.clearcontacts.app.data.AccountKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RestoreLogicTest {
    private val device = AccountRef(null, null)
    private val cloud = AccountRef("me", "com.example")
    private val phone = row(1, MimeTypes.PHONE, 1 to "0421 1", 2 to "2")

    private fun row(id: Long, kind: String, vararg values: Pair<Int, String>) = DataRow(id, kind, mapOf(*values))
    private fun named(name: String) = row(9, MimeTypes.NAME, 1 to name)

    private fun changed(rows: List<DataRow>, vararg changes: RowChange) =
        Difference.Changed(0, Card(emptyList(), null, false), RawContact(1, device, null, 1, false, rows), changes.toList())

    private fun missing(name: String, account: AccountRef = device) =
        Difference.Missing(0, Card(listOf(named(name)), CardMeta(account, false, null, 1), false), null, LinkChange())

    private fun lines(rows: List<DataRow>, vararg changes: RowChange) =
        changeLines(changed(rows, *changes), { "${it.day}. ${it.month}. ${it.year ?: ""}".trim() }, { if (it.mimeType == MimeTypes.PHONE) "phone_v2" + it.values[2] else it.mimeType.substringAfterLast('/') }, "Standard")

    @Test
    fun `shows old against new, and what goes and comes`() {
        val mail = row(2, MimeTypes.EMAIL, 1 to "a@b.de")

        assertEquals(
            listOf(ChangeLine("email_v2", "a@b.de", null), ChangeLine("phone_v22", "0421 1", "0421 2"), ChangeLine("phone_v22", null, "0421 3")),
            lines(
                listOf(phone, mail),
                RowChange.Delete(2), RowChange.Update(phone.copy(values = phone.values + (1 to "0421 2"))),
                RowChange.Insert(row(0, MimeTypes.PHONE, 1 to "0421 3", 2 to "2")),
            ),
        )
    }

    @Test
    fun `a change is visible even if the value itself stays`() {
        val name = row(3, MimeTypes.NAME, 1 to "Anna Maria", 2 to "Anna", 3 to "Maria")

        assertEquals(
            listOf(
                ChangeLine("phone_v23", "0421 1 (phone_v22)", "0421 1 (phone_v23)"),
                ChangeLine("phone_v22", "0421 1", "0421 1 (Standard)"),
                ChangeLine("name", "Anna, Maria", "Anna Maria"),
            ).map { it.now to it.then },
            lines(
                listOf(phone, name),
                RowChange.Update(phone.copy(values = phone.values + (2 to "3"))),
                RowChange.Update(phone.copy(isSuperPrimary = true)),
                RowChange.Update(name.copy(values = mapOf(1 to "Anna Maria", 2 to "Anna Maria"))),
            ).map { it.now to it.then },
        )
    }

    @Test
    fun `birthdays are written as elsewhere, and a change that this hides is still seen`() {
        fun birthday(text: String) = row(4, MimeTypes.EVENT, 1 to text, 2 to "3")
        fun line(now: String, then: String) = lines(listOf(birthday(now)), RowChange.Update(birthday(then))).single().let { it.now to it.then }

        assertEquals("3. 5. 1985" to "4. 5.", line("1985-05-03", "--05-04"))
        assertEquals("im Mai" to "3. 5. 1985", line("im Mai", "1985-05-03"))
        assertEquals("19850503" to "1985-05-03", line("19850503", "1985-05-03"))
    }

    @Test
    fun `a position that gets its company changes no label`() {
        val job = row(5, MimeTypes.ORGANIZATION, 4 to "Leitung")
        val lines = changeLines(
            changed(listOf(job), RowChange.Update(job.copy(values = mapOf(1 to "Messe", 4 to "Leitung")))),
            { "" }, { if (it.values[1] == null) "Position" else "Firma" }, "Standard",
        )

        assertEquals(listOf(ChangeLine("Firma", "Leitung", "Messe\nLeitung")), lines)
    }

    @Test
    fun `long texts show where they differ`() {
        val start = "a".repeat(500)
        val now = excerpt(start + "neu", start + "alt")

        assertTrue(now, now.startsWith("…") && now.endsWith("neu") && now.length < 100)
        assertEquals("kurz", excerpt("kurz", "kurzer"))
        assertTrue(excerpt(start, null).let { it.endsWith("…") && it.length < 300 })
    }

    @Test
    fun `an excerpt never cuts a character in half`() {
        val text = "😀".repeat(400)

        listOf(excerpt(text, null), excerpt(text + "a", text + "b"), excerpt("x$text", null)).forEach {
            assertEquals(it, String(it.toByteArray(Charsets.UTF_8), Charsets.UTF_8))
        }
    }

    @Test
    fun `sorts by title within missing and changed`() {
        val lists = restoreLists(listOf(missing("zoe"), changed(listOf(named("Ben"))), missing("Änne"), missing("Bert"), changed(listOf(named("anna")))))

        assertEquals(listOf("Änne", "Bert", "zoe"), lists.missing.map { it.title })
        assertEquals(listOf("anna", "Ben"), lists.changed.map { it.title })
    }

    @Test
    fun `selecting all leaves out what could be somebody else or exists elsewhere`() {
        val plain = missing("A")
        val all = listOf(plain, missing("B").copy(index = 1, existsIn = listOf(cloud)), changed(listOf(phone)).copy(index = 2, isRenamed = true), changed(listOf(phone)).copy(index = 3))

        assertEquals(setOf(0, 3), selectedByAll(all, accounts(isLocked = false)))
        assertEquals("another account can be chosen for it", setOf(0, 3), selectedByAll(all, accounts(isLocked = true)))
    }

    @Test
    fun `unticking all leaves what was picked by hand`() {
        val all = setOf(0, 3)

        assertEquals(setOf(0, 2, 3), chooseAll(setOf(2), all, isTicked = true))
        assertEquals(setOf(2), chooseAll(setOf(0, 2, 3), all, isTicked = false))
    }

    @Test
    fun `a missing contact whose account is gone cannot be chosen`() {
        val gone = missing("C", AccountRef("old", "com.old"))

        assertFalse(canBeRestored(gone, accounts(isLocked = false)))
        assertEquals(setOf(1), selectedByAll(listOf(gone, missing("A").copy(index = 1)), accounts(isLocked = false)))
        listOf(missing("A"), missing("B", cloud), changed(listOf(phone))).forEach { assertTrue(canBeRestored(it, accounts(isLocked = true))) }
    }

    private fun accounts(isLocked: Boolean) = listOf(
        AccountInfo(device, AccountKind.DEVICE, "Device", writable = true, acceptsNew = !isLocked),
        AccountInfo(cloud, AccountKind.SYNCED, "me", writable = true, acceptsNew = true),
    )

    @Test
    fun `asks for another account only for missing contacts of the locked device`() {
        assertTrue(needsTarget(listOf(missing("A", cloud), missing("B")), accounts(isLocked = true)))
        assertFalse(needsTarget(listOf(missing("B")), accounts(isLocked = false)))
        assertFalse(needsTarget(listOf(missing("A", cloud), changed(listOf(phone))), accounts(isLocked = true)))
        assertFalse("gone, which no other account helps", needsTarget(listOf(missing("C", AccountRef("old", "com.old"))), accounts(isLocked = true)))
    }
}
