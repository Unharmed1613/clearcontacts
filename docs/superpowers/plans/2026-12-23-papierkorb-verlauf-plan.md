# clearcontacts 1.1: Papierkorb und Verlauf – Umsetzungsplan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Was in clearcontacts gelöscht oder geändert wird, lässt sich 30 Tage lang zurückholen.

**Architecture:** Je Eintrag eine vCard-Datei im Format der Sicherungen, abgelegt von einer gemeinsamen Klasse `CardStore` in `files/trash` und `files/history`. Vor dem Löschen schreibt `Trash`, vor dem Ändern `History`; geschrieben wird weiter nur über `ContactWriter`. Zurückholen nutzt den vorhandenen Ablauf in `BulkActions.Restore` und den Vergleich `changedFrom`.

**Tech Stack:** Kotlin, Jetpack Compose, ez-vcard, JUnit 4, coroutines-test. Keine neue Bibliothek.

**Spec:** `docs/superpowers/specs/2026-12-23-papierkorb-verlauf-design.md` (Begriffe: `GLOSSARY.md`, Grundsätze: `docs/adr/`)

## Global Constraints

- Zweig `version-1.1`, abgezweigt von `main`. Nach `main` erst, wenn 1.0 veröffentlicht ist. Push nur nach Rückfrage.
- Frist 30 Tage: `val KEPT_FOR: Duration = Duration.ofDays(30)` in `data/CardStore.kt`, nur dort.
- Keine neue Berechtigung, kein `INTERNET`. `minSdk 26`, `targetSdk 36`.
- Nur `data/ContactWriter.kt` ruft `insert`, `update`, `delete` oder `applyBatch` auf Kontakten auf.
- Format der Dateien bleibt `X-CLEARCONTACTS-VERSION:1`; `safety-copy-1.vcf` muss lesbar bleiben.
- Jeder Text in `values/strings.xml` (Englisch) und `values-de/strings.xml`. Code und Kommentare Englisch, Begriffe aus `GLOSSARY.md`.
- Farben nur über `clearColors`. Tippflächen mindestens 48 dp, jedes Symbol mit Beschreibung für TalkBack.
- **Emulator:** nur `emulator-5582`, immer `adb -s emulator-5582`, für Gradle `$env:ANDROID_SERIAL = 'emulator-5582'`. Dort ist das Google-Konto des Owners angemeldet: Kontakte darin nie ändern oder löschen. Nur eigene Gerätekontakte namens `ZZ Test`, danach wieder löschen. Vor dem Tippen prüfen, welche App vorn ist.
- Auf diesem Emulator nur die in diesem Plan genannten Gerätetest-Klassen starten, **nie die ganze Suite**: Sie ist laut README nur für einen Emulator ohne echte Kontakte gedacht. Steht das Standardkonto auf Google, lassen sich keine Gerätekontakte anlegen; dann den Owner fragen, nicht umstellen.
- Jeder Task endet mit grünen Unit-Tests (`.\gradlew.bat testDebugUnitTest`) und einem Commit. Schrittweise mit `--tests "<Klasse>"`.

## Review Focus

1. Von zwei gleichnamigen Kontakten wird einer gelöscht und zurückgeholt: Es entsteht ein neuer, der andere bleibt unverändert → Task 6.
2. Speicher voll beim Löschen: Der Kontakt bleibt, die App nennt den Grund → Task 3.
3. App wird zwischen Sichern und Löschen beendet: kein Papierkorb-Eintrag für einen Kontakt, den es noch gibt → Task 3.
4. Das Konto des gelöschten Kontakts wurde inzwischen vom Handy entfernt: Wiederherstellen in ein anderes Konto → Task 6.
5. Die Uhr stand falsch: Einträge mit Datum in der Zukunft bleiben → Task 2.

## Dateien

Alle unter `app/src/main/java/eu/clearcontacts/app/`, Tests spiegelbildlich unter `app/src/test`:

| Datei | Aufgabe |
| --- | --- |
| `data/CardFiles.kt` (neu) | Karten in eine Datei schreiben, gegenlesen, lesen; aus `SafetyCopies` herausgelöst |
| `data/CardStore.kt` (neu) | ein Ordner mit einer Datei je Eintrag, Frist, Umhängen |
| `data/Trash.kt` (neu) | sichern und löschen, auflisten |
| `data/TrashRestore.kt` (neu) | zurückholen und endgültig löschen; eigene Klasse, weil `BulkActions` über `Merging` und `PendingDelete` selbst `Trash` braucht |
| `data/History.kt` (neu) | Stand vor einer Änderung festhalten, auflisten, zurückholen |
| `data/BulkActions.kt` | `putBack`, Festhalten vor `Restore.change` |
| `data/ContactWriter.kt` | mehrere Teile nur unverändert löschen |
| `data/Merging.kt`, `data/Moving.kt`, `ui/edit/EditViewModel.kt` | rufen Papierkorb und Verlauf auf |
| `ui/safety/ChangeText.kt` (neu) | Darstellung der Unterschiede, aus `RestoreScreen` herausgelöst |
| `ui/trash/*`, `ui/history/*` (neu) | Bildschirme |

