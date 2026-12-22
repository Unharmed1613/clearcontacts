package eu.clearcontacts.app.core

import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class MergeTest {
    private val google = AccountRef("someone@example.org", "com.google")
    private var nextId = 1L

    private fun row(mimeType: String, vararg values: Pair<Int, String>, primary: Boolean = false, default: Boolean = false, blob: ByteArray? = null) =
        DataRow(nextId++, mimeType, mapOf(*values), isPrimary = primary || default, blob = blob, isSuperPrimary = default)

    private fun name(name: String) = row(MimeTypes.NAME, 1 to name)
    private fun phone(number: String, type: String = "2", label: String? = null, primary: Boolean = false, default: Boolean = false) =
        row(MimeTypes.PHONE, *listOfNotNull(1 to number, 2 to type, label?.let { 3 to it }).toTypedArray(), primary = primary, default = default)
    private fun email(address: String) = row(MimeTypes.EMAIL, 1 to address, 2 to "1")
    private fun note(text: String) = row(MimeTypes.NOTE, 1 to text)
    private fun birthday(date: String) = row(MimeTypes.EVENT, 1 to date, 2 to MimeTypes.EVENT_TYPE_BIRTHDAY)
    private fun photo(seed: Int) = row(MimeTypes.PHOTO, 14 to "$seed", blob = ByteArray(20) { (it * seed).toByte() })
    private fun raw(vararg rows: DataRow, account: AccountRef = google, starred: Boolean = false, calls: CallOptions = CallOptions()) =
        RawContact(nextId++, account, "source", 3, starred, rows.toList(), calls)

    /** One that has more than any other in these tests. */
    private fun full(vararg rows: DataRow, calls: CallOptions = CallOptions()) = raw(*rows, *Array(9) { row("vnd.example/filler", 1 to "filler $it") }, calls = calls)

    private fun plan(a: RawContact, b: RawContact) = mergePlan(a, b, "49")
    private fun MergePlan.texts(mimeType: String, chosen: Map<String, DataRow> = emptyMap()) = merged(chosen).rows.filter { it.mimeType == mimeType }.map { it.values[1] }

    @Test
    fun `the fuller contact stays`() {
        val less = raw(name("Anna"), phone("0421 1"))
        val more = raw(name("Anna"), phone("0421 1"), email("a@example.org"))

        listOf(plan(less, more), plan(more, less)).forEach {
            assertEquals(more.id to less.id, it.keep.id to it.remove.id)
            assertEquals(emptyList<RowChange>(), it.changes)
        }
        // Custom fields count each, groups do not.
        val fields = raw(name("Anna"), note("[clearcontacts]\nA: 1\nB: 2\nC: 3"))
        val groups = raw(name("Anna"), *Array(8) { row(MimeTypes.GROUP, 1 to "$it") })
        assertEquals(fields.id, plan(groups, fields).keep.id)
    }

    @Test
    fun `equal values appear once`() {
        val keep = full(
            name("Anna"), phone("0151 1234567"), email("Anna@example.org"), row(MimeTypes.WEBSITE, 1 to "https://Example.org/"),
            row(MimeTypes.ADDRESS, 1 to "Weg 1\n28195 Bremen", 4 to "Weg 1", 7 to "Bremen", 9 to "28195"),
        )
        val remove = raw(
            name("Anna"), phone("+49 151 1234567"), email("anna@example.org "), row(MimeTypes.WEBSITE, 1 to "example.org"),
            row(MimeTypes.ADDRESS, 1 to "weg 1,  28195 Bremen"),
        )

        val plan = plan(keep, remove)

        assertEquals(emptyList<RowChange>(), plan.changes)
        assertEquals(emptyList<DataRow>(), plan.notTaken(emptyMap()))
        assertEquals(keep, plan.merged(emptyMap()))
    }

    @Test
    fun `values that differ a little are not equal`() {
        val keep = full(phone("0421 1234"), row(MimeTypes.WEBSITE, 1 to "example.org/a"), row(MimeTypes.ADDRESS, 1 to "Weg 12"))
        val remove = raw(phone("0421 1234,5"), row(MimeTypes.WEBSITE, 1 to "example.org/A"), row(MimeTypes.ADDRESS, 1 to "Weg 1 2"))

        assertEquals(3, plan(keep, remove).changes.size)
    }

    @Test
    fun `missing values are added`() {
        val plan = plan(full(name("Anna"), phone("0421 1")), raw(name("Anna"), phone("0421 2"), phone("+49 421 2"), row(MimeTypes.NICKNAME, 1 to "Anni")))

        assertEquals(listOf("0421 1", "0421 2"), plan.texts(MimeTypes.PHONE))
        assertEquals(listOf("Anni"), plan.texts(MimeTypes.NICKNAME))
        assertTrue(plan.changes.all { it is RowChange.Insert && it.row.id == 0L })
    }

    @Test
    fun `of two labels that of the fuller contact stays`() {
        val plan = plan(full(phone("0421 1", type = "3")), raw(phone("+49421 1", type = "2")))
        assertEquals(emptyList<RowChange>(), plan.changes)
        assertEquals(emptyList<DataRow>(), plan.notTaken(emptyMap()))

        // A word that the user has written does not vanish silently.
        val own = phone("0421 1", type = "0", label = "Boot")
        assertEquals(listOf(own), plan(full(phone("0421 1")), raw(own)).notTaken(emptyMap()))
        assertEquals(emptyList<DataRow>(), plan(full(own.copy(id = 900)), raw(own)).notTaken(emptyMap()))
    }

    @Test
    fun `a default mark survives and there is only one`() {
        fun defaults(plan: MergePlan) = plan.merged(emptyMap()).rows.filter { it.isSuperPrimary }.map { it.values[1] }
        fun primaries(plan: MergePlan) = plan.merged(emptyMap()).rows.filter { it.isPrimary }.map { it.values[1] }

        assertEquals("of an equal number", listOf("0421 1"), defaults(plan(full(phone("0421 1"), phone("0421 3")), raw(phone("+49 421 1", default = true)))))
        assertEquals("of a new number", listOf("0421 2"), defaults(plan(full(phone("0421 1")), raw(phone("0421 2", default = true)))))
        val both = plan(full(phone("0421 1", default = true)), raw(phone("0421 2", default = true)))
        assertEquals(listOf("0421 1"), defaults(both))
        assertEquals(listOf("0421 1"), primaries(both))
        val weaker = plan(full(phone("0421 1", primary = true)), raw(phone("0421 2", default = true)))
        assertEquals("only one is primary", listOf("0421 2"), primaries(weaker))
        assertEquals(listOf("0421 1"), primaries(plan(full(phone("0421 1", primary = true)), raw(phone("0421 2", primary = true)))))
    }

    // --- Choices ---

    @Test
    fun `different names, birthdays and photos become choices`() {
        val keep = full(name("Anna Muster"), birthday("1985-05-03"), photo(3))
        val remove = raw(name("Anna Beispiel"), birthday("--05-03"), photo(5))

        val plan = plan(keep, remove)

        assertEquals(listOf(MimeTypes.NAME, MimeTypes.EVENT, MimeTypes.PHOTO), plan.choices.map { it.mimeType })
        assertEquals(keep.rows.take(3), plan.choices.map { it.a })
        assertEquals(remove.rows, plan.choices.map { it.b })
        // Without choosing the fuller contact's values stay, and the others are named.
        assertEquals(keep, plan.merged(emptyMap()))
        assertEquals(remove.rows, plan.notTaken(emptyMap()))
    }

    @Test
    fun `what is chosen takes the place of the other`() {
        val keep = full(name("Anna Muster"), birthday("1985-05-03"), photo(3))
        val remove = raw(name("Anna Beispiel"), birthday("--05-03"), photo(5))
        val plan = plan(keep, remove)
        val chosen = plan.choices.associate { it.mimeType to it.b }

        val merged = plan.merged(chosen)

        assertEquals("the rows stay", keep.rows.map { it.id }, merged.rows.map { it.id })
        assertEquals(listOf("Anna Beispiel"), plan.texts(MimeTypes.NAME, chosen))
        assertEquals("--05-03", merged.rows.single { it.mimeType == MimeTypes.EVENT }.values[1])
        assertEquals(remove.shownPhoto!!.blob!!.toList(), merged.shownPhoto!!.blob!!.toList())
        assertEquals(keep.rows.take(3), plan.notTaken(chosen))
    }

    @Test
    fun `only a row of the choice can be chosen`() {
        val plan = plan(full(name("Anna")), raw(name("Ben")))
        assertThrows(IllegalArgumentException::class.java) { plan.changesWith(mapOf(MimeTypes.NAME to name("Carl"))) }
        assertThrows(IllegalArgumentException::class.java) { plan.changesWith(mapOf(MimeTypes.PHOTO to photo(1))) }
    }

    @Test
    fun `what only the removed contact has is taken without a question`() {
        val plan = plan(full(phone("0421 1")), raw(name("Anna"), birthday("1985-05-03"), photo(5)))

        assertEquals(emptyList<Choice>(), plan.choices)
        assertEquals(listOf("Anna"), plan.texts(MimeTypes.NAME))
        assertEquals("1985-05-03", plan.texts(MimeTypes.EVENT).single())
        assertTrue(plan.merged(emptyMap()).shownPhoto!!.blob != null)
        // An empty row is filled instead of having a second one.
        val empty = plan(full(row(MimeTypes.NAME)), raw(name("Anna")))
        assertTrue(empty.changes.single() is RowChange.Update)
    }

    @Test
    fun `what does not really differ is no choice`() {
        val photo = photo(3)
        val keep = full(name("Anna  Muster"), birthday("1985-05-03"), photo)
        val remove = raw(
            row(MimeTypes.NAME, 1 to "Anna Muster", 2 to "Anna", 3 to "Muster", 7 to "Änna"),
            birthday("19850503"), photo.copy(id = 900, values = mapOf(14 to "77")),
        )

        val plan = plan(keep, remove)

        assertEquals(emptyList<Choice>(), plan.choices)
        val name = plan.merged(emptyMap()).rows.first().values
        assertEquals("what is missing is added", listOf("Anna  Muster", "Anna", "Muster", "Änna"), listOf(1, 2, 3, 7).map { name[it] })
        assertEquals(1, plan.changes.size)
    }

    @Test
    fun `a second name of the removed contact is named`() {
        val second = name("Mama")
        assertEquals(listOf(second), plan(full(name("Anna")), raw(name("Anna"), second)).notTaken(emptyMap()))
        assertEquals(emptyList<DataRow>(), plan(full(name("Anna"), name("Mama")), raw(name("Anna"), second)).notTaken(emptyMap()))
    }

    // --- Notes ---

    private fun joined(keep: String, vararg remove: String) = plan(full(note(keep)), raw(*remove.map(::note).toTypedArray())).texts(MimeTypes.NOTE).single()!!

    @Test
    fun `notes are joined and custom fields form one block`() {
        assertEquals(
            "Eins\n\nZwei\n\n[clearcontacts]\nKunde: 1\nGröße: 40",
            joined("Eins\n\n[clearcontacts]\nKunde: 1", "Zwei\n\n[clearcontacts]\nKunde: 1\nGröße: 40"),
        )
        assertEquals("Eins\n\n[clearcontacts]\nKunde: 1", joined("Eins", "[clearcontacts]\nKunde: 1"))
    }

    @Test
    fun `equal notes appear once and stay as they are`() {
        // Written anew, this one would look different.
        val odd = "Eins \r\n\r\n\r\n[clearcontacts]\r\nKunde:1\r\n"
        assertEquals(emptyList<RowChange>(), plan(full(note(odd)), raw(note("Eins\n\n[clearcontacts]\nKunde: 1"))).changes)
        assertEquals("Eins\n\nZwei", joined("Eins", "Zwei", "Eins", "Zwei\n"))
        assertEquals("the only one is taken as it is", listOf(odd), plan(full(), raw(note(odd))).texts(MimeTypes.NOTE))
    }

    @Test
    fun `the same custom field with different values stays twice`() {
        assertEquals("[clearcontacts]\nKunde: 1\nKunde: 2", joined("[clearcontacts]\nKunde: 1", "[clearcontacts]\nKunde: 2\nKunde: 1"))
    }

    @Test
    fun `text that only looks like a block stays text`() {
        val text = "Kunde: 2\n[clear contacts]\nGröße: 40"
        val note = joined("[clearcontacts]\nKunde: 1", text)
        assertEquals("$text\n\n[clearcontacts]\nKunde: 1", note)
        assertEquals(listOf(CustomField("Kunde", "1")), NoteBlock.parse(note).fields)
    }

    // --- The rest ---

    @Test
    fun `unknown rows of the removed contact are carried over`() {
        val same = row("vnd.example/x", 1 to "1", 14 to "z", blob = byteArrayOf(1))
        val other = row("vnd.example/x", 1 to "1", 14 to "z", blob = byteArrayOf(2))

        val plan = plan(full(same), raw(same.copy(id = 900), other))

        assertEquals(listOf(RowChange.Insert(other.copy(id = 0))), plan.changes)
    }

    @Test
    fun `groups are carried over`() {
        val plan = plan(full(row(MimeTypes.GROUP, 1 to "4")), raw(row(MimeTypes.GROUP, 1 to "4"), row(MimeTypes.GROUP, 1 to "7")))
        assertEquals(listOf("4", "7"), plan.texts(MimeTypes.GROUP))
    }

    @Test
    fun `a company with less is part of the one with more`() {
        val plan = plan(full(row(MimeTypes.ORGANIZATION, 1 to "Firma")), raw(row(MimeTypes.ORGANIZATION, 1 to "Firma", 4 to "Chefin"), row(MimeTypes.ORGANIZATION, 1 to "Firma", 4 to "Beirat")))
        assertEquals(listOf("Chefin", "Beirat"), plan.merged(emptyMap()).rows.filter { it.mimeType == MimeTypes.ORGANIZATION }.map { it.values[4] })
    }

    @Test
    fun `the merged contact is a favorite if one of them was`() {
        assertTrue(plan(full(), raw(name("A"), starred = true)).merged(emptyMap()).starred)
        assertFalse(plan(full(), raw(name("A"))).merged(emptyMap()).starred)
    }

    @Test
    fun `an own ringtone is kept, or named if there are two`() {
        val plain = full(name("A"))
        val ringing = raw(name("A"), calls = CallOptions("content://ring/1", toVoicemail = true))
        assertEquals("content://ring/1", plan(plain, ringing).merged(emptyMap()).calls.ringtone)
        assertFalse(plan(plain, ringing).losesRingtone)

        val other = plan(plain.copy(calls = CallOptions("content://ring/2")), ringing)
        assertEquals(CallOptions("content://ring/2"), other.merged(emptyMap()).calls)
        assertTrue(other.losesRingtone)
    }

    @Test
    fun `whether calls go to voicemail stays as it is, and a difference is named`() {
        for (mine in listOf(true, false)) for (theirs in listOf(true, false)) {
            val plan = plan(full(name("A"), calls = CallOptions(toVoicemail = mine)), raw(name("A"), calls = CallOptions(toVoicemail = theirs)))
            assertEquals(mine, plan.merged(emptyMap()).calls.toVoicemail)
            assertEquals(mine != theirs, plan.losesVoicemail)
        }
    }

    @Test
    fun `what an equal row has in columns nobody knows is named`() {
        fun lost(keep: DataRow, remove: DataRow) = plan(full(keep), raw(remove)).notTaken(emptyMap()).isNotEmpty()
        val number = phone("0421 1")
        fun DataRow.with(column: Int, value: String) = copy(id = nextId++, values = values + (column to value))

        assertTrue(lost(number, number.with(9, "x")))
        assertTrue("another value", lost(number.with(9, "y"), number.with(9, "x")))
        assertFalse(lost(number.with(9, "x"), number.with(9, "x")))
        assertFalse("blank", lost(number, number.with(9, " ")))
        assertFalse("Android makes that itself", lost(number, number.with(4, "+494211")))
        assertTrue(lost(name("Anna"), name("Anna").with(13, "x")))
        assertTrue("a title that the full name lacks", lost(name("Anna").with(2, "Anna"), name("Anna").with(4, "Dr.")))
        assertTrue(lost(birthday("1985-05-03"), birthday("1985-05-03").with(9, "x")))
        assertTrue(lost(note("Eins"), note("Eins").with(5, "x")))
        assertTrue(lost(row(MimeTypes.ADDRESS, 1 to "Weg 1"), row(MimeTypes.ADDRESS, 1 to "Weg 1", 10 to "Deutschland")))
        assertFalse(lost(row(MimeTypes.ADDRESS, 1 to "Weg 1"), row(MimeTypes.ADDRESS, 1 to "Weg 1", 4 to "Weg 1")))
        assertFalse("a new row has all of it", lost(phone("0421 2"), number.with(9, "x")))
    }

    @Test
    fun `rows without their main value are named, too`() {
        val odd = listOf(row(MimeTypes.PHONE, 2 to "1", 9 to "x"), row(MimeTypes.EMAIL, 4 to "Anna"), row(MimeTypes.NOTE, 1 to " ", 3 to "x"), row(MimeTypes.NAME, 13 to "x"))
        assertEquals(odd, plan(full(), raw(*odd.toTypedArray())).notTaken(emptyMap()))
        assertEquals("the other one has them", emptyList<DataRow>(), plan(full(*odd.map { it.copy(id = nextId++) }.toTypedArray()), raw(*odd.toTypedArray())).notTaken(emptyMap()))
        val empty = arrayOf(row(MimeTypes.PHONE, 2 to "1"), row(MimeTypes.NAME, 10 to "1", 11 to "0"), row(MimeTypes.NOTE, 1 to ""))
        assertEquals("nothing in them", emptyList<DataRow>(), plan(full(), raw(*empty)).notTaken(emptyMap()))
    }

    @Test
    fun `an empty note is filled instead of having a second one`() {
        val empty = row(MimeTypes.NOTE, 1 to " ", 5 to "x")
        val merged = plan(full(empty), raw(note("Eins"), note("Zwei"))).merged(emptyMap()).rows.filter { it.mimeType == MimeTypes.NOTE }
        assertEquals(listOf(empty.id to mapOf(1 to "Eins\n\nZwei", 5 to "x")), merged.map { it.id to it.values })
    }

    @Test
    fun `what is blank in the other one overwrites nothing`() {
        val name = row(MimeTypes.NAME, 1 to "", 12 to "x")
        val note = row(MimeTypes.NOTE, 1 to " ", 5 to "y")
        val plan = plan(full(name, note), raw(row(MimeTypes.NAME, 1 to "Anna", 12 to " "), row(MimeTypes.NOTE, 1 to "Eins", 5 to "")))
        val merged = plan.merged(emptyMap()).rows
        assertEquals("x", merged.single { it.id == name.id }.values[12])
        assertEquals(mapOf(1 to "Eins", 5 to "y"), merged.single { it.id == note.id }.values)
    }

    @Test
    fun `different accounts throw IllegalArgumentException`() {
        assertThrows(IllegalArgumentException::class.java) { plan(raw(name("A")), raw(name("A"), account = AccountRef(null, null))) }
        val same = raw(name("A"))
        assertThrows(IllegalArgumentException::class.java) { plan(same, same) }
        assertThrows("a photo that was not read would be lost", IllegalArgumentException::class.java) { plan(full(), raw(row(MimeTypes.PHOTO, 14 to "7"))) }
    }

    // --- Whether it is possible ---

    private fun contact(vararg raws: RawContact) = Contact(nextId++, "key", null, null, null, raws.toList())
    private fun obstacle(a: Contact, b: Contact, writable: Boolean = true) = mergeObstacle(a, b) { writable }

    @Test
    fun `contacts with several parts, in two accounts or in one that takes no changes cannot be merged`() {
        val one = contact(raw(name("A")))
        assertNull(obstacle(one, contact(raw(name("A")))))
        val linked = contact(raw(name("A")), raw(name("A")))
        assertEquals(MergeObstacle.LINKED, obstacle(one, linked))
        assertEquals(MergeObstacle.LINKED, obstacle(linked, one))
        assertEquals(MergeObstacle.OTHER_ACCOUNT, obstacle(one, contact(raw(name("A"), account = AccountRef(null, null)))))
        assertEquals(MergeObstacle.READ_ONLY, obstacle(one, contact(raw(name("A"))), writable = false))
    }

    @Test
    fun `rows that cannot be written anew are an obstacle where they would be lost`() {
        val partial = row("vnd.example/x", 1 to "1").copy(isPartial = true)
        val less = contact(raw(name("A"), partial))
        assertEquals(MergeObstacle.UNKNOWN_DATA, obstacle(less, contact(full())))
        assertNull(obstacle(contact(raw(name("A"))), contact(full(partial))))
        assertThrows(IllegalArgumentException::class.java) { plan(less.raws.single(), full()) }
    }

    // --- Nothing is lost ---

    /** Everything a user could miss in [rows], in a form that does not depend on how it is written. */
    private fun values(rows: List<DataRow>): Set<String> = rows.flatMap { row ->
        // Column 12 has no meaning in any of the kinds.
        val extra = listOfNotNull(row.values[12]?.takeIf { row.mimeType != "vnd.example/x" }?.let { "${row.mimeType} extra $it" })
        val text = row.values[1].orEmpty().trim()
        val label = if (row.values[2] == "0") listOfNotNull(row.values[3]?.let { "label $it" }) else emptyList()
        extra + if (text.isEmpty() && row.mimeType in listOf(MimeTypes.PHONE, MimeTypes.EMAIL, MimeTypes.WEBSITE, MimeTypes.EVENT)) label
        else when (row.mimeType) {
            MimeTypes.PHONE -> listOf("phone ${phoneKey(text, "49")}") + label
            MimeTypes.EMAIL -> listOf("email ${text.lowercase()}")
            MimeTypes.WEBSITE -> listOf("web ${text.removePrefix("https://")}")
            MimeTypes.NOTE -> NoteBlock.parse(text).let { note ->
                note.fields.map { "field $it" } + note.text.split("\n\n").map { it.trim() }.filter { it.isNotEmpty() }.map { "text $it" }
            }
            MimeTypes.EVENT -> listOf("birthday ${parseBirthday(text)}")
            MimeTypes.PHOTO -> listOfNotNull(row.blob?.let { "photo ${it.toList()}" })
            MimeTypes.NAME -> listOf("name ${text.replace("  ", " ")}").filter { text.isNotEmpty() } + listOfNotNull(row.values[7]?.let { "phonetic $it" })
            MimeTypes.ORGANIZATION -> listOf("company $text", "job ${row.values[4]}").filter { !it.endsWith(" null") && it != "company " }
            else -> listOf("${row.mimeType} ${row.values} ${row.blob?.toList()}")
        }
    }.toSet()

    @Test
    fun `every value of both contacts is in the merged one or named as not chosen`() {
        val random = Random(14)
        fun <T> some(max: Int, make: () -> T) = List(random.nextInt(max + 1)) { make() }
        fun pick(vararg values: String) = values[random.nextInt(values.size)]
        fun contact() = raw(
            *some(2) {
                val phonetic = if (random.nextBoolean()) mapOf(7 to pick("Änna", "Ben")) else emptyMap()
                DataRow(nextId++, MimeTypes.NAME, mapOf(1 to pick("Anna Muster", "Anna  Muster", "Ben")) + phonetic)
            }.toTypedArray(),
            *some(4) {
                val type = pick("0", "1", "2")
                phone(pick("0421 1", "+49 421 1", "0421 2", "0049421 3"), type, if (type == "0") pick("Boot", "Hütte") else null)
            }.let { rows -> rows.mapIndexed { index, row -> if (index == 0 && random.nextBoolean()) row.copy(isPrimary = true, isSuperPrimary = random.nextBoolean()) else row } }.toTypedArray(),
            *some(3) { email(pick("a@example.org", "A@example.org", "b@example.org")) }.toTypedArray(),
            *some(2) { row(MimeTypes.WEBSITE, 1 to pick("example.org", "https://example.org", "example.com")) }.toTypedArray(),
            *some(2) { note(pick("", "Eins", "Zwei") + "\n\n" + pick("", "[clearcontacts]\nA: 1", "[clearcontacts]\nA: 1\nA: 2\nlose", "A: 1")) }.toTypedArray(),
            *some(2) { birthday(pick("1985-05-03", "19850503", "--05-03")) }.toTypedArray(),
            *some(1) { photo(random.nextInt(1, 4)) }.toTypedArray(),
            *some(2) {
                val job = if (random.nextBoolean()) mapOf(4 to pick("Chefin", "Beirat")) else emptyMap()
                DataRow(nextId++, MimeTypes.ORGANIZATION, mapOf(1 to pick("Firma", "Verein")) + job)
            }.toTypedArray(),
            *some(2) { row("vnd.example/x", 1 to pick("1", "2"), blob = ByteArray(1) { random.nextInt(3).toByte() }) }.toTypedArray(),
            *some(3) { row(MimeTypes.GROUP, 1 to pick("4", "7", "9")) }.toTypedArray(),
            starred = random.nextBoolean(),
        ).let { raw ->
            raw.copy(rows = raw.rows.map { row ->
                when (random.nextInt(8)) {
                    0 -> row.copy(values = row.values + (12 to pick("x", "y")))
                    1 -> if (row.mimeType == MimeTypes.PHOTO) row else row.copy(values = row.values - 1 + (12 to pick("x", "y")))
                    else -> row
                }
            })
        }

        repeat(3_000) { round ->
            val (a, b) = contact() to contact()
            val plan = plan(a, b)
            val chosen = plan.choices.filter { random.nextBoolean() }.associate { it.mimeType to if (random.nextBoolean()) it.a else it.b }

            val merged = plan.merged(chosen)

            val named = values(plan.notTaken(chosen))
            assertEquals("round $round", emptySet<String>(), values(a.rows + b.rows) - values(merged.rows) - named)
            assertEquals("round $round: nothing new", emptySet<String>(), values(merged.rows) - values(a.rows + b.rows))
            assertEquals("round $round", a.starred || b.starred, merged.starred)
            val marked = merged.rows.filter { it.isSuperPrimary }
            assertEquals("round $round: one default", marked.distinctBy { it.mimeType }.size, marked.size)
            // The mark of a row without a value goes with that.
            assertEquals("round $round: a default survives", (plan.keep.rows + plan.remove.rows.filter { 1 in it.values }).filter { it.isSuperPrimary }.map { it.mimeType }.toSet(), marked.map { it.mimeType }.toSet())
            // Merging the result again with the removed one adds nothing.
            val again = mergePlan(merged.copy(rows = merged.rows.mapIndexed { index, row -> row.copy(id = 100_000L + index) }), plan.remove.copy(id = 99_999), "49")
            if (again.keep.id == merged.id) assertEquals("round $round: twice", emptyList<RowChange>(), again.changes.filter { it is RowChange.Insert && it.row.mimeType != MimeTypes.NOTE })
        }
    }

    // --- What a row has beside its values ---

    private val sim = PreferredSim("com.android.phone/.Sims", "1")

    @Test
    fun `the preferred SIM card is taken over with the number, or named`() {
        val new = plan(full(name("Anna")), raw(name("Anna"), phone("0421 1").copy(preferredSim = sim)))
        assertEquals(sim, new.merged(emptyMap()).rows.single { it.mimeType == MimeTypes.PHONE }.preferredSim)
        assertEquals(emptyList<DataRow>(), new.withoutSim)

        val equal = plan(full(phone("0421 1")), raw(phone("+49 421 1").copy(preferredSim = sim)))
        assertEquals(sim, equal.merged(emptyMap()).rows.single { it.mimeType == MimeTypes.PHONE }.preferredSim)
        assertEquals("nothing else is written", "0421 1", (equal.changes.single() as RowChange.Update).row.values[1])
        assertEquals(emptyList<DataRow>(), equal.withoutSim)

        val lost = phone("0421 1").copy(preferredSim = sim)
        val other = plan(full(phone("0421 1").copy(preferredSim = sim.copy(id = "2"))), raw(lost))
        assertEquals("the one of the contact that stays", emptyList<RowChange>(), other.changes)
        assertEquals(listOf(lost), other.withoutSim)
        assertTrue(other.losesSettings)
        assertFalse(equal.losesSettings)
    }

    @Test
    fun `without the SIM card it is not the result of merging`() {
        val plan = plan(full(name("Anna")), raw(name("Anna"), phone("0421 1").copy(preferredSim = sim)))
        val merged = plan.merged(emptyMap()).let { raw -> raw.copy(rows = raw.rows.map { if (it.id == 0L) it.copy(id = 500) else it }) }
        assertTrue(plan.isResult(emptyMap(), merged))
        assertFalse(plan.isResult(emptyMap(), merged.copy(rows = merged.rows.map { it.copy(preferredSim = null) })))
    }

    @Test
    fun `a locked row is taken over, and its lock is named`() {
        val locked = phone("0421 1").copy(isReadOnly = true)
        val plan = plan(full(name("Anna")), raw(name("Anna"), locked))
        assertFalse(plan.merged(emptyMap()).rows.single { it.mimeType == MimeTypes.PHONE }.isReadOnly)
        assertEquals(listOf(locked), plan.withoutLock)
        assertTrue(plan.losesSettings)
        assertEquals("also if the value is there already", listOf(locked), plan(full(phone("0421 1")), raw(locked)).withoutLock)
        assertEquals("the other one is locked as well", emptyList<DataRow>(), plan(full(phone("0421 1").copy(isReadOnly = true)), raw(locked)).withoutLock)
    }

    @Test
    fun `a locked row that would have to change is recognized`() {
        val locked = phone("0421 1").copy(isReadOnly = true)
        assertTrue("it would get the SIM card", plan(full(locked), raw(phone("0421 1").copy(preferredSim = sim))).changesLockedRow)
        assertTrue("one of two names", plan(full(name("Anna").copy(isReadOnly = true)), raw(name("Ben"))).changesLockedRow)
        assertTrue("the photo", plan(full(photo(1).copy(isReadOnly = true)), raw(photo(2))).changesLockedRow)
        assertFalse("it stays as it is", plan(full(locked), raw(phone("0421 2"))).changesLockedRow)
        assertFalse("not locked", plan(full(phone("0421 1")), raw(phone("0421 1").copy(preferredSim = sim))).changesLockedRow)
        assertFalse("the other one goes anyway", plan(full(name("Anna")), raw(name("Ben").copy(isReadOnly = true))).changesLockedRow)
    }
}
