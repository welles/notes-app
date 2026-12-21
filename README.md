# Notes

Persönlicher Ort für alles, was ich mir im Laufe des Tages aufschreibe. Läuft nur für mich auf meinem Server (`https://notes.welles.app`) und meinen Geräten.

Bisher gibt es die Module **Stickies**, **Einkauf**, **Aufgaben**, **Ideen** und **Checklisten** plus Core (Kontexte, generischer Sync, Schnellerfassung, KI-Icons). Weitere Module (Wissensdatenbank, …) docken an denselben Core an.

| Teil | Technik | Status |
|---|---|---|
| Server + Web | .NET 10, ASP.NET Core, Blazor, EF Core + SQLite | Core & Stickies (Service-Schicht) |
| Android + Desktop | Kotlin Multiplatform, Compose Multiplatform, Room, Ktor, Koin | `clients/` |

## Struktur

```
server/
  Notes.Core/              Sync, Modul-Registrierung, Capture & Aktionen, Kontexte, Event-Bus
  Notes.Modules.Stickies/  Modul Stickies (Entität, Service, Sync-Handler, Capture-Ziel)
  Notes.Modules.Shopping/  Modul Einkauf (Liste, Produkte, Läden, KI-Kategorien und -Icons)
  Notes.Modules.Tasks/     Modul Aufgaben (eigene Kontexte, Prioritäten, Erledigt-Liste, KI-Icons)
  Notes.Modules.Ideas/     Modul Ideen (eigene Kontexte, Verlauf, KI)
  Notes.Modules.Checklists/ Modul Checklisten (Vorlagen, Läufe zum Abhaken, eigene Kontexte)
  Notes.Server/            Host, Komposition der Module, EF-Migrationen
  Notes.Server.Tests/      xUnit v3
clients/                   Gradle-KMP-Projekt (Android + Desktop/JVM)
  core/model/              DTOs (API-Vertrag), IDs, Zeit
  core/data/               Room-Entities/DAOs für Outbox, Sync-Status, lokale Einstellungen, Kontexte; LocalStore, Capture, Aktionen
  core/sync/               Sync-Engine, API-Client, Scheduler
  core/ui/                 Theme, Shell (Navigation, Kontextwechsel, Schnellerfassung), Einstellungen, Koin-Module (Store, Kontexte, Sync)
  core/android/            nur Android, für jede App: Selbst-Update, Zugangsdaten, QR, Hintergrund-Sync, Application-Start
  core/desktop/            nur Desktop (JVM), für jede Desktop-App: XDG-Verzeichnisse, Secret Service, Einzelinstanz, Hauptfenster
  feature/stickies/        Modul Stickies (Room, Repository, ViewModels, Screens; androidMain: Widgets)
  feature/shopping/        Modul Einkauf (Room, Repository, Liste, Shell der Einkauf-App); nur im Android-Build
  feature/tasks/           Modul Aufgaben (Room-Datenbank der Aufgaben-Apps, Repository, ViewModels, Screens)
  app/                     Komposition der Stickies-App: Room-Datenbank (alle Entities), Koin-Module, Root-Composable
  androidApp/, desktopApp/ Einstiegspunkte der Stickies-App
  shoppingApp/             Android-App Einkauf: eigene Datenbank, synchronisiert nur `shopping.*`, AppFunctions für Gemini, Widget zum Abhaken
  tasksApp/, tasksDesktopApp/  Android- und Desktop-App Aufgaben: eigene Datenbank, synchronisiert nur `tasks.*`
  feature/ideas/           Modul Ideen (Room-Datenbank der Ideen-App, Repository, Liste, Editor, Verlauf)
  ideasApp/                Android-App Ideen: eigene Datenbank, synchronisiert nur `ideas.*`; Verlauf online
  feature/checklists/      Modul Checklisten (Room-Datenbank der Checklisten-App, Repository, Liste, Vorlage, Lauf)
  checklistsApp/           Android-App Checklisten: eigene Datenbank, synchronisiert nur `checklists.*`, Widget zum Abhaken eines Laufs
docs/decisions.md          Entscheidungslog
flake.nix                  Dev-Shells und Desktop-Pakete (nix/desktop-dist.nix, nix/desktop-app.nix)
```

## Lokal entwickeln

Voraussetzung: Nix mit Flakes – oder .NET SDK 10 direkt.