---

## Stufe 1: Ablage und Papierkorb füllen

### Task 1: `CardFiles` aus `SafetyCopies` herauslösen

Reiner Umbau, kein neues Verhalten.

**Files:** Create: `data/CardFiles.kt`; Modify: `data/SafetyCopies.kt`; Test: vorhandener `data/SafetyCopiesTest.kt` unverändert

**Interfaces – Produces:**

```kotlin
class CardFiles(
    private val withThumbnails: suspend (Contact) -> Contact,
    private val fullPhoto: suspend (RawContact) -> ByteArray?,
    private val onProblem: (String, Exception) -> Unit = ::logProblem,
    private val through: (OutputStream) -> OutputStream = { it },
) {
    /** Writes [contacts] to [file], syncs it to disk and reads it back. Throws unless it holds exactly them. */
    suspend fun write(contacts: List<Contact>, file: File)
    /** Without the photos themselves. */
    suspend fun read(file: File): SafetyContent
    fun photos(file: File, indexes: Set<Int>): Flow<Pair<Int, ByteArray>>
    suspend fun readCards(file: File, digest: MessageDigest? = null, onCard: (Card) -> Unit): Int
}
```

- [ ] `write` (mit `verify`, `withPhoto`, `readCards`, `WrittenCard`, `WrittenFile`, `sha256`) sowie die Körper von `SafetyCopies.read` und `photos` verschieben. `SafetyCopies` behält beide Konstruktoren und seine öffentlichen Funktionen und baut sich ein `CardFiles` aus seinen Parametern.
- [ ] Unit-Tests laufen lassen. Erwartet: alle grün, ohne dass eine Testdatei geändert wurde.
- [ ] Commit `refactor: writing and checking card files is a class of its own`

### Task 2: `CardStore`

**Files:** Create: `data/CardStore.kt`; Test: `data/CardStoreTest.kt`

**Interfaces – Consumes:** `CardFiles` aus Task 1. **Produces:**

```kotlin
val KEPT_FOR: Duration = Duration.ofDays(30)
/** Part of the file names, so none may be renamed or taken away. */
enum class Cause { DELETE, EDIT, MERGE, RESTORE }
/** [key] is the id of the Raw contact that this is about, in the trash that of the first part. */
data class Kept(val file: File, val number: Long, val at: Instant, val cause: Cause, val key: Long)

class CardStore(private val dir: File, val files: CardFiles, private val now: () -> Instant = Instant::now) {
    suspend fun add(cause: Cause, contact: Contact): Result<Kept>        // key = contact.raws.first().id
    fun list(): List<Kept>                                               // newest number first, reads only names
    suspend fun remove(kept: Collection<Kept>)
    suspend fun follow(from: Long, to: Long)                             // renames the files with the key [from]
    /** Leaves only the cards at the places [indexes], with their photos and meta lines. */
    suspend fun keepOnly(kept: Kept, indexes: Set<Int>): Result<Kept>
    /** Also deletes unfinished files. Returns what has expired. */
    suspend fun tidyUp(): List<Kept>
}
```

Dateiname `{number}-{millis}-{CAUSE}-{key}.vcf`; die laufende Nummer bestimmt die Reihenfolge. Geschrieben wird nach `kept.tmp`, dann `ATOMIC_MOVE`, alles unter einem `Mutex`, wie in `SafetyCopies.make`. `keepOnly` schreibt die Fotos aus der alten Datei, nicht vom Handy, und behält die Marke `photoIncomplete`.

- [ ] Unit-Tests:

```kotlin
@Test fun `what is added can be read again with photo, account, favorite and link`()
@Test fun `nothing is left if writing fails`()                 // through wirft IOException: Result.failure, dir leer
@Test fun `a file that was damaged while writing is not kept`()
@Test fun `the newest comes first, also if the clock was set back`()
@Test fun `goes after 30 days, not before`()                   // 30 Tage minus 1 ms bleibt, genau 30 Tage geht
@Test fun `what is dated in the future stays`()
@Test fun `follow gives the entries of one raw contact to another`()   // andere Schlüssel unverändert
@Test fun `keepOnly leaves the other part with its photo and raw id`()
@Test fun `files with other names are left alone`()
```

- [ ] Rot laufen lassen, umsetzen, grün.
- [ ] Commit `feat: a folder of kept contacts with an expiry`

### Task 3: Löschen über den Papierkorb

