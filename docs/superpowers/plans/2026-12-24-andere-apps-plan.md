# clearcontacts 1.2: Aus anderen Apps speichern und auswählen – Umsetzungsplan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Andere Apps können über clearcontacts Kontakte anlegen, ergänzen, auswählen, anzeigen und bearbeiten lassen.

**Architecture:** Eine eigene `RequestActivity` nimmt die Aufrufe an und zeigt die vorhandenen Bildschirme `ListScreen` und `EditScreen`. `core/Prefill.kt` bringt übergebene Angaben ohne Android-Klassen ins Formular, `request/Requests.kt` übersetzt Intents. Nur das Anzeigen läuft über `MainActivity`.

**Tech Stack:** Kotlin, Jetpack Compose, JUnit 4, coroutines-test. Keine neue Bibliothek.

**Spec:** `docs/superpowers/specs/2026-12-24-andere-apps-design.md` (Begriffe: `GLOSSARY.md`, Grundsätze: `docs/adr/`)

## Global Constraints

- Zweig `version-1.2`, abgezweigt von `version-1.1`. Push nur nach Rückfrage.
- Keine neue Berechtigung, kein `INTERNET`. `minSdk 26`, `targetSdk 36`.
- Nur `data/ContactWriter.kt` ruft `insert`, `update`, `delete` oder `applyBatch` auf Kontakten auf. Ohne Tipp auf „Speichern“ wird nichts geschrieben.
- Leserecht (`FLAG_GRANT_READ_URI_PERMISSION`) nur bei der Auswahl und nur für das Ausgewählte, nie nach dem Speichern.
- Kein `GET_CONTENT`, kein `ACTION_PICK_CONTACTS`.
- Jeder Text in `values/strings.xml` (Englisch) und `values-de/strings.xml`. Code und Kommentare Englisch, Begriffe aus `GLOSSARY.md`.
- Farben nur über `clearColors`. Tippflächen mindestens 48 dp, jedes Symbol mit Beschreibung für TalkBack.
- Keine Kontaktdaten und keine Intent-Inhalte ins Log, auch nicht in Fehlermeldungen von Tests.
- **Emulator:** nur `emulator-5582`, immer `adb -s emulator-5582`, für Gradle `$env:ANDROID_SERIAL = 'emulator-5582'`. Dort ist das Google-Konto des Owners angemeldet: Kontakte darin nie ändern oder löschen. Nur eigene Gerätekontakte namens `ZZ Test`, danach wieder löschen. Vor dem Tippen prüfen, welche App vorn ist.
- In Androids App-Auswahl immer „Nur einmal“ tippen, nie „Immer“: Der Standard des Owners bleibt, wie er ist.
- Nur die hier genannten Gerätetest-Klassen starten, **nie die ganze Suite**. Steht das Standardkonto auf Google, den Owner fragen, nicht umstellen.
- Jeder Task endet mit grünen Unit-Tests (`.\gradlew.bat testDebugUnitTest`) und einem Commit. Schrittweise mit `--tests "<Klasse>"`.

## Review Focus

1. Die andere App übergibt formatierten Text (`CharSequence` statt `String`): Der Wert kommt trotzdem an → Task 3.
2. Der Aufruf nennt keinen Typ, nur `content://com.android.contacts/contacts`: Die Auswahl weiß trotzdem, was gesucht ist → Task 1.
3. Die übergebene Nummer steht schon im Kontakt, nur anders geschrieben („0151…“ und „+49 151…“): kein Doppel → Task 2.
4. Der Kontakt wird während des Ergänzens woanders geändert, und man wählt „neu laden“: Die übergebene Nummer steht weiter im Formular → Task 4.
5. Eine vCard aus einer Kontakte-App hat dieselbe Herkunft (`com.android.contacts`) wie ein Kontakt: Sie öffnet weiter den Import → Task 6.

## Dateien

Alle unter `app/src/main/java/eu/clearcontacts/app/`, Tests spiegelbildlich unter `app/src/test`:

