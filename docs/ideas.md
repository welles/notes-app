# Ideen – Entwurf

Stand: 2026-12-14. Umgesetzt: Schritt 1 (Server-Kern und Web), 2 (Android-App) und 3 (KI Stufe 1 und 2). Ergebnis eines Brainstormings; Entscheidungen, die beim Bauen fallen, stehen in `docs/decisions.md` („Ideen“).

## Wozu

Ideen hatten bisher keinen Ort. Stickies sind zu kurzlebig (wie echte Post-its: aufschreiben, wegwerfen). In Aufgaben verwässern Ideen die Liste und machen sie stressiger, als sie ist: Eine Idee kann man nicht abhaken. Ein Dokument (Google Docs, Notion) ist zum schnellen Festhalten zu schwerfällig.

Das Modul soll beides tragen: **den halben Satz aus dem Auto und die ausgearbeitete Spec mit Links.** Leitmotiv: *alles kann, nichts muss.*

## Grundsätze

- **Eine Idee wird gepflegt, nicht erledigt.** Kein Abhaken, kein Zähler, keine „17 offene Ideen“.
- **Erfassen so schnell wie bei Aufgaben:** Widget, Gemini, ein einziges Eingabefeld. Nichts ist Pflicht außer Text.
- **Ausgearbeitetheit ist implizit.** Keine Kategorien, Tags, Reifestufen oder Prioritäten: Das sind Prokrastinationsfallen. Wie weit eine Idee ist, sieht man an ihr selbst.
- **Das Dokument ist die Quelle der Wahrheit.** Alles, was bleibt, steht im Markdown-Text. Der Verlauf sorgt dafür, dass nichts verloren geht.
- **Alles zu einer Idee steht bei der Idee.** Vorschläge der KI, Verwandtes, Rückverweise, Gespräch: an der Idee, nicht in einer eigenen Ansicht oder einem Menü. So bleibt es im Kopf verbunden. Keine Benachrichtigungen.
- **Die KI hilft viel und darf mutig sein**, weil jede ihrer Änderungen eine Version im Verlauf ist.

## Plattformen

Web, eigene Android-App mit Widgets und Gemini-AppFunctions (wie Aufgaben). Kein Desktop-Client.

## Datenmodell

### `ideas.context`

Eigener Kontexttyp wie `tasks.context` (siehe `adding-a-module.md`, „Eigener Kontexttyp“). Gedacht vor allem für Arbeit und Privat. Standardkontext „Privat“ mit fester ID (neu vergeben, im Stil `019a0000-0000-7000-8000-0000000002xx`).

### `ideas.idea`

```json
{
  "contextId": "019a…",
  "title": "Ideen-Modul für Notes",
  "content": "Ein Ort für Ideen, von der Kurznotiz bis zur Spec …",
  "state": null,
  "icon": "<svg …>",
  "suggestions": [ { "type": "related", "ideaId": "019b…", "reason": "…" } ]
}
```

- `title`: optional, getrimmt, höchstens 500 Zeichen. Leer lassen ist normal: Haiku füllt ihn (siehe KI, Stufe 1). Wer ihn von Hand setzt, behält ihn.
- `content`: Markdown wie Stickies und Aufgabenbeschreibungen (derselbe Parser, Bilder inklusive). Ohne Längengrenze im Rahmen des Sync-Limits.
- `state`: `null` = lebt, `implemented` = umgesetzt, `released` = losgelassen. Andere Werte bleiben erhalten und gelten als `null`. Beide Endzustände landen im Archiv. Es gibt keinen Zustand dazwischen.
- `icon`: Opus-Piktogramm über `IconPainter` (Stil wie Einkauf und Aufgaben), gezeichnet aus Titel und Anfang des Texts, neu bei neuem Titel. Eigenes Tageslimit `Notes:Ai:IdeaIconsPerDay`.
- `suggestions`: Pflege-Hinweise der KI (Stufe 4), `null` wenn keine. Unbekannte Arten bleiben erhalten.
- Sortierung: **zuletzt angefasst** (letzte inhaltliche Änderung an Titel oder Text, nicht Icon oder Hinweise). Dafür ein eigenes Feld `touchedAt`, weil `modifiedAt` auch bei Icon und Hinweisen steigt.
- LWW ohne Konfliktkopien: Die überschriebene Fassung liegt im Verlauf (siehe unten).

### Verlauf (nicht im Sync)

Eine Tabelle `ideas_revision` auf dem Server: `ideaId`, Zeitpunkt, Urheber (`web`, `device:<name>`, `claude`), Titel und Text als vollständiger Schnappschuss.

