using Microsoft.AspNetCore.DataProtection;
using Microsoft.AspNetCore.HttpOverrides;
using MudBlazor.Services;
using Notes.Core.Modules;
using Notes.Server.Components;
using Microsoft.EntityFrameworkCore;
using Notes.Core.Data;
using Notes.Server;
using Notes.Server.Api;
using Notes.Server.Devices;
using Notes.Server.Security;

// Container healthcheck without curl in the runtime image: `Notes.Server --healthcheck`.
if (args.Contains("--healthcheck")) return await Healthcheck.RunAsync();
// Online backup of the SQLite database: `Notes.Server --backup /data/backup.db` (VACUUM INTO).
if (args is ["--backup", var backupPath]) return await Backup.RunAsync(backupPath);

// Build-time OpenAPI generation (GetDocument.Insider) runs this file without real configuration or database.
var generatingOpenApi = System.Reflection.Assembly.GetEntryAssembly()?.GetName().Name == "GetDocument.Insider";

var builder = WebApplication.CreateBuilder(args);

builder.Services.AddNotes();
// Not while generating the OpenAPI document: it would touch the (missing) database and fail the build at random.
if (!generatingOpenApi)
{
    builder.Services.AddHostedService<TombstonePurgeService>();
    builder.Services.AddHostedService<ImageCleanupService>();
}
builder.Services.AddSingleton<Notes.Server.Api.AndroidApps>();
builder.Services.AddSingleton<Notes.Server.Devices.DeviceTokens>();
builder.Services.AddCloudflareAccess(builder.Configuration);
builder.Services.AddNotesOpenApi();
builder.Services.ConfigureHttpJsonOptions(o => o.SerializerOptions.NumberHandling = System.Text.Json.Serialization.JsonNumberHandling.Strict);
// An idea may hold 200,000 characters, and the editor sends its whole text on input (default limit: 32 KB).
builder.Services.AddRazorComponents().AddInteractiveServerComponents()
    .AddHubOptions(o => o.MaximumReceiveMessageSize = 2 * 1024 * 1024);
builder.Services.AddMudServices(o =>
{
    // Feedback at the bottom centre, neutral, short: it must never cover the actions it reports on.
    o.SnackbarConfiguration.PositionClass = MudBlazor.Defaults.Classes.Position.BottomCenter;
    o.SnackbarConfiguration.SnackbarVariant = MudBlazor.Variant.Filled;
    o.SnackbarConfiguration.HideIcon = true;
    o.SnackbarConfiguration.ShowCloseIcon = false;
    o.SnackbarConfiguration.PreventDuplicates = false;
    o.SnackbarConfiguration.NewestOnTop = true;
    o.SnackbarConfiguration.MaxDisplayedSnackbars = 2;
    o.SnackbarConfiguration.VisibleStateDuration = 2000;
    // MudBlazor 9 keeps a snackbar with an action (Rückgängig) until it is clicked; ours go after their time, and with
    // at most two shown, two waiting undos would hold back every later message. One that must stay says so itself.
    o.SnackbarConfiguration.RequireInteraction = false;
    o.SnackbarConfiguration.ShowTransitionDuration = 150;
    o.SnackbarConfiguration.HideTransitionDuration = 150;
});
// Persist keys so a container restart does not break open browser tabs (antiforgery, circuits).
builder.Services.AddDataProtection()
    .SetApplicationName("Notes")
    .PersistKeysToFileSystem(new DirectoryInfo(builder.Configuration["Notes:DataProtectionKeysPath"] ?? "/data/keys"));
builder.Services.Configure<ForwardedHeadersOptions>(o =>
{
    // Only reachable through cloudflared in the same Docker network.
    o.ForwardedHeaders = ForwardedHeaders.XForwardedFor | ForwardedHeaders.XForwardedProto | ForwardedHeaders.XForwardedHost;
    o.KnownIPNetworks.Clear();
    o.KnownProxies.Clear();
});

var app = builder.Build();

if (!generatingOpenApi)
{
    app.ValidateCloudflareAccess();
    await using var scope = app.Services.CreateAsyncScope();
    var factory = scope.ServiceProvider.GetRequiredService<IDbContextFactory<NotesDbContext>>();
    await using var db = await factory.CreateDbContextAsync();
    await db.Database.MigrateAsync();
    await scope.ServiceProvider.GetRequiredService<Notes.Core.Contexts.ContextServices>()
        .PrepareAsync(assignColors: app.Configuration.GetValue("Notes:AssignContextColors", true));
}

app.UseForwardedHeaders();
app.MapGet("/healthz", () => Results.Ok("ok")).ExcludeFromDescription();
app.UseMiddleware<CloudflareAccessMiddleware>();
app.UseMiddleware<ProtocolMiddleware>();

app.UseAntiforgery();
app.MapStaticAssets();

app.MapOpenApi("/api/openapi.json");
app.MapMetaEndpoints();
app.MapSyncEndpoints();
app.MapSyncEventsEndpoint();
app.MapExportEndpoints();
app.MapAndroidAppEndpoints();
app.MapImageEndpoints();
app.MapLinkPreviewEndpoint();
app.MapIdeaEndpoints();
app.MapDeviceEndpoints();
app.MapRazorComponents<App>()
    .AddInteractiveServerRenderMode()
    .AddAdditionalAssemblies(app.Services.GetRequiredService<ModuleSet>().Modules
        .Select(m => m.GetType().Assembly).Where(a => a != typeof(Program).Assembly).Distinct().ToArray());

app.Run();
return 0;

public partial class Program;