| Datei | Aufgabe |
| --- | --- |
| `core/Picking.kt` (neu) | was sich auswählen lässt, welche Angaben eines Kontakts infrage kommen |
| `core/Prefill.kt` (neu) | übergebene Angaben ins Formular bringen |
| `request/Requests.kt` (neu) | Intent lesen, Ergebnis bauen |
| `request/RequestActivity.kt` (neu) | Einstieg für andere Apps |
| `ui/request/RequestNavHost.kt` (neu) | Liste, Rückfragen, Formular für eine Anfrage |
| `ui/list/ListScreen.kt`, `ListViewModel.kt` | Titel, Filter, Zeile „Neuer Kontakt“ |
| `ui/edit/EditViewModel.kt`, `EditScreen.kt` | nehmen übergebene Angaben an |
| `ui/contact/ContactScreen.kt` | `PartDialog` wird `internal` |
| `MainActivity.kt`, `ui/Navigation.kt` | Anzeigen (Stufe 3) |

---

## Stufe 1: Auswählen

### Task 1: Anfrage lesen, Auswahl zurückgeben

**Files:** Create: `core/Picking.kt`, `request/Requests.kt`, `request/RequestActivity.kt`, `ui/request/RequestNavHost.kt`; Modify: `ui/list/ListScreen.kt`, `ui/list/ListViewModel.kt`, `AndroidManifest.xml`, Strings; Test: `core/PickingTest.kt`, `androidTest/request/PickTest.kt`

**Interfaces – Consumes:** `phoneValue`, `ListScreen`, `PermissionScreen`, `ChoiceDialog`. **Produces:**

```kotlin
// core/Picking.kt
enum class PickKind(val mimeType: String?) { CONTACT(null), PHONE(MimeTypes.PHONE), EMAIL(MimeTypes.EMAIL), ADDRESS(MimeTypes.ADDRESS) }
/** By the type of an ACTION_PICK, such as vnd.android.cursor.dir/phone_v2; null for any other. */
fun pickKind(type: String?): PickKind?
/** What the user can choose from: the primary one first, none without a value, the same one only once. Empty for [PickKind.CONTACT]. */
fun pickRows(contact: Contact, kind: PickKind, countryCode: String): List<DataRow>
/** Whether [contact] is listed. */
fun isPickable(contact: Contact, kind: PickKind): Boolean

// request/Requests.kt
sealed interface Request { data class Pick(val kind: PickKind) : Request }   // Tasks 5 and 6 add more
/** Null for what clearcontacts does not answer. */
fun Context.requestOf(intent: Intent): Request?
/** The result for a picked Contact or, with [row], for one of its values. Null if the Contact is gone. Off the main thread. */
suspend fun Context.pickResult(contact: Contact, row: DataRow?): Intent?

// ListViewModel: @JvmOverloads constructor(application, saved, private val accepts: (Contact) -> Boolean = { true })
// ListScreen, new parameters after onOpenContact:
//   title: String? = null, onBack: (() -> Unit)? = null, @StringRes emptyText: Int = R.string.empty_contacts
```

- [ ] **Zuerst die offene Frage klären:** auf `emulator-5582` in der Telefon-App den Ablauf „Zu Kontakten hinzufügen“ bis zum nächsten Bildschirm öffnen, ohne etwas zu speichern, und mit `adb -s emulator-5582 shell dumpsys activity activities` nachsehen, welcher Aufruf (`act=`, `typ=`, `cmp=`) entsteht. Nur den Aufruf notieren, keine Nummern. Steht dort nach Androids Auflösung zwangsläufig Google Kontakte, weil es die einzige App ist, entscheidet erst die Wiederholung nach Task 5. Öffnet die App Google Kontakte ausdrücklich (Paket im Aufruf), den Owner vor Stufe 2 fragen.
- [ ] Unit-Tests `PickingTest`:

```kotlin
@Test fun `the type says what is looked for`()      // dir/contact, dir/phone_v2, dir/email_v2, dir/postal-address_v2; "image/*", "*/*" und null -> null
@Test fun `the default number comes first`()
@Test fun `one number in two linked parts is offered once`()   // "0151 234" und "+49 151 234", Vorwahl "49" -> 1 Zeile
@Test fun `the same number with another extension is another one`()   // "0421 1,12" und "0421 1,13" -> 2 Zeilen
@Test fun `a contact with only blank numbers is not listed`()  // isPickable == false
@Test fun `every contact can be picked as a whole`()
```