- **Geschrieben beim Speichern einer inhaltlichen Änderung** im `SyncHandler`, in derselben Transaktion.
- **Zusammenfassen wie Google Docs:** Änderungen desselben Urhebers innerhalb von 10 Minuten verschmelzen zu einer Version. KI-Änderungen bekommen immer eine eigene.
- **Konflikte:** Verliert eine Fassung beim LWW, wird sie trotzdem als Version gespeichert, mit Markierung „überschrieben“. Sie ist also nie weg, und die Idee zeigt dezent, dass es eine überschriebene Fassung gibt.
- **Abruf nur online** über eigene Endpunkte (`GET /api/ideas/<id>/revisions`, `POST …/revisions/<rev>/restore`), nicht über den Sync: Der Verlauf ist das Sicherheitsnetz und muss nicht auf jedes Handy.
- **Wiederherstellen** = die alte Fassung als neue Änderung pushen. Damit entsteht wieder eine Version, und nichts wird zurückgespult.
- **Anzeige:** Liste der Versionen mit Urheber, Klick zeigt die Fassung mit hervorgehobenen Unterschieden zur aktuellen.
- Aufräumen: Versionen gelöschter Ideen verschwinden mit dem Tombstone. Sonst bleibt alles; Text ist klein.

## Ansichten

- **Liste** im aktiven Kontext, nach „zuletzt angefasst“. Kurze Ideen kompakt als eine Zeile mit Piktogramm, ausgearbeitete als Karte mit Vorschau der ersten Zeilen. Daran sieht man die Reife.
- **Idee:** Titel, Markdown-Editor (wie Stickies: Quelltext mit Live-Hervorhebung), darunter Rückverweise und Hinweise der KI. Verlauf, Gespräch, Umgesetzt und Loslassen sind Aktionen der Idee.
- **Archiv:** umgesetzte und losgelassene Ideen. Zurückholen geht jederzeit.
- **Papierkorb** wie in den anderen Modulen (`AddTrash`). Löschen ist etwas anderes als Loslassen.

## Erfassen

- **Web:** Eingabefeld oben in der Liste („N“ fokussiert), Enter legt an und bleibt in der Liste. Shift+Enter oder ein zweiter Knopf öffnet die neue Idee zum Weiterschreiben.
- **Android:** „+“ öffnet ein Eingabefeld mit Spracheingabe. Widget „Neue Idee“ (ein Feld bzw. Knopf, Kontext pro Widget).
- **Gemini (AppFunctions):** „Neue Idee …“ legt an; „Zur Idee X: …“ hängt einen Absatz an eine bestehende an (Suche nach Titel, bei mehreren Treffern die zuletzt angefasste). Ohne genannten Kontext rät Haiku ihn aus den Kontextnamen.
- **Umwandeln:** Capture-Ziel `ideas.idea`, damit „Umwandeln in … Idee“ aus Stickies und Aufgaben funktioniert. Damit lassen sich alte Ideen herüberholen.
- **„Daraus Aufgabe machen“:** legt in Aufgaben eine Aufgabe an, deren Beschreibung auf die Idee verweist. Die Idee bleibt und verweist auf die Aufgabe. So landet nur der umsetzbare Schritt auf der Todo-Liste.

## Verknüpfungen

