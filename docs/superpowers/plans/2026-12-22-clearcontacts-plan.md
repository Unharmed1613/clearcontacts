# clearcontacts Version 1 – Umsetzungsplan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Ein schlichtes Android-Adressbuch, das direkt auf Androids Kontakten arbeitet und nichts zerstört, ohne dass man es vorher sieht.

**Architecture:** Ein Modul `app`. Reine Logik in `core` ohne Android-Klassen, Zugriff auf Androids Kontakte in `data`, Bildschirme in `ui`. `ContactReader` hält alle Kontakte im Arbeitsspeicher, `ContactWriter` ist die einzige schreibende Stelle.

**Tech Stack:** Kotlin, Jetpack Compose, Navigation Compose, DataStore, ez-vcard (vCard 2.1/3.0/4.0), JUnit 4. Kein Room.

**Spec:** `docs/superpowers/specs/2026-12-22-clearcontacts-design.md` (Begriffe: `GLOSSARY.md`, Grundsätze: `docs/adr/`)

## Global Constraints

- `minSdk 26`, `targetSdk 36`, `compileSdk 37.1`, Java 17; Versionen aus `C:\Users\localuser\code\clearsubs\gradle\libs.versions.toml`.
- Paket `eu.clearcontacts.app`, Debug `eu.clearcontacts.app.debug`.
- Berechtigungen nur `READ_CONTACTS`, `WRITE_CONTACTS`, `POST_NOTIFICATIONS`, `RECEIVE_BOOT_COMPLETED`. Nie `INTERNET`, `CALL_PHONE`, `CAMERA`; auch nicht über Bibliotheken.
- Nur `data/ContactWriter.kt` ruft `insert`, `update`, `delete` oder `applyBatch` auf Kontakten auf.
- Jeder neue Rohkontakt bekommt `ACCOUNT_NAME` und `ACCOUNT_TYPE` ausdrücklich, fürs Gerät ausdrücklich `null` oder die Werte aus `RawContacts.getLocalAccountName/Type`.
- Jeder Text in `values/strings.xml` (Englisch) und `values-de/strings.xml`. Code und Kommentare Englisch, Begriffe aus `GLOSSARY.md`.
- Farben nur über `ClearColors`. Tippflächen mindestens 48 dp, jedes Symbol mit Beschreibung für TalkBack.
- **Emulator:** nur `emulator-5580`, immer `adb -s emulator-5580`, vor jedem Tippen die App im Vordergrund prüfen. Für Gradle-Gerätetests `$env:ANDROID_SERIAL = 'emulator-5580'` setzen, sonst laufen sie auch auf dem Handy.
- **Fremde Kontakte:** Im Emulator ist ein Google-Konto mit 36 Kontakten angemeldet. Tests legen eigene Gerätekontakte mit dem Namensanfang `ZZ Test` an, ändern und löschen nur diese und räumen in `@After` auf. In das Google-Konto wird nie dauerhaft geschrieben. Vor Screenshots alle Konten außer dem Gerät ausblenden.
- Das Standardkonto wird nur innerhalb eines Tests umgestellt und in `finally` auf den vorher gelesenen Wert zurückgesetzt.

## Review Focus

1. Kontakt ohne Namen (nur Nummer, nur Firma): erscheint mit Ersatztitel, ist auffindbar und stürzt nicht ab → Task 2.
2. Falsche, kaputte oder abgeschnittene vCard-Datei: Meldung mit Anzahl, kein Absturz, Brauchbares bleibt nutzbar → Task 10.
3. Kontakt wird anderswo gelöscht, während er offen ist: Hinweis und zurück zur Liste, kein leerer Bildschirm → Task 4.
4. Leserecht wird im laufenden Betrieb entzogen: Freigabe-Bildschirm statt leerer Liste → Task 2.
5. Geburtstag in ungewohnter Form (`--05-03`, `19850503`, Freitext): lesbare Formen zählen, der Rest bleibt unverändert als Text stehen → Task 16.

## Dateien

Alle unter `app/src/main/java/eu/clearcontacts/app/`:

