using System.Text.Json.Nodes;
using Microsoft.EntityFrameworkCore;
using Microsoft.Extensions.DependencyInjection;
using Notes.Core.Capture;
using Notes.Core.Contexts;
using Notes.Core.Data;
using Notes.Core.Modules;
using Notes.Core.Sync;

namespace Notes.Server.Tests;

/// <summary>Test-only context type of a module that keeps its own contexts (like a tasks module would).</summary>
[SyncEntityType(TypeName)]
public sealed class OwnContext : ContextEntity
{
    public const string TypeName = "test.context";
    public static readonly Guid DefaultId = Guid.Parse("019a0000-0000-7000-8000-0000000000f1");
}

public sealed class OwnContextSyncHandler() : ContextSyncHandler<OwnContext>(OwnContext.DefaultId);

/// <summary>Entity scoped to <see cref="OwnContext"/> instead of <c>core.context</c>.</summary>
[SyncEntityType(TypeName)]
public sealed class Owned : ContextScopedEntity
{
    public const string TypeName = "test.owned";
    public string Text { get; set; } = "";
}

public sealed class OwnedHandler : SyncHandler<Owned>
{
    protected override string ScopedContextType => OwnContext.TypeName;
    protected override IReadOnlyCollection<string> Fields { get; } = ["text"];
    protected override void Write(Owned e, JsonObject data) => data["text"] = e.Text;

    protected override Action<Owned> Parse(JsonObject data)
    {
        var has = JsonFields.Has(data, "text", out var n);
        var text = has ? JsonFields.String(n, "text") ?? "" : "";
        return e => { if (has) e.Text = text; };
    }

    protected override CaptureContent Export(Owned e) => new(null, e.Text);
}

public sealed class OwnedCaptureTarget : ICaptureTarget
{
    public string Key => "owned";
    public string DisplayName => "Owned";
    public string EntityType => Owned.TypeName;

    public Task<JsonObject> CreateDataAsync(NotesDbContext db, CaptureContent content, Guid contextId, CancellationToken ct) =>
        Task.FromResult(new JsonObject { ["text"] = content.Text });
}

public sealed class OwnContextModule : IModule
{
    public string Key => "owned";
    public string DisplayName => "Owned";
    public ModuleNavigation Navigation { get; } = new("Owned", "/owned", "");
    public string? ContextType => OwnContext.TypeName;

    public void ConfigureServices(IServiceCollection services)
    {
        services.AddSingleton<ISyncHandler, OwnContextSyncHandler>();
        services.AddSingleton<ISyncHandler, OwnedHandler>();
        services.AddSingleton<ICaptureTarget, OwnedCaptureTarget>();
    }

    public void ConfigureModel(ModelBuilder b)
    {
        b.ApplyConfiguration(new ContextEntityConfiguration<OwnContext>("test_context", OwnContext.DefaultId));
        b.Entity<Owned>().ToTable("test_owned");
    }
}
