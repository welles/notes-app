# Erinnerungen für Aufgaben – Entwurf

Stand: 2026-12-12. Umgesetzt: alle Schritte (1 Server-Kern, 2 Web, 3a Apps: Editor und Orte, 3b Android-Benachrichtigungen, 4 Schnelleingabe und KI). Entscheidungen im Kurzformat: `docs/decisions.md`, „Erinnerungen“.

## Was es gibt

| Art | Beispiel | Wann |
|---|---|---|
| **Datum & Uhrzeit** | „14.12. um 15:00“ | einmal, zu diesem Zeitpunkt |
| **Am Tag der Aufgabe** | „am Tag um 19:00“, „1 Tag vorher um 18:00“ | relativ zum Tag der Aufgabe; wandert mit, wenn sich der Tag ändert (auch beim Abhaken einer wiederkehrenden Aufgabe) |
| **Ort** | „Ankunft Zuhause“, „Verlassen Arbeit“ | jedes Mal beim Ankommen bzw. Verlassen, solange die Aufgabe offen ist (höchstens einmal pro Stunde je Aufgabe und Ort) |
| **Morgens** | „Heute: 4 Aufgaben“ um 8:00 | täglich eine Sammelmeldung über alle offenen Aufgaben, die heute (oder früher) fällig sind, im aktiven Kontext des Geräts |

Benachrichtigt wird **nur auf Android** (Entscheidung 2026-12-12). Einstellen und Anzeigen geht überall: Web, Android, Desktop. Erinnert wird nur an Aufgaben im **aktiven Kontext des Geräts** (Entscheidung 2026-12-19): ein privates Handy auf „Privat“ meldet nichts aus „Arbeit“.

## Feld `reminders` an `tasks.task`

Liste, weggelassen wenn leer. Unbekannte Arten und Felder bleiben erhalten und werden ignoriert.

```json
"reminders": [
  { "type": "at", "at": "2026-12-14T15:00" },
  { "type": "due", "time": "19:00" },
  { "type": "due", "time": "18:00", "daysBefore": 1 },
  { "type": "place", "placeId": "019b…", "on": "arrive" }
]
```

- `at`: Ortszeit ohne Zone (`yyyy-MM-ddTHH:mm`), wie `dueDate` ein Tag ohne Zone ist. Es zählt die Zeitzone des Geräts.
- `due`: `time` als `HH:mm`, `daysBefore` 0–365 (weggelassen = 0). Ohne `dueDate` ruht sie. Der Server verschiebt alte Tage auf gestern; eine Erinnerung am Tag (oder davor) liegt danach immer noch in der Vergangenheit und kommt nicht noch einmal.
- `place`: `placeId` eines `tasks.place`, `on` = `arrive` oder `leave`. Ein gelöschter Ort (oder einer ohne Koordinaten) lässt sie ruhen.
- Höchstens 20 Einträge. Eine erledigte Aufgabe erinnert nicht. Vergangene Erinnerungen bleiben stehen (im Editor ausgegraut).

Warum zwei Zeitarten: „festes Datum“ war gewünscht; eine wiederkehrende Aufgabe („jeden Montag Müll“) soll aber jeden Montag erinnern, und eine verschobene Aufgabe soll ihre Erinnerung mitnehmen. Ein fester Zeitpunkt, den man beim Abhaken mitverschiebt, ginge kaputt, sobald der Server einen alten Tag auf gestern legt.

## Orte: `tasks.place`

Eigener Sync-Typ, nicht an einen Kontext gebunden (ein Ort gilt für alle Kontexte).

```json
{ "name": "Arbeit", "latitude": 48.137, "longitude": 11.575, "radius": 150, "address": "Marienplatz 1, München", "position": 1 }
```

- `name` Pflicht (getrimmt, höchstens 100 Zeichen). Vorschläge beim Anlegen: „Zuhause“, „Arbeit“, sonst frei.
- `latitude`/`longitude` beide oder keiner; ohne Koordinaten ist der Ort angelegt, aber noch nicht festgelegt (z. B. im Web angelegt, am Handy gesetzt).
- `radius` in Metern, 50–10 000, weggelassen = 150.
- `address` freier Text, nur zur Anzeige.
- Festlegen: Android „Aktuellen Standort übernehmen“ oder Adresse suchen (Android-Geocoder), keine Karte. Web: Standort des Browsers übernehmen, umbenennen, Radius, löschen. Desktop: nur auswählen.

## Benachrichtigungen (Android)

- **Zeit:** ein einziger exakter Alarm für die nächste Prüfung (`AlarmManager.setExactAndAllowWhileIdle`, Berechtigung `USE_EXACT_ALARM`, die App kommt nicht aus dem Play Store). Jede Prüfung zeigt, was seit der letzten fällig wurde, und stellt den Alarm neu; geprüft wird auch nach jeder Änderung (Sync, eigene Bearbeitung), beim Start, nach Neustart, Update und Zeit- oder Zonenwechsel. War das Gerät aus, kommen verpasste Erinnerungen der letzten 24 Stunden einmal nach (`ReminderPlanner`).
- **Ort:** Geofencing der Play-Dienste (wie der QR-Scanner schon Play-Dienste nutzt). Braucht Standort „immer erlauben“; gefragt wird erst, wenn die erste Ort-Erinnerung gesetzt wird.
- **Meldung:** Titel der Aufgabe, darunter Tag bzw. Ort. Aktionen „Erledigt“ (wie Abhaken, eine wiederkehrende springt weiter) und „Später“ (1 Stunde, nur auf diesem Gerät). Tippen öffnet die Aufgabe.
- **Morgens:** Einstellung in der App (an/aus, Uhrzeit, Standard 8:00), nur auf dem Gerät. Eine Sammelmeldung „Heute: n Aufgaben“ mit den Titeln (nach Priorität); keine Meldung bei null.
- Die Berechtigung für Benachrichtigungen wird gefragt, sobald die erste Erinnerung gesetzt oder „Morgens“ eingeschaltet wird.

## Schnelleingabe (Schritt 4)

„morgen 15 Uhr Zahnarzt anrufen“ → morgen, Erinnerung am Tag um 15:00. „um 9:30“ ohne Tag → heute, ist die Zeit schon vorbei: morgen. „jeden Montag um 19 Uhr“ → Wiederholung mit Erinnerung am Tag. „wenn ich zuhause bin“, „wenn ich bei der Arbeit bin“, „bei Ankunft im Büro“, „wenn ich die Arbeit verlasse“, „beim Verlassen von Zuhause“, „wenn ich von der Arbeit losfahre“, „wenn ich nach Hause komme“ → Ort nach Name (nur vorhandene Orte; „Zuhause“ auch als zuhause, zu Hause, daheim). `ReminderInput` in C# und Kotlin mit gemeinsamen Fällen (`api/task-reminder-input-cases.json`), die KI liest mit (`reminderTime`, `reminderPlace`, `reminderOn`).

## Schritte

1. **Server-Kern:** Feld `reminders`, Typ `tasks.place`, Prüfung, Fixtures, OpenAPI.
2. **Web:** Erinnerungen im Aufgabendialog, Glocke in der Liste, Seite „Orte“.
3. **Apps:** a) Kotlin-Modell, Editor (Android und Desktop), Orte; b) auf Android Benachrichtigungen, Geofencing, Morgen-Meldung.
4. **Schnelleingabe und KI.**
