# clearcontacts – Entwurf für Version 1

Stand: 22.12.2026 · Status: freigegeben von Timo am 22.12.2026

**[Timo]** = vom Inhaber festgelegt. **[geprüft]** = am 22.12.2026 im Emulator getestet. Alles ohne Kennzeichnung ist Vorschlag von Claude, mit der Freigabe dieses Dokuments angenommen. Begriffe stehen in `GLOSSARY.md`, Grundsatzentscheidungen in `docs/adr/`.

## Worum es geht

clearcontacts ist ein schlichtes Adressbuch für Android. Es zeigt die Kontakte, die schon auf dem Handy sind, findet sie schnell und hält sie in Ordnung. Ohne Werbung, ohne Konto, ohne Internetzugriff. [Timo]

## Ziele

1. Alle Kontakte aus allen Konten anzeigen, anlegen, bearbeiten und löschen. [Timo]
2. Einen Kontakt in wenigen Sekunden finden, auch über Firma, Ort oder Notiz, und mit einem Tipp erreichen. [Timo]
3. Aufräumen: Duplikate, Verschieben zwischen Konten, Import und Export. [Timo]
4. Keine Aktion zerstört Kontakte, ohne dass man es vorher sieht und zurückkann. [Timo]

## Nicht-Ziele

- Papierkorb, Verlauf, Gruppen, QR-Code und der Rest der Prio-Liste. [Timo]
- Eigener Sync (ADR 0003), Widget, Anrufliste, Wähltastatur, private Kontakte, App-Sperre. [Timo]
- Auswahl- und Bearbeitungsdialog für andere Apps. Einzige Ausnahme: vCard-Dateien aus anderen Apps öffnen.
- Website, Store-Eintrag und Marketing: eigene Vorhaben.

## Anti-Ziele (Fehlschlag, auch wenn es technisch läuft)

- Ein Feld, das clearcontacts nicht kennt, geht beim Bearbeiten verloren.
- Ein Gerätekontakt landet unbemerkt in der Cloud.
- Die App meldet Erfolg, obwohl nur ein Teil geklappt hat.

## Prüfung im Emulator

Android 16 (API 36), Testapp mit API-Ziel 36 und 37, gleiches Ergebnis. [geprüft]

| Fall | Standardkonto nicht festgelegt | Standardkonto ist Google |
| --- | --- | --- |
| Neuer Kontakt ausdrücklich im Gerätespeicher | geht | Android bricht ab: `IllegalArgumentException`, „Cannot add contacts to local or SIM accounts when default account is set to cloud“ |
| Neuer Kontakt ohne Kontoangabe | landet im Gerätespeicher | landet im Google-Konto |
| Vorhandenen Gerätekontakt ändern, Nummer ergänzen, als Favorit markieren | nicht getestet | geht |
| Vorhandenen Gerätekontakt löschen | geht | nicht getestet |
| Notiz mit Umbrüchen, Umlauten, Emoji, bis 400.000 Zeichen | unverändert zurückgelesen | nicht getestet |

Folgen:

1. Die Sperre trifft nicht nur „Verschieben aufs Gerät“, sondern jedes Neuanlegen dort: neuer Kontakt, Import und Wiederherstellen.
2. Jeder neue Kontakt bekommt sein Konto ausdrücklich. Ohne Angabe entscheidet Android.
3. „Rückgängig“ nach dem Löschen darf den Kontakt nicht neu anlegen müssen (siehe Löschen).

**Noch nicht geprüft:** der Weg des Notizblocks über Google und DAVx⁵, Android 8 bis 15 sowie das Anlegen in einem zweiten Cloud-Konto, das nicht Standard ist.

## Ansätze

| Ansatz | Vorteil | Nachteil |
| --- | --- | --- |
| **A. Direkt auf Androids Kontakten, Liste und Suchindex im Arbeitsspeicher** (Empfehlung) | eine einzige Wahrheit, nichts kann auseinanderlaufen, keine Kopie der Kontakte auf dem Speicher | Suchindex entsteht bei jedem Start neu |
| B. Eigene Datenbank als Spiegel | Suche sofort bereit, Grundlage für einen Verlauf | dauernder Abgleich; die ständige Kopie aller Kontakte wurde beim Papierkorb schon abgelehnt |
| C. Androids eingebaute Suche | am wenigsten Code | für „alle Felder“ nicht verlässlich |

A passt zu ADR 0001 („no private store“).

## Aufbau