**Files:** Create: `data/Trash.kt`; Modify: `data/ContactWriter.kt` (`deleteIfUnchanged`), `ClearContactsApp.kt`, `ui/UndoHost.kt`, `ui/contact/ContactScreen.kt` (`DeleteDialog`), Strings; Test: `data/TrashTest.kt`, `androidTest/data/TrashDeviceTest.kt`

**Interfaces – Consumes:** `CardStore`, `Cause`, `ContactRead`. **Produces:**

```kotlin
// ContactWriter: all together or none; at most 249, since each takes two operations. The one-contact version calls it.
suspend fun deleteIfUnchanged(raws: List<RawContact>): WriteResult

/** Nothing was deleted, because it could not be put into the Trash. */
class NoTrashException(cause: Throwable) : IOException("The contact cannot be put into the trash", cause)

/** [cards] are without photos. [isReadable] is false if the file was damaged. */
data class TrashEntry(val kept: Kept, val cards: List<SafetyCard>, val isReadable: Boolean) {
    val title: String            // titleOf the first card that has one, else ""
    val rawIds: List<Long>
}

class Trash(
    private val store: CardStore,
    private val load: suspend (Long) -> ContactRead,                  // reader::loadByRaw
    private val exists: suspend (Long) -> Boolean,                    // reader::exists
    private val deleteUnchanged: suspend (List<RawContact>) -> WriteResult,
    private val onProblem: (String, Exception) -> Unit = ::logProblem,
) {
    suspend fun delete(rawIds: List<Long>): WriteResult
    /** Runs [write], which deletes [raws], with these in the Trash; they leave it if [write] has surely written nothing. */
    suspend fun keeping(cause: Cause, raws: List<RawContact>, write: suspend () -> WriteResult): WriteResult
    suspend fun entries(): List<TrashEntry>
    suspend fun entry(fileName: String): TrashEntry?
}
```

- [ ] Unit-Tests (Kontakte im Speicher, echter `CardStore` in `TemporaryFolder`):

```kotlin
@Test fun `the entry is complete before anything is deleted`()        // deleteUnchanged prüft: entries().size == 1
@Test fun `without an entry nothing is deleted`()                     // Failed(NoTrashException), deleteUnchanged nie gerufen
@Test fun `linked parts are one entry, only with those that go`()     // 3 Teile, 2 gelöscht: 2 Karten, gleicher linkGroup
@Test fun `a contact that changes meanwhile is kept as it was last`() // 1. Conflict, 2. Done: 1 Eintrag mit neuem Stand
@Test fun `after three conflicts it stays and there is no entry`()
@Test fun `if nobody knows whether it was deleted the entry stays`()  // Failed(IOException())
@Test fun `whoever is gone already counts as deleted`()               // Done, kein Eintrag
@Test fun `a contact that cannot be read is not deleted`()            // ContactRead.Failed -> Failed(UnreadableContactException)
@Test fun `an entry whose contact is still there is removed`()        // App zwischen Sichern und Löschen beendet
@Test fun `an entry of which one part is gone stays`()
@Test fun `a damaged file is listed as not readable`()
```

- [ ] Umsetzen. `delete` liest jeden Kontakt frisch, beschränkt ihn auf `rawIds` und ruft `keeping(Cause.DELETE, …)`; bei `Conflict` von vorn, höchstens dreimal. „Sicher nichts geschrieben“ entscheidet das vorhandene `hasSurelyWrittenNothing()`. `entries()` ruft zuerst `store.tidyUp()`. Lässt sich `exists` nicht beantworten, bleibt der Eintrag.
- [ ] `ClearContactsApp`: `cardFiles` (aus `reader`), `trash` in `files/trash`; `pendingDelete` ruft `trash.delete(it)` statt `writer.delete(it)`. `writer.delete` bleibt für `Moving.remove`.
- [ ] `UndoHost.whileVisible`: bei `NoTrashException` `delete_no_trash` statt `delete_failed`. `DeleteDialog` zeigt am Ende `delete_to_trash`.

| Schlüssel | Deutsch | Englisch |
| --- | --- | --- |
| `delete_to_trash` | Der Kontakt bleibt 30 Tage im Papierkorb. Gruppen, Klingeltöne und Einträge anderer Apps kommen beim Wiederherstellen nicht zurück. | The contact stays in the trash for 30 days. Groups, ringtones and entries of other apps do not come back when you restore it. |
| `delete_no_trash` | Nicht gelöscht: Der Kontakt ließ sich nicht in den Papierkorb legen. Prüfe, ob genug Speicher frei ist. | Not deleted: the contact could not be put into the trash. Check whether there is enough free storage. |

