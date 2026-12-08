# Entscheidungslog

Kurz und knapp, neueste unten.

## Schritt 1 – Core & Stickies (Server)

- **Alle Schreibzugriffe laufen über `SyncService.PushAsync`**, auch die des Webs (`PushOrigin.Local`). Damit gibt es genau einen Pfad für Versionierung, Konfliktlogik, Kontext-Regeln und Live-Events.
- **Versionsvergabe zentral in `NotesDbContext.SaveChangesAsync`**: jede geänderte `SyncEntity` bekommt eine neue Version aus `sync_state.LastVersion` (Block-Reservierung per `UPDATE … RETURNING`), `sync_changes` wird in derselben Transaktion upserted. Kein Modul muss daran denken.
- **SQLite-Schreibzugriffe werden prozessintern serialisiert** (Semaphore im `SyncService`). SQLite hat ohnehin nur einen Writer; so gibt es kein `SQLITE_BUSY` und die Versionen werden in Commit-Reihenfolge sichtbar (wichtig für den Pull-Cursor).
- **Idempotenz über `sync_push_log`** (entityType, id, modifiedAt → Ergebnis). Ein wiederholter Push liefert das gespeicherte Ergebnis plus aktuellen Serverzustand, ohne erneut anzuwenden – auch keine zweite Konfliktkopie. Log-Einträge werden wie Tombstones nach 90 Tagen gelöscht. Abgelehnte Einträge werden nicht geloggt (sie sollen später erneut versucht werden können).
- **Lokale (Web-)Änderungen sind nicht idempotent, sondern streng monoton**: `modifiedAt` wird bei Bedarf auf „letzte Änderung + 1 ms“ angehoben, damit schnelle Edits in derselben Millisekunde nicht als Duplikat gelten.
- **Zeitstempel**: UTC, auf Millisekunden gekürzt, als ISO-8601 (`…T12:00:00.000Z`) im JSON.
- **Konflikt-Gleichstand** (`modifiedAt` identisch): Server gewinnt (deterministisch).
- **Konfliktkopie nur bei inhaltlichem Unterschied**: Stickies nur, wenn Titel oder Text abweichen; Farbe/Pin/Position sind reines LWW. Ohne Titel heißt die Kopie „Konflikt“, sonst „Konflikt: <Titel>“. Kontexte: nie Kopie (Spec).
- **Unbekannte Felder bleiben auch auf dem Server erhalten** (`ExtraJson` pro Entität, wird beim Pull wieder eingemischt). Sonst würde ein älterer Server Felder eines neueren Clients beim Zurückspielen verlieren. Lernt ein späterer Server ein solches Feld, holt seine Migration den Wert aus `ExtraJson`.
- **Enum-artige Felder (Farben) werden als String gespeichert**, damit unbekannte Werte unverändert durchlaufen; nur die Anzeige fällt auf den Standard zurück.
- **Push-Reihenfolge**: Core-Typen (Anlegen/Ändern) → Modul-Typen → Core-Löschungen. So klappen „Kontext offline anlegen + Inhalt“ und „alles verschieben + Kontext löschen“ jeweils in einem Push.
- **Kontext löschen** per Push, obwohl nicht leer (oder Standardkontext): Ergebnis `conflict` mit Grund `context_not_empty` / `default_context`, der Kontext bleibt bestehen.
- **Atomare Core-Aktionen** (Capture, Umwandeln, Verschieben) nutzen `PushAsync(atomic: true)`: Wird ein Eintrag nicht übernommen, wird alles zurückgerollt.
- **Standardkontext „Privat“** hat die feste UUID `019a0000-0000-7000-8000-000000000001` (per EF-Seed in der ersten Migration, Version 1).
- **Position**: aufsteigend sortiert, neue Stickies oben (`min − 1`). Beim Umsortieren Mittelwert der Nachbarn; ist die Lücke < 1e-6, werden alle Positionen des Kontexts in einem Push neu durchnummeriert.
- **DbContext per `IDbContextFactory`** (kurzlebig pro Operation), Services sind Singletons – passt zu Blazor-Server-Circuits.
- **Tests: xUnit v3 auf Microsoft.Testing.Platform** (`server/global.json`), da VSTest mit .NET 10 SDK + xUnit v3 nicht mehr unterstützt wird.
- **Repo-Struktur**: `clients/` und `api/` werden erst in den jeweiligen Schritten angelegt (keine leeren Platzhalter).

## Schritt 2 – Sync-API & Cloudflare Access

- **„full resync required“ ist ein Flag in der Pull-Antwort** (`fullResyncRequired: true`, HTTP 200), kein eigener Statuscode – einfacher für die Clients.
- **Push-Body ist `{ "changes": [...] }`** statt eines nackten Arrays, damit später weitere Felder additiv dazukommen können.
- **JSON-Konventionen:** camelCase, Enums kleingeschrieben (`accepted`, `conflict`, `rejected`, `client`, `server`), Zahlen strikt (keine Zahlen als Strings) – damit ist auch das OpenAPI-Schema sauber.
- **`data` bleibt im Schema ein freies Objekt**; die Form je Typ ist als eigene Komponente beschrieben (`ContextData`, `StickyData`). Die Liste steht in `OpenApiSetup.DataSchemas` und muss bei einem neuen Modul ergänzt werden.
- **`Notes-Protocol` fehlt → erlaubt** (Browser, curl). Nur ein gesetzter, nicht unterstützter Wert führt zu 426.
- **`capabilities`**: `sync.v1`, `contexts`, je Modul dessen Key, `convert` erst bei mehr als einem Capture-Ziel, `ai` nur mit KI-Schlüssel (Apps zeigen dann, was noch auf die KI wartet).
- **`minClientVersion`** kommt aus der Konfiguration `Notes__MinClientVersion__<plattform>` (Android: `android`, `android-shopping`, …). Desktop-Versionen sind Commit-Hashes und daher nicht vergleichbar: dort keinen Wert setzen.
- **JWKS von Cloudflare** wird 1 h gecacht; bei unbekannter `kid` (Schlüsselrotation) wird höchstens einmal pro Minute neu geladen.
- **Build-Zeit-OpenAPI** (`Microsoft.Extensions.ApiDescription.Server`) führt `Program.cs` aus; Konfigurationsprüfung und Migration werden dabei übersprungen. Ein Test prüft, dass `api/openapi.json` zum laufenden Server passt.
- **Fixtures** liegen unter `api/fixtures/<entityType>/` bzw. `_future/`; Format siehe `api/fixtures/README.md`.

## Schritt 3 – Web

- **Aktiver Kontext pro Browser als Cookie**, eines je Kontexttyp (`notes-context` für `core.context`, `notes-context-<typ>` für eigene Kontexttypen wie `tasks.context`): so kennt schon das Prerendering den Kontext. Fehlt das Cookie eines Typs, fragt ein Dialog einmalig, auf der ersten Seite, die diesen Typ nutzt.
- **`ActiveContext` (scoped pro Blazor-Circuit), `NoteColors` und `MoveToContextDialog` liegen in `Notes.Core`** (Razor-SDK), damit Module sie nutzen können, ohne einander zu kennen.
- **`IModule.Navigation`** liefert den Navigationseintrag; ein Drawer erscheint erst ab zwei Modulen. `/` leitet auf das erste Modul um.
- **Schnellerfassung**: Enter wird im Browser abgefangen (Text lesen + Feld sofort leeren), damit schnelles Tippen nie zwei Notizen vermischt. `N` fokussiert das Feld.
- **Board** mit zwei Drop-Zonen „Angepinnt“/„Weitere“: Ziehen zwischen den Zonen pinnt/löst, innerhalb wird per Mittelwert sortiert.
- **Sticky-Farben** sind Pastelltöne mit immer dunklem Text, auch im Dark Mode. Die Akzentfarbe des Kontexts erscheint dezent als Linie unter der App-Bar.
- **Keine externen Fonts/CDNs** (System-Schrift), alles kommt vom eigenen Server.

## Schritt 4 – Docker & CI

- **Healthcheck ohne curl im Image**: `dotnet Notes.Server.dll --healthcheck` ruft `/healthz` lokal auf. Hält das Runtime-Image klein und ohne Zusatzpakete.
- **Backup** gleich mitgebaut: `--backup <datei>` macht `VACUUM INTO` im laufenden Betrieb (eigentlich Schritt 10).
- **Image-Tags**: Release-Tag `vN` → `N` + `latest` (siehe „Versionen“ unten). Bei normalen Pushes wird nur gebaut (kein Push), damit das Dockerfile nicht unbemerkt kaputtgeht.
- **Kompatibilitäts-Check** als Skript (`scripts/check-api-compat.sh`), lokal und in CI gleich: `oasdiff breaking --fail-on ERR` gegen den letzten Release-Tag `v*` (oasdiff via Docker-Image), plus „Fixtures nur hinzufügen“.
- **Owner im Image-Namen** kommt in CI aus `github.repository_owner`; README/Compose nennen `ghcr.io/welles/notes`.