- **Links zwischen Ideen** im Markdown als `[Titel](idea:<id>)`, analog zu `image:`. Beide Parser (C#, Kotlin) kennen das Schema; gemeinsame Testfälle in `api/markdown-cases.json`. Eingabe im Editor über `[[` mit Suche nach Titel.
- **Verweise in andere Module** (`task:`, `sticky:`) später nach demselben Muster bzw. über `core.link`, sobald es das gibt. Ein Modul hängt nicht von einem anderen ab: Auflösen übernimmt der Core.
- **Rückverweise** berechnet der Server aus den Texten (wie die Bildersuche im rohen Text) und zeigt sie unter der Idee.
- **Externe Links** wie gehabt. Titel-Vorschau für nackte URLs ist optional und kommt später.

## KI

Alles läuft auf dem Server über die Anthropic API (Schlüssel `Notes:Ai:ApiKey`, wie bisher). Ohne Schlüssel funktioniert das Modul vollständig, nur ohne Hilfe. Für die Hintergrundaufgaben reicht Haiku 5.5, fürs Schreiben und Brainstormen nehmen wir Opus 5.5. KI-Änderungen schreibt der Server unter der Sync-Sperre aus frisch gelesenen Daten (`PushCurrentAsync`, wie der `ShoppingClassifier`), als Version mit Urheber `claude`.

Geschätzte Kosten: 10–25 $ im Monat bei reger Nutzung. Tageslimits schützen vor Schleifen, nicht vor dem Budget.

### Stufe 1 – Beim Erfassen (Haiku, automatisch)

- **Titel** aus dem Text, wenn keiner gesetzt ist: knapp, in der Sprache des Texts.
- **Aufräumen von Diktat:** Füllwörter und Versprecher raus, Inhalt unverändert. Nur bei Ideen, die per Sprache oder Gemini kamen, und nur direkt nach dem Erfassen (einmal). Die Rohfassung bleibt im Verlauf.
- **Kontext raten**, wenn keiner genannt ist (nur Gemini).
- Piktogramm (Opus, siehe oben).

### Stufe 2 – In Form bringen (Opus, auf Knopfdruck)

- **Ordnen:** aus Notizen, Anhängseln und Stichworten wird ein gegliedertes Dokument. Nichts wird erfunden, nur sortiert, zusammengefasst und dezent formatiert (Markdown nicht übertreiben). Ergebnis sofort als neue Version, Rückgängig über den Verlauf.
- **Ausarbeiten:** Claude stellt 2–4 Fragen, die die Idee weiterbringen. Die Antworten (getippt oder diktiert) schreibt Claude in den Text ein. So wächst ein Funke zur Spec, ohne leeres Blatt.
- Eigenes Tageslimit `Notes:Ai:IdeaAssistPerDay`.

### Stufe 3 – Gespräch (Opus mit Websuche)

- Ein Chat an der Idee. Claude kennt das Dokument, die verlinkten Ideen und die Titel der anderen Ideen im Kontext. Mit Websuche (`web_search`), z. B. für „Gibt es das schon?“.
- **Flüchtig:** Der Verlauf des Gesprächs liegt nur im geöffneten Fenster bzw. Screen und wird nicht gespeichert.
- **„Ins Dokument übernehmen“** lässt Claude das Ergebnis des Gesprächs in den Text einarbeiten → neue Version. Danach darf das Gespräch weg.
- Antworten werden gestreamt (eigener Endpunkt mit SSE; `IStructuredAi` reicht dafür nicht, es braucht eine Chat-Schnittstelle im Core).
- Später denkbar: Gespräch per Sprache im Auto.

### Stufe 4 – Pflege (Haiku, im Hintergrund)

- Regelmäßig (z. B. nachts und nach Änderungen) über Titel und Kurzfassungen aller lebenden Ideen eines Kontexts:
  - **verwandt:** „gehört zu X“ → Hinweis mit Knopf „verknüpfen“ (setzt Links in beiden Texten).
  - **zusammenführen:** „X und Y sind dieselbe Idee“ → Hinweis mit Knopf, Opus führt zusammen, die andere Idee kommt ins Archiv (losgelassen, mit Verweis).
  - **loslassen?:** lange nicht angefasst und von einer anderen überholt → Hinweis.
- Hinweise stehen in `suggestions` **an der Idee** und werden dort angezeigt. Wegklicken merkt sich der Hinweis (bleibt mit `dismissed`, damit er nicht wiederkommt).
- **Widget „Idee von früher“:** zeigt eine ältere lebende Idee, die zu den zuletzt angefassten passt (Auswahl durch Haiku, täglich neu). Ohne KI: zufällig.

## Schritte

1. **Server-Kern und Web** (umgesetzt): Typen `ideas.context` und `ideas.idea`, Verlauf, Liste, Editor, Verlauf-Ansicht, Archiv, Papierkorb, Capture-Ziel (Umwandeln), Piktogramme. Fixtures, OpenAPI.
2. **Android-App** (`dev.welles.notes.ideas`, eigener Update-Kanal `/api/app/ideas`): HTTP-Endpunkte für den Verlauf; Liste, Editor, Verlauf, Archiv; Widget „Neue Idee“; AppFunctions „Neue Idee“ und „Zur Idee …“.
3. **KI Stufe 1 und 2** (umgesetzt): Titel, Diktat aufräumen, Kontext raten; Ordnen und Ausarbeiten (Web und Android).
4. **Verknüpfungen:** `idea:`-Links in beiden Parsern, `[[`-Eingabe, Rückverweise, „Daraus Aufgabe machen“ (umgesetzt).
5. **Gespräch:** Chat-Schnittstelle im Core, Streaming-Endpunkt, Websuche, „Ins Dokument übernehmen“ (umgesetzt).
6. **Pflege:** Hinweise an der Idee, Widget „Idee von früher“ (umgesetzt).
7. **Umzug:** alte Ideen aus Todoist (P3), Aufgaben und Stickies herüberholen: von Hand (Todoist abtippen bzw. diktieren, Stickies und Aufgaben per „Umwandeln in … Idee“). Kein Import.

## Offen

- Endzustände `implemented`/`released`: Genügt das, oder reicht ein einziges „Archiv“?
- Soll das Aufräumen von Diktat auch beim Tippen greifen? Vorschlag: nein, nur bei Sprache.
- Name der App auf dem Handy: „Ideen“?
- Zeitfenster für das Zusammenfassen von Versionen (Vorschlag 10 Minuten).