- [ ] Gerätetest `TrashDeviceTest`: `aDeletedContactIsInTheTrashWithItsPhoto` (Hash des Fotos im Eintrag gleich `reader.fullPhoto` vorher) und `aContactChangedAfterReadingIsNotDeleted` (`writer.deleteIfUnchanged(listOf(a, geändertesB))` ergibt `Conflict`, beide noch da). Start mit `.\gradlew.bat connectedDebugAndroidTest "-Pandroid.testInstrumentationRunnerArguments.class=eu.clearcontacts.app.data.TrashDeviceTest"`. Erwartet: 2 bestanden.
- [ ] Commit `feat: deleted contacts go to the trash`

## Stufe 2: Verlauf füllen

### Task 4: `History` und Festhalten beim Bearbeiten

**Files:** Create: `data/History.kt`; Modify: `ui/edit/EditViewModel.kt` (`saveEdit`, `SaveOutcome.Changed`), `ui/Navigation.kt` (`onSaved`), `ClearContactsApp.kt`, Strings; Test: `data/HistoryTest.kt`, `androidTest/ui/edit/EditHistoryTest.kt` (neu)

**Interfaces – Produces:**

```kotlin
class History(private val store: CardStore, private val onProblem: (String, Exception) -> Unit = ::logProblem) {
    /**
     * Runs [write], which changes [raw], and keeps [raw] as it is before that, unless [write] has surely written nothing.
     * If it cannot be kept, [write] runs all the same after [onNotKept].
     */
    suspend fun keeping(cause: Cause, raw: RawContact, onNotKept: () -> Unit = {}, write: suspend () -> WriteResult): WriteResult
    suspend fun follow(from: Long, to: Long)
    suspend fun forget(rawIds: Collection<Long>)
}
// EditViewModel.kt
data class Changed(val undo: EditUndo?, val hasLighterPhoto: Boolean = false, val isKept: Boolean = true) : SaveOutcome
```

- [ ] Unit-Tests:

```kotlin
@Test fun `the old photo is kept before the new one is written`()  // write prüft: Eintrag ist schon da
@Test fun `nothing is kept of a change that was not made`()        // Conflict -> list() leer
@Test fun `what may have been written stays`()                     // Failed(IOException())
@Test fun `the change is made even if the old state cannot be kept`()  // onNotKept 1x, Ergebnis Done
@Test fun `a cancelled change leaves what was kept`()              // CancellationException wird weitergereicht
```

- [ ] Umsetzen. In `saveEdit` umschließt `app.history.keeping(Cause.EDIT, before, …)` nur `app.writer.update(before, changes)`; der erneute Aufruf nach einem Konflikt hält so den neuen Stand fest. `EditUndo` hält nichts fest.
- [ ] `onSaved`: Ist `isKept` falsch, statt der bisherigen Meldung `saved_not_kept` zeigen, mit „Rückgängig“, soweit `undo` da ist. Deutsch „Gespeichert. Der vorige Stand ließ sich nicht im Verlauf festhalten.“, Englisch „Saved. The previous version could not be kept in the history.“
- [ ] Gerätetest `EditHistoryTest.savingKeepsThePreviousState` (nach dem Speichern genau ein `Kept` mit `key == rawId`, Karte enthält die alte Nummer). Eigene Klasse ohne `DefaultAccountRule`, weil `EditViewModelTest` das Standardkonto umstellen kann und deshalb auf diesem Emulator nicht läuft.
- [ ] Commit `feat: an edit keeps the state before it`

### Task 5: Zusammenführen, Wiederherstellen und Verschieben

**Files:** Modify: `data/Merging.kt`, `data/BulkActions.kt` (`Restore.change`), `data/Moving.kt` (`onMoved`), `ui/duplicates/DuplicatesLogic.kt` (`mergeProblem`), `ClearContactsApp.kt`, Strings, `docs/adr/0002-…md`; Test: `data/MergingTest.kt` (neu), `data/RestoreBulkTest.kt`, `ui/duplicates/DuplicatesLogicTest.kt`

**Interfaces – Consumes:** `Trash.keeping`, `History.keeping`, `History.follow`. **Produces:**

```kotlin
// Merging: um den vorhandenen Aufruf herum
class Merging(pairs: Pairs, pendingDelete: PendingDelete, trash: Trash, history: History,
    merge: suspend (RawContact, List<RowChange>, RawContact) -> WriteResult) : MergeAccess     // writer::merge
// BulkActions, beide Konstruktoren, als letzter Parameter mit Standardwert
keepVersion: suspend (RawContact, write: suspend () -> WriteResult) -> WriteResult = { _, write -> write() }
// Moving: neuer letzter Parameter
history: History
```

- [ ] Unit-Tests:

```kotlin
// MergingTest
@Test fun `merging puts one into the trash and the other into the history`()  // Cause.MERGE in beiden
@Test fun `without the trash nothing is merged`()                            // Failed(NoTrashException)
@Test fun `a conflict leaves neither`()
// RestoreBulkTest
@Test fun `a changed contact is kept before it is brought back`()            // keepVersion mit dem Stand vorher gerufen
@Test fun `a missing contact is not kept`()
// DuplicatesLogicTest
@Test fun `says that the trash was the problem`()                            // mergeProblem(Failed(NoTrashException(…))) == merge_no_trash
```

