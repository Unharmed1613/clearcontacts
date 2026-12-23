# clearcontacts 1.1 – Papierkorb und Verlauf

Stand: 23.12.2026 · Status: Kurzentwurf freigegeben von Timo am 23.12.2026, hier ausgeschrieben

**[Timo]** = vom Inhaber festgelegt oder mit dem Kurzentwurf freigegeben. Alles ohne Kennzeichnung hat Claude beim Ausschreiben ergänzt. Begriffe stehen in `GLOSSARY.md`.

## Worum es geht

In Version 1 ist eine Löschung nach etwa 8 Sekunden endgültig und eine Änderung nach der Meldung nicht mehr zurückzunehmen. 1.1 schließt diese Lücke: Gelöschte Kontakte liegen 30 Tage im Papierkorb, und jeder Kontakt hat einen Verlauf seiner früheren Stände. [Timo]

## Ziele

1. Was in clearcontacts gelöscht wird, lässt sich 30 Tage lang zurückholen. [Timo]
2. Was in clearcontacts an einem Kontakt geändert wird, lässt sich 30 Tage lang zurückdrehen. [Timo]
3. Es wird nie gelöscht, ohne dass der Eintrag im Papierkorb vollständig geschrieben und gegengelesen ist. [Timo]

## Nicht-Ziele

- Löschungen und Änderungen durch Google, CardDAV oder andere Apps. Dafür müsste die App dauernd eine Kopie aller Kontakte führen. [Timo]
- Gruppen, Mehrfachauswahl und der Rest der Prio-Liste. [Timo]
- Verlauf für Favorit und Verknüpfung: Beides lässt sich mit einem Tipp zurückstellen.
- Einstellbare Frist, Suche im Papierkorb.

## Anti-Ziele

- Wiederherstellen überschreibt einen anderen Kontakt, etwa einen Namensvetter oder das verbliebene Duplikat.
- Ein Kontakt ist weg, und der Papierkorb hat ihn nicht.
- Die App meldet Erfolg, obwohl Foto oder ein Teil fehlt.

## Ansätze

| Ansatz | Vorteil | Nachteil |
| --- | --- | --- |
| **A. Eine vCard-Datei je Eintrag, Format der Sicherungen** (gewählt) [Timo] | Schreiben, Gegenlesen, Vergleich und Teile des Wiederherstellens gibt es schon | Was keine vCard aufnimmt, fehlt |
| B. Datenbank (Room) mit allen Zeilen | auch Daten anderer Apps | zweites Format; Gruppen-Nummern und fremde Zeilen gelten nach dem Neuanlegen oft nicht mehr |
| C. Die vorhandenen Sicherungen nutzen | kein neuer Speicher | nur drei Stück, und jede enthält alle Kontakte |

## Verhalten

### Löschen

- Nachfrage und „Rückgängig“ bleiben wie in Version 1. Die Nachfrage sagt zusätzlich, dass der Kontakt 30 Tage im Papierkorb bleibt und was nicht mitkommt.
- Ist die Frist abgelaufen oder verlässt man die App, liest clearcontacts den Kontakt neu, schreibt ihn mit Foto in den Papierkorb, liest die Datei gegen und löscht erst dann. [Timo]
- Klappt das Sichern nicht, bleibt der Kontakt bestehen, und die App sagt es. [Timo]
- Ändert ein Abgleich den Kontakt zwischen Sichern und Löschen, wird neu gesichert, höchstens dreimal. Danach bleibt der Kontakt bestehen.
- Wird die App dazwischen beendet, bleibt der Kontakt bestehen. Ein Eintrag, dessen Kontakt es noch vollständig gibt, wird beim nächsten Öffnen des Papierkorbs entfernt.
- Verknüpfte Teile bilden einen Eintrag. [Timo] Teile aus schreibgeschützten Konten bleiben wie bisher bestehen und stehen nicht darin.
- Beim Zusammenführen kommt der gelöschte Kontakt ebenfalls in den Papierkorb. [Timo] Klappt das nicht, wird nicht zusammengeführt. Beim Verschieben nicht, denn dort gibt es den Kontakt weiter.

### Papierkorb

```
Papierkorb                     ⋮      Anna Beispiel
┌──────────────────────────────┐     ┌──────────────────────────────┐
│ Gelöschte Kontakte bleiben   │     │ Mobil        0151 …          │
│ 30 Tage hier. …              │     │ Geburtstag   3. Mai          │
│ Anna Beispiel                │     │ Konto: Gerät                 │
│ Gelöscht 23.12. · noch 30 T. │     │ [ Wiederherstellen ]         │
│ Bäckerei Probe               │     │   Endgültig löschen          │
│ Zusammengeführt 20.12. · …   │     └──────────────────────────────┘
└──────────────────────────────┘
```

