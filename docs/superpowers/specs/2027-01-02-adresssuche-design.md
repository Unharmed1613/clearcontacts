# clearcontacts – Adresssuche im Formular

Stand: 02.01.2027 · Status: freigegeben von Timo am 02.01.2027

**[Timo]** = vom Inhaber festgelegt. Alles ohne Kennzeichnung ist Vorschlag von Claude.

## Worum es geht

Wer eine Adresse einträgt, füllt heute fünf Felder von Hand aus. Künftig genügt eine grobe Eingabe wie „Hauptstr 5 Bremen“: clearcontacts sucht die Adresse online und füllt Straße, PLZ, Ort, Region und Land. [Timo: Online-Suche]

## Ziele

1. Eine Adresse mit einer Eingabe und zwei Tipps vollständig eintragen.
2. Ohne ausdrückliche Zustimmung wird nichts gesendet. Gefragt wird beim ersten Eintippen einer Adresse. [Timo]
3. Wer ablehnt, trägt Adressen ein wie bisher.

## Nicht-Ziele

- Vorschläge bei jedem Buchstaben, Karte, Standort.
- Gespeicherte Adressen prüfen oder im Ganzen ergänzen.

## Anti-Ziele

- Die App sendet etwas, bevor der Nutzer zugestimmt und auf „Adresse suchen“ getippt hat.
- Ein Treffer überschreibt eine Eingabe, ohne dass es ein Zurück gibt.
- App, Store oder Website versprechen weiter „kein Internet“.

## Ansätze

| Ansatz | Vorteil | Nachteil |
| --- | --- | --- |
| **A. Geocoder von Android, mit Knopf** (gewählt) [Timo] | kein Schlüssel, kein eigener Server, kein Preis gefunden; gesendet wird nur auf Knopfdruck | keine Garantie für Treffer; fehlt auf Geräten ohne passenden Dienst |
| B. Bezahlter Dienst mit Vorschlägen beim Tippen | bequemer | Konto, mögliche Kosten, jeder Zwischenstand geht an den Anbieter |
| C. Nur Adressen aus den eigenen Kontakten | ohne Internet | findet keine neuen Adressen |

## Verhalten

### Erste Frage

- Sie erscheint, sobald jemand zum ersten Mal in ein Adressfeld tippt, als Kasten unter der Straße. Kein Dialog, damit Tastatur und Eingabe bleiben.
- Text: „Adressen online suchen? clearcontacts kann Adressen für dich vervollständigen. Dafür geht die eingetippte Adresse über das Internet an den Adressdienst deines Handys, meist Google. Namen und andere Angaben werden nicht mitgeschickt.“
- Knöpfe: „Aktivieren“ und „Nein, danke“. Beide Antworten werden gespeichert, danach kommt die Frage nicht wieder.
- Verlässt man das Formular ohne Antwort, bleibt die Suche aus, und die Frage kommt beim nächsten Mal wieder.
- In den Einstellungen gibt es den Schalter „Adressen online suchen“, anfangs aus. Er ändert die Antwort jederzeit.
- Ohne Adressdienst auf dem Gerät (`Geocoder.isPresent()`) fehlen Frage, Knopf und Schalter.

### Suchen

- Nach der Zustimmung steht „Adresse suchen“ unter der Straße, sobald dort etwas steht. Auch „Aktivieren“ allein sendet noch nichts.
- Gesendet wird, was in den fünf Adressfeldern steht, sonst nichts aus dem Kontakt.
- Bis zu fünf Treffer erscheinen unter dem Knopf, auch wenn es nur einer ist. Ein Tipp füllt die Felder.
- Was der Treffer nicht kennt, bleibt stehen. Fehlt ihm die Hausnummer, bleibt die eingetippte erhalten, soweit sie sich eindeutig erkennen lässt; sonst bleibt die Straße unverändert.
- „Rückgängig“ stellt die vorige Eingabe wieder her, solange die Adresse danach nicht geändert wurde. Im Kontakt landet alles erst mit „Speichern“.
- Ändert sich die Eingabe während der Suche, wird das Ergebnis verworfen.
- Meldungen: „Keine Adresse gefunden“ und „Suche nicht möglich. Bist du online?“. Nach 10 Sekunden gilt die Suche als fehlgeschlagen.
- Adressen, die aus einem einzigen Text bestehen (`parts == null`), bekommen keine Suche.

## Technik

- `AddressLookup` als Schnittstelle, dahinter der Geocoder: ab Android 13 mit `GeocodeListener`, darunter der blockierende Aufruf auf einem Hintergrund-Thread. Tests nutzen eine Attrappe.
- Übersetzung eines Treffers in `AddressParts` als reine Funktion in `core`, mit Unit-Tests für Deutschland, USA, Großbritannien und fehlende Teile.
- Die Antwort (nicht gefragt, an, aus) liegt in `Settings`.
- Neue ADR: Warum die App jetzt online sucht, und weshalb über Android.

## Vor dem Bau zu klären

- Braucht der Geocoder die Berechtigung `INTERNET`? Die Android-Doku nennt keine. Kurzer Versuch im Emulator; nur wenn nötig, kommt sie ins Manifest.
- Verlangen Googles Bedingungen einen Quellenhinweis bei den Treffern? Wenn ja, steht er unter der Liste.
- Was gehört ins Play-Formular zur Datensicherheit?

## Texte

Mit derselben Version ändern sich, übersetzt in 17 Sprachen: Berechtigungstext der App, Store-Texte und Website. Datenschutz (Englisch), README, Checkliste und Statusdatei ziehen nach. Aus „kein Internetzugriff“ wird sinngemäß „sendet nichts, außer du schaltest die Adresssuche ein“. Website und Store gehen erst mit der neuen Version online, nicht vorher.

## Prüfung

- Unit-Tests: Übersetzung der Treffer, Antwort auf die Frage, verworfene Ergebnisse, Rückgängig.
- Gerätetest mit Attrappe: Vor der Zustimmung und vor dem Knopfdruck gibt es keinen Aufruf des Dienstes.
- Emulator 5582 mit der Dev-Version: öffentliche Adressen aus mehreren Ländern, Flugmodus, große Schrift, dunkel, Arabisch. Echte Kontakte bleiben unberührt.
