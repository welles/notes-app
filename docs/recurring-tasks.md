# Wiederkehrende Aufgaben – Entwurf

Stand: 2026-12-10. Umgesetzt: Schritt 1 (Server-Kern), 2 (Schnelleingabe und KI, Server), 3 (Web) und 4 (Apps). Entscheidungen im Kurzformat: `docs/decisions.md`, „Wiederkehrende Aufgaben“.

## Verhalten in einem Satz

Eine Aufgabe mit Wiederholung bleibt beim Abhaken offen und springt auf ihren nächsten Termin. Nur **„Endgültig erledigen“** im Menü der Aufgabe schließt sie wirklich ab (`completedAt`); erst dann landet sie unter „Erledigt“.

## Zwei Arten der Wiederkehr

| Art | `from` | Nächster Termin | Beispiele |
|---|---|---|---|
| **Fester Rhythmus** | `due` | der nächste Termin der Regel nach **max(Termin, heute)**; verpasste Termine werden übersprungen | „jeden Montag“, „jeden ersten Donnerstag“, „jeden 15.“, „werktags“ |
| **Nach Erledigung** | `done` | **Tag des Abhakens + Intervall** | „jede Woche“, „alle 30 Tage“, „jeden Monat“ |

**Grundregel, damit es vorhersagbar bleibt:**

- Eine Regel, die **nur ein Intervall** nennt („jede Woche“, „alle 3 Monate“), zählt ab dem Abhaken.
- Eine Regel mit **Anker** (Wochentag, Tag im Monat, n-ter Wochentag, Monat, Startdatum mit „ab …“) hat einen festen Rhythmus.
- Ein Zusatz übersteuert das: „nach Erledigung“, „nach dem Abhaken“ oder „seit dem letzten Mal“ erzwingen `done`, „fest“ oder „regelmäßig“ erzwingen `due` (dann ist heute bzw. der genannte Tag der Anker). Im Dialog gibt es dafür einen Schalter.
- `done` gibt es nur für reine Intervalle. „Alle 2 Wochen montags nach Erledigung“ wird `due`, weil sonst nicht klar wäre, welcher Montag gemeint ist.

## Internes Modell: eine Teilmenge von RRULE (RFC 5545)

Statt eines eigenen Schemas speichern wir eine **RRULE** wie im iCalendar-Format, plus Art und Anker. Die Gründe:

- Alle Todoist-Regeln lassen sich damit ausdrücken, und die Bedeutung ist seit Jahren genau festgelegt.
- Die KI kennt RRULE sehr gut. Sie liefert damit verlässlicher etwas Gültiges als mit einem selbst erfundenen JSON-Schema.
- Später gibt es einen ICS- oder CalDAV-Export ohne Umrechnung.

Wie beim Markdown und bei `TaskInput` gibt es **eine eigene, kleine Implementierung in C# und eine in Kotlin**, mit gemeinsamen Testfällen in `api/recurrence-cases.json`. Die Apps müssen offline abhaken können und dabei denselben nächsten Termin errechnen wie der Server.

### Feld an `tasks.task`

```json
"recurrence": {
  "rule": "FREQ=MONTHLY;BYDAY=1TH",
  "from": "due",
  "start": "2026-12-03",
  "input": "jeden ersten Donnerstag"
},
"lastDoneAt": "2026-12-03T17:12:00Z"
```

- `rule`: die RRULE ohne `DTSTART`. Sie wird normalisiert gespeichert (feste Reihenfolge der Teile, Großschreibung), damit gleiche Regeln gleich aussehen.
- `from`: `due` oder `done`.
- `start`: der Anker (wie `DTSTART`), als Tag ohne Uhrzeit. Er ist wichtig, weil `TaskRescheduler` `dueDate` verschiebt. Der Rhythmus darf daran nicht hängen, und bei „alle 2 Wochen montags“ legt der Anker fest, welche Montage gelten.
- `input`: die erkannte Wendung, wie sie getippt wurde (nur zur Anzeige im Dialog).
- `remaining`: übrige Male bei „5 mal“, sonst fehlend; wird beim Abhaken heruntergezählt. (Nicht `COUNT` der RRULE: der zählt Termine ab `start`, verpasste mit.)
- `lastDoneAt`: „Zuletzt erledigt am …“ im Dialog. Mehr Verlauf gibt es nicht, und es entsteht kein Archiv-Eintrag pro Abhaken.
- Unbekannte Teile einer RRULE (von neueren Versionen) bleiben erhalten. Eine Regel, die diese Version nicht versteht, gilt beim Abhaken wie „Endgültig erledigen“ und zeigt „Wiederholung (unbekannt)“.
- **Invariante:** Mit Wiederholung gibt es immer ein `dueDate`. Wer im Dialog „Ohne“ wählt, entfernt die Wiederholung mit.