- Menüpunkt „Papierkorb“ in der Liste, neueste Löschung zuerst. Antippen zeigt den Inhalt.
- **Wiederherstellen** legt den Kontakt neu an, mit Foto, Favorit und Verknüpfung der Teile untereinander. Er entsteht immer neu und ersetzt nie einen vorhandenen.
- Verknüpft Android ihn dabei von selbst mit jemandem, bleibt das so und wird genannt, wie beim Wiederherstellen aus einer Sicherung.
- Nimmt das alte Konto gerade keine neuen Kontakte an oder gibt es das Konto nicht mehr, fragt die App nach einem anderen. [Timo, für das gesperrte Gerät]
- Klappt es ganz, verschwindet der Eintrag. Klappt es nur für einen Teil, bleibt der Rest im Papierkorb.
- **Endgültig löschen** und **Papierkorb leeren** fragen nach und entfernen auch den Verlauf dieser Kontakte. [Timo]
- Vor dem Wiederherstellen entsteht keine Sicherung aller Kontakte, weil dabei kein vorhandener Kontakt geändert wird.

### Verlauf

- Menüpunkt „Verlauf“ in der Kontaktansicht. Bei verknüpften Kontakten stehen die Stände aller Teile zusammen, mit Konto.
- Festgehalten wird der Stand vor jedem Speichern im Formular, vor dem Zusammenführen (beim bleibenden Kontakt), vor dem Wiederherstellen aus einer Sicherung und vor dem Zurückholen eines Standes.
- Jeder Stand zeigt Datum, Anlass und **was sich gegenüber jetzt ändern würde**, in denselben Worten wie das Wiederherstellen aus einer Sicherung. Stände ohne Unterschied zu jetzt erscheinen nicht, zum Beispiel nach „Rückgängig“.
- **Diesen Stand zurückholen** ändert nur, was angezeigt wird. Der Stand davor kommt in den Verlauf, dazu gibt es „Rückgängig“. [Timo]
- Hat sich der Kontakt seit der Anzeige geändert, schreibt die App nichts und zeigt die Unterschiede neu.
- Lässt sich der alte Stand nicht festhalten, wird die Änderung trotzdem gespeichert, und die App sagt es. Speichern zu verweigern wäre schlimmer.
- Der Verlauf zieht beim Verschieben und beim Wiederherstellen aus dem Papierkorb mit um. [Timo]
- Gibt ein Abgleich dem Kontakt eine neue Nummer, ist der Verlauf für ihn nicht mehr zu finden. Das kommt selten vor.

### Frist und Ablage

- 30 Tage ab Löschung oder Änderung. [Timo, beim Verlauf Vorschlag von Claude] Entfernt wird beim Start der App und beim Öffnen von Papierkorb oder Verlauf. Einträge mit einem Datum in der Zukunft bleiben, weil dann die Uhr verstellt wurde.
- `files/trash` und `files/history`, außerhalb des Google-Backups. Beim Deinstallieren sind sie weg, das sagt die App.
- Format wie Sicherungen der Version 1 (`X-CLEARCONTACTS-VERSION:1`), eine Datei je Eintrag.

### Was nicht zurückkommt

Gruppen, Klingeltöne, Daten anderer Apps, die Einstellungen für Mailbox und SIM-Karte und ein paar seltene Angaben, wie bei den Sicherungen. Aus dem Papierkorb ist der Kontakt für Google und andere Apps ein neuer. Beim Zurückholen aus dem Verlauf bleibt all das unberührt, weil der Kontakt bestehen bleibt. Ein Foto, das sich nicht ganz lesen lässt, steht nur klein darin.

## Fehler

Technische Meldungen erscheinen nicht im Wortlaut. Eine beschädigte Datei wird im Papierkorb als „nicht lesbar“ gezeigt und lässt sich nur endgültig löschen.

## Prüfen

Unit-Tests zuerst. Gerätetests nur auf `emulator-5582` mit eigenen lokalen Kontakten namens `ZZ Test`: Dort ist das Google-Konto des Owners angemeldet, dessen Kontakte nie geändert oder gelöscht werden.

## Einordnung

1.1 wird auf dem Zweig `version-1.1` gebaut und kommt erst nach `main`, wenn 1.0 veröffentlicht ist. Die offenen Prüfungen für 1.0 bleiben davon unberührt.
