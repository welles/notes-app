# Neues Modul hinzufügen

Checkliste am Beispiel eines Moduls `todos` mit dem Entitätstyp `todos.todo`. Referenz ist immer das Modul Stickies (`stickies`). Ein Modul hängt nur vom Core ab, nie von einem anderen Modul.

Vorher lesen: Kompatibilitätsregeln in der Spec, Abschnitt 5.2 (nur additiv, unbekannte Felder erhalten).

## Server (`server/`)

1. **Projekt** `Notes.Modules.Todos` (Razor Class Library, `Microsoft.NET.Sdk.Razor`) mit Referenz auf `Notes.Core`; in `Notes.slnx`, als Referenz in `Notes.Server.csproj` und im `Dockerfile` (csproj-Kopie vor dem Restore) aufnehmen.
   Vorlage: `Notes.Modules.Stickies/Notes.Modules.Stickies.csproj`.
2. **Entität** `Todo : ContextScopedEntity` mit `[SyncEntityType("todos.todo")]`; Aufzählungswerte als `string` speichern. Ohne Kontexte von `SyncEntity` ableiten.
   Vorlage: `Sticky.cs`.
3. **Tabelle** mit Präfix (`todos_todo`) per `IEntityTypeConfiguration<Todo>`.
   Vorlage: `StickyConfiguration`.
4. **Sync-Handler** `TodoSyncHandler : SyncHandler<Todo>`: `Fields`, `Write`, `Parse` (erst alles validieren, dann zuweisen), optional `NeedsConflictCopy`/`PrepareConflictCopy`, `Export` (→ `CaptureContent`), `DataSchema`. Mit eigenem Kontexttyp zusätzlich `protected override string ScopedContextType => TodoContext.TypeName;` (siehe unten).
   Vorlage: `StickySyncHandler.cs`.
5. **Capture-Ziel** (falls aus Text etwas entstehen kann): `ICaptureTarget`. Ab dem zweiten Ziel erscheint „Umwandeln in …“ in Web und Clients automatisch. Für „Neu“ in der Web-Shell zusätzlich einen `ICaptureEditor` registrieren, der den Editor des Moduls öffnet (Vorlage: `StickyCaptureEditor`). Hat die Seite ein eigenes Eingabefeld, `ShellCapture => false` setzen: Dann bleibt das Ziel für „Umwandeln in …“ und andere Module, die Shell zeigt aber keine Schnellnotiz.
   Vorlage: `StickyCaptureTarget.cs`.
6. **Service** für die Web-UI; alle Schreibzugriffe als Push über `SyncService.PushAsync(…, PushOrigin.Local)`.
   Vorlage: `StickyService.cs`.
7. **`IModule`** implementieren: `Key`, `DisplayName`, `Navigation` (Seite des Moduls), `ConfigureServices` (Handler, Capture-Ziel, Service), `ConfigureModel`, Unterseiten über `Subpages`. `ContextType` ist der Kontexttyp, in dem das Modul arbeitet: Standard `core.context` (geteilt, wie Stickies), ein eigener (z. B. `todos.context`) oder `null` ohne Kontexte (wie Einkauf; dann weder Kontextwechsel noch Schnellnotiz).
   Vorlage: `StickiesModule.cs`.
8. **Komposition**: in `Notes.Server/NotesComposition.Modules()` eintragen.
9. **Web-UI**: Seite mit `@page "/todos"` im Modulprojekt; `ActiveContext` für den Kontext (`Active.IdOf(TodoContext.TypeName)` bei eigenem Kontexttyp, sonst `Active.Id`), `EventBus` für Live-Updates, `MoveToContextDialog.PickAsync(…, contextType: …)` für „In Kontext verschieben …“. Kontextwechsel, Kontextverwaltung, Schnellnotiz und „Neu“ der Shell folgen automatisch dem `ContextType` des Moduls (Schnellnotiz/„Neu“ nutzen das erste Capture-Ziel dieses Kontexttyps mit `ShellCapture`).
   Vorlage: `StickiesPage.razor`.
