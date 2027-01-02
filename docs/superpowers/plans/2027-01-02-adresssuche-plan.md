# clearcontacts: Adresssuche im Formular – Umsetzungsplan

> **For agentic workers:** REQUIRED SUB-SKILL: superpowers:executing-plans. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Eine grob eingetippte Adresse lässt sich nach Zustimmung online suchen und mit einem Tipp vollständig übernehmen.

**Architecture:** `core/FoundAddresses.kt` übersetzt Treffer ohne Android-Klassen in `AddressParts`. `data/AddressLookup.kt` kapselt den Geocoder. `ui/edit/AddressSearch.kt` hält Frage, Suche, Treffer und Rückgängig; Ergebnisse gelten nur, solange die Felder noch so sind wie bei der Suche.

**Tech Stack:** Kotlin, Jetpack Compose, JUnit 4, coroutines-test. Keine neue Bibliothek.

**Spec:** `docs/superpowers/specs/2027-01-02-adresssuche-design.md`

## Global Constraints

- Zweig `adresssuche`, abgezweigt von `main`. Commit und Push nur nach Rückfrage.
- Vor der Zustimmung und vor dem Tipp auf „Adresse suchen“ kein Aufruf des Dienstes. Gesendet werden nur die fünf Adressfelder.
- Keine Adressen ins Log. `minSdk 26`, `targetSdk 36`. `INTERNET` nur, falls der Versuch zeigt, dass es nötig ist.
- Farben nur über `clearColors`, Tippflächen mindestens 48 dp, Code und Kommentare Englisch, Texte in allen 17 Sprachen.
- Höchstens 5 Treffer, Abbruch nach 10 Sekunden.

## Review Focus

1. Der Treffer hat keine Hausnummer: die eingetippte bleibt → Task 1.
2. Die Eingabe ändert sich während der Suche: alte Treffer erscheinen nicht → Task 2.
3. Kein Netz oder der Dienst antwortet nie: Meldung statt endlosem Warten → Task 2.
4. Zwei Adressen in einem Kontakt: Treffer und Rückgängig betreffen nur die eine → Task 2.
5. Stadtstaaten (Bremen, Hamburg, Berlin): der Ort steht nicht noch einmal als Region da → Task 1.

### Task 1: Treffer übersetzen

**Files:** Create `core/FoundAddresses.kt`, Test `core/FoundAddressesTest.kt`

**Produces:** `data class FoundAddress(street, houseNumber, postcode, city, region, country, text: String)`; `fun AddressParts.with(found: FoundAddress): AddressParts`; `val AddressParts.query: String`

- [ ] Tests: deutsche Adresse, Nummer vor der Straße (USA, GB), fehlende Hausnummer, mehrdeutige Nummer, Stadtstaat, fehlende Teile bleiben
- [ ] Umsetzen, Tests grün

### Task 2: Frage, Suche und Zustand

**Files:** Create `data/AddressLookup.kt`, `ui/edit/AddressSearch.kt`; Modify `data/Settings.kt`, `ClearContactsApp.kt`; Test `ui/edit/AddressSearchTest.kt`, `data/SettingsTest.kt`

**Consumes:** Task 1. **Produces:** `interface AddressLookup { val isAvailable: Boolean; suspend fun find(query: String): List<FoundAddress>? }` (null = fehlgeschlagen); `Settings.addressSearch: Flow<Boolean?>`, `setAddressSearch(Boolean)` (nicht im Backup); `class AddressSearch(scope, lookup, choice, choose)` mit `typed(rowId)`, `answer(Boolean)`, `search(rowId, parts)`, `pick(rowId, parts, found): AddressParts`, `undo()`

- [ ] Tests: kein Aufruf vor Zustimmung und Tipp; Frage nur ohne Antwort und nur beim Tippen; kein Dienst, keine Frage; Treffer, nichts gefunden, Fehler, 10 Sekunden; veraltete Treffer; zweite Zeile; Rückgängig
- [ ] Umsetzen, Tests grün

### Task 3: Oberfläche

**Files:** Modify `ui/edit/EditFields.kt`, `EditScreen.kt`, `EditViewModel.kt`, `ui/settings/SettingsScreen.kt`, `SettingsViewModel.kt`, alle `strings.xml`; Create `ui/edit/AddressSearchFields.kt`; Test `androidTest/.../ui/edit/AddressSearchScreenTest.kt`

- [ ] Kasten mit Frage, Knopf, Treffer, Meldungen, Rückgängig unter der Straße; Schalter in den Einstellungen
- [ ] Gerätetest mit Attrappe, danach echte Suche im Emulator samt Flugmodus, großer Schrift, dunkel, Arabisch

### Task 4: Texte und Unterlagen

- [ ] Berechtigungstext der App, README, ADR 0007, Store-Texte, Website mit Datenschutz, Checkliste, Changelog, Funktionen, Entscheidungen, Statusdatei
- [ ] Nichts hochladen und nichts veröffentlichen