```bash
nix develop
```

Tests:

```bash
cd server && dotnet test
```

Server lokal starten (Datenbank `server/Notes.Server/notes-dev.db`, Port 5080):

```bash
cd server && dotnet run --project Notes.Server
```

Health-Check: `curl http://localhost:5080/healthz`

Neue EF-Migration nach Modelländerungen:

```bash
cd server && dotnet tool restore && dotnet ef migrations add <Name> -p Notes.Server -o Data/Migrations
```

Ein Test (`MigrationTests`) schlägt fehl, wenn das Modell geändert wurde, ohne eine Migration anzulegen.

Lokal ist die Cloudflare-Prüfung über das Launch-Profil abgeschaltet (`CloudflareAccess__Enabled=false`, Warnung im Log).
Web-UI: <http://localhost:5080>, OpenAPI: <http://localhost:5080/api/openapi.json>.

## Clients (Android + Desktop)

Dev-Shell mit Android-SDK (einmalig ~1 GB):

```bash
nix develop .#android
cd clients
```

Desktop starten (Daten unter `$XDG_DATA_HOME/notes/`):

```bash
./gradlew :desktopApp:run
```

Aufgaben auf dem Desktop (Daten unter `$XDG_DATA_HOME/notes-tasks/`):

```bash
./gradlew :tasksDesktopApp:run
```

Android-Debug-APK bauen und installieren:

```bash
./gradlew :androidApp:assembleSelfhostedDebug && adb install -r androidApp/build/outputs/apk/selfhosted/debug/androidApp-selfhosted-debug.apk
```

Tests (gemeinsamer Code läuft auf JVM; Room in-memory):

```bash
./gradlew :core:model:desktopTest :core:sync:desktopTest :app:desktopTest :feature:tasks:desktopTest :desktopApp:jvmTest :tasksDesktopApp:jvmTest
```

Room-Schemas liegen committed unter `clients/app/schemas/`, `clients/shoppingApp/schemas/` und `clients/feature/tasks/schemas/` (Grundlage für Migrationstests).

### Verbindung einrichten (Android/Desktop)

In der App: Einstellungen → Synchronisation. Server-URL (vorbelegt `https://notes.welles.app`), CF-Access-Client-ID und -Secret eines Service-Tokens (am besten einer pro Gerät, siehe „Cloudflare Zero Trust einrichten“). Leer gelassene Token-Felder = keine Cloudflare-Header (lokale Entwicklung).

Bequemer per QR-Code: Web-App → Einstellungen → Geräte → Gerät antippen. Am Handy „QR-Code scannen“ (Google Code Scanner, braucht Google-Play-Dienste), am Desktop „Kopieren“ und in der App „Einfügen“. Die Geräte kommen aus der Konfiguration `Notes:Devices:<name>:ClientId` / `…:ClientSecret` (env `Notes__Devices__phone__ClientId` …, auf dem Heimserver aus dem sops-Secret `notes`, das `cloudflare/notes-devices-secret.sh` in nixos-config aus der tofu-Ausgabe schreibt). Nur die Google-Anmeldung im Browser bekommt die Zugangsdaten, nie ein Gerät mit seinem Service-Token.

Ohne Web-App am PC erzeugen:

```bash
read -rsp "Client-Secret: " SECRET; echo
qrencode -t ansiutf8 "{\"url\": \"https://notes.welles.app\", \"clientId\": \"<id>.access\", \"clientSecret\": \"$SECRET\"}"
```

Die Zugangsdaten liegen verschlüsselt: Android über Tink mit Schlüssel im Android Keystore (nicht im Backup), Desktop im Secret Service (gnome-keyring, KWallet, KeePassXC …) über `secret-tool`; ohne Secret Service als Datei `$XDG_CONFIG_HOME/notes/credentials.json` (Aufgaben: `notes-tasks/`) mit Rechten 0600 (Warnung im Log). Stickies und Aufgaben haben getrennte Einträge (`application` = `dev.welles.notes` bzw. `dev.welles.notes.tasks`, `dev.welles.notes.ideas`) und richten die Verbindung jeweils selbst ein.