- [ ] Rot laufen lassen, `core/Picking.kt` umsetzen, grün. E-Mails werden klein geschrieben und getrimmt verglichen, Adressen ohne Zeilenumbrüche.
- [ ] `requestOf`: Typ über `intent.resolveType(contentResolver)`, weil viele Apps nur die Adresse `Contacts.CONTENT_URI` oder `Phone.CONTENT_URI` nennen.
- [ ] `pickResult`: ohne `row` `Contacts.getLookupUri(contentResolver, <Contacts.CONTENT_URI/id>)`, mit `row` `ContentUris.withAppendedId(Data.CONTENT_URI, row.id)`; dazu `FLAG_GRANT_READ_URI_PERMISSION`, keine Schreib- oder Dauerrechte.
- [ ] Manifest: `RequestActivity`, `exported="true"`, `windowSoftInputMode="adjustResize"`, `launchMode` nicht gesetzt (nur so kommt das Ergebnis an). Filter `ACTION_PICK`, Kategorie `DEFAULT`, Typen `vnd.android.cursor.dir/contact`, `…/phone_v2`, `…/email_v2`, `…/postal-address_v2`.
- [ ] `RequestActivity`: `setResult(RESULT_CANCELED)` zu Beginn; `requestOf(intent) == null` beendet sofort. `onStart` ruft `app.reader.refresh()`. Ohne Lesezugriff `PermissionScreen`, danach weiter mit der Anfrage.
- [ ] `RequestNavHost` zeigt für `Pick` die Liste mit `accepts = { isPickable(it, kind) }`. `ListViewModel` wendet `accepts` nach `withoutAccounts` an; `allHidden` wird davor bestimmt. Eine Zeile: sofort zurückgeben. Mehrere: `ChoiceDialog` mit Bezeichnung und Wert. `pickResult` null: Toast `contact_gone`, Liste bleibt. Ein zweiter Tipp während der Rückgabe zählt nicht.

| Schlüssel | Deutsch | Englisch |
| --- | --- | --- |
| `pick_contact` | Kontakt auswählen | Choose a contact |
| `pick_empty_phone` | Kein Kontakt hat eine Telefonnummer. | No contact has a phone number. |
| `pick_empty_email` | Kein Kontakt hat eine E-Mail-Adresse. | No contact has an email address. |
| `pick_empty_address` | Kein Kontakt hat eine Adresse. | No contact has an address. |

(Titel sonst: vorhandene `choose_number`, `choose_email`, `choose_address`.)

- [ ] Gerätetest `PickTest`: Start mit `Instrumentation.startActivitySync` und `setClass(app, RequestActivity::class.java)`, Kontakte über `TestContacts`:

```kotlin
@Test fun aContactUriWithoutTypeIsAPickOfContacts()      // requestOf(Intent(ACTION_PICK, Contacts.CONTENT_URI)) == Pick(CONTACT); Phone.CONTENT_URI -> PHONE
@Test fun theResultLeadsToThePickedNumber()              // pickResult(...).data gelesen: Phone.NUMBER ist die gewählte Nummer
@Test fun theResultOnlyAllowsReading()                   // flags: READ ja, WRITE, PERSISTABLE und PREFIX nein
@Test fun whateverIsNotAnsweredClosesAtOnce()            // Intent ohne Aktion: isFinishing
```

Start mit `.\gradlew.bat connectedDebugAndroidTest "-Pandroid.testInstrumentationRunnerArguments.class=eu.clearcontacts.app.request.PickTest"`. Erwartet: 4 bestanden.

- [ ] Commit `feat: other apps can have a contact or a number chosen`

## Stufe 2: Anlegen und ergänzen

### Task 2: Angaben ins Formular bringen

Reine Logik ohne Android.

**Files:** Create: `core/Prefill.kt`; Test: `core/PrefillTest.kt`