| Datei | Aufgabe |
| --- | --- |
| `core/Model.kt` | `AccountRef`, `DataRow`, `RawContact`, `Contact` |
| `core/ContactOrder.kt`, `core/ContactSearch.kt` | Titel, Sortierung, Abschnitte, Suche |
| `core/NoteBlock.kt` | eigene Felder in der Notiz |
| `core/ContactEdit.kt` | Formular ↔ geänderte Datenzeilen |
| `core/VCards.kt` | vCard lesen und schreiben |
| `core/RestoreDiff.kt`, `core/Duplicates.kt`, `core/Merge.kt`, `core/Birthdays.kt` | wie benannt |
| `data/ContactReader.kt`, `data/ContactWriter.kt`, `data/Accounts.kt`, `data/SafetyCopies.kt`, `data/Settings.kt`, `data/PendingDelete.kt`, `data/BulkActions.kt` | Android-Anbindung |
| `reminders/*` | nach dem Muster von clearsubs |
| `ui/<bildschirm>/` | je `…Screen.kt`, `…ViewModel.kt`, bei Bedarf `…Logic.kt` |

Unit-Tests spiegelbildlich unter `app/src/test`, Gerätetests unter `app/src/androidTest`.

**Befehle** (im Repo, PowerShell):
- Unit-Tests: `.\gradlew.bat testDebugUnitTest --tests "<Klasse>"`
- Gerätetests: `$env:ANDROID_SERIAL='emulator-5580'; .\gradlew.bat connectedDebugAndroidTest`
- Installieren: `.\gradlew.bat assembleDebug`, dann `adb -s emulator-5580 install -r app\build\outputs\apk\debug\app-debug.apk`

Jeder Task endet mit grünen Unit-Tests und einem Commit; die Nachricht steht am Ende des Tasks.

---

## Stufe 1: Lesen

### Task 1: Gerüst

**Files:** Create: Gradle-Dateien, Wrapper, `keystore/debug.keystore`, Manifest, `res/`, `MainActivity.kt`, `ui/Navigation.kt`, `ui/Components.kt`, `ui/theme/Theme.kt` nach dem Vorbild von clearsubs; `core/Model.kt`; Test: `core/ModelTest.kt`

**Interfaces – Produces:**

```kotlin
data class AccountRef(val name: String?, val type: String?, val dataSet: String? = null)
/** One row of ContactsContract.Data; values holds data1..data14 that are not null. */
data class DataRow(val id: Long, val mimeType: String, val values: Map<Int, String>, val isPrimary: Boolean = false, val blob: ByteArray? = null)
data class RawContact(val id: Long, val account: AccountRef, val sourceId: String?, val version: Int, val starred: Boolean, val rows: List<DataRow>)
data class Contact(val id: Long, val lookupKey: String, val displayName: String?, val displayNameAlt: String?, val photoUri: String?, val raws: List<RawContact>)
// Typed views, read-only: Contact.phones, emails, addresses, organizations, websites, notes, birthday, isStarred
fun ClearContactsTheme(content: @Composable () -> Unit)
```

`DataRow` vergleicht `blob` nach Inhalt (`equals`/`hashCode` überschreiben).

- [ ] Test `typed views read their mime type`: Kontakt mit Telefon- und Notizzeile, `phones.single()` liefert `data1`, unbekannter MIME-Typ taucht in keiner Ansicht auf, bleibt aber in `rows`. Dazu `rows with equal blobs are equal`. Rot laufen lassen.
- [ ] Projekt anlegen und Modell umsetzen. Symbol aus `C:\Users\localuser\Koofr\05 Projects\clearcontacts\01 Design\icon`. Backup-Regeln: nur `datastore/` einschließen, `files/safety` ist damit draußen.
- [ ] Unit-Tests grün; `.\gradlew.bat assembleDebug` baut; App startet im Emulator.
- [ ] Prüfen: `adb -s emulator-5580 shell dumpsys package eu.clearcontacts.app.debug` zeigt kein `INTERNET`.
- [ ] Commit `feat: project skeleton and contact model`

### Task 2: Lesen, Titel, Sortierung, Freigabe

**Files:** Create: `data/ContactReader.kt`, `data/Settings.kt`, `core/ContactOrder.kt`, `ui/permission/PermissionScreen.kt`; Test: `core/ContactOrderTest.kt`, `androidTest/data/ContactReaderTest.kt`, `androidTest/TestContacts.kt`

**Interfaces – Produces:**

```kotlin
enum class NameOrder { FIRST_LAST, LAST_FIRST }
data class Section(val label: String, val contacts: List<Contact>)
fun Contact.title(order: NameOrder): String?               // name, else organization, phone, email, else null
fun sections(contacts: List<Contact>, sort: NameOrder, locale: Locale): List<Section>   // favorites excluded, "#" last

sealed interface ContactsState { data object Loading; data object NoPermission; data class Ready(val contacts: List<Contact>) }
class ContactReader(context: Context, scope: CoroutineScope) { val state: StateFlow<ContactsState>; fun refresh(); suspend fun load(contactId: Long): Contact? }
class Settings { val sortOrder; val displayOrder; val hiddenAccounts: Flow<Set<String>>; val newContactAccount: Flow<AccountRef?>; /* plus suspend setters */ }
object TestContacts { fun create(name: String, vararg rows: DataRow): Long; fun deleteAll() }
```