**Live-Sync:** Die Apps halten (Android auch im Hintergrund, über einen Vordergrunddienst, dessen stille Benachrichtigung – falls Benachrichtigungen erlaubt sind – im eigenen, ausblendbaren Kanal „Live-Synchronisierung“ liegt; Desktop solange die App läuft) eine Server-Sent-Events-Verbindung zu `/api/sync/events`. Der Server meldet jede Änderung sofort, der Client holt sie über den normalen Pull. Gemessen lokal: ~40 ms Client↔Client, ~80–180 ms Server→App; nach einem Server-Neustart verbinden sich die Clients innerhalb weniger Sekunden neu. Über Cloudflare kommt die Netzwerk-Latenz dazu; ein Heartbeat alle 25 s hält die Verbindung durch den Tunnel offen. Ältere Server ohne Fähigkeit `sync.events` werden wie bisher nur abgefragt.

Sync läuft außerdem: Android beim Start/Vordergrund, ca. 2 s nach lokalen Änderungen, per Pull-to-Refresh und alle 15 min im Hintergrund (WorkManager, nur mit Netz); Desktop beim Start, bei Fensterfokus, nach lokalen Änderungen und alle 5 min. Fehler werden mit Backoff wiederholt.

Lokal gegen einen Dev-Server testen: Debug-Builds erlauben Klartext-HTTP zu `10.0.2.2` (Emulator) und `localhost` (`adb reverse tcp:5080 tcp:5080`).

## Desktop (NixOS)

### Installieren

Zwei Desktop-Apps: **Stickies** (`packages.x86_64-linux.default` bzw. `notes-desktop`, Befehl `notes`) und **Aufgaben** (`tasks-desktop`, Befehl `notes-tasks`). Sie teilen keine Daten: eigene Verzeichnisse (`$XDG_DATA_HOME/notes` bzw. `…/notes-tasks`), eigene Datenbank, eigener Eintrag im Secret Service, eigene Verbindung.

Flake-Input in der NixOS-/Home-Manager-Konfiguration (jeder Commit auf `main` ist ein Release, `nix flake update` holt den neuesten):

```nix
inputs.notes.url = "github:welles/notes-app";
```

NixOS:

```nix
environment.systemPackages = [
  inputs.notes.packages.x86_64-linux.default        # Stickies
  inputs.notes.packages.x86_64-linux.tasks-desktop  # Aufgaben
];
```

Home-Manager, inklusive Autostart im Hintergrund (Stickies erscheinen nach dem Login, Hauptfenster bleibt zu):

```nix
home.packages = [ inputs.notes.packages.x86_64-linux.default inputs.notes.packages.x86_64-linux.tasks-desktop ];
xdg.configFile."autostart/notes.desktop".text = ''
  [Desktop Entry]
  Type=Application
  Name=Stickies
  Exec=notes --background
'';
# Aufgaben ebenso, falls gewünscht:
xdg.configFile."autostart/notes-tasks.desktop".text = ''
  [Desktop Entry]
  Type=Application
  Name=Aufgaben
  Exec=notes-tasks --background
'';
```

Ausprobieren ohne Installation:

```bash
nix run github:welles/notes-app                 # Stickies
nix run github:welles/notes-app#tasks-desktop   # Aufgaben
```

Gebaut wird aus dem Quellcode, beide Apps in einem Gradle-Lauf (`nix/desktop-dist.nix`, verpackt von `nix/desktop-app.nix`; Gradle-Abhängigkeiten beider Apps gepinnt in `nix/desktop-deps.json`). Nach Änderungen an Abhängigkeiten:

```bash
nix build .#notes-desktop.mitmCache.updateScript -o update-deps && ./update-deps
```

Beide Apps laufen unter Wayland über XWayland (AWT/X11). Zugangsdaten landen über `secret-tool` im Secret Service. Hell oder dunkel richtet sich nach dem Desktop (Einstellung „Farbschema“ des Desktop-Portals, wie Cinnamon und KDE Plasma sie setzen) und wechselt mit ihm.

Im Hintergrund zeigen beide Apps ein Symbol im Systembereich der Leiste (StatusNotifierItem, z. B. Cinnamon und KDE Plasma; sonst XEmbed), auch wenn die Leiste erst nach der App startet. Darüber öffnet man das Hauptfenster, legt Neues an oder beendet die App.

### Befehle