**Interfaces – Consumes:** `EditForm`, `FormRow`, `toForm`, `newRowId`, `phoneValue`. **Produces:**

```kotlin
/** What another app hands over. [isIncomplete] if it had more than the form can take or than could be read. */
data class Prefill(val rows: List<DataRow>, val isIncomplete: Boolean = false)
enum class PrefillNote { PARTIAL, KNOWN }
/** [note] is null if there is nothing to say. */
data class Prefilled(val form: EditForm, val note: PrefillNote?)
fun EditForm.with(prefill: Prefill, countryCode: String): Prefilled
/** "Muster, Anna" and "Anna Maria Muster" -> first and last name; a single word is the first name. */
internal fun splitName(whole: String): Pair<String, String>
```

- [ ] Unit-Tests:

```kotlin
@Test fun `an empty form takes everything`()        // Name, 2 Nummern mit Typ, E-Mail, Adresse, Firma, Position, Website, Geburtstag, Notiz
@Test fun `the empty rows of a new contact give way`()     // eine übergebene Nummer: genau 1 Zeile, E-Mail behält ihre leere
@Test fun `a full name is split`()                  // "Anna Maria Muster", "Muster, Anna", "Anna", " " -> ("","")
@Test fun `a name in parts stays as it is`()        // Spalten 2 und 3 gefüllt
@Test fun `a new number is added and the others stay`()
@Test fun `a number that is there already is not added`()  // "0151 234" vorhanden, "+49151234" übergeben, Vorwahl "49" -> KNOWN
@Test fun `the same number twice is added once`()
@Test fun `an existing company is not replaced`()   // andere Firma übergeben -> Formular unverändert, PARTIAL
@Test fun `another name is ignored without a word`()       // note == null, wenn eine neue Nummer dazukam
@Test fun `the note is appended once`()             // "alt" + "neu" -> "alt\nneu"; steht "neu" schon darin: unverändert
@Test fun `custom fields in the note become custom fields`()   // Block [clearcontacts] in der übergebenen Notiz
@Test fun `new rows never have the id of an existing one`()    // alle Ids der neuen Zeilen < 0 und verschieden
@Test fun `what the form does not know is told`()   // MESSENGER-Zeile -> PARTIAL
```

- [ ] Umsetzen: aus `prefill.rows` mit fortlaufend negativen Ids einen `RawContact` bauen und `toForm()` nutzen, danach zusammenführen. `PARTIAL` gilt vor `KNOWN`. Das Foto zählt als nicht übernommen.
- [ ] Commit `feat: a form can be filled in with what another app hands over`

### Task 3: Angaben aus dem Intent lesen

**Files:** Modify: `request/Requests.kt`; Test: `androidTest/request/PrefillExtrasTest.kt` (`Bundle` und `ContentValues` gibt es in Unit-Tests nicht)

**Interfaces – Consumes:** `Prefill`. **Produces:** `internal fun prefillOf(extras: Bundle?): Prefill`

- [ ] Gerätetests (schreiben nichts, legen keine Kontakte an):

```kotlin
@Test fun allThreeNumbersComeWithTheirTypes()       // PHONE, SECONDARY_PHONE, TERTIARY_PHONE; Typ als Int
@Test fun aTypeInWordsIsAnOwnLabel()                // PHONE_TYPE = "Ferienhaus" -> Spalte 2 "0", Spalte 3 "Ferienhaus"
@Test fun formattedTextIsTaken()                    // SpannableString als PHONE und NAME
@Test fun dataRowsAreTaken()                        // Insert.DATA mit Phone-, Website- und Event-Zeile
@Test fun whatIsNoTextIsLeftOutAndTold()            // PHONE als Int-Array -> isIncomplete, kein Absturz
@Test fun anUnknownParcelableDoesNotCrash()         // Bundle, dessen Lesen BadParcelableException wirft -> leere rows, isIncomplete
@Test fun nothingGivesNothing()                     // null und leeres Bundle -> Prefill(emptyList())
```