## Schritt 5 – Clients (KMP)

- **Versionen (Nov. 2026):** Kotlin 2.4, AGP 9.5, Compose Multiplatform 1.12, Room 2.8, Ktor 3.6, Koin 4.2, Gradle 9.9. Gemeinsame Module nutzen das AGP-9-Plugin `com.android.kotlin.multiplatform.library`; `androidApp` ist ein eigenes Modul (AGP 9 erlaubt keine App + KMP in einem Modul).
- **compileSdk 37** (Compose 1.12 verlangt es), minSdk 37, targetSdk 37. minSdk 37, weil die Apps nur auf dem eigenen Handy (Flip 8) laufen: keine Versionsweichen, AppFunctions verfügbar.
- **Zusätzliches Modul `:app`** (gemeinsame Komposition): Die Room-`@Database` muss alle Entities aller Module kennen und gehört deshalb in ein Modul, das alle Features sieht. Dort liegen auch Koin-Komposition und Root-Composable; `androidApp`/`desktopApp` sind nur noch Einstiegspunkte.
- **`:core:android`** (nur Android) bündelt, was jede Android-App braucht: Selbst-Update (`AndroidAppSpec` mit eigenem Update-Kanal `/api/app/<pfad>`), verschlüsselte Zugangsdaten, QR-Scanner, periodischer Sync und `ClientApplication` (Start, Datenbankfehler, Foreground-Sync). Worker und Install-Receiver sind abstrakt; jede App leitet sie unter einem festen Namen ab, weil WorkManager und der Paketinstaller den Klassennamen speichern. Generische Komposition (`coreModule`, `syncModule`, `StartupErrorScreen`, Datenbank-Versionsprüfung) liegt in `core`, die App-spezifische (Datenbank, Features) in der App.
- **DAOs der Features** bekommen die Module per Koin aus der Datenbank; Features kennen `NotesDatabase` nicht.
- **Jede lokale Änderung ist ein JSON-Patch** auf das Roh-JSON (`rawData`) der Entität (`LocalStore`). Spalten in Room sind nur eine Projektion fürs Abfragen/Anzeigen. So überleben Felder neuerer Versionen jede Bearbeitung, und „In Kontext verschieben“ funktioniert generisch für jeden Typ.
- **Outbox** pro Entität eine Zeile (zusammengefasst), `baseVersion` der ersten ungesyncten Änderung bleibt erhalten; `batchId` hält zusammengehörige Änderungen in einem Push.
- **Standardkontext lokal** mit fester UUID und Version 0 angelegt, aber nicht in die Outbox geschrieben; der Pull überschreibt ihn.
- **Aktiver Kontext** in der lokalen Tabelle `core_local_setting` (nie synchronisiert). Ist er gelöscht, Fallback auf den Standardkontext plus Hinweis.
- **Eigene Mini-Navigation** (Back-Stack aus Routen-Strings + `BackHandler`) statt navigation-compose – Module registrieren ihre Screens über `FeatureRoutes`.
- **Neuere lokale DB** wird vor dem Öffnen per `PRAGMA user_version` erkannt; die App zeigt dann einen Hinweis statt abzustürzen oder Daten zu verwerfen.
- **Share-Target** legt das Sticky direkt an (Toast), ohne die App zu öffnen; `EXTRA_SUBJECT` wird zum Titel.
- **Sortieren auf den Clients** per Long-Press-Drag innerhalb der Abschnitte „Angepinnt“/„Weitere“ (`sh.calvin.reorderable`); Anpinnen über den Pin-Button.
- **Desktop-Dark-Mode**: Compose erkennt ihn unter Linux nicht selbst. Zuerst gilt das Farbschema des Desktop-Portals (`org.freedesktop.appearance color-scheme` per `gdbus`), das Cinnamon (xdg-desktop-portal-xapp) und KDE Plasma beide liefern; ohne Portal-Vorgabe `GTK_THEME`, GNOMEs `color-scheme` (nur ein ausdrückliches prefer-*: Cinnamon lässt es auf „default“, das früher fälschlich hell bedeutete), der Name des Cinnamon-GTK-Themes, dann `kdeglobals` (Name oder Fensterfarbe des Schemas). Alle 5 s neu gelesen, damit ein Wechsel am Desktop die offenen Fenster mitnimmt. `NOTES_DARK=1` erzwingt ihn.
- **Backup (Android)**: Datenbank darf ins Backup, Zugangsdaten nicht (Ausschluss in `client_data_extraction_rules.xml` aus `:core:android`, gilt für jede App).

## Schritt 6 – Client-Sync

- **Hand-geschriebene DTOs** in `core/model` (statt Generator, OpenAPI 3.1). `ApiContractTest` prüft Feldnamen und Enum-Werte gegen `api/openapi.json`.
- **Engine-Tests laufen im `desktopTest` von `:app`** (JVM), nicht in `commonTest`: Sie brauchen die echte Room-Datenbank in-memory, und die gibt es ohne Android-Context nur auf JVM/Native. Die getestete Logik ist trotzdem der gemeinsame Code. Fixtures werden direkt aus `api/fixtures` gelesen.
- **Push-Reihenfolge**: Batches mit Kontexten zuerst, dann nach Entstehungsreihenfolge; Batches werden nie über mehrere Pushes verteilt (max. 200 Einträge pro Push).
- **Typen, die der Server laut `meta` nicht kennt**, werden gar nicht erst gesendet, sondern direkt als „wartet auf Server-Update“ markiert.
- **Während eines Pushs lokal geändert** → Outbox-Eintrag bleibt und wird auf die neue Server-Version „rebased“, damit der nächste Push nicht mit sich selbst kollidiert.
- **Full Resync nach Client-Update**: Die Engine merkt sich die beim letzten Sync bekannten Typen; kennt das neue Update mehr, wird der Cursor auf 0 gesetzt.
- **Weiterleitungen werden nicht verfolgt**: Cloudflares Login-Redirect, 401/403 oder eine HTML-Antwort werden als „Zugangsdaten prüfen“ angezeigt, nicht als Parse-Fehler.
- **Offline** wird dezent (graues Wolken-Icon) angezeigt, echte Fehler rot.
- **QR-Code**: Google Code Scanner (Play-Dienste) statt CameraX + ML Kit – keine Kamera-Berechtigung, wenig Code. Fallback: JSON einfügen.
- **Desktop-Zugangsdaten über `secret-tool`** (libsecret-CLI) statt JNA-Bindings an libsecret: deutlich weniger Code; das Nix-Paket bringt `secret-tool` mit. Fallback-Datei 0600.
- **Debug-Builds** erlauben Klartext-HTTP nur zu `10.0.2.2`/`localhost` (eigenes Manifest-Overlay unter `src/debug`).
- **Erprobt**: Emulator offline bearbeitet + Web gleichzeitig geändert → nach Reconnect gewinnt die neuere Änderung, die andere bleibt als „Konflikt: …“ erhalten; Desktop ↔ Handy synchronisieren in beide Richtungen.

## Schritt 7 – Android-Widgets

- **Glance im `androidMain` von `feature/stickies`** (Receiver, Manifest-Einträge und `appwidget-provider`-XML liegen im Modul; Android-Ressourcen im KMP-Modul per `androidResources.enable`).
- **Widget-Daten als Flows innerhalb von `provideContent`**: Glance hält nach dem Platzieren eine Session offen; vorher gelesene Daten würden bei `update()` nicht neu geladen.
- **Aktualisierung**: (1) ein Beobachter auf die Sticky-Tabelle und den aktiven Kontext (gedrosselt, 500 ms), (2) zusätzlich ein `SyncObserver`, der innerhalb des Syncs aktualisiert – auch im WorkManager-Job, bevor der Prozess beendet werden kann.
- **Einzel-Widget-Konfiguration** (welches Sticky) liegt gerätelokal in `core_local_setting` (`widget.sticky.<appWidgetId>`).
- **Hintergrund pro Widget** (`widget.background.<appWidgetId>`, ebenfalls gerätelokal): deckend, transparent mit heller oder transparent mit dunkler Schrift. Zwei Varianten statt einer, weil Glance keinen Textschatten kann und die Helligkeit des Hintergrundbilds nichts mit dem Dark Mode zu tun hat. Beim Übersichts-Widget verschwindet nur der Rahmen, die Stickies behalten ihre Papierfarbe; beim Einzel-Widget steht der Text direkt auf dem Hintergrundbild, ein schmaler Streifen in der Sticky-Farbe bleibt.
- **Konfiguration**: Das Einzel-Widget zeigt beim Bearbeiten das aktuelle Sticky markiert und „Fertig“ (nur Hintergrund ändern). Beim Übersichts-Widget ist sie optional (`configuration_optional`); startet ein Launcher sie trotzdem beim Platzieren, setzt sie sofort `RESULT_OK`, sonst entfernte „Zurück“ das Widget. Beide Activities sind exportiert und prüfen, dass die übergebene Widget-ID zu ihrem Provider gehört.
- **Aufräumen**: Beim Entfernen eines Widgets werden seine Einstellungen gelöscht (`GlanceAppWidget.onDelete`), beim Start zusätzlich alle `widget.*`-Einstellungen ohne existierendes Widget – verpasste Löschungen und aus dem Backup eines anderen Geräts übernommene IDs, die sonst für fremde neue Widgets gälten.
- **Widget öffnet die App über den Launch-Intent** mit Extras (`AppIntents`), damit das Feature-Modul `MainActivity` nicht kennen muss.
- **Erprobt**: Web-Änderung → periodischer WorkManager-Sync → Widget zeigt neue Farbe und neuen Text, ohne dass die App geöffnet war.

