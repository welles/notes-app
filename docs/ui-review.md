# UI/UX-Review „Notes“ – Web, Android, Desktop (2026-12-03)

Geprüft von einem unabhängigen Fable-5.2-Agenten (Effort medium). Web lokal gerendert (800×600 dunkel, 375×812 hell) und bedient; Android und Desktop nur aus dem Code. „(gesehen)“/„(gemessen)“ = aus dem Lauf, sonst aus dem Code.

## 1. Inventar

### Web (Blazor Server + MudBlazor)

| Screen / Dialog | Datei | Zustand |
|---|---|---|
| App-Bar: Logo, Kontext-Umschalter, Schnellerfassung, Export, Android-APK, Version | `server/Notes.Server/Components/Layout/MainLayout.razor` | Funktioniert; Dienst-Icons mischen sich mit der Hauptaktion, Kontextfarbe nur 3-px-Linie |
| Kontext-Umschalter | `Components/Shell/ContextSwitcher.razor` | Aktiver Kontext nur fett, 31 px hoch |
| Erststart-Dialog „Kontext“ | `Components/Shell/ContextPickerDialog.razor` | Nicht abbrechbar, keine Farbwahl |
| Schnellerfassung (Feld, `N`, Enter) | `Components/Shell/QuickCapture.razor`, `wwwroot/app.js` | Schnell; Erfolgsmeldung verdeckt „Neu“ |
| Board „Stickies“ | `server/Notes.Modules.Stickies/StickiesPage.razor`, `StickyCard.razor` | Aktionen nur bei Hover, 26 px, nicht per Tastatur |
| Editor-Dialog | `StickyEditDialog.razor` | Speichern/Abbrechen, kein Löschen, kein Markdown-Highlight |
| „In Kontext verschieben …“ | `server/Notes.Core/Web/MoveToContextDialog.razor` | In Ordnung |
| „Umwandeln in …“ | `StickiesPage.razor:142-149` | In v1 unsichtbar |
| Kontexte verwalten `/contexts` | `Components/Pages/ContextsPage.razor` | Roh; mobil kein Rückweg |
| NotFound | `Components/Routes.razor:9-13` | Nackter Text |
| Verbindungsverlust | – | Framework-Standard, ungestaltet |

### Android und Desktop (Compose Multiplatform)

| Screen / Dialog | Datei | Zustand |
|---|---|---|
| Shell: Top-Bar, FAB, Snackbar, Bottom-Bar ab 2 Modulen | `clients/core/ui/.../Shell.kt` | Solide fürs Handy, am Desktop gestreckt |
| Erststart „Kontext“ | `Shell.kt:205-223` | Breit: oben links geklebt |
| Board (Grid 160 dp, Long-Press-Drag, Pull-to-Refresh) | `clients/feature/stickies/.../ui/StickiesScreen.kt` | Gut; Spinner flackert bei Hintergrund-Sync |
| Karte mit Pin + ⋮ | `StickiesScreen.kt:197-255` | 36-dp-Ziele; Farbe über Menü → Dialog |
| Editor (Autosave beim Schließen, Live-Markdown) | `ui/StickyEditorDialog.kt` | Beste Variante; kein Verwerfen |
| Schnellerfassungs-Dialog | `core/ui/.../Components.kt:62-89` | In v1 praktisch unerreichbar |
| Verschieben, Umwandeln | `Components.kt:92-113`, `StickiesScreen.kt:181-189` | In Ordnung |
| Kontexte verwalten | `core/ui/.../ContextsScreen.kt` | Doppelte Wege, Löschen ohne Rückfrage/Undo |
| Einstellungen | `Shell.kt:225-238` | Lose Sammlung |
| Synchronisation | `core/ui/.../SyncUi.kt:66-156` | Formular mit 5 gleichrangigen Knöpfen |
| Sync-Indikator | `SyncUi.kt:44-64` | Mehrdeutig |
| Startfehler / „Update nötig“ | `clients/core/ui/.../StartupErrorScreen.kt` | Kryptisch, ohne Insets |

### Nur Android