- [ ] Umsetzen: Werte als `CharSequence` lesen und trimmen, leere weglassen. Ausgewertet werden `NAME`, `PHONE`/`EMAIL` je dreifach mit Typ, `POSTAL` mit Typ, `COMPANY`, `JOB_TITLE`, `NOTES`, `DATA`; `IM_HANDLE`, `PHONETIC_NAME` und ein Foto setzen `isIncomplete`. `EXTRA_ACCOUNT` wird nicht gelesen. Aus `DATA` zählen nur `data1` bis `data14` als Text. Jedes Lesen fängt `RuntimeException` ab, ohne Inhalt ins Log.
- [ ] Commit `feat: reads what other apps want to have saved`

### Task 4: Formular mit übergebenen Angaben

**Files:** Modify: `ui/edit/EditViewModel.kt`, `ui/edit/EditScreen.kt`, Strings; Test: `androidTest/ui/edit/EditPrefillTest.kt`

**Interfaces – Consumes:** `Prefill`, `EditForm.with`. **Produces:**

```kotlin
class EditViewModel(application, rawId: Long?, reader = …, private val prefill: Prefill? = null)
// EditState: val prefillNote: PrefillNote? = null
fun EditScreen(rawId: Long?, onBack: () -> Unit, prefill: Prefill? = null, onSaved: (SaveOutcome) -> Unit)
```

- [ ] Gerätetests (eigene `ZZ Test`-Kontakte im Gerätespeicher, danach `history.forget`):

```kotlin
@Test fun aNewContactIsFilledInAndNothingIsWrittenYet()    // form gefüllt, TestContacts.count() == 0
@Test fun leavingAnUntouchedPrefilledFormAsksNothing()     // leaving() == GO
@Test fun leavingAfterTypingAsks()                         // leaving() == ASK
@Test fun aNumberIsAddedToAnExistingContact()              // save(): alte und neue Nummer stehen im Kontakt, Verlauf hat 1 Stand
@Test fun reloadingAfterAConflictKeepsWhatWasHandedOver()  // fremde Änderung, save -> conflict, reload(): neue Nummer weiter im Formular
@Test fun savingWhatIsKnownAlreadyWritesNothing()          // outcome == Unchanged
```

- [ ] Umsetzen: `startNew` und `show` wenden `prefill` an, `initialForm` ist das gefüllte Formular. `base` bleibt der gelesene Kontakt, damit `changes(base, form)` die neuen Zeilen schreibt. `leaving()` stimmt dann ohne Änderung.
- [ ] `EditScreen` zeigt den Hinweis als `FormCard` über dem Konto, als `liveRegion`.

| Schlüssel | Deutsch | Englisch |
| --- | --- | --- |
| `prefill_partial` | Nicht alle Angaben der anderen App wurden übernommen. | Not everything from the other app was taken over. |
| `prefill_known` | Die Angaben der anderen App stehen schon in diesem Kontakt. | This contact already has what the other app sent. |

- [ ] Commit `feat: the form takes over what another app sends`

### Task 5: Anlegen und Hinzufügen über andere Apps

**Files:** Modify: `request/Requests.kt`, `request/RequestActivity.kt`, `ui/request/RequestNavHost.kt`, `ui/list/ListScreen.kt`, `ui/contact/ContactScreen.kt`, `AndroidManifest.xml`, Strings; Test: `androidTest/request/SaveRequestTest.kt`

**Interfaces – Consumes:** Tasks 1 bis 4, `writableParts`, `PartDialog` (jetzt `internal`). **Produces:**

```kotlin
data class Create(val prefill: Prefill) : Request
data class AddTo(val prefill: Prefill) : Request
/** For what was saved; without any right to read it. Null if the Contact cannot be found. */
suspend fun Context.savedResult(rawId: Long): Intent?
/** The message for [outcome], shown as a toast since the screen is gone; null for [SaveOutcome.Unchanged]. */
@StringRes fun savedText(outcome: SaveOutcome): Int?
// ListScreen: topRow: (@Composable () -> Unit)? = null, first item of the list, not while searching
```

- [ ] Gerätetests:

```kotlin
@Test fun insertIsARequestToCreate()                // Typen dir/contact und dir/raw_contact, auch nur als Adresse
@Test fun insertOrEditAsksWhichContact()            // item/contact und item/raw_contact -> AddTo
@Test fun theSavedContactIsNamedButNotOpened()      // savedResult: Adresse gesetzt, flags == 0
@Test fun nothingIsWrittenWithoutSaving()           // Activity mit PHONE starten, beenden: TestContacts.count() == 0
```

- [ ] Manifest: Filter `INSERT` mit `vnd.android.cursor.dir/contact` und `…/raw_contact`, Filter `INSERT_OR_EDIT` mit `vnd.android.cursor.item/contact` und `…/raw_contact`, beide mit `DEFAULT`.
- [ ] `Create` öffnet gleich `EditScreen(null, prefill)`, auch ohne Lesezugriff. `AddTo` zeigt die Liste mit Titel `add_to_contact` und der Zeile „Neuer Kontakt“ (vorhandenes `add_contact`) oben, auch wenn es keine Kontakte gibt. Zurück aus dem Formular führt zur Liste, aus der Liste in die andere App.
- [ ] Antippen: ein Teil und schreibbar: Formular. Mehrere Teile: `PartDialog`. Kein schreibbarer Teil: Toast `add_to_read_only`.
- [ ] Nach dem Speichern: Toast mit `savedText`, bei `Created` und `Changed` `RESULT_OK` mit `savedResult`, bei `Unchanged` `RESULT_OK` ohne Daten, dann `finish()`. `savedText` nimmt vorhandene Texte: neu `saved` oder `saved_lighter_photo`; geändert `saved_in_history`, `saved_in_history_lighter_photo` oder `saved_not_kept`.

| Schlüssel | Deutsch | Englisch |
| --- | --- | --- |
| `add_to_contact` | Zu Kontakt hinzufügen | Add to contact |
| `add_to_read_only` | Dieser Kontakt lässt sich nicht ändern. | This contact cannot be changed. |

- [ ] Im Emulator den ersten Schritt von Task 1 wiederholen: Bietet die Telefon-App jetzt clearcontacts an? Mit einer erfundenen Nummer anlegen und zu einem `ZZ Test`-Kontakt hinzufügen. Beide Kontakte müssen im Gerätespeicher liegen; danach löschen.
- [ ] Commit `feat: other apps can save to new and existing contacts`

## Stufe 3: Anzeigen und bearbeiten

### Task 6: Kontakt aus einer anderen App öffnen

**Files:** Modify: `request/Requests.kt`, `request/RequestActivity.kt`, `ui/request/RequestNavHost.kt`, `MainActivity.kt`, `ui/Navigation.kt`, `AndroidManifest.xml`, Strings; Test: `androidTest/request/OpenContactTest.kt`, vorhandener `androidTest/ui/transfer/OpenFileTest.kt` unverändert (nicht auf `emulator-5582` starten, er stellt das Standardkonto um)

**Interfaces – Produces:**

```kotlin
data class Edit(val uri: Uri, val prefill: Prefill) : Request
/** Whether [intent] is about one Contact or Raw contact of Android's own contacts, by its resolved type and authority. */
fun Context.contactUriOf(intent: Intent): Uri?
sealed interface Resolved { data class Found(val contact: Contact, val rawId: Long?) : Resolved; data object Unknown : Resolved }
/** [Resolved.Found.rawId] is set if [uri] names a Raw contact. Also for old lookup addresses. */
suspend fun ClearContactsApp.resolve(uri: Uri): Resolved
```

- [ ] Gerätetests:

```kotlin
@Test fun contactLookupAndRawAddressesLeadToTheContact()   // contacts/ID, contacts/lookup/KEY/ID, raw_contacts/ID
@Test fun aCardOfTheContactsProviderIsStillAFile()         // contacts/as_vcard/KEY, Typ text/x-vcard -> contactUriOf == null
@Test fun addressesOfOtherProvidersAreNotOpened()          // fremde authority, auch "0@com.android.contacts" -> null
@Test fun whatDoesNotExistIsUnknown()                      // gelöschter ZZ Test, contacts/lookup/encoded, sehr große Id -> Unknown
@Test fun viewShowsTheContactAndBackLeaves()               // Name sichtbar, nach Zurück isFinishing
```

