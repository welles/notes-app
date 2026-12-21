# Checklisten – Entwurf

Stand: 2026-12-21. Umgesetzt: alle vier Schritte (Server und Web, Piktogramme, Android-App, Widget). Ergebnis eines Gesprächs; Entscheidungen, die beim Bauen fallen, stehen in `docs/decisions.md` („Checklisten“).

## Wozu

Wiederkehrende Abläufe und Packlisten: Einmal als **Vorlage** anlegen, bei Bedarf als **Lauf** einfügen und abhaken. Aufgaben passen dafür nicht: 40 Packpunkte würden die Aufgabenliste fluten, und ein Ablauf ist mehr als eine einzelne Aufgabe.

## Grundsätze

- **Vorlage und Lauf sind getrennt.** Ein Lauf ist eine Kopie der Vorlage zum Zeitpunkt des Starts. Spätere Änderungen an der Vorlage ändern laufende Läufe nicht.
- **Die Vorlage wird mit der Zeit besser.** Was einem im Lauf einfällt, lässt sich mit einem Schalter gleich in die Vorlage übernehmen.
- **Zwei Arten, abzuhaken:** erledigt und nicht zutreffend (wie bei GitHub-Issues „completed“ und „not planned“).
- **Ein Lauf endet nur, wenn man ihn abschließt**, nicht von selbst mit dem letzten Haken. Danach verschwindet er; es gibt keinen Verlauf.
- **Varianten sind eigene Vorlagen** (z. B. „Packliste Strand“, „Packliste Ski“), keine Bedingungen an Punkten.
- **Offline abhaken** in der App, Sync wie in den anderen Modulen.

## Plattformen

Web und eigene Android-App mit Widget. Kein Desktop-Client.

## Begriffe

| Begriff | Bedeutung |
|---|---|
| Vorlage | Name, Piktogramm, Abschnitte und Punkte. Wird nicht abgehakt. |
| Lauf | eingefügte Checkliste zum Abhaken, aus einer Vorlage oder leer |
| Abschnitt | eine Ebene der Gliederung (z. B. „Kleidung“, „Bad“), keine Verschachtelung |
| Punkt | eine Zeile zum Abhaken, mit optionaler Notiz |

## Datenmodell

Sync ist LWW pro Entität. Damit gleichzeitiges Abhaken (Widget, Web, App) nichts verliert, sind Abschnitte und Punkte **eigene Entitäten** und nicht ein Array in Vorlage bzw. Lauf.

### `checklists.context`

Eigener Kontexttyp wie `tasks.context` und `ideas.context` (siehe `adding-a-module.md`, „Eigener Kontexttyp“). Ein Kontext ist die oberste Ebene und trennt Inhalte vollständig (z. B. Arbeit und Privat). Standardkontext „Privat“ mit fester ID `019a0000-0000-7000-8000-000000000301`.

### `checklists.template`

```json
{
  "contextId": "019a…",
  "title": "Packliste Strand",
  "icon": "<svg …>",
  "position": 3.0
}
```

- `title`: Pflicht, getrimmt, höchstens 500 Zeichen.
- `icon`: Piktogramm (siehe unten), neu bei neuem Titel.
- `position`: eigene Reihenfolge per Ziehen (Mittelwert der Nachbarn, wie bei Stickies).

### `checklists.run`

```json
{
  "contextId": "019a…",
  "templateId": "019b…",
  "title": "Packliste Strand – Mallorca",
  "icon": "<svg …>"
}
```

- `templateId`: die Vorlage, aus der der Lauf stammt; `null` bei einem leeren Lauf. Zeigt sie auf eine gelöschte Vorlage, verhält sich der Lauf wie ohne Vorlage.
- `title`: beim Starten vorbelegt mit dem Namen der Vorlage, änderbar. Kein automatisches Datum.
- `icon`: beim Start von der Vorlage übernommen; bei einem leeren Lauf eigenes Piktogramm aus dem Titel.
- `contextId`: der Kontext der Vorlage zum Zeitpunkt des Starts.
- Sortierung: zuletzt gestartet zuerst (`createdAt`).
- **Abschließen** löscht den Lauf (Tombstone); ein eigenes „Löschen“ gibt es für Läufe nicht. Der Papierkorb zeigt ihn als „Lauf“, Wiederherstellen holt ihn samt Haken zurück. (Ein Feld `closedAt` gibt es nicht: Ein Löschen trägt im Sync keine Daten mit.)

### `checklists.section`

```json
{
  "templateId": "019b…",
  "runId": null,
  "templateSectionId": null,
  "title": "Bad",
  "position": 1.0
}
```