```
notes                      Hauptfenster (startet Stickies, falls nötig)
notes --capture            Schnellerfassung
notes --new-desktop-sticky neues Sticky direkt auf dem Desktop
notes --capture-text TEXT  Sticky ohne Fenster
notes --background         ohne Hauptfenster starten
notes --quit               beenden
```

```
notes-tasks                Hauptfenster (startet Aufgaben, falls nötig)
notes-tasks --background   ohne Hauptfenster starten
notes-tasks --quit         beenden
```

Jede App läuft nur einmal: Ein zweiter Aufruf reicht seine Argumente über `$XDG_RUNTIME_DIR/notes.sock` bzw. `notes-tasks.sock` an die laufende Instanz weiter (ohne Argumente: Hauptfenster nach vorn). Schließen des Hauptfensters beendet Stickies nicht. Aufgaben verschwindet beim Schließen in den Systembereich, wenn es einen gibt, und beendet sich sonst. Fensterklassen (`StartupWMClass`): `notes` und `notes-tasks`.

### Tastenkürzel

`notes --new-desktop-sticky` legt ein leeres Sticky unter dem Mauszeiger auf den Desktop, bereit zum Tippen; bleibt es leer und wird vom Desktop genommen, ist es wieder weg. `notes --capture` öffnet stattdessen die Schnellerfassung.

- **Cinnamon:** Systemeinstellungen → Tastatur → Tastenkürzel → Benutzerdefinierte Tastenkürzel → *Benutzerdefiniertes Tastenkürzel hinzufügen*: Name „Neues Sticky“, Befehl `notes --new-desktop-sticky`, Kürzel z. B. `Super+N`. Per Home Manager:

  ```nix
  dconf.settings = {
    "org/cinnamon/desktop/keybindings".custom-list = [ "custom0" ];
    "org/cinnamon/desktop/keybindings/custom-keybindings/custom0" = {
      name = "Neues Sticky";
      command = "notes --new-desktop-sticky";
      binding = [ "<Super>n" ];
    };
  };
  ```
- **KDE Plasma:** Systemeinstellungen → Tastatur → Kurzbefehle → *Neu hinzufügen* → *Befehl oder Skript*: `notes --new-desktop-sticky`, Kürzel zuweisen.

### Stickies auf dem Desktop

Im Hauptfenster am Sticky ⋮ → *Auf den Desktop legen*. Beim Überfahren erscheint oben eine Leiste: Farbe, Ebene (normal → immer oben → unten), im Hauptfenster öffnen, vom Desktop nehmen. Fenster lassen sich an der oberen Kante verschieben und an der rechten unteren Ecke breiter oder schmaler ziehen; die Höhe folgt dem Inhalt, kleiner als ihr Inhalt werden sie nicht (auch nicht über den Fenstermanager). Position, Größe und Ebene werden pro Kontext gerätelokal gespeichert. Liegt ein Sticky schon auf dem Desktop, heißt der Menüpunkt *Auf dem Desktop zeigen*; *Auf diesen Bildschirm holen* (⋮ am Sticky im Hauptfenster oder im Editor) setzt sein Fenster in die Mitte des Bildschirms unter dem Mauszeiger, auf die Standardbreite und holt es nach vorn, etwa wenn es nach dem Abstecken eines Monitors außerhalb liegt. Ein Sticky auf der Ebene *Auf dem Desktop* kommt dabei dauerhaft auf die Ebene *Normal*, sonst bliebe es hinter den anderen Fenstern. Das Tray-Menü holt mit *Stickies auf diesen Bildschirm holen* alle auf einmal.

Fensterklasse der Stickies: `notes-sticky`. Für KDE Plasma liegt eine importierbare KWin-Regel bei: `docs/kwin/notes.kwinrule` (Systemeinstellungen → Fensterverwaltung → Fensterregeln → *Importieren*). Ergebnisse des Fenster-Spikes: `docs/desktop-spike.md`.

## Android-Apps und Updates

Es gibt keine App-Releases: Die Server-Action baut bei jedem Commit auf `main` die signierten APKs und legt sie ins Image, je App ein Ordner (`/app/android/stickies/stickies.apk`, `/app/android/shopping/shopping.apk`, `/app/android/tasks/tasks.apk`, `/app/android/ideas/ideas.apk`, `/app/android/checklists/checklists.apk`, jeweils mit `version.json`). Alle Apps haben dieselbe Version und denselben Schlüssel, aber eigene Paketnamen (`dev.welles.notes.stickies`, `dev.welles.notes.shopping`, `dev.welles.notes.tasks`, `dev.welles.notes.ideas`) und eigene Update-Kanäle. App und Server stammen also immer aus demselben Commit. `versionCode` ist die Zahl der Commits, die `clients/` geändert haben (eine reine Server-Änderung ist keine neue App-Version), `versionName` der letzte davon.