| Screen | Datei | Zustand |
|---|---|---|
| Update-Indikator, „App-Version“ | `core/ui/.../UpdateUi.kt`, `AndroidAppUpdater.kt` | Zweites Update-Konzept neben dem Sync |
| Teilen mit Notes | `ShareActivity.kt` | Toast ohne Kontext |
| Widget Einzel-Sticky | `StickyWidgets.kt:128-212` | Anderer Look als die App |
| Widget Angepinnt + „+“ | `StickyWidgets.kt:215-283` | „+“ als Text, Leerzustand „—“ |
| Widget-Konfiguration | `SingleStickyWidgetConfigActivity.kt`, `PinnedStickiesWidgetConfigActivity.kt`, `WidgetConfigUi.kt` | Erklärsätze, implizite Schrittfolge |

### Nur Desktop

| Screen | Datei | Zustand |
|---|---|---|
| Hauptfenster 1000×720 | `desktopApp/.../Main.kt:133-156` | Handy-Layout, Schließen versteckt nur |
| Erfassungsfenster `--capture` | `CaptureWindow.kt` | Ohne Bedienelemente, feste Höhe |
| Sticky-Fenster | `StickyWindows.kt:219-303` | Werkzeuge 26 dp nur bei Hover, Ebenen-Zyklus, Resize-Griff unsichtbar |
| Tray | `Main.kt:177-183` | Unter KDE kein Zugang, kein Beenden |

## 2. Probleme

### Web

| # | Schwere | Problem | Ort |
|---|---|---|---|
| W1 | Hoch | Zwei Schriften gemischt: `system-ui` auf `body`, MudBlazor bleibt Roboto (gemessen); Karte und Editor unterschiedlich | `wwwroot/app.css:1`, `MainLayout.razor:61-66` |
| W2 | Hoch | Snackbar oben rechts verdeckt „Neues Sticky“ und Export (gesehen) | `MainLayout.razor:15`, `Program.cs:26` |
| W3 | Hoch | Zwei Anlege-Wege mit verschiedenem Verhalten nebeneinander (Feld speichert sofort, Knopf öffnet Dialog) | `QuickCapture.razor:10-14`, `StickiesPage.razor:16` |
| W4 | Hoch | Editor verwirft still bei Esc (und vermutlich Klick daneben); Clients speichern in denselben Fällen | `StickyEditDialog.razor:47-51` |
| W5 | Hoch | Karte nicht tastaturbedienbar (`div` mit `@onclick`, kein role/tabindex); Icon-Knöpfe ohne `aria-label`, Erfassungsfeld ohne Label | `StickyCard.razor:2,5-16`, `QuickCapture.razor:11` |
| W6 | Hoch | Touch-Ziele zu klein: Karten-Aktionen 26 px, Farbfelder 26 px, Kontext-Knopf 31 px (gemessen) | `StickyCard.razor:5-16`, `app.css:74`, `ContextSwitcher.razor:7` |
| W7 | Mittel | Editor ohne Markdown-Hervorhebung und ohne Löschen | `StickyEditDialog.razor:6-19` |
| W8 | Mittel | Leere namenlose gestrichelte Box, solange nichts angepinnt ist | `StickiesPage.razor:39-40`, `app.css:15` |
| W9 | Mittel | `/contexts` ohne Rückweg auf dem Handy (Logo ≤ 600 px ausgeblendet) | `ContextsPage.razor`, `app.css:81` |
| W10 | Mittel | Kontextzeile: nackte Zahl, Umbenennen implizit beim Verlassen, Pfeile statt Drag, aktiver Kontext nicht markiert, mobil zweizeilig | `ContextsPage.razor:17-43` |
| W11 | Mittel | Kontextfarbe wirkungslos: neue Kontexte und „Privat“ sind grau, beim Anlegen keine Farbe | `NoteColors.cs:23`, `ContextPickerDialog.razor:17`, `ContextsPage.razor:47`, `app.css:12` |
| W12 | Mittel | Karten fix 240 px, toter Rand; ≤ 380 px einspaltig (Android zweispaltig); lange Notizen hart abgeschnitten | `app.css:14-16,28,80-87` |
| W13 | Mittel | Keine deutsche, gestaltete Reconnect-Anzeige; NotFound ohne Link | `Components/App.razor`, `Routes.razor:11` |
| W14 | Niedrig | Großbuchstaben-Knöpfe, Clients schreiben normal | `MainLayout.razor:61-66` |
| W15 | Niedrig | Export, APK, Version dauerhaft in der App-Bar | `MainLayout.razor:26-35` |
| W16 | Niedrig | Lange, holprige Meldungssätze | `StickiesPage.razor:115-116,124`, `ContextsPage.razor:99`, `MainLayout.razor:86,128` |
| W17 | Niedrig | Mobiler Editor ohne rechten Rand; `FocusOnNavigate` zielt auf fehlendes `h1` | `app.css:65-70`, `Routes.razor:7` |

