# clearcontacts 1.2 – Aus anderen Apps speichern und auswählen

Stand: 24.12.2026 · Status: freigegeben von Timo am 24.12.2026, mit Stufe 3

**[Timo]** = vom Inhaber festgelegt. **[geprüft]** = am 24.12.2026 nachgesehen, im Emulator (Android 16) oder in der Android-Dokumentation. Alles ohne Kennzeichnung ist Vorschlag von Claude. Begriffe stehen in `GLOSSARY.md`.

## Worum es geht

Tippt man in der Telefon-App auf „Zu Kontakten hinzufügen“ oder will eine App einen Kontakt auswählen lassen, kann nur eine Kontakte-App antworten, die sich dafür anmeldet. clearcontacts tut das bisher nicht. Deshalb braucht man daneben eine zweite Kontakte-App. 1.2 schließt diese Lücke. [Timo]

## Ziele

1. „Zu Kontakten hinzufügen“ in anderen Apps öffnet clearcontacts mit ausgefülltem Formular, für einen neuen oder einen vorhandenen Kontakt. [Timo]
2. Andere Apps können über clearcontacts einen Kontakt, eine Nummer, eine E-Mail-Adresse oder eine Adresse auswählen lassen. [Timo]
3. Andere Apps können einen Kontakt in clearcontacts anzeigen und bearbeiten lassen. (Vorschlag von Claude, mit dem Plan freigegeben.) [Timo]

## Nicht-Ziele

- Die neue Kontaktauswahl von Android 17 (`ACTION_PICK_CONTACTS`): Android lässt dort nur die eigene zu. [geprüft]
- Auswahl über den Datei-Dialog (`GET_CONTENT`): Dann stünde clearcontacts auch in der Dateiauswahl anderer Apps, zum Beispiel beim Anhängen eines Bildes.
- Mehrere Kontakte auf einmal auswählen: Die alte Auswahl von Android hat dafür keine feste Regel.
- „Anzeigen oder anlegen“ (`SHOW_OR_CREATE_CONTACT`), Kontaktbild aus der Galerie zuweisen (`ATTACH_IMAGE`), Verknüpfungen auf dem Startbildschirm.
- Ein Schalter „Standard-Kontakte-App“: Android kennt keine solche Rolle, es fragt beim ersten Mal, welche App antworten soll.
- Mehrfachauswahl und Gruppen: nächster Punkt der Prio-Liste.

## Anti-Ziele

- Eine andere App ändert oder liest Kontakte, ohne dass man selbst auf „Speichern“ oder auf einen Kontakt getippt hat.
- Eine übergebene Nummer ersetzt eine vorhandene oder geht ohne Hinweis verloren.
- Der Kontakt landet in einem Konto, das man nicht sieht.

## Was Android vorgibt

| Fall | Stand |
| --- | --- |
| Auswählen, Anlegen, Hinzufügen, Anzeigen, Bearbeiten | feste Aufrufe, auf die jede App antworten darf. Im Emulator antwortet dafür heute nur Google Kontakte. [geprüft] |
| Auswahl ab Android 17 | Bei Apps mit API-Ziel 37 leitet Android auch den alten Aufruf auf die eigene Auswahl um. [geprüft] Die Auswahl über clearcontacts wirkt also bei immer weniger Apps. Anlegen, Hinzufügen, Anzeigen und Bearbeiten sind in den gelesenen Seiten nicht betroffen. |
| Rückgabe bei der Auswahl | Verweis auf den Kontakt oder die eine Angabe, mit befristetem Leserecht nur dafür. [geprüft] |
| Rückgabe nach dem Speichern | nicht dokumentiert. [geprüft] |

**Noch nicht geprüft:** ob die Telefon-App von Google beim Hinzufügen fragt oder fest Google Kontakte öffnet. Im zweiten Fall kann clearcontacts das nicht ändern. Task 1 des Plans prüft das zuerst.

## Ansätze

| Ansatz | Vorteil | Nachteil |
| --- | --- | --- |
| **A. Eigener Einstieg (`RequestActivity`) mit vorhandener Liste und vorhandenem Formular** (Empfehlung) | Läuft getrennt neben der offenen App, eindeutige Rückgabe, „Zurück“ führt in die andere App | eine zweite Activity |
| B. Alles über `MainActivity` | keine neue Activity | Rückgabe, Menü, Meldungen und offene Bildschirme der App kommen sich in die Quere |
| C. Eigene schlanke Bildschirme nur für andere Apps | sehr übersichtlich | Liste, Suche und Formular gäbe es doppelt |