10. **OpenAPI**: Data-Record (`TodoData`) anlegen und in `Notes.Server/Api/OpenApiSetup.DataSchemas` eintragen; Server bauen, `api/openapi.json` committen (nur additive Änderungen).
11. **Migration**: `dotnet ef migrations add AddTodos -p Notes.Server -o Data/Migrations`.
12. **Fixtures**: `api/fixtures/todos.todo/v1-basic.json` (+ Tombstone). Veröffentlichte Fixtures nie ändern.
13. **Tests**: Handler-Konflikte, Kontext-Filter (laufen über `ListInContextAsync` automatisch mit), Fixture-Roundtrip läuft automatisch.

### Eigener Kontexttyp (optional)

Ein Modul kann statt der geteilten Kontexte (`core.context`) eigene haben, z. B. `todos.context`. Die Kontext-Mechanik (Push-Prüfung `unknown_context`, Löschsperre `context_not_empty`/`default_context`, „Alles verschieben …“, Verwaltungsseite `/contexts/todos.context`, aktiver Kontext pro Browser) gilt dann je Typ getrennt; der JSON-Feldname bleibt `contextId`.

```csharp
[SyncEntityType(TypeName)]
public sealed class TodoContext : ContextEntity
{
    public const string TypeName = "todos.context";
    public static readonly Guid DefaultId = Guid.Parse("…"); // fest, auch den Clients bekannt
}

public sealed class TodoContextSyncHandler() : ContextSyncHandler<TodoContext>(TodoContext.DefaultId)
{
    public override Type DataSchema => typeof(TodoContextData); // Felder wie ContextData
}
```

- Handler als `ISyncHandler` registrieren, Tabelle samt Standardkontext „Privat“ per `modelBuilder.ApplyConfiguration(new ContextEntityConfiguration<TodoContext>("todos_context", TodoContext.DefaultId))`. Der Seed hat Version 0; beim Start gibt `ContextServices.PrepareAsync` ihm eine echte Version, damit Clients ihn pullen.
- Entitäten bleiben `ContextScopedEntity`; ihr Handler überschreibt `ScopedContextType`, das Modul `ContextType => TodoContext.TypeName`.
- Verwaltung über `ContextServices.For(TodoContext.TypeName)` (Liste, Anlegen, Umbenennen, Farbe, Reihenfolge, Löschen, „Alles verschieben“).
- „Umwandeln in …“ in ein Modul mit anderem Kontexttyp landet im Standardkontext des Zieltyps.
- OpenAPI: `TodoContextData` in `OpenApiSetup.DataSchemas` eintragen; Fixture unter `api/fixtures/todos.context/`.

## Clients (`clients/`)

1. **Gradle-Modul** `feature/todos` (Plugin `notes.kmp.compose`), in `settings.gradle.kts` aufnehmen.
   Vorlage: `feature/stickies/build.gradle.kts`.
2. **Room**: `TodoEntity` (Tabelle `todos_todo`, Spalten als Projektion plus `rawData`), `TodoDao` (u. a. `idsInContext`, `deleteAllExcept`).
   Vorlage: `feature/stickies/.../data/Sticky.kt`.
3. **`LocalEntityHandler`** `TodoHandler`: `put` liest Felder tolerant aus dem Roh-JSON und speichert es vollständig; `export` für „Umwandeln in …“.
4. **Repository**: alle Schreibzugriffe über `LocalStore.create/change/delete` bzw. `batch { }` (JSON-Patches, Outbox).
   Papierkorb: im Handler `deletedSince` (DAO-Abfrage `deletedAt >= :since`, mit `asDeletedRecords`) und im Koin-Modul `single(named("trash:todos.todo")) { TrashSource("todos.todo", "Todo", { it.str("title") ?: "" }) }` – dieselben Regeln wie `AddTrash` auf dem Server.
   Vorlage: `StickyRepository.kt`.
5. **Capture-Ziel** `CaptureTarget` (optional).
6. **UI**: `ClientFeature` (Key, Titel, Icon, Start-Route, `routes`) und Screens; ViewModels lesen den aktiven Kontext aus `ContextRepository.active`.
   Vorlage: `StickiesFeature.kt`, `ui/StickiesScreen.kt`. Ab zwei Features zeigt die Shell eine Navigationsleiste.