### Clients gemeinsam

| # | Schwere | Problem | Ort |
|---|---|---|---|
| C1 | Hoch | Farbfelder ohne Rolle/Name/Auswahlzustand, 32 dp; Kontext-Umschalter ohne Rolle | `Components.kt:52-56`, `Shell.kt:187` |
| C2 | Hoch | Karten-Knöpfe 36 dp, Editor-Werkzeuge 40 dp | `StickiesScreen.kt:225,229`, `StickyEditorDialog.kt:157` |
| C3 | Hoch | Editor speichert beim Schließen immer, kein Verwerfen (Web genau umgekehrt) | `StickyEditorDialog.kt:85-91` |
| C4 | Mittel | Pull-to-Refresh-Indikator hängt am globalen Sync, flackert, doppelt zur Top-Bar | `StickiesScreen.kt:127`, `SyncUi.kt:50` |
| C5 | Mittel | Vier verschiedene Farbwähler (Karte, Editor, Desktop-Fenster, Web) | `StickiesScreen.kt:231,246-253`, `StickyEditorDialog.kt:131-136`, `StickyWindows.kt:276-281` |
| C6 | Mittel | „Auf den Desktop legen“ und „Umwandeln in …“ beide mit `Transform`-Icon | `StickiesScreen.kt:233,238` |
| C7 | Mittel | Sync-Indikator: offline und Zugangsdaten nur durch Farbe unterscheidbar; keine Tooltips am Desktop; wartende Änderungen nur in den Einstellungen | `SyncUi.kt:51-61` |
| C8 | Mittel | Zwei Update-Konzepte mit zwei Icons, beide gleichzeitig möglich | `SyncUi.kt:58-61,98`, `UpdateUi.kt:42-45` |
| C9 | Mittel | Sync-Abschnitt als Rohformular, 5 Knöpfe ohne Hierarchie, „Fehler: null“ möglich | `SyncUi.kt:93-124` |
| C10 | Mittel | „JSON einfügen“ ohne Label; Fehlermeldung erscheint hinter dem offenen Dialog | `SyncUi.kt:126-141` |
| C11 | Mittel | Kontexte: doppelte Wege, nackte Zahl, Pfeile, Löschen ohne Rückfrage/Undo, aktiver Kontext nicht markiert, leerer Name still ignoriert | `ContextsScreen.kt:45,56-77,97-107`, `ShellViewModel.kt:61` |
| C12 | Mittel | Kontextfarbe nur 10-dp-Punkt, keine Akzentlinie; neue Kontexte farblos | `Shell.kt:188`, `Components.kt:43` |
| C13 | Mittel | „Neu“ als Route: Board neu aufgebaut, Scroll weg, FAB verschwindet, Zurück-Pfeil | `Shell.kt:122-124,141-143`, `StickiesFeature.kt:29-30` |
| C14 | Mittel | Leere Fläche beim Laden; „Unbekannte Seite“; Startfehler „Datenbank v3 > v2“ ohne Insets | `Shell.kt:115-117,161`, `StickiesScreen.kt:122`, `StartupErrorScreen.kt` |
| C15 | Niedrig | Top-Bar zeigt immer den Kontext-Umschalter, auch in Einstellungen | `Shell.kt:133,230-231` |
| C16 | Niedrig | Kein eigenes Typografie-/Formen-Schema; Platzhalter im Editor mit wenig Kontrast | `Theme.kt:25`, `StickyEditorDialog.kt:120` |

### Android