### Unterstützte Teilmenge

| Teil | Werte |
|---|---|
| `FREQ` | `DAILY`, `WEEKLY`, `MONTHLY`, `YEARLY` |
| `INTERVAL` | 1–999 |
| `BYDAY` | `MO`…`SU`, bei MONTHLY/YEARLY auch mit Ordnungszahl (`1TH`, `-1FR`, `-2FR`) |
| `BYMONTHDAY` | 1…31, −1…−31 (vom Monatsende) |
| `BYMONTH` | 1–12 |
| `BYSETPOS` | ±1…±31 (für „erster/letzter Werktag“, auch „10. Werktag“) |
| `UNTIL` | Tag (`yyyyMMdd`) |

Bewusst **abweichend von RFC 5545**: Ein Tag im Monat, den es nicht gibt, wird auf den letzten Tag **gekürzt** statt übersprungen (wie Todoist). „Jeden 31.“ fällt im Februar auf den 28./29., „jährlich am 29.2.“ auf den 28.2. Doppelte Treffer werden zusammengefasst. `WKST` ist immer Montag.

Nicht unterstützt (die KI gibt dann keine Regel zurück, die Aufgabe bekommt nur einen Tag): Uhrzeiten und Mehrfaches am Tag („zweimal täglich“), Feiertage, gemischte Regeln („jeden Montag und jeden 15.“, die RRULE nur als Schnittmenge kennt) sowie `done` mit Anker.

## Abhaken genau definiert

Es gibt eine Funktion `Next(rule, from, start, due, today) → DateOnly?`, in beiden Sprachen gleich und durch die gemeinsamen Testfälle geprüft:

- **`from = due`:** der erste Termin der Regel (ab `start`) **echt nach max(due, today)**.
  - Pünktlich abgehakt („jeden Montag“, heute ist Montag) → nächster Montag.
  - Zu früh abgehakt (fällig am Montag, abgehakt am Donnerstag davor) → der Montag danach. Der fällige Termin gilt als erledigt.
  - **Verpasst:** Ein nicht abgehakter Termin bleibt offen und steht jeden Tag unter „Heute“ (wie jede Aufgabe mit vergangenem Tag), bis er abgehakt wird. Erst dann gilt der nächste Termin nach dem Tag des Abhakens: Montag verpasst, Dienstag abgehakt → nächster Montag. „Jeden Tag“ gestern verpasst, heute abgehakt → morgen. Verpasste Termine werden nicht einzeln nachgeholt.
- **`from = done`:** heute + Intervall (`DAILY` n Tage, `WEEKLY` 7·n Tage, `MONTHLY` n Monate mit gekürztem Monatstag, `YEARLY` n Jahre).
- Ist danach `UNTIL` überschritten oder `remaining` aufgebraucht, gibt `Next` `null` zurück. Das Abhaken wird dann zum endgültigen Erledigen.

Beim Abhaken schreibt die App `dueDate = Next(…)`, `lastDoneAt = jetzt` und gegebenenfalls `remaining − 1`. `completedAt` bleibt leer. Das ist ein normales LWW-Schreiben. Haken zwei Geräte offline denselben Termin ab, kommen sie bei `due` auf denselben Tag.

**Erster Termin**, wenn die Eingabe keinen Tag nennt: bei `due` der erste Termin ab heute („jeden Montag“ an einem Donnerstag → nächster Montag; „werktags“ an einem Samstag → Montag), bei `done` heute (wie in Todoist). Mit „ab 4.1.“ ist der genannte Tag gleichzeitig `start`.

### Ältere Apps