## Schritt 8 – Android-Release

- **`versionCode` aus dem Tag** (`major·1 000 000 + minor·1 000 + patch`) statt aus der Run-Nummer: deterministisch und mit der Version steigend, auch wenn ein Release neu gebaut wird.
- **Signing nur über Umgebungsvariablen** (`NOTES_KEYSTORE_FILE`, `…_PASSWORD`, `NOTES_KEY_ALIAS`, `NOTES_KEY_PASSWORD`); ohne sie bleibt der Release-Build unsigniert.
- **APK-Name `stickies-<version>.apk`** (früher `notes-…` für Obtainium, das nicht mehr genutzt wird).
- **Umbenennung Notes → Stickies** (2026-12): neue `applicationId` `dev.welles.notes.stickies`, daher einmalig die alte App deinstallieren, Stickies über die Web-Einstellungen installieren und per QR neu koppeln. Die alten Update-Routen `/api/app/android…` bleiben bis zum nächsten Deploy als veraltet markiert (404) stehen, damit der API-Kompatibilitätscheck besteht. Die KWin-Regel muss neu importiert werden (neuer Fenstertitel).
- **Erprobt**: R8-Release 0.9.0 installiert, Daten angelegt, 0.9.1 als Update drüber installiert → Daten erhalten; Sync unter R8 funktioniert.

## Schritt 9 – Desktop

- **Spike-Ergebnis** in `docs/desktop-spike.md`: Unter Cinnamon (Muffin, X11) funktionieren Position/Größe, „immer oben“, „unten“, keine Taskleiste und alle Arbeitsflächen. KDE/Wayland konnte hier nicht getestet werden; dafür gibt es die KWin-Regel `docs/kwin/notes.kwinrule`. Da die Spike-Ergebnisse positiv waren, ist 9b im vollen Umfang umgesetzt.
- **Sticky-Fenster sind rohe `ComposeWindow`s** (nicht der `Window`-Composable), damit die EWMH-Hinweise per Xlib **vor** dem Mappen gesetzt werden können; die Ebene wird nach dem Mappen zusätzlich per Client-Message gesetzt (Muffin ignoriert `BELOW` aus der Property).
- **Hauptfenster bleibt in der Komposition** und wird beim Schließen nur versteckt – so läuft Notes im Hintergrund weiter. Beenden: Tray, `notes --quit`.
- **Fensterzustand pro Kontext** in `core_local_setting` (`desktop.stickyWindows.<contextId>`); beim Kontextwechsel werden die Fenster geschlossen bzw. wiederhergestellt.
- **Single-Instance** über einen Unix-Domain-Socket (Java 16+, keine Zusatzbibliothek), Argumente Base64-kodiert.
- **`--capture-text` ohne laufende Instanz** schreibt direkt in die Datenbank, versucht einen kurzen Sync (max. 15 s) und beendet sich.
- **Tray** als StatusNotifierItem über D-Bus (dbus-java, Menü über `com.canonical.dbusmenu`): KDE Plasma und Cinnamon (xapp-sn-watcher) zeigen es in Farbe; AWTs XEmbed-Icons malt Cinnamon nur als schwarze Kästchen, Plasma 6 gar nicht. Als gezeigt gilt es erst, wenn der Watcher einen Host hat; ein Watcher oder Host, der später kommt oder neu startet, bekommt das Item erneut. Nur wenn es 10 s lang nicht gezeigt wird, zeigt die App das XEmbed-Icon von AWT, sofern AWT ein Tray findet (alle 2 s geprüft: im Autostart kommt die App oft vor der Leiste). Abstrakte Session-Bus-Adressen (`unix:abstract=`) kann dbus-java nicht öffnen; dort bleibt es beim XEmbed-Icon. Ohne beides ist Notes über den Starter (öffnet das Hauptfenster der laufenden Instanz) bzw. `notes --quit` bedienbar. Der Starter entfernt `GNOME_DESKTOP_SESSION_ID`, das Cinnamon noch setzt („this-is-deprecated“): AWT hält den Desktop sonst für GNOME Shell und schaltet das Tray ab.
- **Neues Sticky per Tastenkürzel** (`--new-desktop-sticky`): leer, im aktiven Kontext, unter dem Mauszeiger auf dem Desktop und mit Fokus im Text. Wird es leer vom Desktop genommen, wird es gelöscht, damit ein versehentliches Kürzel keine leeren Stickies hinterlässt.
- **WM_CLASS** des Hauptfensters per Reflection auf `notes` gesetzt (`--add-opens java.desktop/sun.awt.X11`), passend zu `StartupWMClass` der `.desktop`-Datei.
- **Nix-Paket aus dem Quellcode**: `-Pnotes.desktopOnly=true` baut ohne Android-Module/-SDK; `nixDistribution` sammelt alle Laufzeit-JARs (gleichnamige JARs verschiedener Gruppen werden mit Gruppen-Präfix abgelegt); Start über das JDK aus nixpkgs mit `makeWrapper`. Der Abhängigkeits-Lock wird mit dem echten Build aufgezeichnet (`gradleUpdateTask`), weil KSP seinen Prozessor erst zur Ausführungszeit auflöst; ohne Parallelität, da Maven Central bei vielen parallelen Downloads über den Proxy abbricht.
- **Nicht getestet**: KDE Plasma 6 / KWin. Das StatusNotifierItem ist im Test-X-Server mit eigenem Session-Bus, snixembed als Watcher und stalonetray geprüft (Icon, Menü, Klick).

## UI-Texte

- **Keine Erklärsätze an UI-Elementen** (Wunsch des Nutzers): nur knappe Labels, Platzhalter, Titel und echte Status-/Fehlermeldungen. Wo etwas ohne Erklärung nicht verständlich ist, wird das Design verbessert statt ein Hinweis ergänzt.

## Schritt 10 – Feinschliff

- **Export** über `GET /api/export` (alle Typen über den generischen Pull, nur nicht gelöschte Entitäten, gruppiert nach Typ) – kein modulspezifischer Code; Download-Symbol in der App-Bar.
- **Kompatibilität über Versionen**: `RealServerSyncTest` (echte Sync-Engine, echter Server, nur mit `-Pnotes.e2eServer`) + `scripts/compat-e2e.sh` für beliebige Ref-Paare (Git-Worktrees). Ältere Client-Tags ohne diesen Test werden übersprungen.

## Live-Sync (nach Rücksprache ergänzt)

- **Server-Sent Events statt WebSocket**: nur Server→Client nötig, läuft als normales HTTP durch Cloudflare, einfach in Ktor und ASP.NET Core.
- **Der Stream trägt keine Daten**, nur „neueste Version = N“ (beim Verbinden sofort, danach bei jeder Änderung). Der Client synchronisiert über den normalen Pull, wenn N über seinem Cursor liegt – damit gelten dieselben Regeln, und eigene Pushes lösen keinen zweiten Sync aus.
- **Heartbeat alle 25 s** (SSE-Kommentar), weil Cloudflare inaktive Verbindungen nach ~100 s trennt; der Client erkennt tote Verbindungen über einen Socket-Timeout von 90 s.
- **Beim Herunterfahren beendet der Server die Streams sofort** (`ApplicationStopping`); sonst hielt Kestrel sie bis zum Shutdown-Timeout offen und die Clients hingen am alten Prozess.
- **Wiederverbinden mit Backoff 1 s → max. 10 s.** Gemessen: erste Änderung nach ~11 s Serverausfall nach ~4 s zugestellt; mit 60 s Maximum waren es 12–16 s.
- **Sync-Anstöße werden zusammengefasst** (während ein Sync läuft, höchstens einer in der Warteschlange).
- **Android nur im Vordergrund** (ProcessLifecycleOwner start/stop), Hintergrund weiter über WorkManager. **Desktop immer**, weil die Sticky-Fenster ständig sichtbar sind.
- **Fähigkeit `sync.events` in `meta`**: Clients verbinden sich nur, wenn der Server sie meldet – ältere Server bleiben beim Polling.
- **Nicht gemessen**: Latenz und Verhalten über den echten Cloudflare-Tunnel (würde eine öffentliche Test-URL erfordern).