- [ ] Unit-Tests:

```kotlin
@Test fun `contact without a name shows company, then number, then email`()
@Test fun `umlauts sort with their base letter in German`()      // Ärger between Anton and Berg, section "A"
@Test fun `digits and symbols go to the last section`()          // "3M" -> "#"
@Test fun `untitled contact is kept and sorts into the last section`()
```

- [ ] `ContactOrder` umsetzen (`java.text.Collator`, Stärke PRIMARY; Abschnitt über Normalisierung NFD und ersten Buchstaben).
- [ ] Gerätetests: `reads all rows of a device contact including unknown mime types`, `emits again after an outside change` (Änderung über `TestContacts`, neuer Wert binnen 5 s).
- [ ] `ContactReader`: `RawContactsEntity` in einem Durchgang lesen, `ContentObserver` mit 300 ms Verzögerung, `SecurityException` ergibt `NoPermission`. Fotos nur als URI, `blob` nur in `load`.
- [ ] `PermissionScreen` mit Begründung; nach zweimaligem Ablehnen führt der Knopf in die App-Einstellungen. `refresh()` bei jedem `onStart`.
- [ ] Prüfen: Rechte mit `pm revoke` entziehen, App öffnen: Freigabe-Bildschirm.
- [ ] Commit `feat: read contacts and sort them`

### Task 3: Liste und Suche

**Files:** Create: `core/ContactSearch.kt`, `ui/list/ListScreen.kt`, `ListViewModel.kt`, `LetterBar.kt`; Test: `core/ContactSearchTest.kt`

**Interfaces – Produces:** `data class SearchHit(val contact: Contact, val foundIn: String?)`; `class SearchIndex(contacts: List<Contact>) { fun find(query: String): List<SearchHit> }`. `foundIn` ist `null`, wenn der Name trifft, sonst der getroffene Text.

- [ ] Unit-Tests:

```kotlin
@Test fun `ignores case and accents`()                      // "muller" finds "Müller"
@Test fun `all words must match, in any field`()            // "anna bremen": name + city
@Test fun `finds numbers in any notation`()                 // "0151 234" finds "+49 151-23456"; "+49151234" finds "0151/23456"
@Test fun `names the field when the name does not match`()  // foundIn == "Messe Bremen"
@Test fun `finds 1 of 2000 contacts in under 50 ms`()
```

Nummern: Trennzeichen weg, führendes `+49`, `0049` oder `0` auf dieselbe Form; die Landesvorwahl kommt als Parameter `countryCode: String` in den `SearchIndex` (Standard aus der Geräteregion).
- [ ] Umsetzen. Liste: Favoriten, Abschnitte mit festem Kopf, Buchstabenleiste rechts (Ziehen springt, für TalkBack ausgeblendet, weil die Abschnitte Überschriften sind), Suchfeld oben, Menü, Plus-Knopf. Leerzustände für „keine Kontakte“, „nichts gefunden“ und „alle Konten ausgeblendet“.
- [ ] Im Emulator mit 30 `ZZ Test`-Kontakten prüfen, hell und dunkel.
- [ ] Commit `feat: contact list with search`

### Task 4: Kontakt und Direktaktionen

**Files:** Create: `ui/contact/ContactScreen.kt`, `ContactViewModel.kt`, `QuickActions.kt`; Test: `ui/contact/QuickActionsTest.kt`

**Interfaces – Produces:** `enum class QuickAction { CALL, MESSAGE, EMAIL, ROUTE }`; `fun quickTargets(contact: Contact): Map<QuickAction, List<String>>` (nur belegte Aktionen, Doppelte entfernt, Primärwert zuerst); `fun intentUri(action: QuickAction, target: String): String`

- [ ] Unit-Tests: `actions without data are missing`, `primary number comes first`, `same number in two accounts is offered once`, `addresses are encoded` (`geo:0,0?q=Hauptstr.%201%2C%20Bremen`), Präfixe `tel:`, `smsto:`, `mailto:`.
- [ ] Umsetzen mit `ACTION_DIAL`, `ACTION_SENDTO`, `ACTION_VIEW`; mehrere Ziele ergeben eine Auswahl, fehlende App eine Meldung. Bei verknüpften Kontakten Konto je Teil. Lange drücken kopiert einen Wert.
- [ ] Verschwindet der Kontakt aus dem Reader: zuerst über `Contacts.lookupContact` suchen (die ID ändert sich beim Verknüpfen), sonst Meldung „Kontakt ist nicht mehr vorhanden“ und zurück. Im Emulator durch Löschen von außen prüfen.
- [ ] Commit `feat: contact screen with quick actions`