| # | Schwere | Problem | Ort |
|---|---|---|---|
| A1 | Mittel | Erklärsätze in der Widget-Konfiguration | `WidgetConfigUi.kt:54-58,73` |
| A2 | Mittel | Einzel-Widget-Konfiguration: Tipp speichert sofort, Hintergrundwahl darüber, „Fertig“ nur beim Umkonfigurieren | `SingleStickyWidgetConfigActivity.kt:85-111` |
| A3 | Mittel | Widgets mit anderer Formensprache, Leerzustände „—“, „+“ als Text | `StickyWidgets.kt:183,205,250,260,263,269` |
| A4 | Mittel | Share-Toast nennt den Kontext nicht | `ShareActivity.kt:37` |
| A5 | Niedrig | Material You ersetzt die Markenfarbe | `Theme.android.kt:12-16` |

### Desktop

| # | Schwere | Problem | Ort |
|---|---|---|---|
| D1 | Hoch | Unter KDE kein Tray: Schließen versteckt, App läuft unsichtbar, Beenden nur per `notes --quit` | `Main.kt:141,176-183` |
| D2 | Hoch | Hauptfenster als gestrecktes Handy-Layout: FAB, Pull-to-Refresh mit Maus, Sortieren per Long-Press, keine Kürzel, keine Hover-Aktionen | `Shell.kt:140-144,209`, `StickiesScreen.kt:127,152`, `SyncUi.kt:100-103` |
| D3 | Mittel | Erfassungsfenster: keine Bedienelemente, feste Höhe ohne Scrollen, kein Highlight, keine Bestätigung, immer gelb | `CaptureWindow.kt:44-65` |
| D4 | Mittel | Sticky-Fenster: Werkzeuge 26 dp nur bei Hover, Ebenen-Zyklus, unsichtbarer Resize-Griff, kein Pin/Löschen/Tooltips | `StickyWindows.kt:270-300,309` |
| D5 | Niedrig | „✕“ (vom Desktop nehmen) sieht aus wie Löschen | `StickyWindows.kt:288` |

## 3. Inkonsistenzen

| Aspekt | Web | Clients | Desktop-Sonderfenster |
|---|---|---|---|
| Anlegen | Feld plus Knopf „Neues Sticky“ | FAB „Neu“ | Tray „Schnell notieren“ |
| Editor schließen | Speichern/Abbrechen; Esc verwirft | Speichert immer | Autosave (600 ms) |
| Löschen im Editor | fehlt | mit Undo | fehlt |
| Markdown im Editor | Rohtext | Live-Highlight | Highlight nur im Sticky-Fenster |
| Kartenaktionen | Pin, Palette, ⋮ (Hover) | Pin, ⋮ (immer) | Palette, Ebene, Öffnen, ✕ (Hover) |
| Farbe wählen | Popover / inline | Menü → Dialog / Dropdown | Dropdown |
| Sortieren | Drag, über Zonen pinnt | Long-Press nur im Abschnitt | – |
| Icons | Verschieben `DriveFileMove`, Löschen Outlined | `SwapHoriz`, Löschen Filled, Desktop `Transform` | – |
| Kontextfarbe | Linie + Punkt | nur Punkt | kein Akzent |
| Kontext löschen | Rückfrage | sofort, ohne Undo | – |
| Kontext bearbeiten | inline | Dialog | – |
| Einstellungen | keine; Export/APK/Version in App-Bar | Zahnrad → Seite | – |
| Snackbar | oben rechts, farbig | unten, neutral | keine |
| Knöpfe | GROSSBUCHSTABEN | normal | – |
| Schrift | gemischt | Plattform | feste Größen |
| Kartenmaße | fix 240 px, harter Schnitt | adaptiv 160 dp, 12 Zeilen „…“ | – |
| Papier-Look | Knick 20/32 px | Knick 18/30 dp | Fenster ohne Knick; Widgets rund |
| Primärfarbe | #4F5BD5 / #8C96FF | Android Material You; Desktop wie Web | – |
| Modulnavigation | Drawer | Bottom-Bar (auch Desktop) | – |

## 4. Konzept „Rahmen und Papier“

Rahmen (Leisten, Menüs, Einstellungen) neutral und ruhig. Farbe tragen nur das Papier der Notizen und der Akzent des aktiven Kontexts. Jede Aktion sieht überall gleich aus, heißt gleich, verhält sich gleich.