## Versionen (Dezember 2026 umgestellt, wie music-manager)

- **Jeder Commit auf `main` ist ein Release**, benannt nach seinem Hash (`sha-<commit>`): Image-Tag, Anzeige in der Web-App, `serverVersion` in `/api/meta`. Keine Tags, keine GitHub Releases, keine Versionsdatei. Die frühere Zählung `vN` mit Release-Workflow ist abgeschafft; der einzige Release v1 wurde zurückgenommen.
- **Deploy**: Die Server-Action pusht das Image und startet in welles/nixos-config `update-notes.yml`, das den Tag im Stack setzt; der nächste Deploy bringt ihn. Ebenso die Desktop-Apps: nach grünem `clients`-Lauf auf `main` hebt `update-notes-input.yml` dort den Flake-Input `notes` (nur ihn, nach einem Bau der Hosts, die ihn benutzen), statt auf das nächtliche `nix flake update` zu warten.
- **Android-Apps kommen im Image mit** (`/app/android/<app>/`): App und Server aus demselben Commit, die App sieht ihr Update erst, wenn der Server es ausliefert. `versionCode` = Zahl der Commits, die `clients/` geändert haben, damit eine reine Server-Änderung kein App-Update auslöst.
- **Kompatibilitätsprüfungen gegen den laufenden Server** (Commit aus dem Image-Tag in welles/nixos-config) statt gegen den letzten Release-Tag: installierte Apps sind höchstens so neu wie er.
- **Desktop** über die Flake auf `main`; `version` ist der kurze Hash. jpackage bekommt fest `1.0.0`.

## Stickies: kein Titel, Markdown, Sticky-Look (Issues #1–#3)

- **Kein Titel mehr, das Feld `title` bleibt im Protokoll**: Aktuelle Versionen schreiben `null`; ein vorhandener Titel (alte Daten, ältere Clients) wird überall als `# Titel` über dem Text angezeigt und beim nächsten Bearbeiten des Texts in `content` übernommen (`StickyText` auf Server und Client). Keine Datenmigration: Sie hätte Versionen hochzählen und alle Geräte neu laden lassen müssen, und ältere Clients schreiben weiter Titel.
- **Schnellerfassung/Teilen mit Titel** (z. B. `EXTRA_SUBJECT`) wird zur Überschrift im Text. **Umwandeln** gibt eine führende `# `-Überschrift wieder als Titel an das Zielmodul.
- **Konfliktkopie**: Ohne Titel landet die Markierung in der ersten Überschrift (`# Konflikt: …`, sonst wird `# Konflikt` vorangestellt). Stickies mit altem Titel behalten das bisherige Verhalten (`Konflikt: <Titel>` im Titel), damit ältere Clients es sehen.
- **Eigener, kleiner Markdown-Parser statt Bibliothek**, je einer in C# (`Notes.Core/Web/Markdown.cs`) und Kotlin (`core/model/Markdown.kt`), mit gemeinsamen Testfällen in `api/markdown-cases.json`. Grund: Web, Compose, Glance-Widgets und der Live-Editor sollen exakt dieselbe Teilmenge sehen, und der Editor braucht Quellpositionen. Umfang: Überschriften, Listen, Aufgaben `- [ ]`, Trennlinie, fett/kursiv/durchgestrichen, Code, Links (nur http/https/mailto). Blöcke sind einzelne Zeilen – Zeilenumbrüche bleiben wie getippt, wie bisher beim Klartext. HTML wird nie durchgereicht.
- **Editor zeigt Markdown-Quelltext mit Live-Hervorhebung** (Zeichen bleiben sichtbar, aber blass; Überschriften größer), damit Cursor und Text nie springen. Glance kann nur Strings: Widgets zeigen eine führende Überschrift fett, den Rest als Klartext.
- **Anlegen und Bearbeiten im selben Sticky-Dialog** (Clients): Der „+“-Knopf öffnet bei Modulen mit eigenem `createRoute` dessen Dialog statt der generischen Schnellerfassung, ebenso das „+“ des Widgets. Der Dialog liegt über der Übersicht; aus der Übersicht geöffnet als lokaler Zustand (Scroll-Position bleibt), von außen (Widget, Desktop-Fenster) über die Route `stickies/edit`. Schließen (Zurück, daneben tippen, ✓) speichert.
- **Sticky-Look** auf Web und Clients gleich: fast eckiges Papier, angedeuteter Klebestreifen oben, leichter Lichtverlauf, abgeknickte Ecke unten rechts (Umriss als Form, damit der Schatten der Ecke folgt). Keine Drehung, damit das Raster ruhig bleibt. Desktop-Fenster sind rechteckig und bekommen nur die Papier-Schattierung.

## Update aus der App (Android)

- **Quelle ist der Notes-Server** (`/api/app/<app>`, z. B. `/api/app/stickies`, mit dem Service-Token der Synchronisation): `versionCode`, `versionName`, Größe und SHA-256 der APK im Image; neuer als installiert, wenn der `versionCode` größer ist. Anfangs waren es die GitHub Releases; mit den Commit-Releases liegt die APK nur noch im Image.
- **Prüfungen vor der Installation**: Größe, SHA-256 (vom Server) und Paketname der heruntergeladenen APK. Die Signatur prüft Android selbst – ein Update mit anderem Schlüssel wird abgelehnt und als „Signatur passt nicht“ angezeigt.
- **`PackageInstaller`-Session statt `ACTION_VIEW` + FileProvider**: kein Provider nötig, Ergebnis kommt als Status zurück, und `USER_ACTION_NOT_REQUIRED` spart die Bestätigung, weil die App sich selbst aktualisiert (laut Doku reicht das, auch wenn die laufende Version per adb kam; auf einem Gerät nicht geprüft).
- **Prüfen automatisch, Herunterladen und Installieren auf Knopfdruck**: Die Suche läuft beim Wechsel in den Vordergrund (nach erfolgreicher Suche höchstens alle fünf Minuten); der Download startet erst nach „Aktualisieren“. Wann danach installiert wird, steht unten („Installation erst auf Wunsch …“). Ein Update, das die App mitten beim Schreiben beendet, wäre störend.
- **Berechtigung „Unbekannte Apps installieren“**: Fehlt sie, öffnet „Aktualisieren“ die Systemeinstellung; beim Zurückkehren geht es weiter, wenn sie erteilt wurde – sonst nicht, auch nicht später von selbst. Die Absicht steht in SharedPreferences, weil Android den Prozess beim Ändern der Berechtigung neu starten kann; dann geht es nach der ersten erfolgreichen Suche weiter.
- **Bestätigungsdialog** wird automatisch nur wiederholt, wenn er nicht gezeigt werden konnte (Notes im Hintergrund); ein angenommener oder mit Home verlassener Dialog nicht, dafür gibt es „Fortsetzen“. „Aktualisieren“ bricht eine laufende automatische Suche ab, statt ignoriert zu werden.
- **Ohne Bestätigung** braucht es zusätzlich `UPDATE_PACKAGES_WITHOUT_USER_ACTION` (normale Berechtigung) und `setRequireUserAction(USER_ACTION_NOT_REQUIRED)`; dann beendet Android die App nach dem Update einfach.
- **Bestätigung, die nicht erscheint** (Download endete im Hintergrund, Android blockiert dann den Start des Dialogs; oder Dialog mit Home verlassen): Die Session bleibt offen, ein im Hintergrund blockierter Dialog wird beim nächsten Wechsel in den Vordergrund gezeigt, und „Fortsetzen“ zeigt ihn von Hand bzw. gibt eine Session auf, die verschwunden ist oder 2 min nach dem Übergeben weder Dialog noch Ergebnis geliefert hat (vorher könnte sie noch ohne Bestätigung installieren). Status und Dialoge werden über die Session-ID zugeordnet, Nachzügler einer aufgegebenen Session ignoriert.
- **„Update nötig“** (Datenbank einer neueren Version) zeigt den Update-Abschnitt, und die Suche läuft unabhängig von der Datenbank – genau dann muss man aktualisieren.
- **Fehlgeschlagene Suche** (z. B. offline) zählt nicht für das Intervall, behält ein bekanntes Update und zeigt nur bei der Suche von Hand einen Fehler.
- **Nur Release-Builds**: Debug-Builds sind anders signiert, ein Update würde immer an der Signatur scheitern. Desktop aktualisiert über die Flake.
- **Nicht auf einem Gerät erprobt** (kein Emulator in der Entwicklungsumgebung): geprüft sind Abfrage/Parsing gegen die echte API, Kompilierung, R8-Release-Build und Lint.
- **Installation erst auf Wunsch oder mit sichtbarem Update-Abschnitt**: Das Ersetzen des Pakets beendet die App ohne Lebenszyklus-Callbacks, und der Sticky-Editor speichert erst beim Schließen. Nach dem Download wartet das Update daher als „bereit“; nur wenn der Abschnitt in den Einstellungen den Download mitverfolgt hat (man wartet also dort), startet die Installation sofort.
- **Automatische Suche** blendet ein bekanntes Update währenddessen nicht aus (kein „Suche …“).
- **Geladene APK wird wiederverwendet**: Nach „Abbrechen“ im Dialog, einer aufgegebenen oder fehlgeschlagenen Installation steht das Update wieder als „bereit“ da, solange die geprüfte Datei existiert.
- **Committete Session über einen Prozess-Neustart hinweg**: Ihre ID steht in SharedPreferences; das Aufräumen beim Start lässt sie eine Stunde stehen, weil ihr Bestätigungsdialog noch offen sein kann (Prozess z. B. von Widget oder WorkManager neu gestartet).
- **Zustandswechsel ohne Überholen**: Eine abgebrochene oder überholte Suche schreibt ihr Ergebnis nur, wenn der Zustand noch der vom Start der Suche ist; die Installation einer geladenen APK wartet nicht auf das Ende des Download-Jobs.