## Stufe 2: Schreiben

### Task 5: Konten und `ContactWriter`

**Files:** Create: `data/Accounts.kt`, `data/ContactWriter.kt`; Test: `androidTest/data/ContactWriterTest.kt`, `androidTest/DefaultAccountRule.kt`

**Interfaces – Produces:**

```kotlin
enum class AccountKind { DEVICE, SIM, SYNCED }
data class AccountInfo(val ref: AccountRef, val kind: AccountKind, val label: String, val writable: Boolean, val acceptsNew: Boolean)
class Accounts(context: Context) { suspend fun all(): List<AccountInfo>; suspend fun defaultForNew(): AccountRef?; fun deviceLocked(): Boolean }

sealed interface RowChange { data class Insert(val row: DataRow); data class Update(val row: DataRow); data class Delete(val rowId: Long) }
sealed interface WriteResult { data class Done(val rawId: Long); data object Conflict; data object DeviceLocked; data object Rejected; data class Failed(val cause: Exception) }
class ContactWriter(resolver: ContentResolver, accounts: Accounts) {
    suspend fun create(account: AccountRef, rows: List<DataRow>, starred: Boolean = false): WriteResult
    suspend fun update(raw: RawContact, changes: List<RowChange>): WriteResult   // asserts raw.version
    suspend fun delete(rawIds: List<Long>): WriteResult
    suspend fun setStarred(contactId: Long, starred: Boolean): WriteResult
    suspend fun setLinked(rawIds: List<Long>, linked: Boolean): WriteResult
    suspend fun setPhoto(rawId: Long, jpeg: ByteArray?): WriteResult
}
```

- [ ] Gerätetests:

```kotlin
@Test fun createsInDeviceAccountOnly()                 // account_type is null after create
@Test fun updateKeepsUnknownRows()                     // own mime type still there, identical
@Test fun updateAfterOutsideChangeIsConflict()         // nothing written
@Test fun createOnDeviceIsLockedWhileDefaultIsCloud()  // WriteResult.DeviceLocked, raw contact count unchanged
@Test fun editAndDeleteOnDeviceWorkWhileDefaultIsCloud()
@Test fun unlinkSeparatesLinkedContactsAgain()
```

- [ ] `DefaultAccountRule`: ab API 36, liest den Zustand, setzt ihn über `getUiAutomation().adoptShellPermissionIdentity("android.permission.SET_DEFAULT_ACCOUNT_FOR_CONTACTS", …)` und Reflexion auf `RawContacts.DefaultAccount.setDefaultAccountForNewContacts`, stellt ihn in `finally` zurück. Diese Tests brauchen `adb -s emulator-5580 shell am instrument -w --no-hidden-api-checks -e class … eu.clearcontacts.app.debug.test/androidx.test.runner.AndroidJUnitRunner`; ohne die Option überspringen sie sich mit `assumeTrue`.
- [ ] Umsetzen. `applyBatch` je Kontakt, davor `newAssertQuery` auf `RawContacts.VERSION`. `OperationApplicationException` aus dieser Prüfung wird `Conflict`. `IllegalArgumentException` beim Anlegen wird `DeviceLocked` bei Gerät und SIM, sonst `Rejected`. `deviceLocked()` ist unter API 36 immer `false`. Schreibbarkeit über `ContentResolver.getSyncAdapterTypes()` und `supportsUploading()`.
- [ ] Commit `feat: single write path for contacts`

### Task 6: Eigene Felder

**Files:** Create: `core/NoteBlock.kt`; Test: `core/NoteBlockTest.kt`

**Interfaces – Produces:** `data class CustomField(val label: String, val value: String)`; `data class ParsedNote(val text: String, val fields: List<CustomField>)`; `object NoteBlock { const val MARKER = "[clearcontacts]"; fun parse(note: String): ParsedNote; fun write(text: String, fields: List<CustomField>): String }`

- [ ] Unit-Tests:

```kotlin
@Test fun `reads fields after the marker`()          // "Hallo\n\n[clearcontacts]\nKundennummer: 12345"
@Test fun `splits at the first colon`()              // "Web: https://a.de" -> "https://a.de"
@Test fun `line without a colon becomes note text and is not lost`()
@Test fun `note without marker is all text`()        // "Tel: 123" stays text
@Test fun `accepts CRLF and spaces around the marker`()
@Test fun `no fields means no block`()
@Test fun `write then parse returns the same`()
@Test fun `line breaks in a value and colons in a label are replaced`()   // by a space
@Test fun `second marker merges into one block`()
```

- [ ] Umsetzen, grün, Commit `feat: custom fields in the note`

### Task 7: Anlegen und Bearbeiten

**Files:** Create: `core/ContactEdit.kt`, `ui/edit/EditScreen.kt`, `EditViewModel.kt`, `ui/accounts/AccountsScreen.kt`, `ui/accounts/AccountPicker.kt`, `ui/UndoHost.kt`; Test: `core/ContactEditTest.kt`

**Interfaces – Produces:** `data class EditForm(...)` mit Namensteilen, Firma, Position, `phones`, `emails`, `addresses`, `websites` (je Zeilen-ID, Wert, Typ, eigene Bezeichnung), `birthday`, `note`, `fields`; `fun RawContact.toForm(): EditForm`; `fun changes(before: RawContact, form: EditForm): List<RowChange>`; `fun inverse(before: RawContact, after: RawContact): List<RowChange>`

- [ ] Unit-Tests: `unchanged form yields no changes`, `changed number updates only that row`, `emptied value deletes its row`, `unknown columns of a changed row survive`, `unchanged note is not rewritten` (auch bei CRLF), `inverse restores the old values`, `custom type label is kept`.
- [ ] Umsetzen. Ein verknüpfter Kontakt wird je Rohkontakt bearbeitet, nicht schreibbare Teile sind nur zu sehen. Ein leerer neuer Kontakt lässt sich nicht speichern.
- [ ] `AccountPicker`: gesperrtes Gerät ausgegraut mit dem Satz aus der Spezifikation; fragt beim ersten Anlegen, wenn es kein Standardkonto gibt. `AccountsScreen` blendet Konten ein und aus.
- [ ] Bei `Conflict`: „Der Kontakt wurde inzwischen geändert“ mit „Neu laden“ und „Weiter bearbeiten“. Nachfrage beim Verlassen mit Änderungen. „Rückgängig“ nach dem Speichern über `inverse`; Schreibrecht erst hier anfragen.
- [ ] Im Emulator einen Gerätekontakt anlegen, ändern, zurücknehmen; Drehen des Geräts behält die Eingaben.
- [ ] Commit `feat: create and edit contacts`

### Task 8: Löschen mit Verzögerung

**Files:** Create: `data/PendingDelete.kt`; Modify: Liste, Kontakt, `MainActivity.kt`; Test: `data/PendingDeleteTest.kt`

**Interfaces – Produces:** `class PendingDelete(scope: CoroutineScope, delayMs: Long = 8_000, delete: suspend (List<Long>) -> WriteResult) { val hidden: StateFlow<Set<Long>>; val failures: SharedFlow<WriteResult>; fun request(rawIds: List<Long>); fun undo(); fun commitNow() }`

- [ ] Unit-Tests mit virtueller Zeit (`coroutines-test`): `deletes after 8 seconds, not before`, `undo deletes nothing`, `commitNow deletes at once and only once`, `a second request commits the first`, `failed delete shows the contact again`.
- [ ] Umsetzen im Scope der `Application`. `MainActivity.onStop` ruft `commitNow()`, außer bei `isChangingConfigurations`. Die Nachfrage nennt bei verknüpften Kontakten alle betroffenen Konten. TalkBack: Frist über `AccessibilityManager.getRecommendedTimeoutMillis` verlängern.
- [ ] Im Emulator: Löschen und Rückgängig, Löschen und Home-Taste, Löschen und `am force-stop` direkt danach (nach `onStop` ist der Kontakt weg, ohne `onStop` noch da).
- [ ] Commit `feat: delete with undo`

### Task 9: Foto

**Files:** Create: `ui/photo/CropScreen.kt`, `ui/photo/CropMath.kt`, `ui/ContactPhoto.kt`, `res/xml/file_paths.xml`; Test: `ui/photo/CropMathTest.kt`

**Interfaces – Produces:** `fun cropRect(imageW: Int, imageH: Int, view: Int, scale: Float, offsetX: Float, offsetY: Float): Rect4` (`data class Rect4(left, top, right, bottom: Int)`)