Kotlin, Jetpack Compose, ein Modul `app`, Android 8.0 (API 26), API-Ziel 36 wie clearsum. Paket `eu.clearcontacts.app`, Debug mit `.debug`. Farben aus der clear-Familie, Navigation wie clearsubs.

| Paket | Aufgabe |
| --- | --- |
| `core` | reine Logik ohne Android: Notizblock, vCard, Duplikate, Vergleich, Suche, Sortierung, Geburtstage |
| `data/ContactReader` | liest Androids Kontakte, lädt bei Änderungen neu |
| `data/ContactWriter` | **einzige** Stelle, die schreibt (ADR 0004) |
| `data/Accounts` | Konten, Schreibbarkeit, Standardkonto, Sperre des Gerätespeichers |
| `data/SafetyCopies` | Sicherungen anlegen, auflisten, lesen |
| `data/Settings` | DataStore: Sortierung, Konten, Erinnerung, abgelehnte Duplikate |
| `reminders` | tägliche Geburtstagserinnerung, Aufbau wie clearsubs |
| `ui/...` | je Bildschirm Screen, ViewModel und Logik |

Berechtigungen: `READ_CONTACTS`, `WRITE_CONTACTS`, `POST_NOTIFICATIONS` und `RECEIVE_BOOT_COMPLETED` für Erinnerungen. Kein `INTERNET`, kein `CALL_PHONE` (Anruf öffnet die Telefon-App mit der Nummer), kein `CAMERA` (das Foto nimmt die Kamera-App auf).

## Bildschirme

```
Liste                          Kontakt
┌──────────────────────────┐   ┌──────────────────────────┐
│ Suchen               ⋮   │   │ ←                 ☆  ✎ ⋮ │
│ FAVORITEN                │   │          (Foto)          │
│ ◯ Anna Beispiel          │   │       Anna Beispiel      │
│ A                       A│   │  Anruf  SMS  Mail  Route │
│ ◯ Anton Muster          B│   │ Mobil     0151 …         │
│ B                       C│   │ Geburtstag 3. Mai (41)   │
│ ◯ Bäckerei Probe        ⋮│   │ Kundennummer 12345       │
│                     [+]  │   │ Notiz …      Konto: Gerät│
└──────────────────────────┘   └──────────────────────────┘
```

- **Liste:** Favoriten, dann A–Z mit Buchstabenleiste. Umlaute sortieren nach Gerätesprache, Einträge ohne Buchstaben unter „#“. Kontakte ohne Namen zeigen Firma, Nummer oder E-Mail.
- **Suche:** alle Felder, Groß- und Kleinschreibung sowie Akzente egal, Nummern auch ohne Leerzeichen und Vorwahl-Schreibweise. Mehrere Wörter müssen alle vorkommen. Trifft die Suche nicht den Namen, steht der Fundort darunter.
- **Kontakt:** Unter dem Namen steht zentriert eine Zeile mit Position und Firma („Vertriebsleiterin, Muster GmbH“), soweit vorhanden und ohne das, was schon der Titel ist. Direktaktionen nur für vorhandene Daten; bei mehreren Nummern fragt die App nach. Das Konto steht nicht auf der Karte, auch nicht bei verknüpften Kontakten [Timo, 30.12.2026]; beim Bearbeiten und Löschen nennt die App es. Der Stern oben gilt für den ganzen Kontakt mit allen Teilen. Wird die Verknüpfung getrennt, bleibt der Bildschirm bei dem Teil, für den er geöffnet wurde. Aus Liste, Geburtstagen und Erinnerung ist das der Teil, der dort den Namen gibt, nach dem Anlegen der neue. Verschwindet dieser Teil, während der verknüpfte Kontakt offen ist, zeigt der Bildschirm einen anderen Teil von ihm nur dann weiter, wenn der übrige Kontakt genauso heißt wie der gezeigte (ohne Rücksicht auf Groß- und Kleinschreibung; ohne Namen gilt nichts als gleich). Sonst sagt die App, dass es den Kontakt nicht mehr gibt, und zeigt keinen anderen. Das gilt auch, wenn ein Export den Kontakt noch einmal liest. Bearbeiten und Verschieben lassen sich nur öffnen, solange es den gewählten Teil gibt; der Verschieben-Bildschirm nennt den Kontakt nach ihm.
- **Bearbeiten:** Name, Firma, Nummern, E-Mails, Adressen, Websites, Geburtstag, Notiz, eigene Felder, Foto. An jeder Nummer lässt sich die Ländervorwahl aus einer durchsuchbaren Liste wählen; sie ersetzt die vorhandene oder die führende 0. Beim Verlassen mit ungespeicherten Änderungen fragt die App nach.
- **Menü:** Geburtstage, Duplikate, Importieren, Exportieren, Sicherungen, Konten, Einstellungen.
- **Ohne Leserecht:** ein Bildschirm, der den Grund nennt und zur Freigabe führt. **Ohne Schreibrecht:** alles lesbar, die Freigabe wird erst beim Ändern verlangt.