## Einkauf (Schritt 1: Server und Web)

- **Kontexte gehören zum Modul.** Der Einkauf hat keine (`IModule.ContextType => null`; `UsesContexts()` ist nur noch eine Ableitung davon): eine Liste, ein Produktkatalog, eine Menge Läden. Auf seinen Seiten zeigt die Web-Shell weder Kontextwechsel noch Schnellnotiz; nach dem Kontext gefragt wird erst auf einer Seite, die einen nutzt.
- **Drei Typen:** `shopping.item` (Eintrag), `shopping.product` (Katalog: Kategorie, Emoji, wie oft und wann gekauft), `shopping.store`. Alles reines LWW, keine Konfliktkopien.
- **Produkt-ID = UUIDv5 des normalisierten Namens** (NFC, getrimmt, Leerraum zusammengefasst, klein; Namespace in `ShoppingText`). So entsteht „Milch“ auf allen Geräten als dasselbe Produkt, auch offline.
- **Kategorie und Emoji stehen am Eintrag und am Produkt.** Der Eintrag übernimmt sie beim Hinzufügen; was man am Eintrag ändert, merkt sich das Produkt. Keine Standardkategorie: ohne Kategorie steht ein Eintrag oben ohne Überschrift. Feste Kategorienliste, unbekannte Schlüssel bleiben erhalten und gelten als keine.
- **Laden optional.** Einträge ohne Laden erscheinen in jeder Laden-Ansicht. Ein gelöschter Laden zählt als „egal“, die Einträge behalten seine ID (Rückgängig stellt alles wieder her).
- **Einkauf abschließen** löscht abgehakte Einträge und zählt sie beim Produkt als gekauft (Anzahl, Datum, Laden). Der Server macht das selbst für alles, was länger als 6 h im Wagen liegt.
- **Vorschläge** nur aus Produkten, die schon einmal gekauft wurden (Tippfehler kommen nicht wieder); ohne Eingabe die zuletzt gekauften.
- **Pull und Live-Events mit `types`** (Capability `sync.types`): eine App, die nur einige Module synchronisiert, bekommt nur deren Änderungen; der Cursor springt trotzdem über alles andere.
- **Kaufzähler ist ein absoluter Wert** (LWW wie alles andere): schließen zwei Geräte offline verschiedene Einkäufe mit demselben Produkt ab, geht eine Zählung verloren. Für die Reihenfolge der Vorschläge reicht das.
- **Produkt-ID-Normalisierung** hat gemeinsame Testfälle in `api/shopping-product-ids.json` (wie bei Markdown), damit jede Plattform zur selben ID kommt.

## Einkauf (Schritt 2: Kategorie und Emoji per KI)

- **Auf dem Server, nicht in den Apps.** `ShoppingClassifier` läuft kurz nach jeder Änderung an Einträgen und alle 10 Minuten (erstmals 30 s nach dem Start). Er füllt nur leere Felder: zuerst aus dem Produkt, sonst fragt er das Modell und merkt sich die Antwort am Produkt. Was jemand von Hand gesetzt hat, bleibt.
- **Erst fragen, dann aus dem aktuellen Stand schreiben.** Die Antwort kann dauern; geschrieben wird unter der Schreibsperre des Syncs (`SyncService.PushCurrentAsync`) aus frisch gelesenen Daten: nur noch leere Felder, keine gelöschten oder abgeschlossenen Einträge. Als Zeitstempel dient der des Eintrags selbst, damit jede echte Änderung danach (auch offline gemacht) gewinnt.
- **Kategorie `none` heißt „bewusst keine“** (vom Modell oder im Dialog „Keine“ gewählt) und wird wie keine angezeigt, aber nie mehr gefüllt. `null` heißt „noch offen“: Clients, die „keine Kategorie“ meinen, schicken `none`, sonst wird wieder gefüllt. Ein geleertes Emoji wird dagegen neu vergeben.
- **Claude Haiku 5.5** mit strukturierter Ausgabe (Kategorie aus der festen Liste oder `none`, genau ein Emoji), Aufwand `low`. Bekannte Produkte kosten nichts.
- **Allgemein im Core:** `IStructuredAi` (Schlüssel `Notes:Ai:ApiKey` oder `ANTHROPIC_API_KEY`). Ohne Schlüssel ist es aus und alles andere funktioniert weiter. Spätere Module (Emoji für To-dos) nutzen dieselbe Schnittstelle.
- **Fehlschläge** lassen den Eintrag ohne Wert: 20 s Timeout, ein Wiederholversuch. Dasselbe Produkt wird frühestens nach einer Stunde wieder gefragt (nur im Speicher, ein Neustart fragt neu). Nach einem Schlüssel- oder Modellfehler pausiert die KI 6 Stunden, nach einem Limit oder abgelehnter Anfrage 10 Minuten, nach Timeout oder Netzfehler 2 Minuten (sonst kostet eine hängende API 40 s pro Produkt).

## Einkauf (Schritt 3: Android-App)

- **Eigene App „Einkauf“** (`dev.welles.notes.shopping`, `shoppingApp`) mit eigener Datenbank `shopping.db`, eigenem Update-Kanal (`/api/app/shopping`) und eigener Plattform im `Notes-Client`-Header (`android-shopping`, also auch eigenes `Notes__MinClientVersion__android-shopping`). Gleicher Kern, gleicher Signaturschlüssel, gleiche Versionsnummer wie Stickies. Kein Desktop-Client: `feature/shopping` und `shoppingApp` sind nicht im Desktop-only-Build (Nix).
- **Nur die eigenen Typen synchronisieren:** `syncModule(pullOwnTypesOnly = true)` holt mit `types=shopping.item,shopping.product,shopping.store`, sofern der Server `sync.types` kann; sonst alles, und unbekannte Typen werden wie bisher übersprungen. Stickies holt weiter alles.
- **Kern ohne Kontexte:** `coreModule` ist jetzt `storeModule` (LocalStore) plus `contextsModule` (Kontexte, Capture, Aktionen, Shell-ViewModels). Die Prüfung „aktiver Kontext gelöscht?“ nach dem Sync ist ein `SyncObserver` im Kontext-Teil statt fest im `SyncController`.
- **Gleiche Regeln wie im Web:** Hinzufügen (Menge vorn abtrennen, doppelte Produkte nicht zweimal, Produkt mit derselben ID anlegen), Bearbeiten (Kategorie und Emoji lernt das Produkt), Abhaken und „Fertig“ (zählt als gekauft) und die Vorschläge sind aus `ShoppingService.cs` übernommen. Kategorie und Emoji rät die App nie; die füllt der Server.
- **Schreiben auf einer alten Kopie verlernt nichts:** Apps schicken immer das ganze Objekt. Kennt der Server ein Produkt schon, das eine App offline neu angelegt hat (Basis `null`), oder zählt eine App einen Kauf auf einer alten Version, gilt beim Produkt: Kaufanzahl und letzter Kauf (mit Laden) gehen nur vorwärts, Name bleibt, leere Kategorie bzw. leeres Emoji löschen keine bekannten. Beim Eintrag löschen leere Kategorie/Emoji keine inzwischen gefüllten. Dafür gibt es im Kern `ISyncHandler.PrepareStaleApply` (Standard: wie `PrepareApply`); sonst bleibt es bei Last-Write-Wins. Grenze: verliert die App das Last-Write-Wins (Server-Stand jünger), fällt ihr Kauf weg, und zwei gleichzeitige Käufe auf derselben Version zählen einmal.
- **Dialog wie im Web:** Gespeichert wird nur, was sich gegenüber dem Stand beim Öffnen geändert hat; was inzwischen per Sync kam (z. B. die Kategorie der KI), bleibt.
- **Live-Sync mit Filter:** Einkauf hört auf `/api/sync/events?types=…` und wird von Notizen nicht geweckt.
- **Produkt-ID auf dem Client:** wie auf dem Server (NFC, Unicode-Leerraum inkl. geschütztem Leerzeichen, Kleinschreibung, UUIDv5); geprüft gegen `api/shopping-product-ids.json`. Die Shopping-Fixtures laufen in `feature/shopping` durch einen eigenen Round-Trip-Test.
- **Gemini über AppFunctions** (`androidx.appfunctions` 1.0.0): „Artikel hinzufügen“, „offene Artikel auflisten“, „Artikel abhaken“ (nach Name, gleiche Normalisierung wie die Produkt-ID). Der Dienst `ShoppingFunctionService` und `assets/shopping_functions.xml` werden vom AppFunctions-Compiler erzeugt. Ob Gemini die Funktionen aufruft, entscheidet das System; auf dem Gerät noch nicht erprobt.