- [ ] Unit-Tests: Ausschnitt bleibt quadratisch und im Bild, auch bei extremem Verschieben; ungezoomtes Hochformat ergibt die Mitte.
- [ ] Umsetzen: Photo Picker und `ACTION_IMAGE_CAPTURE` mit `FileProvider`, Ausgabe höchstens 720 × 720 JPEG, EXIF-Drehung beachten, große Bilder verkleinert laden. Temporäre Dateien danach löschen. Ohne Foto: Anfangsbuchstabe.
- [ ] Commit `feat: contact photos`

## Stufe 3: vCard und Sicherung

### Task 10: vCard lesen und schreiben

**Files:** Create: `core/VCards.kt`; Test: `core/VCardsTest.kt`, `src/test/resources/vcf/*.vcf` (erfundene Personen)

**Interfaces – Produces:**

```kotlin
data class CardMeta(val account: AccountRef?, val starred: Boolean, val linkGroup: String?, val rawId: Long?)
data class Card(val rows: List<DataRow>, val meta: CardMeta?)
data class ParseResult(val cards: List<Card>, val broken: Int)
object VCards { fun read(input: InputStream): ParseResult; fun write(raws: List<RawContact>, out: OutputStream, withMeta: Boolean) }
```

`withMeta` schreibt `X-CLEARCONTACTS-ACCOUNT`, `-STARRED`, `-LINK`, `-RAWID`. Nur Sicherungen nutzen es, damit der Kontoname nie in eine geteilte Datei gerät.

- [ ] Unit-Tests: Hin und zurück für alle Felder aus Task 7 samt Foto, Umlauten, Emoji und Notizblock; Lesen von 2.1 (Quoted-Printable, `CHARSET=ISO-8859-1`), 3.0 und 4.0; `broken card is counted, the others are read`; `cut off file keeps the complete cards`; `a jpeg or empty file yields no cards and does not throw`; `export contains no X-CLEARCONTACTS line`.
- [ ] Umsetzen mit ez-vcard (Maven Central, neueste stabile Version prüfen; `jsoup`, `freemarker` und `jackson` ausschließen). `assembleRelease` baut mit R8, die Keep-Regeln werden bei Bedarf ergänzt.
- [ ] Commit `feat: vCard reading and writing`

### Task 11: Sicherungen

**Files:** Create: `data/SafetyCopies.kt`, `ui/safety/SafetyScreen.kt`; Test: `data/SafetyCopiesTest.kt`

**Interfaces – Produces:** `data class SafetyCopy(val file: File, val createdAt: Instant, val reason: Reason, val contacts: Int)`; `enum class Reason { IMPORT, MERGE, MOVE, RESTORE }`; `class SafetyCopies(dir: File, load: suspend () -> List<RawContact>) { suspend fun create(reason: Reason, keep: SafetyCopy? = null): Result<SafetyCopy>; fun list(): List<SafetyCopy>; fun read(copy: SafetyCopy): ParseResult }`

- [ ] Unit-Tests: `keeps the last three`, `keeps the copy being restored even if it is the oldest`, `failed write leaves no file and no copy lost`, `copy with a wrong contact count is rejected`.
- [ ] Umsetzen: in `filesDir/safety` als `.tmp` schreiben, zurücklesen, Anzahl vergleichen, umbenennen, erst dann alte löschen. `load` liefert alle Konten, auch ausgeblendete, mit Fotos und kontaktweise, damit der Speicher reicht. Die Liste zeigt Datum, Anlass und Anzahl; „Teilen“ exportiert ohne Zusatzzeilen.
- [ ] Commit `feat: automatic safety copies`

### Task 12: Import und Export

**Files:** Create: `data/BulkActions.kt`, `ui/transfer/ImportScreen.kt`, `ExportActions.kt`, `ui/BulkResult.kt`; Modify: Manifest (`ACTION_VIEW` für `text/x-vcard`, `text/vcard`); Test: `androidTest/data/ImportTest.kt`

**Interfaces – Produces:** `data class BulkResult(val done: Int, val failed: List<Failure>)`; `data class Failure(val title: String, val reason: WriteResult)`; `class BulkActions(...) { suspend fun import(cards: List<Card>, target: AccountRef, onProgress: (Int) -> Unit): Result<BulkResult> }`. `Result.failure` heißt: Die Sicherung gelang nicht, nichts wurde geändert.

- [ ] Gerätetests: `importWritesNothingWhenSafetyCopyFails`, `importReportsPartialFailure`, `importedContactsGoToTheChosenAccount`.
- [ ] Umsetzen. Vorschau mit Anzahl, kaputten Einträgen und Zielkonto; mögliche Duplikate kommen in Task 14 dazu. Export über `CreateDocument` und Teilen, für einen Kontakt oder alle sichtbaren. Eine Aktion läuft im Scope der `Application` weiter, wenn man den Bildschirm verlässt.
- [ ] Commit `feat: import and export`