Apps ohne diese Funktion kennen `recurrence` nicht, behalten es aber (unbekannte Felder bleiben erhalten). Haken sie ab, setzen sie nur `completedAt`. **Vertrag:** Wer endgültig erledigt, setzt `completedAt` und `lastDoneAt` auf denselben Zeitpunkt. Setzt ein Schreiben `completedAt` an einer offenen Aufgabe mit Wiederholung, ohne dass `lastDoneAt` gleich ist, schiebt der Server sie stattdessen auf den nächsten Termin (mit `lastDoneAt` = `completedAt`; eine laufende KI-Lesung der Eingabe endet). Endet die Regel oder versteht der Server sie nicht, bleibt sie erledigt. So braucht es keine Mindestversion und keinen Blick auf den `Notes-Client`-Header.

## Erkennung

### Statisch: `TaskInput` (C# und Kotlin, offline)

Ein neuer Span-Typ `recurrence`; die Fälle kommen nach `api/task-input-cases.json`. Erkannt wird **eine** Wiederholung pro Eingabe, wie heute ein Tag. „ab <Tag>“ und „bis <Tag>“ gehören zum Span der Regel. Ein eigenständiger Tag („morgen“) neben der Regel ist ihr erster Termin.

### Dynamisch: `TaskInputReader` (KI)

Das Schema bekommt `recurrence: { rule, from }` (oder leer). Der Server prüft die RRULE gegen die Teilmenge oben und normalisiert sie. Ungültiges wird verworfen, als hätte die KI nichts erkannt. Die Anweisung lautet: nur eine Wiederholung, die die Eingabe **ausdrücklich** nennt, nach der Grundregel oben. Damit gilt wie bisher: Die KI ergänzt, was die Regeln nicht kennen, und nimmt weg, was sie falsch erkannt haben. Solange `inputPending` gilt, darf sie auch die Wiederholung setzen oder ändern; wer sie vorher selbst ändert, beendet das.

Die **Anzeige** („Jeden 1. Do im Monat“) erzeugt immer der Code aus der Regel, nie die KI. Dafür gibt es eine Funktion `Label(recurrence)` in beiden Sprachen mit gemeinsamen Fällen. So sieht dieselbe Regel überall gleich aus.

## Regelliste

Legende: **S** = statischer Parser, **K** = nur KI. Die KI kann natürlich auch alles, was S kann.

### Täglich

| Eingabe | RRULE | from | |
|---|---|---|---|
| täglich, jeden Tag | `FREQ=DAILY` | done | S |
| alle 2 Tage, jeden zweiten Tag, jeden 2. Tag, jeden anderen Tag | `FREQ=DAILY;INTERVAL=2` | done | S |
| alle 30 Tage | `FREQ=DAILY;INTERVAL=30` | done | S |
| werktags, jeden Werktag, an Werktagen | `FREQ=WEEKLY;BYDAY=MO,TU,WE,TH,FR` | due | S |
| Mo–Fr, jeden Mo-Fr, montags bis freitags | `FREQ=WEEKLY;BYDAY=MO,TU,WE,TH,FR` | due | S |
| jedes Wochenende, an jedem Wochenende | `FREQ=WEEKLY;BYDAY=SA` | due | S |
| am Wochenende (gemeint wiederkehrend) | `FREQ=WEEKLY;BYDAY=SA` | due | K |
| alle 3–4 Tage, alle paar Tage | `FREQ=DAILY;INTERVAL=3` | done | K |

### Wöchentlich

| Eingabe | RRULE | from | |
|---|---|---|---|
| wöchentlich, jede Woche | `FREQ=WEEKLY` | done | S |
| alle 2 Wochen, jede zweite Woche, zweiwöchentlich, 14-tägig, vierzehntägig | `FREQ=WEEKLY;INTERVAL=2` | done | S |
| jeden Montag, montags, immer montags | `FREQ=WEEKLY;BYDAY=MO` | due | S |
| jeden Mo und Do, montags und donnerstags, jeden Mo, Mi, Fr | `FREQ=WEEKLY;BYDAY=MO,TH` | due | S |
| jeden zweiten Montag, alle 2 Wochen montags, alle 2 Wochen am Montag | `FREQ=WEEKLY;INTERVAL=2;BYDAY=MO` | due | S |
| jede gerade/ungerade Woche montags | `FREQ=WEEKLY;INTERVAL=2;BYDAY=MO` mit passendem `start` | due | K |