**Erste Installation:** In der Web-App unter *Einstellungen → App* (`/api/app/stickies/stickies.apk`, `/api/app/shopping/shopping.apk` `/api/app/tasks/tasks.apk`, `/api/app/ideas/ideas.apk` bzw. `/api/app/checklists/checklists.apk`, hinter Cloudflare Access wie die Web-App). Jede App wird einzeln verbunden (QR-Code oder Einfügen); ein Gerät kann für alle denselben Service-Token nehmen.

**Updates:** Die App fragt beim Wechsel in den Vordergrund (höchstens alle fünf Minuten) und über *Einstellungen → App-Version → Nach Updates suchen* den Server (`/api/app/stickies`, `/api/app/shopping`, `/api/app/tasks`, `/api/app/ideas` bzw. `/api/app/checklists`, mit dem Service-Token der Synchronisation). Bringt er eine neuere App mit, erscheint ein Download-Symbol in der App-Leiste; *Aktualisieren* lädt die APK und prüft Größe, SHA-256 und Paketnamen. Bleibt man dabei in den Einstellungen, startet die Installation sofort, sonst erst mit *Installieren* – das Update beendet die App, und ein gerade offenes Sticky soll nicht verloren gehen. Android prüft die Signatur und fragt beim ersten Mal nach der Berechtigung „Unbekannte Apps installieren“ für Stickies. Stickies installiert sich ohne Rückfrage, sobald es sich einmal selbst installiert hat. Ein Update erscheint erst, wenn der Server die neue Version läuft. Debug-Builds haben die Funktion nicht (anderer Schlüssel).

**Google Play:** Jede App gibt es in zwei Varianten: `selfhosted` (Standard) ist die APK oben; `play` ist das Bundle für den internen Test in Google Play (`./gradlew :<modul>:bundlePlayRelease`), dort ist jede App eine eigene App im selben Entwicklerkonto. Play aktualisiert die Apps selbst und erlaubt ihnen keine eigenen Updates, darum fehlen dieser Variante das Selbst-Update und seine Berechtigungen (`src/play/AndroidManifest.xml` der Apps, `selfUpdate` in `ClientApplication`). Die Server-Action baut beide; ein Push auf `main`, dessen `versionCode` neuer ist als der des internen Tests einer App, lädt deren Bundle dorthin hoch (Job `play`, je App ein Lauf; Secret `PLAY_SERVICE_ACCOUNT_JSON`: JSON-Schlüssel eines Google-Cloud-Dienstkontos nur für dieses Repo, das in der Play Console Release-Rechte für die vier Apps hat; ohne das Secret wird nichts hochgeladen). Der Release-Schlüssel ist der Upload-Schlüssel; Play signiert die Apps mit einem eigenen, darum ersetzen sich eine selfhosted- und eine Play-Installation nicht gegenseitig: Zum Wechseln die App deinstallieren. Die erste Version jeder App wurde von Hand in der Play Console hochgeladen.

### Signaturschlüssel

Einmal erzeugen und **sicher aufbewahren** (z. B. im Passwortmanager), nie ins Repo legen. Geht er verloren, muss die App einmal deinstalliert werden.

```bash
keytool -genkeypair -v -keystore notes-release.jks -alias notes -keyalg RSA -keysize 4096 -validity 36500
```

GitHub-Secrets setzen (ohne sie bekommt das Image keine APK):

```bash
gh secret set NOTES_KEYSTORE_BASE64 < <(base64 -w0 notes-release.jks)
```

```bash
gh secret set NOTES_KEYSTORE_PASSWORD
```

```bash
gh secret set NOTES_KEY_ALIAS --body notes
```

```bash
gh secret set NOTES_KEY_PASSWORD
```

## Konfiguration (Server)