### Task 13: Wiederherstellen

**Files:** Create: `core/RestoreDiff.kt`, `ui/safety/RestoreScreen.kt`; Modify: `BulkActions.kt`; Test: `core/RestoreDiffTest.kt`, `androidTest/data/RestoreTest.kt`

**Interfaces – Produces:** `sealed interface Difference { data class Missing(val card: Card); data class Changed(val card: Card, val current: RawContact, val changes: List<RowChange>) }`; `fun restoreDiff(copy: List<Card>, current: List<RawContact>): List<Difference>`; `suspend fun BulkActions.restore(chosen: List<Difference>, using: SafetyCopy, missingDeviceTarget: AccountRef?): Result<BulkResult>`

Zuordnung: gleiche Rohkontakt-ID im selben Konto, sonst gleicher Name mit gleicher Nummer oder E-Mail im selben Konto.

- [ ] Unit-Tests: `unchanged contact is not listed`, `contact newer than the copy is never listed`, `changed contact lists only its differences`, `re-created contact is matched by name and number`, `unknown rows are not reported as removed`.
- [ ] Gerätetests: `restoresADeletedContact`, `lockedDeviceContactIsNotMovedSilently` (ohne `missingDeviceTarget` ein `Failure` mit `DeviceLocked`).
- [ ] Umsetzen: nichts vorausgewählt, Vorschau alt gegen neu, vorher neue Sicherung mit `keep = using`, Verknüpfungen über `linkGroup`.
- [ ] Commit `feat: restore from a safety copy`

## Stufe 4: Aufräumen

### Task 14: Duplikate

**Files:** Create: `core/Duplicates.kt`, `core/Merge.kt`, `ui/duplicates/DuplicatesScreen.kt`, `PairScreen.kt`; Modify: `BulkActions.kt`, `ImportScreen.kt`, `Settings.kt`; Test: `core/DuplicatesTest.kt`, `core/MergeTest.kt`, `androidTest/data/MergeTest.kt`

**Interfaces – Produces:** `enum class MatchReason { PHONE, EMAIL, NAME }`; `data class DuplicatePair(val a: Contact, val b: Contact, val reasons: Set<MatchReason>)`; `fun findDuplicates(contacts: List<Contact>, dismissed: Set<String>, countryCode: String): List<DuplicatePair>`; `data class MergePlan(val keep: RawContact, val remove: RawContact, val changes: List<RowChange>, val choices: List<Choice>)`; `data class Choice(val mimeType: String, val a: DataRow, val b: DataRow)`; `fun mergePlan(a: RawContact, b: RawContact): MergePlan`; `suspend fun BulkActions.merge(plan: MergePlan, chosen: Map<String, DataRow>, session: CleanupSession): WriteResult`; `class CleanupSession` hält die eine Sicherung der Aufräumrunde.

- [ ] Unit-Tests Suche: gleiche Nummer in anderer Schreibweise, E-Mail ohne Rücksicht auf Großschreibung, Name ohne Akzente; `linked contacts are not suggested`; `dismissed pair stays away`; `empty names never match`; `2000 contacts in under one second` (über Schlüssel gruppieren, nicht jeden mit jedem vergleichen).
- [ ] Unit-Tests Zusammenführen: `the fuller contact stays`, `equal values appear once`, `different names, birthdays and photos become choices`, `notes are joined and custom fields form one block`, `unknown rows of the removed contact are carried over`, `groups are carried over`, `different accounts throw IllegalArgumentException`.
- [ ] Gerätetests: `mergeWritesAndDeletesTogether` (ein `applyBatch`), `mergeStopsWhenEitherContactChanged`, `oneSafetyCopyPerSession` (vier Paare, eine Datei), `noMergeWithoutSafetyCopy`.
- [ ] Umsetzen. Verknüpfen ist der Hauptknopf, Zusammenführen erscheint nur im selben schreibbaren Konto. „Verknüpfung trennen“ steht im Menü des Kontakts. Die Import-Vorschau nennt mögliche Duplikate.
- [ ] Commit `feat: find, link and merge duplicates`

### Task 15: Verschieben

**Files:** Create: `ui/move/MoveScreen.kt`; Modify: `BulkActions.kt`; Test: `androidTest/data/MoveTest.kt`

**Interfaces – Produces:** `fun notCarried(raw: RawContact): List<String>` (Gruppen und unbekannte MIME-Typen); `suspend fun BulkActions.move(raws: List<RawContact>, target: AccountRef): Result<BulkResult>`