## Einkauf (Schritt 4: Widget)

- **Widget „Einkauf“** (Glance, in `shoppingApp`): die offenen Einträge in der Reihenfolge der App-Liste (ohne Kategorie zuerst, dann Supermarkt-Reihenfolge; gemeinsam in `ShoppingList`), mit Emoji und Menge. Antippen hakt ab, ohne die App zu öffnen (`CheckItemAction` über das Repository; gesendet wird per einmaliger WorkManager-Arbeit `shopping-sync-now` mit Netz-Bedingung, ohne auf sie zu warten – mehrere Tipper hintereinander bleiben schnell, und der Sync läuft auch, wenn der Prozess inzwischen beendet ist). Kopf öffnet die App, „+“ öffnet sie mit fokussiertem Eingabefeld.
- **Transparent:** kein Hintergrund, Text direkt auf dem Hintergrundbild; wählbar sind helle oder dunkle Schrift (wie bei Stickies). Optional ein Laden: dann dessen Einträge plus die für jeden Laden, wie die Ansicht in der App. Einstellungen pro Widget nur auf dem Gerät (`core_local_setting`).
- **Aktualisierung:** solange die Glance-Sitzung lebt direkt aus der Datenbank, sonst nach lokalen Änderungen (gedrosselt) und nach jedem Sync (`SyncObserver`, auch im Hintergrund-Worker). Höchstens 40 Einträge, der Rest als „+N“ (eine RemoteViews-Übertragung).
- **Umbenennen auf einer alten Kopie:** Hat der Eintrag auf einer alten Kopie einen anderen Produktnamen als auf dem Server, gilt die Regel „leer löscht nichts“ nicht: die Werte passen nicht zum anderen Namen, die KI füllt die leeren Felder neu. Das gilt in beide Richtungen – die App hat umbenannt, oder auf dem Server wurde umbenannt und die App gewinnt mit dem alten Namen das Last-Write-Wins. Nur Groß-/Kleinschreibung oder Leerraum geändert (gleiche Produkt-ID) zählt nicht als Umbenennen.
- **Widget-Schrift ohne Einstellung:** wird das Widget ohne Konfiguration platziert, richtet sich die Schrift nach dem Nachtmodus (dunkel → helle Schrift, hell → dunkle Schrift). Ein „+“ aus dem Verlauf der zuletzt genutzten Apps öffnet das Eingabefeld nicht noch einmal.
- **Kein Absturz beim Start durch Widgets:** die Widget-Beobachter (Einkauf und Stickies) holen Datenbank und Repository erst in ihrer Coroutine und enden still, wenn die Datenbank nicht geöffnet werden kann; so bleibt bei einer neueren Datenbank der Startfehler-Bildschirm.

## Einkauf (Schritt 5: ohne Emoji, Abhaken, Produkte)

- **Kein Emoji mehr.** Das Feld ist aus `shopping.item` und `shopping.product` entfernt (Server-Spalten, App-Datenbank v3, Dialoge, KI-Frage). Was in den Schritten oben über Emoji steht, gilt nicht mehr. Symbol ist allein das KI-Icon des Produkts; ohne Icon bleibt sein Platz leer, damit die Namen bündig stehen. Schickt eine alte App noch `emoji`, wird es wie jedes unbekannte Feld behandelt.
- **Abhaken ist Kaufen.** Kein „Im Wagen“ und kein „Fertig“ mehr: ein abgehakter Eintrag bleibt auf dem Gerät, das ihn abgehakt hat, eine Sekunde durchgestrichen an seinem Platz (erneut tippen = rückgängig) und wird dann von diesem Gerät abgeschlossen (`CompleteAsync(ids)` bzw. `complete(ids)`: gelöscht, beim Produkt als gekauft gezählt). Abgehakte Einträge, die nicht gerade auf diesem Gerät warten, zeigt keine Oberfläche. Bleibt einer liegen (App direkt nach dem Tippen beendet, alte App), schließt ihn der Server nach einer Minute ab (`ShoppingTripService`, jede Minute). AppFunctions schließen sofort ab.
- **Widget mit Kategorien:** Überschriften wie in der App, pro Widget abschaltbar (`widget.categories.<id>`, Standard an).
- **Produkte bearbeiten** (Web `/shopping/products`, App „Produkte“): Name, Kategorie, Icon neu zeichnen, löschen (rückgängig). Da die ID aus dem Namen kommt, ist Umbenennen ein Umzug: gibt es das Zielprodukt schon, werden die Käufe addiert, der letzte Kauf ist der spätere, Kategorie und Icon des Ziels bleiben (außer sie fehlen oder die Kategorie wurde im Dialog geändert); sonst entsteht es mit den alten Werten. Das alte Produkt wird gelöscht, offene Einträge mit seinem Namen heißen danach wie das neue (steht das neue schon auf der Liste, verschwinden sie, damit es nicht doppelt dasteht). Eine im Dialog geänderte Kategorie bekommen auch die offenen Einträge des Produkts. Alles in einem atomaren Push.
- **Löschen auf alter Version gewinnt hier nach Zeit:** Sonst gewinnt bei „Löschen gegen Änderung“ immer die Änderung. Einkaufseinträge und -produkte setzen `ISyncHandler.StaleDeleteByLastWrite`: Ein Löschen auf alter Version gewinnt, wenn es später ist als der gespeicherte Stand. Sonst käme ein gekaufter Eintrag zurück, nur weil die KI inzwischen seine Kategorie gefüllt hat. Ein Löschen, das früher ist als eine Änderung auf dem Server, verliert weiter (der Eintrag kommt zurück, der Kauf ist trotzdem gezählt). Beim Start räumt die App außerdem abgehakte Einträge weg, die älter als eine Minute sind.

## Einkauf (Schritt 6: schlichtere Icons)

- **Piktogramm statt Emoji-Illustration.** Die Icons werden auf dem Handy etwa 20 px groß gezeigt, die emoji-artigen Zeichnungen mit Verläufen und Details waren dort kaum zu erkennen. Der Prompt verlangt jetzt ein flaches Symbol: ein Motiv als kräftige Silhouette, höchstens drei flache Farben, keine Verläufe, Schatten, Konturen oder Kleinteile, höchstens etwa sechs Formen, lieber das Produkt selbst als seine Verpackung, höchstens 1500 Zeichen. Die Allowlist des Sanitizers bleibt (sie regelt Sicherheit, nicht Stil).
- **Stil-Marke statt Neuzeichnen auf einen Schlag.** Der Painter setzt `id="notes-icon-2"` auf die Wurzel jedes Icons (`ShoppingIconSvg.Style`, heute `IconSvg.Style` im Core). Ein Icon ohne diese Marke ist aus einem älteren Prompt und wird neu gezeichnet, aber erst, wenn sein Produkt auf der Liste steht, und nach den Produkten ganz ohne Icon. Die Warteschlange wird nach jeder Zeichnung neu bestimmt, damit ein inzwischen hinzugefügtes Produkt ohne Icon vorgeht, und Neuzeichnungen dürfen höchstens die Hälfte des Tageslimits nehmen. So kostet der Stilwechsel nichts für Produkte, die niemand mehr kauft, und neue Produkte haben immer Platz. Auch ein Icon, das eine App selbst schickt, gilt ohne Marke als alt. Ein neuer Stil bekommt eine neue Marke. Keine API-Änderung: die Marke ist Teil des SVG.