| Variable | Default | Bedeutung |
|---|---|---|
| `ConnectionStrings__Default` | `Data Source=/data/notes.db` | SQLite-Datei |
| `CloudflareAccess__Enabled` | `true` | JWT-Prüfung von Cloudflare Access (nur lokal abschalten) |
| `CloudflareAccess__TeamDomain` | – | z. B. `meinteam.cloudflareaccess.com` |
| `CloudflareAccess__Audience` | – | AUD-Tag der Access-Application |
| `Notes__DataProtectionKeysPath` | `/data/keys` | Data-Protection-Schlüssel (überleben Neustarts) |
| `Notes__ImagePath` | `images/` neben der Datenbank (`/data/images`) | Hochgeladene Bilder aus Stickies und Aufgaben; unbenutzte werden nach 7 Tagen gelöscht |
| `Notes__MinClientVersion__android` | – | Stickies-Apps mit kleinerem `versionCode` bekommen den Hinweis „Update empfohlen“ (Einkauf: `…__android-shopping`, Aufgaben: `…__android-tasks`, Ideen: `…__android-ideas`, Checklisten: `…__android-checklists`) |
| `Notes__AndroidAppPath` | `android/` neben dem Server | Ordner mit einem Unterordner je App (`stickies/stickies.apk`, `shopping/shopping.apk`, `tasks/tasks.apk`, `ideas/ideas.apk`, `checklists/checklists.apk`, jeweils mit `version.json`; kommt im Image mit) |
| `Notes__Ai__ApiKey` (oder `ANTHROPIC_API_KEY`) | – | Anthropic-API-Schlüssel: Kategorie neuer Einkaufsartikel per Claude Haiku 5.5, Produkt- und Aufgaben-Icons per Claude Opus 5.5. Ohne Schlüssel kommen Kategorien nur aus bekannten Produkten, Icons gibt es keine. Mit Schlüssel gehen die Namen neuer Artikel und die Titel offener Aufgaben an die Anthropic-API |
| `Notes__Ai__IconsPerDay` | `50` | Höchstzahl gezeichneter Produkt-Icons pro Tag (UTC) |
| `Notes__Ai__TaskIconsPerDay` | `50` | Höchstzahl gezeichneter Aufgaben-Icons pro Tag (UTC), unabhängig von den Produkt-Icons |
| `Notes__Ai__IdeaIconsPerDay` | `50` | Höchstzahl gezeichneter Ideen-Piktogramme pro Tag (UTC) |
| `Notes__Ai__IdeaCapturePerDay` | `300` | Höchstzahl neuer Ideen pro Tag (UTC), die Claude Haiku 5.5 betitelt, aufräumt (Diktat) oder einem Kontext zuordnet |
| `Notes__Ai__IdeaAssistPerDay` | `40` | Höchstzahl der Aufträge an Claude Opus 5.5 pro Tag (UTC): Ideen ordnen, Fragen stellen, Antworten einarbeiten. Mit Schlüssel gehen Titel und Text der betroffenen Ideen an die Anthropic-API |
| `ASPNETCORE_HTTP_PORTS` | `8080` (Image) | Port im Container |

EF-Migrationen laufen beim Start automatisch. Health-Check: `GET /healthz` (ohne JWT).

## Betrieb mit Docker

Das Image liegt unter `ghcr.io/welles/notes` (Tags `sha-<commit>`, `main` und `latest`, gebaut bei jedem Commit auf `main`).
Es läuft als Non-Root-User, Daten liegen im Volume `/data`.

```bash
cp docker-compose.example.yml docker-compose.yml   # .env mit TUNNEL_TOKEN, CF_TEAM_DOMAIN, CF_AUDIENCE anlegen
docker compose up -d
```

Notes veröffentlicht **keinen Port**; erreichbar ist es nur über `cloudflared` im selben Docker-Netzwerk.

Lokaler Test ohne Cloudflare:

```bash
docker build -t notes:local .
docker run --rm -p 127.0.0.1:8080:8080 -e CloudflareAccess__Enabled=false -v notes-data:/data notes:local
```

### Backup

SQLite im laufenden Betrieb sichern (konsistent, ohne Stopp):

```bash
docker compose exec notes sh -c 'dotnet Notes.Server.dll --backup /data/backup-$(date +%F).db'
```