Anzeigen läuft als Ausnahme über `MainActivity`, weil die Kontaktansicht das Bearbeiten, Verschieben, Löschen und „Rückgängig“ der App braucht.

## Verhalten

### Auswählen

```
┌──────────────────────────────┐    ┌──────────────────────────────┐
│ ←  Nummer auswählen          │    │ Nummer auswählen             │
│ Suchen                       │    │  Mobil     0151 …            │
│ A                            │ →  │  Arbeit    0421 …            │
│ ◯ Anna Beispiel              │    │                    Abbrechen │
│ ◯ Anton Muster               │    └──────────────────────────────┘
└──────────────────────────────┘
```

- Gleiche Liste und Suche wie in der App, ohne Menü und ohne (+). Favoriten stehen oben, ausgeblendete Konten bleiben ausgeblendet.
- Will die App eine Nummer, E-Mail-Adresse oder Adresse, stehen nur Kontakte da, die eine haben. Bei mehreren fragt clearcontacts nach, die Standardangabe zuerst und Gleiches nur einmal.
- Zurückgegeben wird genau das Ausgewählte, mit Leserecht nur dafür. „Zurück“ bricht ab, die andere App bekommt nichts.

### Neuer Kontakt

- Das Formular öffnet mit den übergebenen Angaben: Name, Nummern, E-Mails, Adresse, Firma, Position, Website, Geburtstag und Notiz. Alles lässt sich vor dem Speichern ändern.
- Einen Namen in einem Stück teilt die App: „Muster, Anna“ am Komma, sonst ist das letzte Wort der Nachname, ein einzelnes Wort der Vorname.
- Das Konto wählt man wie sonst. Schlägt die andere App ein Konto vor, zählt das nicht.
- Unverändertes Zurück fragt nicht nach, denn getippt wurde nichts.

### Zu Kontakten hinzufügen

- Die Liste zeigt oben „Neuer Kontakt“, darunter alle Kontakte zum Ergänzen.
- Bei einem vorhandenen Kontakt kommen Nummern, E-Mails, Adressen und Websites dazu. Was schon da ist, auch in anderer Schreibweise, kommt nicht doppelt.
- Einzelne Angaben wie Firma oder Geburtstag füllen nur leere Felder. Die Notiz wird angehängt. Name und Foto des Kontakts bleiben.
- Bei verknüpften Kontakten fragt die App nach dem Teil, wie in der Kontaktansicht. Lässt sich kein Teil ändern, sagt sie das und bleibt in der Liste.
- Über dem Formular steht ein Hinweis, wenn etwas nicht übernommen wurde oder alles schon im Kontakt steht.

### Speichern

- Danach geht es zurück in die andere App, mit kurzer Systemmeldung („Gespeichert …“). „Rückgängig“ gibt es dort nicht; bei vorhandenen Kontakten liegt der vorige Stand im Verlauf.
- Die andere App erfährt, dass gespeichert wurde, und bekommt den Verweis auf den Kontakt, aber **kein** Leserecht: Im Kontakt kann mehr stehen, als sie übergeben hat.

### Anzeigen und Bearbeiten (Stufe 3)

- **Anzeigen** öffnet die Kontaktansicht. „Zurück“ führt in die andere App.
- **Bearbeiten** öffnet das Formular, ergänzt um übergebene Angaben, nach denselben Regeln wie oben.
- Kontakte aus Arbeitsprofil oder Firmenverzeichnis und Kontakte, die es nicht mehr gibt, kann die App nicht zeigen und sagt das.

### Berechtigungen

- Keine neue. Ohne Lesezugriff erscheint zuerst der bekannte Bildschirm mit der Freigabe, danach geht es mit der Anfrage weiter.
- Ein neuer Kontakt lässt sich ohne Lesezugriff ausfüllen, gefragt wird beim Speichern.

## Fehler

- Unlesbare oder falsche Angaben einer anderen App führen nicht zum Absturz. Was nicht lesbar ist, fehlt im Formular, mit Hinweis.
- Beendet Android die App im Hintergrund, steht das Formular danach wieder mit den übergebenen Angaben da; Getipptes ist weg, wie in Version 1.

## Prüfen

Unit-Tests zuerst. Gerätetests nur auf `emulator-5582` mit eigenen lokalen Kontakten namens `ZZ Test`. Dazu von Hand aus der Telefon-App und der Nachrichten-App.

## Einordnung

1.2 baut auf 1.1 auf (Verlauf), deshalb Zweig `version-1.2` ab `version-1.1`. Nach `main` erst nach der Veröffentlichung von 1.0 und nach 1.1.