## Aufgaben (Schritt 1: Server und Web)

- **Eigener Kontexttyp `tasks.context`** statt der geteilten Kontexte: Aufgaben haben andere Kontexte als Notizen (z. B. „Haushalt“, „Arbeit“), und jeder wechselt für sich. Standardkontext „Privat“ mit der festen ID `019a0000-0000-7000-8000-000000000101` (auch den Clients bekannt), mit Version 0 geseedet und beim Start veröffentlicht. Eine Aufgabe in einem `core.context` wird mit `unknown_context` abgelehnt; ein Aufgabenkontext ist erst leer, wenn auch keine erledigte Aufgabe mehr darin liegt.
- **Typ `tasks.task`** (nicht `Task`, um nicht mit `System.Threading.Tasks.Task` zu kollidieren: Klasse `TaskItem`): `title` (Pflicht, getrimmt, höchstens 500 Zeichen), `description` (Markdown wie Stickies, sonst null), `priority` (1–3 oder null; andere ganze Zahlen ≥ 1 bleiben erhalten und gelten als keine), `position` (manuelle Reihenfolge), `completedAt` (null = offen), `icon`. Reines LWW ohne Konfliktkopien. Ein Löschen auf alter Version gewinnt nach Zeit (`StaleDeleteByLastWrite`), sonst käme eine gelöschte Aufgabe zurück, nur weil inzwischen ihr Icon gezeichnet wurde.
- **Abhaken = erledigen.** Im Web bleibt eine abgehakte Aufgabe eine Sekunde durchgestrichen an ihrem Platz (erneut tippen = rückgängig), dann verschwindet sie aus der Liste. `completedAt` wird sofort gesetzt, damit andere Geräte es gleich sehen. Erledigte Aufgaben stehen unter `/tasks/done` (neueste zuerst), dort wieder öffnen (an ihren alten Platz) oder löschen (mit Rückgängig).
- **Icon aus dem Titel, wie beim Einkauf.** Gemeinsame Mechanik im Core (`IconPainter`, `IconSvg`, gleicher Stil `notes-icon-2`, gleicher Prompt-Stil): Tageslimit, Pause nach Fehlschlag, Aufgeben nach vier Versuchen, Ausfall kostet nichts, Neuzeichnen alter Stile höchstens auf der halben Tagesmenge. Gezeichnet werden nur offene Aufgaben. Ein neuer Titel löscht das Icon (auch wenn eine App die ganze Aufgabe mit dem alten Icon schickt; außer sie bringt selbst ein anderes), dann wird neu gezeichnet. Ein Schreiben auf alter Kopie kann ein Icon weder löschen noch zurückbringen, außer es benennt um.
- **Eigenes Tageslimit** `Notes:Ai:TaskIconsPerDay` (Standard 50) neben `Notes:Ai:IconsPerDay` des Einkaufs: eine lange Aufgabenliste nimmt den Produkten keine Icons weg.
- **Ansicht pro Browser und Kontext** (Gruppierung nach Priorität, Sortierung eigene Reihenfolge/neueste/älteste/A–Z) im `localStorage`, nicht synchronisiert. Bei eigener Reihenfolge wird gezogen; mit Gruppen setzt das Ziehen in eine andere Gruppe die Priorität.
- **Keine Schnellnotiz und kein „Neu“ der Shell auf `/tasks`:** Aufgaben haben (noch) kein Capture-Ziel; die Seite hat ihr eigenes Eingabefeld („N“ fokussiert es).

## Aufgaben (Schritt 3: Desktop)

- **Eigene Desktop-App „Aufgaben“** (`tasksDesktopApp`, Befehl `notes-tasks`) neben Stickies, nicht als Modul im Stickies-Fenster: wie auf Android eigene Daten (`$XDG_DATA_HOME/notes-tasks/tasks.db`), eigene Kontexte (`tasks.context`), eigene Verbindung und eigener Eintrag im Secret Service (`application=dev.welles.notes.tasks`, Bezeichnung „Aufgaben (…)“), eigener Socket (`notes-tasks.sock`), WM_CLASS `notes-tasks`, Plattform `desktop-tasks` im `Notes-Client`-Header. Synchronisiert nur `tasks.*` (`syncModule(pullOwnTypesOnly = true)`), periodisch und live wie Stickies.
- **Gemeinsame Desktop-Plattform `core/desktop`** (nur JVM): XDG-Verzeichnisse, `secret-tool`, Einzelinstanz, WM_CLASS, Hauptfenster, „App“ und „Beenden“ in den Einstellungen. Jede App beschreibt sich mit einer `DesktopAppSpec`. Die Werte von Stickies (`notes`, `notes.sock`, `dev.welles.notes`, `notes.db`, `desktop`) sind unverändert und per Test festgehalten, damit bestehende Installationen Daten und Anmeldung behalten.
- **Datenbank in `feature/tasks`:** `TasksDatabase` (Kern-Tabellen, Kontexte, Aufgaben) liegt jetzt im gemeinsamen Modul und wird von Android und Desktop genutzt; jede App legt ihre eigene Datei an. Das Schema wandert nach `feature/tasks/schemas` (gleicher Identity-Hash, bestehende Android-Datenbanken bleiben gültig).
- **Schließen:** Gibt es ein Tray-Icon (siehe Schritt 9), versteckt das Schließen das Fenster und Aufgaben läuft weiter; sonst beendet es die App, weil sie ohne Fenster nicht mehr erreichbar wäre. Ein zweiter Start holt das Fenster nach vorn, `--quit` beendet, `--background` startet ohne Fenster.
- **Ein Gradle-Lauf für beide Apps** (`nix/desktop-dist.nix`; `nix/desktop-app.nix` verpackt nur Launcher, Icon und Desktop-Eintrag), damit Nix nicht zwei speicherhungrige Builds parallel startet, und ein gemeinsamer Abhängigkeits-Lock (`nix/desktop-deps.json`), aufgezeichnet mit dem Bau beider Apps. Icon: ein Haken (`clients/tasksDesktopApp/notes-tasks.svg`, wie das Android-Icon).

## Bilder in Stickies und Aufgaben (Schritt 1: Server und Web)

- **Bilder stehen im Markdown-Text:** `![Alt](image:<sha256>.webp)` für hochgeladene, `![Alt](https://…)` für Bilder aus dem Netz. Beide Parser kennen dafür ein Inline-Element `Image`; ein Bild steht immer als eigener Block in voller Breite. Andere Adressen (auch `http:`) bleiben Text. Klartext (Widgets, Fenstertitel): der Alt-Text, sonst `[Bild]`. Gilt für Stickies und Aufgaben-Beschreibungen gleich.
- **Inhaltsadressiert:** der Name eines hochgeladenen Bilds ist der SHA-256 seiner Bytes. Ein Bild ändert sich nie, doppelte Uploads sind harmlos, Konflikte zwischen Geräten gibt es nicht; Bilder brauchen deshalb keinen Platz im Sync.
- **Eigene Endpunkte statt Sync-Typ:** `PUT /api/images/<sha256>.<ext>` (Hash und Dateityp müssen zum Namen passen, nur WebP/JPEG/PNG/GIF, höchstens 10 MB; kein SVG, weil es Skript enthalten kann) und `GET` mit `Cache-Control: private, immutable`. Capability `images` in `/api/meta`. Clients laden ein Bild vor dem Push des Textes hoch, der es benutzt.
- **Ablage als Dateien** neben der Datenbank (`/data/images/<ab>/<sha256>.<ext>`), erst in `tmp/` geschrieben und nach der Prüfung verschoben. `--backup` kopiert sie mit.
- **Aufräumen täglich:** gelöscht wird ein Bild, auf das seit 7 Tagen nichts mehr verweist. Jeder Lauf markiert benutzte Bilder als frisch, damit die Frist ab der letzten Verwendung zählt: ein heute aus einem Sticky geschnittenes Bild darf morgen in ein anderes. Ein erneuter Upload zählt auch; die Frist deckt die Zeit zwischen Upload und Push. Verweise sucht der Server im rohen Text (`image:<sha256>.<ext>`), nicht über den Parser, in Inhalt, alter Überschrift und unbekannten Feldern, auch bei gelöschten Stickies und Aufgaben, solange der Tombstone lebt: eine Bearbeitung von einem anderen Gerät kann sie zurückholen. Lieber ein Bild zu lange behalten als eines verlieren. Prüfen und Löschen laufen unter derselben Sperre wie das Ablegen eines Uploads.
- **Verkleinert wird auf dem Gerät:** jedes Bild wird neu gezeichnet, längste Kante höchstens 2000 px, WebP mit Qualität 80 (JPEG, wo der Browser kein WebP schreiben kann, z. B. Safari), Drehung aus EXIF angewendet, Metadaten (auch GPS) weg. Nur GIFs bleiben, wie sie sind (Animation). Der Server prüft nur und rechnet nichts um.
- **Web:** Einfügen aus der Zwischenablage (nur ein Bild allein: Tabellenzellen und Dokumente bringen neben ihrem Text ein gerendertes Bild mit), Ablegen per Drag & Drop und ein Bild-Knopf im Sticky-Editor und in der Aufgabenbeschreibung. Das Bild wird hochgeladen und als eigene Zeile am Cursor eingefügt; danach speichert der Editor wie beim Tippen. Bilder aus dem Netz werden ohne Referrer geladen.