### 4.1 Navigation
- Modul-Board als Wurzel, Editor als schwebendes Papier, Nebenbereich „Einstellungen“.
- Einstellungen überall (Web `/settings`): Kontexte · Verbindung (Clients) · App (Version, Update; Web: Android-Download) · Daten (Export, Web) · Beenden (Desktop).
- Top-Bar 56 hoch: `[← nur Unterseiten] [Kontext-Chip] … [Erfassungszeile, nur breit] … [Status-Slot] [⚙]`; auf Unterseiten Seitentitel statt Chip.
- Module ab zwei: < 840 Bottom-Bar, ≥ 840 Navigationsleiste links (Web und Desktop gleich).

### 4.2 Raster
Skala 4 · 8 · 12 · 16 · 24 · 32.

| Klasse | Breite | Rand | Kartenabstand | Min. Kartenbreite |
|---|---|---|---|---|
| kompakt | < 600 | 12 | 12 | 160 |
| mittel | 600–839 | 16 | 16 | 200 |
| weit | ≥ 840 | 24 | 16 | 220 |

- Board fließend (Web `repeat(auto-fill, minmax(…, 1fr))`, Clients `GridCells.Adaptive`), 360-px-Handy überall zweispaltig.
- Karte: Innenabstand 14, Mindesthöhe 120, max. 12 Zeilen mit Auslauf.
- Formulare/Listen max. 640, zentriert. Touch-Ziele ≥ 48 (Touch) / 32 (Maus), Icons 20.

### 4.3 Farb-Tokens

| Token | Hell | Dunkel |
|---|---|---|
| `bg` | #F7F7F9 | #1B1C22 |
| `surface` | #FFFFFF | #24252D |
| `surfaceVariant` | #ECEDF2 | #2F3039 |
| `outline` | #D5D7E0 | #44464F |
| `onSurface` | #1D1E24 | #E6E6EC |
| `onSurfaceVariant` | #5C5F6E | #A9ACBA |
| `primary` | #4F5BD5 | #8C96FF |
| `error` | #C62828 | #FF8A80 |
| `warning` | #B26A00 | #FFB74D |
| `noteText` | #202124 | #202124 |

- Papierfarben bleiben (`NoteColors.cs`, `Theme.kt`).
- Android: Material You bleibt für `primary`/Flächen.
- Kontext-Akzent an vier Stellen: Punkt im Chip, 3-px-Linie unter der Top-Bar (auch Clients), Oberkante Erfassungsfenster, Punkt im Widget-Kopf.
- Neue Kontexte bekommen automatisch die nächste freie Palettenfarbe.

### 4.4 Typografie
Eine Familie je Plattform (Web: `system-ui` im `MudTheme.Typography`).

| Rolle | Größe/Zeile | Gewicht |
|---|---|---|
| Titel | 20/28 | 500 |
| Abschnitt | 12/16, +0,5 Laufweite | 500 |
| Notiz | 15/22 | 400 |
| Editor | 16/24 | 400 |
| Label | 14/20 | 500 |
| Klein | 12/16 | 400 |

Markdown H1 1,25 em, H2 1,1 em, H3 fett, überall gleich. Keine Großbuchstaben-Knöpfe. Radien: Papier 2 · Bedienelemente 8 · Menüs/Dialoge 12 · Chips rund.

### 4.5 Komponenten
1. Kontext-Chip (Punkt, Name, ▾; 40 hoch, 48 Treffer; ✓ am aktiven; „Kontexte verwalten …“ als letzter Eintrag).
2. Papier – eine Komponente für Karte, Editor, Erfassungsfenster, Desktop-Fenster, Widget-Konfiguration.
3. Farbreihe – sieben Kreise, 32 sichtbar/48 Treffer, ✓, mit Rolle und Namen; ersetzt alle vier Farbwähler.
4. Karten-Menü ⋮: Farbreihe · Anpinnen/Lösen · In Kontext verschieben … · Auf den Desktop legen · Umwandeln in … · Löschen.
5. Icon-Satz Outlined: `PushPin`, `Palette`, `DriveFileMove`, `PictureInPictureAlt`, `Transform`, `Delete`, `Settings`, `Add`, `Check`, `CloudOff`, `Key`, `SyncProblem`, `SystemUpdateAlt`.
6. Snackbar unten mittig, neutral, max. drei Wörter + „Rückgängig“; 5 s mit Aktion, 2 s ohne.
7. Leerzustand: Icon 48 + Substantiv.
8. Status-Slot: genau ein Icon.
9. Einstellungszeile: Icon, Titel, Statuszeile, ›.
10. Tooltip an jedem Icon-Knopf bei Maus (gleicher Text wie `aria-label`/`contentDescription`).