### Monatlich

| Eingabe | RRULE | from | |
|---|---|---|---|
| monatlich, jeden Monat | `FREQ=MONTHLY` | done | S |
| alle 2 Monate, zweimonatlich | `FREQ=MONTHLY;INTERVAL=2` | done | S |
| vierteljährlich, quartalsweise, alle 3 Monate | `FREQ=MONTHLY;INTERVAL=3` | done | S |
| halbjährlich, alle 6 Monate | `FREQ=MONTHLY;INTERVAL=6` | done | S |
| jeden 15., am 15. jedes Monats, monatlich am 15. | `FREQ=MONTHLY;BYMONTHDAY=15` | due | S |
| jeden 1. und 15. | `FREQ=MONTHLY;BYMONTHDAY=1,15` | due | S |
| jeden 31. | `FREQ=MONTHLY;BYMONTHDAY=31` (gekürzt) | due | S |
| jeden Monatsanfang, jeden Monatsersten | `FREQ=MONTHLY;BYMONTHDAY=1` | due | S |
| jedes Monatsende, jeden Monatsletzten, jeden letzten Tag im Monat, zu jedem Ultimo | `FREQ=MONTHLY;BYMONTHDAY=-1` | due | S |
| jeden ersten Donnerstag (im Monat) | `FREQ=MONTHLY;BYDAY=1TH` | due | S |
| jeden letzten Freitag | `FREQ=MONTHLY;BYDAY=-1FR` | due | S |
| jeden vorletzten Freitag | `FREQ=MONTHLY;BYDAY=-2FR` | due | S |
| jeden 2. und 4. Dienstag | `FREQ=MONTHLY;BYDAY=2TU,4TU` | due | S |
| jeden ersten Werktag (im Monat) | `FREQ=MONTHLY;BYDAY=MO,TU,WE,TH,FR;BYSETPOS=1` | due | S |
| jeden letzten Werktag | `FREQ=MONTHLY;BYDAY=MO,TU,WE,TH,FR;BYSETPOS=-1` | due | S |
| alle 2 Monate am 1. | `FREQ=MONTHLY;INTERVAL=2;BYMONTHDAY=1` | due | S |
| 3 Tage vor Monatsende | `FREQ=MONTHLY;BYMONTHDAY=-4` | due | K |
| Monatsmitte | `FREQ=MONTHLY;BYMONTHDAY=15` | due | K |

### Jährlich

| Eingabe | RRULE | from | |
|---|---|---|---|
| jährlich, jedes Jahr | `FREQ=YEARLY` | done | S |
| alle 2 Jahre | `FREQ=YEARLY;INTERVAL=2` | done | S |
| jeden 24.12., jährlich am 24.12., jedes Jahr am 24.12. | `FREQ=YEARLY;BYMONTH=12;BYMONTHDAY=24` | due | S |
| jeden 3. März, jährlich am 3. März | `FREQ=YEARLY;BYMONTH=3;BYMONTHDAY=3` | due | S |
| jeden ersten Montag im Mai | `FREQ=YEARLY;BYMONTH=5;BYDAY=1MO` | due | S |
| jeden letzten Sonntag im März | `FREQ=YEARLY;BYMONTH=3;BYDAY=-1SU` | due | S |
| jeden Quartalsanfang | `FREQ=YEARLY;BYMONTH=1,4,7,10;BYMONTHDAY=1` | due | S |
| jedes Quartalsende | `FREQ=YEARLY;BYMONTH=3,6,9,12;BYMONTHDAY=-1` | due | S |
| jeden Januar, jedes Jahr im Januar | `FREQ=YEARLY;BYMONTH=1;BYMONTHDAY=1` | due | K |

### Zusätze (mit allen oben kombinierbar)

