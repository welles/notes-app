# Oberflächenkonzept „Rahmen und Papier“

Verbindlich für Web, Android und Desktop. Herleitung, Befunde und die vollständigen Tabellen (Tokens, Typografie,
Komponenten, Interaktionsmuster, Zuordnung je Oberfläche, Wortschatz): [ui-review.md](ui-review.md), Abschnitt 4.

## Grundsätze

- Der Rahmen (Leisten, Menüs, Einstellungen) ist neutral. Farbe tragen nur das Papier der Notizen und der Akzent des
  aktiven Kontexts (Punkt im Kontext-Chip, 3-px-Linie unter der Kopfleiste).
- Keine Erklärtexte: Bedienelemente, Icons und kurze Wörter müssen reichen.
- Jede Aktion sieht überall gleich aus, heißt gleich und verhält sich gleich.

## Entscheidungen (2026-12-03)

- Der Editor speichert beim Schließen (✓, Esc, Zurück, Tippen daneben) und nach kurzer Tipppause, überall.
  „Änderungen verwerfen“ im ⋮-Menü stellt den Stand beim Öffnen wieder her.
- Android nutzt weiter die Systemfarben (Material You); der neutrale Rahmen hält den Unterschied klein.
- Jeder Kontext hat eine Akzentfarbe. Neue Kontexte bekommen die am wenigsten benutzte Farbe der Reihenfolge
  Blau, Grün, Orange, Lila, Pink, Gelb; der Server gibt farblosen Kontexten (auch „Privat“) beim Start einmalig eine.
- Löschen und Verschieben passieren sofort, mit „Rückgängig“ in der Snackbar statt Rückfrage.

## Maße

| Breitenklasse | Breite | Seitenrand | Kartenabstand | Mindest-Kartenbreite |
|---|---|---|---|---|
| kompakt | < 600 | 12 | 12 | 150 (zwei Spalten ab 360) |
| mittel | 600–839 | 16 | 16 | 200 |
| weit | ≥ 840 | 24 | 16 | 220 |

Abstände 4 · 8 · 12 · 16 · 24 · 32. Trefferflächen mindestens 48 (Touch) bzw. 32 (Maus). Radien: Papier 2,
Bedienelemente 8, Menüs und Dialoge 12, Chips rund. Anlegen: schmal „Neu“-Button unten rechts, breit
Schnellerfassung in der Kopfleiste (Enter speichert, Aufklapp-Icon öffnet den Editor).