- [ ] Umsetzen. Der gelöschte Kontakt muss in den Papierkorb, sonst wird nicht zusammengeführt; der Verlauf des bleibenden ist kein Hindernis. In `Restore.change` umschließt `keepVersion` nur den Aufruf von `phone.update`, nicht die Korrekturen in `Mover`. `Moving.onMoved` ruft `history.follow(from, to)`.
- [ ] Texte: `merge_no_trash` „Der zweite Kontakt ließ sich nicht in den Papierkorb legen, deshalb wurde nichts zusammengeführt.“ / „The second contact could not be put into the trash, so nothing was merged.“ `merged` neu: „Zusammengeführt. Der gelöschte Kontakt liegt 30 Tage im Papierkorb.“ / „Merged. The deleted contact stays in the trash for 30 days.“
- [ ] ADR 0002: Der erste Punkt unter „Consequences“ gilt seit 1.1 nicht mehr; ergänzen, dass Papierkorb und Verlauf den Rückweg bieten.
- [ ] Commit `feat: merging and restoring can be taken back later`

## Stufe 3: Zurückholen

### Task 6: Aus dem Papierkorb wiederherstellen

**Files:** Create: `data/TrashRestore.kt`; Modify: `data/BulkActions.kt`, `ClearContactsApp.kt`; Test: `data/TrashRestoreTest.kt` (mit `FakePhone`), `androidTest/data/TrashDeviceTest.kt`

**Interfaces – Consumes:** `Comparison`, `RestoreDiff`, `Difference.Missing`, `placeFor`, `CardStore.keepOnly`. **Produces:**

```kotlin
// TrashRestore.kt
/** All parts of [entry] that are not on the phone any more, as missing ones. Whose Account takes none goes to [target]. */
fun trashComparison(entry: TrashEntry, present: Map<Int, RawContact>, accounts: List<AccountInfo>, links: List<Set<Long>>, target: AccountRef?): Comparison
/** Whether an Account has to be chosen first, because that of a missing part is gone, locked or read-only. */
fun needsTarget(entry: TrashEntry, present: Set<Int>, accounts: List<AccountInfo>): Boolean
/** Null for [firstRawId] if nothing was restored. */
class PutBack(val result: BulkResult, val firstRawId: Long?)
// BulkActions: without a Safety copy, but never at the same time as another Bulk change
suspend fun putBack(from: SafetyCopy, compare: suspend () -> Comparison, onRestored: suspend (index: Int, rawId: Long) -> Unit): Result<BulkResult>
class TrashRestore(store: CardStore, phone: RestoreAccess, accounts: suspend () -> List<AccountInfo>, bulk: BulkActions, history: History) {
    suspend fun needsTarget(entry: TrashEntry): Boolean
    suspend fun putBack(entry: TrashEntry, target: AccountRef?): Result<PutBack>
    suspend fun deleteForGood(entries: Collection<TrashEntry>)   // auch history.forget(rawIds)
}
```

`matchCards` darf hier **nicht** benutzt werden: Es sucht einen vorhandenen Kontakt mit gleichem Inhalt und würde den Namensvetter ändern. Vorhanden ist ein Teil nur, wenn genau seine `rawId` noch existiert. `Kept` wird für `phone.photos` und `restoreAll` als `SafetyCopy(kept.file, kept.at, Reason.RESTORE, 1)` übergeben. Die Karten in der `Comparison` tragen das gewählte Konto schon in `meta.account`, deshalb ist `missingDeviceTarget` hier immer `null`.

- [ ] Unit-Tests:

```kotlin
@Test fun `a deleted contact comes back with photo, favorite and account`()
@Test fun `a namesake with the same number is not changed`()       // Version und Zeilen des anderen gleich, 2 Rohkontakte
@Test fun `both parts come back linked with each other`()
@Test fun `a part that is still there is not created twice`()
@Test fun `the entry is gone after that and the history belongs to the new one`()
@Test fun `what could not be restored stays in the trash alone`()  // 1 von 2 scheitert: Eintrag mit genau dieser Karte
@Test fun `if nothing works the entry stays as it is`()
@Test fun `another account can be chosen if the old one is gone`()
@Test fun `another account can be chosen while the device is locked`()
@Test fun `an account that takes contacts is not replaced`()       // target gesetzt, Teil bleibt trotzdem im eigenen Konto
@Test fun `not while another bulk change is running`()             // BulkChangeRunningException, Eintrag bleibt
@Test fun `no safety copy is made`()                               // phone.log ohne "copy for"
@Test fun `deleting for good forgets the history`()
```