`--backup` nutzt `VACUUM INTO` und schreibt eine vollständige Kopie, während der Server weiterläuft; die hochgeladenen Bilder kopiert es daneben (`backup-….db` → `backup-…-images/`). Ohne Docker: `scripts/backup.sh <ziel.db>` (braucht `sqlite3`; kopiert die Bilder ebenso). Jedes Backup kopiert alle Bilder neu; alte Backups bei Bedarf aufräumen.
Wiederherstellen: Container stoppen, Datei als `/data/notes.db` und den Bilder-Ordner als `/data/images` zurückkopieren (alte `-wal`/`-shm` löschen), starten.

## Cloudflare Zero Trust einrichten

Notes hat keine eigenen Benutzerkonten. Cloudflare Access lässt nur mich (Browser, Google-Login) und meine Geräte (Service-Tokens) durch; der Server prüft zusätzlich das JWT, das Cloudflare an jeden Request hängt.

1. **Google als Identity Provider**: Zero Trust → *Settings → Authentication → Login methods → Add new → Google*. Client-ID/Secret aus einem Google-Cloud-OAuth-Client (Typ „Web“, Redirect-URI `https://<team>.cloudflareaccess.com/cdn-cgi/access/callback`).
2. **Tunnel**: *Networks → Tunnels → Create a tunnel* (cloudflared). Token kopieren (→ `TUNNEL_TOKEN`). Public Hostname: `notes.welles.app` → Service `http://notes:8080`.
3. **Access-Application**: *Access → Applications → Add an application → Self-hosted*, Domain `notes.welles.app`.
4. **Policy „Allow“**: Action *Allow*, Include → *Emails* → meine Google-Adresse; Login-Methode Google.
5. **Service-Token** (am besten einer pro Gerät): *Access → Service Auth → Service Tokens → Create*. Client-ID und Client-Secret notieren – das Secret wird nur einmal angezeigt.
6. **Policy „Service Auth“** in derselben Application: Action *Service Auth*, Include → *Service Token* → die angelegten Tokens.
7. **AUD-Tag**: in der Application unter *Overview* („Application Audience (AUD) Tag“) → `CF_AUDIENCE`.
8. **Team-Domain**: *Settings → Custom Pages* bzw. oben im Dashboard, Form `<team>.cloudflareaccess.com` → `CF_TEAM_DOMAIN`.

Widerrufen oder Rotieren eines Geräts: Service-Token im Dashboard löschen bzw. erneuern.

## Export

Alle Daten aller Module als JSON: Download-Symbol in der Web-App bzw. `GET /api/export`.

## Neues Modul

Checkliste: [`docs/adding-a-module.md`](docs/adding-a-module.md).

## CI

- `.github/workflows/server.yml`: Build + Tests bei jedem Push und PR; prüft, dass `api/openapi.json` aktuell ist; `scripts/check-api-compat.sh` vergleicht die Spec mit dem Server, der gerade auf dem Homeserver läuft (`oasdiff breaking`, Commit aus dem Image-Tag in welles/nixos-config), und stellt sicher, dass veröffentlichte Fixtures nicht verändert wurden. Baut die signierte APK und das Image; auf `main` wird es gepusht und welles/nixos-config per `update-notes.yml` auf `sha-<commit>` gesetzt (Secret `NIXOS_CONFIG_DISPATCH_TOKEN`).

- `.github/workflows/clients.yml`: Client-Tests, Android-/Desktop-Build, Nix-Pakete (`nix build .#notes-desktop .#tasks-desktop`). Auf `main` startet es danach in welles/nixos-config `update-notes-input.yml`, das den Flake-Input `notes` auf diesen Commit hebt (gleiches Secret).
- `.github/workflows/compat.yml`: echte Client-Sync-Engine gegen echten Server über Versionsgrenzen (`scripts/compat-e2e.sh`): aktuell↔aktuell, Clients des laufenden Servers gegen aktuellen Server, aktuelle Clients gegen den laufenden Server. Lokal:

```bash
nix develop .#android --command scripts/compat-e2e.sh current current
```

## Versionen

Jeder Commit auf `main` ist ein Release, benannt nach seinem Hash: Image `ghcr.io/welles/notes:sha-<commit>`, die APK darin, die Desktop-Version der Flake. Die Web-App zeigt den laufenden Commit in der App-Leiste, `/api/meta` als `serverVersion`. Ob Server und Clients zusammenpassen, entscheiden Protokoll und Fähigkeiten (`/api/meta`), nicht eine Nummer.