## Verhalten

### Konten

- Ausgeblendete Konten verschwinden aus Liste, Suche und Geburtstagen, nicht aus Sicherungen.
- Das Konto für neue Kontakte ist zu Beginn Androids Standardkonto (ab API 36 lesbar), sonst fragt die App beim ersten Anlegen.
- Ist der Gerätespeicher gesperrt, steht er in jeder Kontoauswahl ausgegraut mit Begründung: „Android speichert neue Kontakte zurzeit nur im Konto, das in den Einstellungen als Standard gewählt ist.“
- Lehnt Android ein anderes Konto ab, meldet die App das und ändert nichts. Konten, die keine Änderungen erlauben, sind nur lesbar.

### Bearbeiten

- Geschrieben werden nur die geänderten Felder, unbekannte Daten bleiben unberührt.
- Wurde der Kontakt währenddessen woanders geändert, überschreibt die App nichts, sondern fragt nach.
- „Rückgängig“ schreibt die alten Werte zurück.
- Ein vorhandener Kontakt lässt sich nicht ganz leeren: Die App sagt es und speichert nicht.

### Löschen

Nachfrage, die bei einem verknüpften Kontakt jeden Teil nennt, der gelöscht wird; hat sich der Kontakt inzwischen geändert, fragt die App neu. Dann verschwindet der Kontakt aus der Liste und „Rückgängig“ erscheint für etwa 8 Sekunden. **Erst danach löscht die App wirklich**, ebenso sobald man sie verlässt. Rückgängig heißt dadurch: Es ist nichts passiert. Der Kontakt behält seine Identität bei Google, und die Sperre des Gerätespeichers spielt keine Rolle. Wird die App in dieser Zeit beendet, bleibt der Kontakt erhalten.

### Eigene Felder im Notizblock

```
Freier Text der Notiz

[clearcontacts]
Kundennummer: 12345
Kennengelernt: Messe Bremen
```

- Der Block beginnt mit der Zeile `[clearcontacts]` und reicht bis zum Ende. Die Markierung ist in allen Sprachen gleich. Getrennt wird am ersten Doppelpunkt, Bezeichnung und Wert sind einzeilig, die Bezeichnung enthält keinen Doppelpunkt.
- Eine Zeile, deren erster Doppelpunkt direkt von `//` gefolgt wird oder direkt zwischen zwei Ziffern steht, ist Notiztext und kein Feld, damit Webadressen und Uhrzeiten unverändert bleiben.
- Zeilen ohne Doppelpunkt zeigt die App als normalen Notiztext und behält sie beim Speichern. Fehlt die Markierung, ist alles Notiz.
- Unveränderte Notizen werden nie neu geschrieben. Ohne eigene Felder gibt es keinen Block.
- Das Format steht erst fest, wenn der Weg über Google und DAVx⁵ geprüft ist.

### Sicherung und Wiederherstellen

- Eine vCard-Datei je Sicherung im App-Speicher, mit Fotos, die letzten 3 mit Kontakten bleiben. [Timo] Zusätzliche `X-CLEARCONTACTS-`Zeilen halten Konto, Favorit und Verknüpfung fest, dazu die Version des Formats. Sicherungen der Version 1, auch die ersten ohne diese Zeile, müssen immer lesbar bleiben.
- Hat die Aktion sicher gar nichts geändert, wird ihre neue Sicherung wieder gelöscht, damit sie keine ältere verdrängt. Ältere Sicherungen werden erst gelöscht, wenn das Ergebnis der Aktion feststeht. Wurde ein Wiederherstellen abgebrochen, bleibt seine Sicherung zusätzlich, bis die App das gemeldet hat.
- Die App sagt auf dem Bildschirm der Sicherungen und vor dem Wiederherstellen, was nicht darin ist: Gruppen, Klingeltöne, Einträge anderer Apps, Einstellungen für Anrufe und ein paar seltene Angaben.
- Die Datei wird fertig geschrieben und gegengelesen, bevor die Aktion startet. Klappt das nicht, etwa weil Speicher fehlt, startet die Aktion nicht.
- **Eine Sicherung je Aufräumrunde:** Bei Duplikaten entsteht sie vor dem ersten Zusammenführen und gilt, bis man den Bildschirm verlässt. Sonst hätte man nach vier Paaren den Stand vom Anfang schon verloren. ADR 0002 ist entsprechend angepasst.
- Wiederherstellen zeigt fehlende und geänderte Kontakte, man wählt aus. Neuere Kontakte werden nie gelöscht. [Timo] Vorher entsteht eine neue Sicherung; die gerade benutzte wird dabei nicht verdrängt.
- Gerätekontakte bei gesperrtem Gerätespeicher: Geänderte lassen sich zurücksetzen, fehlende nur in ein anderes Konto. Die App fragt, statt still umzuleiten.
- Die Sicherungen sind vom Google-Backup ausgeschlossen (bestätigt mit der Freigabe). Beim Deinstallieren sind sie weg.