- [ ] Umsetzen. `Restore.one` meldet jeden erfolgreich angelegten Teil über `onRestored`; das vorhandene `restore` übergibt eine leere Funktion. Danach: alle Teile da → Eintrag entfernen, einige → `keepOnly` mit den übrigen, keiner → unverändert.
- [ ] Gerätetest `TrashDeviceTest.aContactComesBackFromTheTrash`: anlegen, `trash.delete`, `trashRestore.putBack`; Zeilen als Karte gleich (`contentOf`), Foto vorhanden, neue `rawId`.
- [ ] Commit `feat: contacts can be restored from the trash`

### Task 7: Bildschirme für den Papierkorb

**Files:** Create: `ui/trash/TrashScreen.kt`, `TrashEntryScreen.kt`, `TrashViewModel.kt`, `TrashLogic.kt`; Modify: `ui/Navigation.kt`, `ui/safety/RestoreScreen.kt`, `ui/safety/SafetyScreen.kt`, Strings; Test: `ui/trash/TrashLogicTest.kt`

**Interfaces – Produces:** `Route.Trash`, `Route.TrashEntry(fileName: String)`; `fun daysLeft(at: Instant, now: Instant): Int`; `fun isClean(result: BulkResult): Boolean` (alles geklappt und keine Liste mit Namen gefüllt).

- [ ] Unit-Tests: `a contact deleted just now has 30 days left`, `the last hours count as one day`, `a date in the future is 30 days`, `a lost photo is not a clean result`, `a link with somebody else is not a clean result`.
- [ ] `TrashScreen`: Hinweis `trash_hint`, je Eintrag Name, Anlass mit Datum und Restzeit, bei `isReadable == false` `trash_unreadable`. Menü mit „Papierkorb leeren“, nur wenn etwas darin ist. Leerzustand `trash_empty`. Neu laden bei jedem `ON_RESUME`. Zeilen wie in `SafetyScreen` mit `groupShape`.
- [ ] `TrashEntryScreen`: Inhalt je Teil mit Bezeichnung und Wert wie in `ContactScreen.Part` (über `shownText`, `entries`, `rowLabel`), Konto, Satz `trash_small_photo`, wenn `meta.photoIncomplete`. `MainButton` „Wiederherstellen“, darunter „Endgültig löschen“. Verlangt vorher das Schreibrecht (`WriteAccess.kt`) und bei `needsTarget` den `AccountPicker`.
- [ ] Wiederherstellen und endgültiges Löschen laufen in `app.scope`, Knöpfe sind solange gesperrt. Ist `isClean`, öffnet sich der Kontakt über `firstRawId`, und es erscheint `trash_restored`. Sonst bleibt der Bildschirm und zeigt das Ergebnis; dafür `Result` und `finished` in `RestoreScreen` so ändern, dass sie `total` und `Result<BulkResult>` statt `RestoreState.Finished` nehmen und `internal` sind.
- [ ] Menü der Liste: „Papierkorb“ direkt nach „Sicherungen“.

| Schlüssel | Deutsch | Englisch |
| --- | --- | --- |
| `trash` | Papierkorb | Trash |
| `trash_hint` | Hier liegen Kontakte, die du in clearcontacts gelöscht oder zusammengeführt hast, 30 Tage lang. Was über Google oder eine andere App gelöscht wurde, findest du im Papierkorb des Anbieters. Beim Deinstallieren der App wird der Papierkorb gelöscht. | Contacts that you deleted or merged in clearcontacts stay here for 30 days. For those deleted through Google or another app, look in the trash of that provider. Uninstalling the app deletes the trash. |
| `trash_empty` | Der Papierkorb ist leer. | The trash is empty. |
| `trash_deleted` | Gelöscht am %1$s | Deleted on %1$s |
| `trash_merged` | Zusammengeführt am %1$s | Merged on %1$s |
| `trash_days` (plurals) | Noch %1$d Tag / Noch %1$d Tage | %1$d day left / %1$d days left |
| `trash_unreadable` | Dieser Eintrag ist beschädigt und lässt sich nicht wiederherstellen. | This entry is damaged and cannot be restored. |
| `trash_small_photo` | Vom Foto ist nur eine kleine Fassung vorhanden. | Only a small version of the photo is available. |
| `trash_choose_account` | Wohin soll der Kontakt? Sein altes Konto nimmt gerade keine neuen Kontakte an oder ist nicht mehr auf dem Handy. | Where should the contact go? Its old account takes no new contacts right now or is no longer on this phone. |
| `trash_restored` | Kontakt wiederhergestellt | Contact restored |
| `trash_delete` | Endgültig löschen | Delete for good |
| `trash_delete_ask` | „%1$s“ endgültig löschen? Auch der Verlauf wird gelöscht. Das lässt sich nicht rückgängig machen. | Delete “%1$s” for good? Its history is deleted as well. This cannot be undone. |
| `trash_clear` | Papierkorb leeren | Empty trash |
| `trash_clear_ask` (plurals) | %1$d Kontakt endgültig löschen? … / %1$d Kontakte endgültig löschen? Auch ihr Verlauf wird gelöscht. Das lässt sich nicht rückgängig machen. | Delete %1$d contact for good? … / Delete %1$d contacts for good? Their history is deleted as well. This cannot be undone. |