- Gehört **entweder** zu einer Vorlage (`templateId`) **oder** zu einem Lauf (`runId`).
- `templateSectionId`: nur im Lauf, der Abschnitt der Vorlage, aus dem er stammt.
- Punkte ohne Abschnitt stehen oben, vor dem ersten Abschnitt.

### `checklists.item`

```json
{
  "templateId": null,
  "runId": "019c…",
  "sectionId": "019d…",
  "templateItemId": "019e…",
  "title": "Zahnbürste",
  "note": "Ersatzkopf nicht vergessen",
  "position": 4.0,
  "state": "done",
  "checkedAt": "2026-12-21T08:12:00.000Z"
}
```

- Gehört **entweder** zu einer Vorlage **oder** zu einem Lauf, wie Abschnitte.
- `title`: Pflicht, höchstens 500 Zeichen. Mengen stehen einfach im Text („3× T-Shirt“).
- `note`: optional, Markdown (derselbe Parser wie Stickies). Klein unter dem Punkt angezeigt. **Bilder kommen später** über `image:` wie bei Stickies und Aufgaben; deshalb schon jetzt Markdown.
- `templateItemId`: nur im Lauf, der Punkt der Vorlage, aus dem er stammt. Grundlage für „In Vorlage übernehmen / ändern / entfernen“.
- `state`: nur im Lauf. `null` = offen, `done` = erledigt, `skipped` = nicht zutreffend. Andere Werte bleiben erhalten und gelten als offen.
- `checkedAt`: Zeitpunkt des letzten Abhakens, für „Rückgängig“ und Anzeige nicht nötig, aber billig.
- Abschnitte und Punkte haben keinen Kontext, sie gehören zu ihrer Vorlage bzw. ihrem Lauf. Wird diese(r) gelöscht, bleiben sie unverändert (so kommt sie aus dem Papierkorb ganz zurück); sobald sie den Papierkorb verlassen hat (30 Tage), löscht der Server sie (`ChecklistCleanup`). Verschieben in einen anderen Kontext betrifft nur Vorlage bzw. Lauf.

### Piktogramme

Vorlagen, Abschnitte und Punkte bekommen Piktogramme (Opus über `IconPainter`, Stil wie Einkauf, Aufgaben und Ideen).

- **Pro Text gemerkt**, wie die Produkte im Einkauf: eigener Typ `checklists.icon`, dessen ID die UUIDv5 des normalisierten Texts ist (NFC, getrimmt, Leerraum zusammengefasst, alle führenden Anzahlen wie „3×“ entfernt, Kleinschreibung; gemeinsame Testfälle in `api/checklist-icon-ids.json`). „Zahnbürste“ wird einmal gezeichnet, egal in wie vielen Vorlagen und Läufen sie vorkommt, „3× T-Shirt“ teilt sich das Bild mit „T-Shirt“. Der Speicher ist kontextübergreifend; er enthält keine Inhalte, nur Bilder zu Wörtern.
- Vorlagen speichern ihr Piktogramm selbst (aus dem Titel), Läufe übernehmen es beim Start; ein Lauf, der vor dem Zeichnen gestartet wurde, bekommt es mit. Läufe ohne (lebende) Vorlage bekommen eins aus ihrem Titel.
- Bis ein Piktogramm da ist, steht ein neutraler Platzhalter.
- **„Piktogramm neu zeichnen“** im Menü von Vorlage, Abschnitt und Punkt (bei Abschnitt und Punkt: neu für diesen Text überall).
- Eigenes Tageslimit `Notes:Ai:ChecklistIconsPerDay`. Ohne KI-Schlüssel funktioniert alles, nur mit Platzhaltern.

## Ansichten

### Liste (Startseite des Moduls)

Im aktiven Kontext:

1. **Läufe**, zuletzt gestartet zuerst, je mit Piktogramm und Fortschritt („12/30“; nicht zutreffend zählt als erledigt).
2. **Vorlagen**, in eigener Reihenfolge per Ziehen.
3. Knopf **„Leerer Lauf“** für eine schnelle Einmal-Checkliste.

### Vorlage

- Titel, Abschnitte und Punkte bearbeiten: anlegen, umbenennen, Notiz, löschen, per Ziehen sortieren (auch zwischen Abschnitten).
- **„Lauf starten“** fragt nach dem Namen (vorbelegt) und öffnet den neuen Lauf.
- Menü: In Kontext verschieben (nur die Vorlage; offene Läufe bleiben in ihrem Kontext), Löschen (offene Läufe bleiben erhalten).

### Lauf