7. **Koin-Modul** `todosModule`: Handler (`bind LocalEntityHandler`), Repository, Capture-Ziel (`bind CaptureTarget`), `ClientFeature`, ViewModels.
   Vorlage: `stickiesModule`.
8. **Datenbank** (`app/.../NotesDatabase.kt`): `TodoEntity` in `entities`, DAO-Accessor, **`VERSION` erhöhen** und eine `Migration` (bzw. `AutoMigration`) ergänzen; das exportierte Schema unter `app/schemas/` committen. Ein älterer Client erkennt die neuere DB und meldet sie.
9. **Komposition**: DAO in `databaseModule`, `todosModule` in `notesModules(...)`; Modul-Abhängigkeit in `app/build.gradle.kts`.
10. **Sync**: nichts weiter zu tun. Nach dem Update kennt der Client einen Typ mehr und macht automatisch einen vollständigen Resync, damit vorher übersprungene `todos.todo`-Einträge ankommen.
11. **Eigene App** (optional, wie Einkauf): ein Android-Modul wie `shoppingApp` mit eigener Room-Datenbank (Core-Tabellen + die des Moduls), `storeModule` statt `coreModule` (ohne Kontexte), `syncModule(pullOwnTypesOnly = true)` (holt nur die eigenen Typen), eigene `ClientApplication` mit `AndroidAppSpec` (Name, Plattform, Update-Kanal) und festen Klassennamen für Sync-Worker und Install-Receiver; Eintrag in `AndroidApps.All` auf dem Server und in der Schleife „Collect APKs“ in `server.yml`.
12. **Android-Widgets** (optional) in `feature/todos/src/androidMain`, Receiver im Modul-Manifest, Updater als `SyncObserver` in einem Android-Koin-Modul (Vorlage: `stickiesAndroidModule`), in `NotesApplication.appModules()` registrieren.
13. **Tests**: `app/src/desktopTest` – Fixtures für den neuen Typ laufen über `ContractFixtureTest` automatisch mit.
14. **Nix-Lock** aktualisieren, falls neue Bibliotheken dazukommen: `nix build .#notes-desktop.mitmCache.updateScript -o update-deps && ./update-deps` (zeichnet beide Desktop-Apps auf, `nix/desktop-deps.json`).

## Modulübergreifend

- Verweise zwischen Modulen nur über `EntityRef` bzw. später den Core-Typ `core.link`, nie direkt.
- KI-Icons: von `Notes.Core.Ai.IconPainter` ableiten (was gezeichnet wird, Prompt über `BuildPrompt`, Speichern), mit `services.AddIconPainter<…>()` registrieren, eigenes Tageslimit `Notes:Ai:…PerDay`; Icons mit `IconSvg.Sanitize` prüfen. Vorlage: `TaskIconPainter`.
- Papierkorb: gelöschte Entitäten eines Typs mit `services.AddTrash<Todo>(ModuleKey, "Todo", t => t.Title)` im Papierkorb des Moduls zeigen (optional Filter für Löschungen, die kein „Löschen“ sind, Detail, Icon). Gelöschte Kontexte des Modul-Kontexttyps kommen automatisch dazu.
- Mehr als den aktuellen Stand behalten (z. B. einen Verlauf): `SyncHandler.AppliedAsync` überschreiben. Läuft nach jedem angewandten Push-Eintrag in derselben Transaktion, mit dem gespeicherten Stand und einer Änderung, die einen Konflikt verloren hat; der Urheber kommt als `SyncAuthor` mit dem Push (`PushAsync(…, author:)`). Vorlage: `IdeaSyncHandler`.
- Unterseiten mit wechselndem Pfad (eine Seite pro Eintrag): `ModuleSubpage("<modul>/*", …)` hinter die festen Unterseiten. Vorlage: `IdeasModule`.
- Neue Felder an bestehenden Entitäten: optional, mit Default, im Handler tolerant lesen; neue Fixture unter `api/fixtures/` ergänzen.