### Duplikate

- Vorschlag bei gleicher Nummer, gleicher E-Mail oder gleichem Namen, mit Angabe des Grundes. „Kein Duplikat“ merkt sich die App.
- Jedes Paar mit Vorschau und Bestätigung, Verknüpfen ist Standard, Zusammenführen nur im selben Konto. [Timo]
- Zusammenführen: Der vollständigere Kontakt bleibt, fehlende Angaben kommen dazu, Gleiches nur einmal. Bei zwei Namen, Geburtstagen oder Fotos wählt man. Notizen werden aneinandergehängt, die eigenen Felder zu einem Block vereint.

### Verschieben

Reihenfolge: Sicherung, neuen Kontakt anlegen, zurücklesen und vergleichen, erst dann den alten löschen. Scheitert ein Schritt, bleibt der alte bestehen. Die Vorschau nennt, was nicht mitgeht, zum Beispiel Gruppen. Aufs Gerät ist es bei gesperrtem Gerätespeicher nicht wählbar.

### vCard

- Import: Versionen 2.1, 3.0 und 4.0, Vorschau mit Anzahl, Zielkonto und möglichen Duplikaten. Kaputte Einträge werden gezählt und genannt, der Rest geht weiter. Kontakte mit Angaben, für die es keinen Platz gibt, werden ebenfalls gezählt.
- Export: Version 3.0 wegen der Verträglichkeit, einzelner Kontakt oder alle sichtbaren, über den Speichern- oder Teilen-Dialog von Android.

### Geburtstage

- Liste nach nächstem Termin, mit Alter, wenn das Jahr bekannt ist. Der 29. Februar zählt in Jahren ohne 29. Februar am 1. März, wie in cleardays und clearcal; auch das neue Alter gilt erst dann.
- Erinnerung am Tag selbst um 9 Uhr, Uhrzeit einstellbar, zu Beginn aus.
- cleardays, clearcal und clearcontacts dürfen alle an Geburtstage erinnern. [Timo] Jede App wird für sich eingeschaltet, sie stimmen sich nicht ab, und clearcontacts prüft nicht, ob eine der anderen installiert ist.

## Fehler

Import, Verschieben und Wiederherstellen enden mit einem Ergebnis: wie viele geklappt haben, welche nicht und warum. Technische Meldungen von Android erscheinen nicht im Wortlaut.

## Prüfen

- **Unit-Tests zuerst** für alles in `core`, besonders Notizblock, vCard hin und zurück, Zusammenführen und Vergleich.
- **Gerätetests** für `ContactWriter` nur im Emulator `App_Tests_Pixel_9` mit selbst angelegten Testkontakten im Gerätespeicher. Dort ist ein Google-Konto mit 36 Kontakten angemeldet; Tests fassen nur Kontakte an, die sie selbst angelegt haben.
- Jeder Schreibweg mit Standardkonto „nicht festgelegt“ und „Cloud“, die Einstellung wird danach zurückgestellt.
- Englisch und Deutsch, hell und dunkel, große Schrift, TalkBack, 2.000 Kontakte.

## Reihenfolge beim Bauen

1. Gerüst, Lesen, Liste, Suche, Kontakt, Direktaktionen
2. Schreiben: Anlegen, Bearbeiten, Löschen, Favoriten, Foto, Konten, eigene Felder
3. vCard, Sicherung, Wiederherstellen
4. Duplikate, Verschieben
5. Geburtstage, Feinschliff

Sicherung und Wiederherstellen kommen vor allem, was viele Kontakte ändern kann.