- [ ] Manifest: `VIEW` mit `vnd.android.cursor.item/contact` und `…/raw_contact` an `MainActivity` in eigenem Filter; `EDIT` mit denselben Typen an `RequestActivity`. Beide mit `DEFAULT`.
- [ ] `MainActivity.vCardOf` lässt aus, was `contactUriOf` erkennt; sonst würde ein Kontakt als vCard-Datei geöffnet. Neuer Parameter von `ClearContactsNavHost`: `shown: Uri?`, `onShown: () -> Unit`, Umgang wie bei `reminded`, auch `isRepeated`. Aufgelöst wird erst, wenn `reader.state` `Ready` ist, damit die Freigabe vorher kommt.
- [ ] Wurde die Activity für diesen Aufruf neu gestartet (nicht über `onNewIntent`), beendet „Zurück“ in genau diesem `Route.Contact` die Activity, auch die Systemgeste. Die Id des Eintrags in `rememberSaveable` merken.
- [ ] `Unknown`: Toast `contact_not_shown`; die Activity endet, wenn sie nur dafür gestartet wurde.
- [ ] `Edit`: nennt die Adresse einen Teil, gilt dieser, sonst Auswahl des Teils wie in Task 5.

| Schlüssel | Deutsch | Englisch |
| --- | --- | --- |
| `contact_not_shown` | Diesen Kontakt kann clearcontacts nicht öffnen. | clearcontacts cannot open this contact. |

- [ ] Commit `feat: other apps can open a contact`

## Stufe 4: Abschluss

### Task 7: Version und Unterlagen

**Files:** Modify: `app/build.gradle.kts`, `README.md`; Create: `docs/adr/0006-requests-of-other-apps-in-an-activity-of-their-own.md`

- [ ] `versionName = "1.2"`, `versionCode = 3`.
- [ ] ADR 0006: die drei Ansätze aus der Spezifikation, warum die Auswahl Leserecht gibt und das Speichern nicht, warum `GET_CONTENT` fehlt, und dass Android 17 die Auswahl bei Apps mit API-Ziel 37 selbst übernimmt.
- [ ] README: „What version 1 can do“ um Speichern, Auswählen, Anzeigen aus anderen Apps ergänzen; bei den Grenzen Android 17 nennen und dass Android beim ersten Mal fragt, welche App antworten soll.
- [ ] Commit `docs: requests of other apps`

### Task 8: Gesamtprüfung

- [ ] `.\gradlew.bat testDebugUnitTest lintDebug assembleDebug assembleCheck`. Erwartet: `BUILD SUCCESSFUL`, keine neuen Lint-Meldungen.
- [ ] Gerätetests `PickTest`, `PrefillExtrasTest`, `EditPrefillTest`, `SaveRequestTest`, `OpenContactTest`, dazu `EditHistoryTest` auf `emulator-5582`. Erwartet: alle bestanden.
- [ ] Von Hand im `check`-Build, mit `ZZ Test`-Kontakten: aus der Telefon-App hinzufügen (neu und vorhanden); eine App ohne Kontaktzugriff eine Nummer auswählen lassen und prüfen, dass sie ankommt; während clearcontacts mit halb ausgefülltem Formular offen ist, aus einer anderen App hinzufügen (das erste Formular bleibt); Freigabe verweigern und erteilen; Handy drehen.
- [ ] Deutsch und Englisch, hell und dunkel, Schriftgröße 2.0, TalkBack liest Titel und Hinweise vor.
- [ ] `adb -s emulator-5582 shell dumpsys package eu.clearcontacts.app.check` zeigt kein `INTERNET` und keine neue Berechtigung.
- [ ] Eigene Testkontakte und deren Verlauf entfernen, Sprache, Dunkelmodus und Schriftgröße zurückstellen.
- [ ] Bericht nach `C:\Users\localuser\Koofr\05 Projects\clearcontacts\04 Recherche\pruefung-1.2\`, darin offen lassen und nennen: Android 8 bis 15 und 17, echtes Handy, Telefon-Apps anderer Hersteller.