(In der Einzahl lautet der Rest „Auch sein Verlauf wird gelöscht. Das lässt sich nicht rückgängig machen.“ / „Its history is deleted as well. This cannot be undone.“)

- [ ] Im Emulator mit einem eigenen `ZZ Test`-Kontakt: löschen, Papierkorb öffnen, wiederherstellen; danach löschen und einzeln endgültig löschen. Deutsch und Englisch, hell und dunkel, Schriftgröße 2.0.
- [ ] Commit `feat: trash screens`

### Task 8: Früheren Stand zurückholen

**Files:** Modify: `data/History.kt`, `ClearContactsApp.kt`; Test: `data/HistoryRestoreTest.kt` (mit `FakePhone`)

**Interfaces – Consumes:** `changedFrom`, `Difference.Changed.allows`, `photoWrite`, `RestoreAccess.load/photo/update/photoWritten`. **Produces:**

```kotlin
/** [change] is what bringing it back would do to the Raw contact as it is now; never empty and never about the Favorite. */
data class Version(val kept: Kept, val change: Difference.Changed)
// History, bekommt dafür phone: RestoreAccess und protect (pendingDelete::protect) als Parameter
suspend fun versions(rawIds: List<Long>): List<Version>          // newest first
suspend fun putBack(version: Version): VersionResult
sealed interface VersionResult {
    /** [before] and [after] are for undoing; null if one of them could not be read. */
    data class Done(val before: RawContact?, val after: RawContact?, val hasLostPhoto: Boolean) : VersionResult
    data class NotDone(val reason: WriteResult) : VersionResult
}
```

- [ ] Unit-Tests:

```kotlin
@Test fun `shows what would change compared with now`()          // Nummer A -> B: genau ein Update zurück auf A
@Test fun `a state like the present one is not listed`()         // nach dem Zurücknehmen
@Test fun `the favorite is neither shown nor changed`()
@Test fun `brings back values and photo and leaves unknown rows`()   // Gruppe und fremde Zeile unverändert
@Test fun `the state before that is kept as well`()              // Cause.RESTORE, danach lässt sich B zurückholen
@Test fun `a photo brought back does not count as another one`() // photoWritten gerufen, versions() danach ohne Fotounterschied
@Test fun `nothing is written if the contact has changed since`()    // Conflict über allows
@Test fun `a contact that is about to be deleted is left alone`()
@Test fun `without its photo the rest still comes back`()        // Datei liefert kein Foto: hasLostPhoto
@Test fun `a damaged file is left out`()
```

- [ ] Umsetzen: `changedFrom(0, card, current, photos)?.copy(starred = null)`, danach auf „nichts übrig“ prüfen. `putBack` lädt neu, vergleicht mit `allows`, schreibt über `keeping(Cause.RESTORE, …)` und `phone.update`. Das Foto kommt aus `store.files.photos(file, setOf(0))`.
- [ ] Commit `feat: an earlier state of a contact can be brought back`

### Task 9: Bildschirm „Verlauf“

**Files:** Create: `ui/history/HistoryScreen.kt`, `HistoryViewModel.kt`, `ui/safety/ChangeText.kt`; Modify: `ui/safety/RestoreScreen.kt`, `ui/contact/ContactScreen.kt` (Menü, `onHistory: (Long) -> Unit`), `ui/Navigation.kt`, Strings; Test: `androidTest/ui/history/HistoryViewModelTest.kt`

**Interfaces – Consumes:** `Version`, `History.versions/putBack`, `EditUndo`. **Produces:** `Route.History(rawId: Long)`; `@Composable internal fun ChangeText(changed: Difference.Changed)` samt `Detail` in `ChangeText.kt`, unverändert verschoben.

- [ ] `HistoryScreen`: je Stand eine Karte mit Datum und Uhrzeit, Anlass, bei mehreren Teilen Konto, darunter `ChangeText`, Knopf `history_put_back`. Oben `history_hint`, Leerzustand `history_empty`. Menüpunkt „Verlauf“ in der Kontaktansicht nach „Exportieren“, auch ohne Stände.
- [ ] Zurückholen verlangt das Schreibrecht und läuft in `app.scope`; Knöpfe sind solange gesperrt. Danach zurück zum Kontakt mit `history_done` und „Rückgängig“ (`EditUndo(before, after)`), ohne beide Stände nur die Meldung. Bei `hasLostPhoto` `history_photo_lost`. Bei `Conflict` neu laden und `history_changed` zeigen, sonst `failureText`.
- [ ] Gerätetest: `puttingBackAndUndoLeaveTheContactAsItWas` (Nummer ändern, Stand zurückholen, „Rückgängig“: geänderte Nummer steht wieder da).