| Eingabe | Wirkung | |
|---|---|---|
| ab 4.1., ab Montag, ab nächster Woche | `start` und erster Termin; macht ein reines Intervall zum festen Rhythmus | S |
| bis 31.3., bis zum 1.1., bis einschließlich Freitag | `UNTIL` (der Tag selbst zählt noch) | S |
| bis Ende des Jahres, bis zum Jahresende, bis Ende nächsten Jahres, bis Ende 2027 | `UNTIL` = 31.12. | S |
| bis Monatsende, bis Ende des (nächsten) Monats, bis Quartalsende | `UNTIL` = letzter Tag des Monats bzw. Quartals | S |
| bis Ende der Woche, bis Ende nächster Woche | `UNTIL` = Sonntag | S |
| bis Ende März (2027), bis 15. März, bis Silvester, bis Heiligabend | `UNTIL`; ohne Jahr der nächste solche Tag ab dem Beginn („ab …“) bzw. heute | S |
| bis März, bis Ostern, bis zu den Ferien | `UNTIL` | K |
| 5 mal, 5×, für 3 Wochen | `remaining = 5` bzw. `UNTIL` = Start + 3 Wochen | S |
| nach Erledigung, nach dem Abhaken, seit dem letzten Mal | `from = done` (nur bei reinem Intervall) | S |
| fest (direkt davor, bei reinem Intervall) | `from = due`, Anker = erster Termin | S |
| regelmäßig, immer (bei reinem Intervall) | `from = due` | K |

### Falsch-positive Treffer, die der Parser meiden muss

„Montagsmaler“, „Wochenbericht“, „Monatsabschluss machen“ (ohne „jeden“ o. Ä.) und „Tagesordnung“ dürfen nicht anschlagen; Wortgrenzen und Pflichtwörter wie „jeden/alle/-s/-lich“ sorgen dafür. „Montags-Meeting vorbereiten“ wird zu „jeden Montag“. Liegt der Parser falsch, korrigiert das die KI (wie heute bei „Guten Morgen sagen“).

## Oberflächen

- **Liste:** neben dem Tag ein ↻; ein langer Druck bzw. Tooltip zeigt das Label.
- **Abhaken:** Die Checkbox füllt sich kurz, dann rutscht die Zeile auf den neuen Termin (oder verlässt „Heute“). Eine Snackbar zeigt „Nächstes Mal: Mo, 14.12.“ mit **Rückgängig**, das `dueDate`, `lastDoneAt` und `remaining` zurückstellt.
- **Menü der Aufgabe:** „Endgültig erledigen“, „Diesen Termin überspringen“ (nächster Termin, ohne als erledigt zu zählen), „Wiederholung entfernen“.
- **Dialog:** ein Feld „Wiederholen“ mit Vorlagen (Täglich, Werktags, Wöchentlich, Monatlich, Jährlich), Freitext (live mit `TaskInput` erkannt, das Label darunter), dem Schalter „Fester Rhythmus / Nach Erledigung“ (ausgegraut, wenn die Regel einen Anker hat), „Zuletzt erledigt am …“, den nächsten drei Terminen als Vorschau und „Endet: Nie / Am …“ (Kalender, setzt `UNTIL`).
- **Erledigt-Liste:** nur endgültig Erledigtes. „Wieder öffnen“ bringt die Wiederholung mit; die Aufgabe behält ihren Tag (ein vergangener gilt wie immer als heute).
- **Widgets und Gemini-Funktionen:** Abhaken heißt auch dort, dass die Aufgabe weiterspringt.
- **Datum manuell ändern** heißt: nur dieser Termin wird verschoben. Der Rhythmus (`start`) bleibt; nach dem Abhaken geht es im alten Rhythmus weiter.

## Umsetzung in Schritten (wie bisher)

1. **Kern (Server):** `Recurrence` (Parsen und Normalisieren der Teilmenge, `Next`, `Label`, Vorschau), `api/recurrence-cases.json`, Feld und Migration, Prüfung im Sync-Handler, Umwandlung für alte Apps, OpenAPI.
2. **Schnelleingabe und KI:** `TaskInput` (C#) und `TaskInputReader` erweitern, Fälle in `task-input-cases.json`.
3. **Web:** Abhaken, Menü, Dialogfeld, Anzeige.
4. **Apps (Kotlin):** dieselbe Engine und dieselben Parser gegen dieselben Fälle, Repository, Oberfläche, Widget, Mindestversion im Server.
5. `docs/decisions.md` nachziehen.