### 4.6 Interaktionsmuster
- **Anlegen:** kompakt FAB → Editor; weit Erfassungszeile (Enter speichert, Aufklapp-Icon öffnet Editor); Knopf „Neues Sticky“ entfällt; Web `N`, Desktop `Strg+N`.
- **Bearbeiten:** Modell der Clients überall – Schließen (✓, Esc, Zurück, daneben) speichert; Werkzeugzeile `[Farbe] [Pin] [Löschen] [⋮: Verschieben, Auf den Desktop legen, Änderungen verwerfen] … [✓]`; Web mit Autosave (600 ms) und Markdown-Highlight.
- **Löschen/Verschieben/Kontext löschen:** sofort, Snackbar mit „Rückgängig“, keine Rückfrage.
- **Sortieren:** Drag überall (Maus nach 4 px, Touch Long-Press), über Abschnittsgrenze pinnt/löst; leere „Angepinnt“-Zone nur während des Ziehens.
- **Karte:** Pin sichtbar wenn angepinnt; Maus: Hover Pin + ⋮; Touch: ⋮ immer, 48; fokussierbar (Enter öffnet, Entf löscht, Rechtsklick ⋮).
- **Kontext wechseln:** Chip → Menü; Snackbar mit Name; Akzentlinie wechselt. Erststart zentriert, max. 480, automatische Farbe.
- **Sync-Status:** synchron = nichts; > 1 s = Spinner; offline = `CloudOff` + Zähler; Zugangsdaten = `Key` rot; Fehler = `SyncProblem` rot. Tipp öffnet Popover (Zustand, zuletzt, wartend, „Jetzt synchronisieren“, „Verbindung …“). Pull-to-Refresh nur Android, nur eigene Geste. Web: `CloudOff` bei getrenntem Circuit, deutsche Reconnect-Anzeige.
- **Updates:** ein Icon `SystemUpdateAlt` im Slot (rot bei „nötig“); Karte (Version, Größe, Primärknopf je Zustand, „Später“) oben auf den Startseiten der Module; dieselbe Karte ohne „Später“ in Einstellungen › App.
- **Verbindung einrichten:** nicht verbunden: ein Primärweg (QR / Einfügen), Felder unter „Manuell“; verbunden: Zusammenfassung mit Host, Haken, „Zuletzt …“, „Ändern“; Testergebnis inline; Einfüge-Fehler am Feld.
- **Kontexte verwalten:** Zeile `[Griff] [Farbpunkt] [Name] [Sticky-Icon + Zahl] [✓ aktiv] [⋮: Umbenennen, Alles verschieben …, Löschen]`; Drag statt Pfeile.

### 4.7 Zuordnung

| Baustein | Web | Android | Desktop |
|---|---|---|---|
| Tokens | `MudTheme` + CSS-Variablen | `NotesTheme` (Farben, Typografie, Formen), dynamische Farben bleiben | wie Android ohne dynamische Farben |
| Top-Bar | `MainLayout.razor`; Export/APK/Version nach `/settings` | `Shell.kt` + Akzentlinie | + Erfassungszeile ab 840 dp |
| Anlegen | Feld (weit) / FAB (kompakt) | FAB | Erfassungszeile, `Strg+N`, Capture-Fenster |
| Editor | Autosave, Werkzeugzeile, Highlight | ⋮ + Verwerfen | wie Android; Esc schließt |
| Karte | fokussierbar, ARIA, Menü, Farbreihe | 48-dp-Ziele, Farbreihe | Hover, Sofort-Drag, Rechtsklick |
| Snackbar | unten mittig, neutral | bleibt | bleibt |
| Einstellungen | `/settings` | Liste mit Unterseiten | + „Beenden“ |
| Erfassungsfenster | – | – | Papier, Akzent, Chip, Highlight, wächst bis 320 dp, ✓/✕, kurzer Haken |
| Sticky-Fenster | – | – | Werkzeuge 32 dp + Tooltips, Ebene als Popover, Resize-Griff, ⋮ mit Pin/Löschen, Ablage-Icon statt ✕ |
| Widgets | – | Papier innen, Kopf mit Kontext, „+“ als Icon, Leerzustand mit Icon | – |
| Widget-Konfiguration | – | Vorschau-Kacheln statt Erklärsatz; erst wählen, dann „Fertig“ | – |
| Teilen | – | Toast „Sticky → Arbeit“ | – |