| Schlüssel | Deutsch | Englisch |
| --- | --- | --- |
| `history` | Verlauf | History |
| `history_hint` | Frühere Stände aus den letzten 30 Tagen, soweit sie sich von jetzt unterscheiden. Änderungen durch andere Apps und Geräte stehen nicht darin. | Earlier versions from the last 30 days, as far as they differ from now. Changes by other apps and devices are not included. |
| `history_empty` | Es gibt keinen früheren Stand. | There is no earlier version. |
| `history_edit` | Vor dem Bearbeiten am %1$s | Before editing on %1$s |
| `history_merge` | Vor dem Zusammenführen am %1$s | Before merging on %1$s |
| `history_restore` | Vor dem Wiederherstellen am %1$s | Before restoring on %1$s |
| `history_put_back` | Diesen Stand zurückholen | Bring back this version |
| `history_done` | Früherer Stand zurückgeholt | Earlier version brought back |
| `history_photo_lost` | Zurückgeholt, aber ohne das Foto. | Brought back, but without the photo. |
| `history_changed` | Der Kontakt hat sich inzwischen geändert. Bitte prüfe die Unterschiede noch einmal. | The contact has changed meanwhile. Please check the differences again. |

- [ ] Im Emulator: `ZZ Test`-Kontakt zweimal ändern, davon einmal das Foto; beide Stände ansehen, den ältesten zurückholen, zurücknehmen. Deutsch und Englisch, hell und dunkel, Schriftgröße 2.0.
- [ ] Commit `feat: history screen`

## Stufe 4: Abschluss

### Task 10: Aufräumen beim Start, Version, Unterlagen

**Files:** Modify: `ClearContactsApp.kt`, `app/build.gradle.kts`, `README.md`, `GLOSSARY.md`, Kommentare in `res/xml/backup_rules.xml` und `data_extraction_rules.xml`; Create: `docs/adr/0005-trash-and-history-as-card-files.md`; Test: `data/BackupRulesTest.kt` (unverändert)

- [ ] `onCreate` ruft im vorhandenen IO-Block `tidyUp()` beider Ablagen auf, jede für sich abgesichert, damit ein Fehler die andere nicht verhindert.
- [ ] `versionName = "1.1"`, `versionCode` um eins höher als die dann veröffentlichte Fassung.
- [ ] `GLOSSARY.md`: **Trash** aus „Later“ nach „Safety“ verschieben, dazu **Version**: „A **Raw contact** as it was before clearcontacts changed it, kept for 30 days.“ _Avoid_: revision, snapshot.
- [ ] ADR 0005: vCard-Dateien statt Datenbank, die drei Ansätze aus der Spezifikation, die Grenzen und dass Einträge immer neu angelegt und nie zugeordnet werden.
- [ ] README: „It has no trash, no history“ streichen, Abschnitt „Safety copies“ um Papierkorb und Verlauf mit ihren Grenzen ergänzen; der Satz „There is no copy before you edit or delete a single contact“ entfällt.
- [ ] Commit `docs: trash and history`

### Task 11: Gesamtprüfung

- [ ] `.\gradlew.bat testDebugUnitTest lintDebug assembleDebug assembleCheck`. Erwartet: `BUILD SUCCESSFUL`, keine neuen Lint-Meldungen.
- [ ] Gerätetests `TrashDeviceTest`, `HistoryViewModelTest`, `EditHistoryTest` auf `emulator-5582`. Erwartet: alle bestanden.
- [ ] Von Hand mit eigenen `ZZ Test`-Kontakten, im `check`-Build: Kontakt mit Foto löschen und sofort die Home-Taste drücken (weg und im Papierkorb, oder noch da, nie beides nicht); zwei gleichnamige zusammenführen und den gelöschten zurückholen; zwei verknüpfte Teile löschen und zurückholen; TalkBack liest Restzeit und Unterschiede vor.
- [ ] `adb -s emulator-5582 shell dumpsys package eu.clearcontacts.app.check` zeigt kein `INTERNET`.
- [ ] Eigene Testkontakte, Papierkorb und Verlauf der Test-Versionen entfernen, Sprache, Dunkelmodus und Schriftgröße zurückstellen.
- [ ] Bericht nach `C:\Users\localuser\Koofr\05 Projects\clearcontacts\04 Recherche\pruefung-1.1\`, darin offen lassen und nennen: die übrige Gerätetest-Suite (braucht einen Emulator ohne echte Kontakte), Google- und DAVx⁵-Konten, echtes Handy, Android 8 bis 15 und 17.