## Bilder in Stickies und Aufgaben (Schritt 2: Android und Desktop)

- **Offline zuerst:** ein eingefügtes Bild wird sofort verkleinert, unter seinem Namen in der Bild-Ablage des Geräts gespeichert (Android `files/images`, Desktop `$XDG_DATA_HOME/<app>/images`) und als eigene Zeile am Cursor eingefügt. Eine leere Marker-Datei in `images/pending/` merkt sich den Upload; keine Tabelle, weil Bilder nie in den Sync kommen.
- **Upload im Sync vor dem Push**, nur wenn der Server `images` anbietet. Lehnt er ein Bild ab (4xx: zu groß, kaputt), wird es nicht wieder versucht; bei einem Serverfehler bleibt es für den nächsten Sync liegen und der Text geht trotzdem hinaus. Andere Geräte zeigen dann einen Platzhalter, bis das Bild ankommt.
- **Laden bei Bedarf:** hochgeladene Bilder kommen aus der Ablage, sonst vom Server (dann bleiben sie liegen). Bilder aus dem Netz holt ein eigener HTTP-Client ohne die Zugangsdaten des Servers, nur über https (auch nach Weiterleitungen), nur Bilder bis 10 MB; ihr Cache wird geleert, sobald er 64 MB überschreitet. Dekodierte Bilder hält ein kleiner Speicher-Cache je Breite.
- **Anzeige:** der Text wird an seinen Bildern geteilt; jedes Bild steht in voller Breite (begrenzte Höhe), ein Listenpunkt oder eine Checkbox nur vor einem Bild fällt weg. Karten, Aufgaben-Vorschau und schwebende Desktop-Stickies benutzen das. Desktop-Stickies mit Bildern zeigen ohne Fokus das gerenderte Markdown, ein Klick öffnet den Quelltext; ohne Bilder bleiben sie, wie sie waren.
- **Einfügen:** Bild-Knopf in den Editoren (Android: Galerie oder Kamera, über den Photo Picker und die Kamera-App, ohne Berechtigungen; Desktop: Dateiauswahl), Einfügen aus der Zwischenablage auf dem Desktop (Bild oder Bilddateien per Strg+V, sonst Text). Auf Android nicht: Bilder von Tastatur und Zwischenablage nimmt nur das zustandsbasierte Textfeld an, die Editoren brauchen für die Markdown-Hervorhebung das wertbasierte. Darunter kleine Vorschaubilder; ein Klick setzt den Cursor hinter das Bild.
- **Widgets:** das erste Bild eines Stickies, klein vorgerechnet (Einzel-Widget 360 px, Listen 112 px für höchstens 8 Stickies): alles, was ein Widget zeigt, geht in einem Binder-Aufruf von etwa 1 MB an den Launcher. Fehlt ein Bild noch, zeigt das Widget erst den Text und lädt es nach.

## Aufgaben: Datum und „Heute“

- **Ein Tag, keine Uhrzeit:** `dueDate` als `yyyy-MM-dd` (oder fehlend). Nur geschrieben, wenn gesetzt, damit die veröffentlichten Fixtures unverändert gültig bleiben; ein kaputter Wert wird vom Server abgelehnt und von den Apps als „kein Datum“ gelesen (der rohe Wert bleibt im JSON).
- **Ein vergangener Tag ist heute:** alle Oberflächen zeigen ihn als heute. Der Server verschiebt offene Aufgaben von Tagen vor gestern kurz nach Mitternacht (und stündlich, für Tage, die offline gesetzt wurden) auf gestern, mit dem `modifiedAt` der Aufgabe selbst, damit eine spätere echte Bearbeitung gewinnt. Gestern, nicht heute: ein Gerät, dessen Zeitzone hinter der des Servers liegt, ist vielleicht noch am Vortag und würde den Tag des Servers als „Morgen“ zeigen. „Heute“ ist der Tag in `Notes:TimeZone` (Standard Europe/Berlin), in den Apps der des Geräts.
- **Filter „Heute“ pro Kontext,** neben Sortierung und Gruppierung in der Ansicht gespeichert (Web: `localStorage`, Apps: lokal, Widget: in seiner Konfiguration). Neue Aufgaben bekommen bei aktivem Filter das heutige Datum, damit sie nicht gleich verschwinden.
- **Setzen im Aufgabendialog:** Heute, Morgen, Ohne und ein Kalender (ohne vergangene Tage). In der Liste rechts „Heute“, „Morgen“, ein Wochentag innerhalb einer Woche, sonst das Datum; heute hervorgehoben.

## Aufgaben: Schnelleingabe

- **Eine Zeile, sofort verstanden:** „P1 Heute Email an Chef schreiben“ wird zur Aufgabe „Email an Chef schreiben“, heute, P1. Erkannt werden offline P1–P3 und der erste Tag: heute, morgen, übermorgen, ein Wochentag (der nächste, nie heute), „nächste Woche“ (deren Montag), „in 3 Tagen“/„in einer Woche“, „am 24.12.“ (der nächste 24.12.) und „15.03.2027“. Das Erkannte wird im Eingabefeld hinterlegt (Tag in der Akzentfarbe, Priorität in ihrer Farbe). Bleibt nichts als Titel übrig, wird nichts herausgenommen, und ohne Erkanntes bleibt die Eingabe, wie sie getippt wurde. Nur ASCII-Ziffern und Leerzeichen (auch geschützte), damit Server, Desktop und Android dasselbe erkennen. Auch Teilen an die Aufgaben-App und „Neu“ ohne Editor lesen die erste Zeile so. Zwei Parser (`TaskInput` in C# und Kotlin) mit gemeinsamen Fällen in `api/task-input-cases.json`; das Web fragt den Server beim Tippen.
- **Danach liest die KI die Eingabe noch einmal** (`TaskInputReader`, Haiku): Tippfehler im Titel, was die Regeln nicht kennen („Ende des Monats“, „dringend“), was sie falsch verstanden haben („Guten Morgen sagen“). Die Eingabe bleibt als `input` an der Aufgabe und steht im Dialog als „Originaleingabe“. Solange `inputPending` gilt, darf die KI Titel, Priorität und Tag ändern; wer eines davon vorher selbst ändert, beendet das. Ohne KI-Schlüssel wird nur das Flag gelöscht, ebenso nach drei Fragen ohne Antwort. Nennt die Eingabe keinen Tag, bleibt der, den die Aufgabe hat (unter „Heute“ eingegeben). Der Eingabetag, den die KI bekommt, ist der Tag von `createdAt` in `Notes:TimeZone`; ein Gerät in einer anderen Zeitzone kann um Mitternacht einen Tag daneben liegen. Geschrieben wird mit dem `modifiedAt` der Aufgabe; eine App, die ihre Kopie von vor der KI zurückschreibt (noch `inputPending`, gleiche Eingabe), überschreibt deren Ergebnis nicht. Das Icon wird erst nach der KI gezeichnet. Apps früherer Versionen kennen das Flag nicht und schicken es unverändert mit: ändert ein Schreiben auf der aktuellen Version Titel, Priorität oder Tag, endet das Warten trotzdem.
- **Was noch auf die KI wartet, atmet:** die Checkbox einer Aufgabe mit `inputPending` und die eines Einkaufseintrags ohne Abteilung pulsiert langsam (Web und Apps, nicht in Widgets). Die Apps wissen über die Capability `ai`, ob der Server überhaupt eine KI hat; bevor er erreicht wurde, nehmen sie es an.
- **Der Editor schreibt nur, was in ihm geändert wurde:** Titel, Priorität und Tag, die er unverändert lässt, bleiben, wie sie inzwischen sind; ein offener Editor übernimmt solche Änderungen.