### 4.8 Wortschatz
Sticky · Neu · Schnell notieren … · Anpinnen / Lösen · Farbe · In Kontext verschieben … · Auf den Desktop legen / Vom Desktop nehmen · Löschen · Rückgängig · Fertig · Änderungen verwerfen · Kontexte · Einstellungen · Verbindung · App.
Meldungen max. ein kurzer Satz: „Woanders geändert · Konfliktkopie angelegt“, „Kontext nicht leer“, „Kontext gelöscht · jetzt in Privat“.

## 5. Umsetzungsschritte

**P0 – Fehler und Barrieren**
1. Web-Snackbar unten mittig, neutral (`Program.cs:26`). [W2]
2. Web-Schrift vereinheitlichen, keine Großbuchstaben (`MainLayout.razor:61-66`, `app.css:1`). [W1, W14]
3. Web-Karte fokussierbar, Enter/Entf, `aria-label`s, Trefferflächen bei `(hover: none)` (`StickyCard.razor`, `QuickCapture.razor:11`, `app.css:44-49,74`). [W5, W6]
4. Clients: Farbfelder mit Semantik und 48 dp, Kontext-Umschalter mit Rolle, Knöpfe 48 dp (`Components.kt:47-59`, `Shell.kt:187`, `StickiesScreen.kt:225-229`, `StickyEditorDialog.kt:155-157`). [C1, C2]
5. Leere Pin-Zone ausblenden, Rückweg auf `/contexts`, NotFound mit Link, deutsche Reconnect-Anzeige. [W8, W9, W13]
6. JSON-Dialog-Fehler am Feld, Pull-to-Refresh nur eigene Geste, Desktop-Ablage-Icon tauschen. [C10, C4, C6]

**P1 – einheitliches Verhalten**
7. Tokens (`MudTheme`, `NotesTheme`, Spacing) und `docs/ui.md`.
8. Editor angleichen: Web speichert beim Schließen mit Autosave, Löschen, ⋮, „Änderungen verwerfen“; Clients bekommen „Änderungen verwerfen“. [W4, W7, C3]
9. Anlegen angleichen: Knopf „Neues Sticky“ weg; Clients „Neu“ ohne Routenwechsel. [W3, C13]
10. Farbreihe und Karten-Menü überall, ein Icon-Satz. [C5]
11. Kontextfarbe wirksam: automatische Farbe, Akzentlinie in `Shell.kt`, ✓ am aktiven. [W11, C12]
12. Löschen/Verschieben überall mit Undo-Snackbar, Meldungen kürzen. [C11, W16]

**P2 – Struktur**
13. Einstellungen neu gliedern; Web `/settings`. [W15, C15]
14. Verbindungs-Seite, Status-Slot mit Popover, Update-Anzeige zusammenführen. [C7, C8, C9]
15. Kontextverwaltung mit einheitlicher Zeile und Drag. [W10, C11]
16. Fließendes Raster mit Breitenklassen, Formulare max. 640. [W12, D2]
17. Drag über die Abschnittsgrenze auf den Clients, Sofort-Drag mit Maus.

**P3 – Desktop- und Android-Feinschliff**
18. Desktop-Hauptfenster: Erfassungszeile, `Strg+N`, Esc, `Strg+,`, Hover, Rechtsklick, Tooltips, „Beenden“. [D1, D2]
19. Erfassungsfenster nach 4.7. [D3]
20. Sticky-Fenster nach 4.7. [D4, D5]
21. Widgets und Konfiguration, Share-Toast mit Kontext. [A1–A4]
22. Lade- und Fehlerzustände. [C14]

## Offene Entscheidungen
- Speichern beim Schließen im Web (empfohlen) statt „Abbrechen“ auf den Clients.
- Material You auf Android beibehalten (empfohlen) oder Markenfarbe erzwingen.
- Soll „Privat“ einmalig eine Farbe bekommen?