- [ ] Gerätetests mit einem eigenen Testkonto (`AccountManager`, Authenticator nur im `androidTest`-Manifest) statt Google: `moveKeepsAllKnownFieldsAndThePhoto`, `originalStaysWhenVerificationFails`, `originalStaysWhenItChangedMeanwhile`, `moveToLockedDeviceChangesNothing`.
- [ ] Umsetzen in der Reihenfolge der Spezifikation: Sicherung, anlegen, zurücklesen, vergleichen, löschen. Scheitert Vergleich oder Löschen, wird der neue Kontakt wieder entfernt. War der Kontakt verknüpft, wird die Verknüpfung erneuert.
- [ ] Commit `feat: move contacts between accounts`

## Stufe 5: Geburtstage und Abschluss

### Task 16: Geburtstage

**Files:** Create: `core/Birthdays.kt`, `ui/birthdays/BirthdaysScreen.kt`, `ui/settings/SettingsScreen.kt`, `reminders/*`; Modify: Manifest, `Settings.kt`; Test: `core/BirthdaysTest.kt`, `reminders/DailyAlarmTest.kt`

**Interfaces – Produces:** `data class Birthday(val month: Int, val day: Int, val year: Int?)`; `fun parseBirthday(text: String): Birthday?`; `data class Upcoming(val contact: Contact, val date: LocalDate, val turns: Int?)`; `fun upcoming(contacts: List<Contact>, today: LocalDate): List<Upcoming>`; `fun ownReminderActive(userChoice: Boolean?, clearDaysInstalled: Boolean): Boolean`

- [ ] Unit-Tests: `1985-05-03`, `--05-03`, `19850503` und `1985-05-03T00:00:00Z` lesbar, `im Mai`, `2023-02-30` und Leeres ergeben `null`; 29.02. fällt 2027 auf den 28.02. und 2028 auf den 29.02.; heute steht vorn; ohne Jahr kein Alter; ein Jahr in der Zukunft ergibt kein Alter; verknüpfter Kontakt mit zwei gleichen Geburtstagen erscheint einmal; die Erinnerung ist ohne Wahl aus, und ist cleardays installiert, bleibt sie es, bis der Nutzer sie ausdrücklich einschaltet.
- [ ] Umsetzen; Alarm, Boot-Empfänger und Benachrichtigungsrecht nach dem Muster von clearsubs, Standard 9:00 Uhr. `<queries>` für `eu.cleardays.app` und `.debug` (Paketname vor dem Bau in den Unterlagen von cleardays prüfen). Unlesbare Geburtstage stehen im Kontakt als Text.
- [ ] Im Emulator eine Erinnerung mit einem `ZZ Test`-Kontakt auslösen; Tippen öffnet den Kontakt.
- [ ] Commit `feat: birthdays with reminder`

### Task 17: Abschluss

**Files:** Create: `ui/info/InfoScreen.kt` (Version, Lizenz, Hinweis zu DAVx⁵ und Nextcloud, Lizenz von ez-vcard); Modify: `README.md`; Test: `androidTest/BigListTest.kt`

- [ ] `BigListTest`: 2.000 `ZZ Test`-Kontakte im Gerätespeicher, Liste bereit in unter 3 s, danach alle wieder gelöscht.
- [ ] Alle Bildschirme prüfen: Englisch und Deutsch, hell und dunkel, Schriftgröße 200 %, TalkBack, Querformat, Tastatur offen. Systemeinstellungen danach zurückstellen.
- [ ] `.\gradlew.bat testDebugUnitTest lintDebug assembleRelease` ohne Fehler; Rechte im Release-Manifest gegen die Global Constraints prüfen; `grep -rE "applyBatch|\.insert\(|\.delete\(" app/src/main` trifft Kontakte nur in `ContactWriter.kt`.
- [ ] Außerhalb des Repos `clearcontacts-funktionen.md`, `clearcontacts-changelog.md` und `clearcontacts.md` nachziehen.
- [ ] Commit `docs: describe version 1`

## Vor der Veröffentlichung noch offen

- Weg des Notizblocks über Google und DAVx⁵. Bis dahin darf keine Version erscheinen, weil sich das Format danach kaum noch ändern lässt. Braucht ein Google-Testkonto oder Timos Zustimmung für einen Testkontakt.
- Android 8 bis 15: mindestens ein Durchlauf der Gerätetests auf einem eigenen, zusätzlichen Emulator.
- Anlegen in einem zweiten Cloud-Konto, das nicht Standard ist.