- Abschnitte einklappbar, mit Fortschritt pro Abschnitt („Bad 4/6“), Gesamtfortschritt oben.
- Abgehakte Punkte **bleiben an ihrem Platz**. Schalter **„Abgehakte ausblenden“**, pro Gerät gespeichert (nicht synchronisiert).
- **Abhaken:**
  - Tippen auf die Box = erledigt, erneut tippen = wieder offen.
  - Langes Drücken (Web: Menü oder Rechtsklick) = nicht zutreffend.
  - **Wischen** (App und Web bei Touch): nach rechts = erledigt, nach links = nicht zutreffend. Ein abgehakter Punkt wird mit Wischen in beide Richtungen wieder offen.
  - Nach jedem Abhaken kurz „Rückgängig“.
- **Darstellung:** erledigt = Haken und durchgestrichen; nicht zutreffend = Strich statt Haken, ausgegraut, nicht durchgestrichen.
- **Menü eines Abschnitts:** „Alle offenen: nicht zutreffend“ (z. B. „Ski“ fällt diesmal weg), umbenennen, Piktogramm neu zeichnen.
- **Nachträglich hinzufügen:** am Ende jedes Abschnitts eine Zeile „+ Punkt“ (und „+ Abschnitt“ am Ende des Laufs), mit Schalter **„auch in Vorlage“, standardmäßig an**. Der neue Punkt landet in der Vorlage im entsprechenden Abschnitt hinter dem Vorgänger, der ihm entspricht (sonst am Ende des Abschnitts). Fehlt der Abschnitt in der Vorlage, wird er dort mit angelegt. Ohne Vorlage gibt es den Schalter nicht.
- **Menü eines Punkts:** Bearbeiten (Titel, Notiz; nur im Lauf), nicht zutreffend, Löschen, Piktogramm neu zeichnen, und mit Vorlage:
  - ohne Gegenstück in der Vorlage: **„In Vorlage übernehmen“**
  - mit Gegenstück: **„In Vorlage ändern“** (nur, wenn Titel oder Notiz abweichen) und **„Aus Vorlage entfernen“**
- **„Als Vorlage speichern“** (Menü des Laufs): legt eine neue Vorlage mit allen Abschnitten und Punkten an (ohne Haken) und verknüpft den Lauf mit ihr. Praktisch für leere Läufe.
- **„Abschließen“**: geht jederzeit. Sind Punkte offen, fragt es nach („3 Punkte sind noch offen. Trotzdem abschließen?“). Danach liegt der Lauf im Papierkorb.

### Papierkorb

Wie in den anderen Modulen (`AddTrash`): gelöschte Vorlagen, abgeschlossene Läufe, gelöschte Kontexte. Einzelne Abschnitte und Punkte erscheinen nicht einzeln.

## Android

- Eigene App **„Checklisten“**, Paket `dev.welles.notes.checklists`, eigene Datenbank, synchronisiert nur `checklists.*`, eigener Update-Kanal `/api/app/checklists` (wie Ideen).
- Ansichten wie im Web.
- **Widget „Lauf“:**
  - Zeigt einen fest gewählten Lauf mit seinen Punkten zum Abhaken.
  - **Ohne gewählten Lauf** zeigt es die offenen Läufe des aktiven Kontexts der App zum Antippen; der gewählte bleibt fest, auch wenn die App den Kontext wechselt.
  - Wird der Lauf abgeschlossen oder gelöscht, zeigt das Widget wieder die Auswahl.
  - Im Widget: erledigt antippen und erneut antippen zum Zurücknehmen. Nicht zutreffend, Hinzufügen und alles andere in der App (Tipp auf den Titel öffnet den Lauf).
  - Einstellung pro Widget: **„Abgehakte ausblenden“**.
  - Starten neuer Läufe nur in der App.

## Schritte

1. **Server-Kern und Web** (umgesetzt): Typen `checklists.context`, `.template`, `.run`, `.section`, `.item`; Liste, Vorlage, Lauf (Abhaken, Wischen, Rückgängig, Abschnitts-Menü, „auch in Vorlage“, Abschließen), Papierkorb. Fixtures, OpenAPI.
2. **Piktogramme** (umgesetzt): `checklists.icon`, Painter für Vorlagen, Abschnitte und Punkte, Neu zeichnen.
3. **Android-App** (umgesetzt): Liste, Vorlage, Lauf, Wischen, Papierkorb.
4. **Widget „Lauf“** (umgesetzt).

## Später

- Fotos in der Notiz eines Punkts (`image:` wie bei Stickies und Aufgaben).
- Vorlage aus Text (eine Zeile pro Punkt, `## Abschnitt`, `- [ ]`) und „Umwandeln in … Checkliste“ aus Stickies.
- KI: Vorlage aus einem Satz („Packliste für 5 Tage Skiurlaub“).
- Gemini (AppFunctions): „Starte Checkliste …“, „Hake … ab“.
- Zeitliche Auslöser (z. B. jeden Sonntag „Wochenreview“), evtl. über wiederkehrende Aufgaben.
