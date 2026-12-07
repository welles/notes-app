using System.Text.Json.Nodes;
using Notes.Core;
using Notes.Core.Capture;
using Notes.Core.Contexts;
using Notes.Core.Sync;
using Notes.Core.Web;
using Notes.Modules.Stickies;
using static Notes.Server.Tests.TestApp;

namespace Notes.Server.Tests;

/// <summary>A module with its own context type (<see cref="OwnContext"/>) next to modules in <c>core.context</c>.</summary>
public sealed class OwnContextTypeTests
{
    private static readonly DateTime T0 = new(2026, 11, 20, 10, 0, 0, DateTimeKind.Utc);

    private static PushEnvelope NewOwned(Guid id, Guid contextId, string text) =>
        new(Owned.TypeName, id, null, T0, false, new() { ["contextId"] = contextId.ToString(), ["text"] = text });

    private static PushEnvelope NewOwnContext(Guid id, string name) =>
        new(OwnContext.TypeName, id, null, T0, false, new() { ["name"] = name, ["position"] = 1 });

    [Fact]
    public async Task Each_context_type_has_its_own_published_default()
    {
        await using var app = await CreateWithOwnContextsAsync();
        var own = app.AllContexts.For(OwnContext.TypeName);

        Assert.Equal([Context.TypeName, OwnContext.TypeName], app.AllContexts.Types);
        Assert.Equal([Context.DefaultId], (await app.Contexts.ListAsync()).Select(c => c.Id));
        var privat = Assert.Single(await own.ListAsync());
        Assert.Equal((OwnContext.DefaultId, "Privat"), (privat.Id, privat.Name));
        Assert.True(privat.Version > 1);
        Assert.Contains(await app.PullAllAsync(), e => e.EntityType == OwnContext.TypeName && e.Id == OwnContext.DefaultId && !e.Deleted);

        await app.AllContexts.PrepareAsync(assignColors: false); // idempotent
        Assert.Equal(privat.Version, (await own.GetAsync(OwnContext.DefaultId))!.Version);
    }

    [Fact]
    public async Task Handlers_know_their_context_type()
    {
        await using var app = await CreateWithOwnContextsAsync();

        Assert.Equal(OwnContext.TypeName, app.Handlers.Get(Owned.TypeName).ContextType);
        Assert.Equal(Context.TypeName, app.Handlers.Get(Sticky.TypeName).ContextType);
        Assert.Null(app.Handlers.Get(OwnContext.TypeName).ContextType);
        Assert.Throws<InvalidOperationException>(() => new SyncHandlerRegistry([new OwnedHandler()]));
    }

    [Fact]
    public async Task Pushes_are_validated_against_the_handlers_context_type()
    {
        await using var app = await CreateWithOwnContextsAsync();

        var intoCore = await app.PushOneAsync(NewOwned(Guid.CreateVersion7(), Context.DefaultId, "x"));
        var stickyIntoOwn = await app.PushOneAsync(NewSticky(Guid.CreateVersion7(), T0, "x", contextId: OwnContext.DefaultId));
        var ok = await app.PushOneAsync(NewOwned(Guid.CreateVersion7(), OwnContext.DefaultId, "x"));

        Assert.Equal((PushStatus.Rejected, RejectReasons.UnknownContext), (intoCore.Status, intoCore.Reason));
        Assert.Equal((PushStatus.Rejected, RejectReasons.UnknownContext), (stickyIntoOwn.Status, stickyIntoOwn.Reason));
        Assert.Equal(PushStatus.Accepted, ok.Status);
    }

    [Fact]
    public async Task Offline_created_own_context_and_content_arrive_in_one_push()
    {
        await using var app = await CreateWithOwnContextsAsync();
        var ctx = Guid.CreateVersion7();
        var owned = Guid.CreateVersion7();

        var r = await app.PushAsync(NewOwned(owned, ctx, "x"), NewOwnContext(ctx, "Arbeit"));

        Assert.All(r.Results, e => Assert.Equal(PushStatus.Accepted, e.Status));
        Assert.Equal([new EntityRef(Owned.TypeName, owned)], await app.Actions.ListInContextAsync(OwnContext.TypeName, ctx));
    }

    [Fact]
    public async Task Pushing_into_a_deleted_own_context_restores_it()
    {
        await using var app = await CreateWithOwnContextsAsync();
        var own = app.AllContexts.For(OwnContext.TypeName);
        var work = await own.CreateAsync("Arbeit");
        Assert.True(await own.TryDeleteAsync(work));

        var r = await app.PushOneAsync(NewOwned(Guid.CreateVersion7(), work, "x"));

        Assert.Equal(PushStatus.Accepted, r.Status);
        Assert.Equal("Arbeit", (await own.GetAsync(work))!.Name);
    }

    [Fact]
    public async Task Deletion_only_counts_entities_of_the_same_context_type()
    {
        await using var app = await CreateWithOwnContextsAsync();
        var own = app.AllContexts.For(OwnContext.TypeName);
        var work = await own.CreateAsync("Arbeit");
        await app.PushOneAsync(NewOwned(Guid.CreateVersion7(), work, "x"));
        await app.Actions.CaptureAsync(new CaptureContent(null, "sticky"), Context.DefaultId);

        Assert.False(await own.TryDeleteAsync(work));
        var v = (await own.GetAsync(OwnContext.DefaultId))!.Version;
        var r = await app.PushOneAsync(Delete(OwnContext.TypeName, OwnContext.DefaultId, v, T0.AddDays(1)));
        Assert.Equal((PushStatus.Conflict, ConflictReasons.DefaultContext), (r.Status, r.Reason));

        await own.MoveAllAsync(work, OwnContext.DefaultId);
        Assert.True(await own.IsEmptyAsync(work));
        Assert.True(await own.TryDeleteAsync(work));
        Assert.Single(await own.ListContentAsync(OwnContext.DefaultId));
        Assert.Single(await app.Actions.ListInContextAsync(Context.DefaultId)); // only the sticky
    }

    [Fact]
    public async Task Own_contexts_can_be_managed_like_core_contexts()
    {
        await using var app = await CreateWithOwnContextsAsync();
        var own = app.AllContexts.For(OwnContext.TypeName);

        var work = await own.CreateAsync("Arbeit");
        await own.UpdateAsync(work, name: "Büro", color: "pink", position: -1);
        await own.AssignMissingColorsAsync();

        var list = await own.ListAsync();
        Assert.Equal([work, OwnContext.DefaultId], list.Select(c => c.Id));
        Assert.Equal(("Büro", "pink"), (list[0].Name, list[0].Color));
        Assert.NotNull(list[1].Color);
        Assert.All(list, c => Assert.IsType<OwnContext>(c));
        Assert.Single(await app.Contexts.ListAsync());
    }

    [Fact]
    public async Task Moving_only_works_within_the_context_type()
    {
        await using var app = await CreateWithOwnContextsAsync();
        var own = app.AllContexts.For(OwnContext.TypeName);
        var ownWork = await own.CreateAsync("Arbeit");
        var coreWork = await app.Contexts.CreateAsync("Arbeit");
        var owned = new EntityRef(Owned.TypeName, Guid.CreateVersion7());
        await app.PushOneAsync(NewOwned(owned.Id, OwnContext.DefaultId, "x"));
        var sticky = await app.Actions.CaptureAsync(new CaptureContent(null, "y"), Context.DefaultId);

        await Assert.ThrowsAsync<SyncRejectedException>(() => app.Actions.MoveToContextAsync(owned, coreWork));
        await Assert.ThrowsAsync<InvalidOperationException>(() => app.Actions.MoveToContextAsync([owned, sticky], ownWork));
        await app.Actions.MoveToContextAsync(owned, ownWork);

        Assert.Equal([owned], await own.ListContentAsync(ownWork));
        Assert.Equal([sticky], await app.Actions.ListInContextAsync(Context.DefaultId));
    }

    [Fact]
    public async Task Conversion_to_another_context_type_lands_in_its_default()
    {
        await using var app = await CreateWithOwnContextsAsync();
        var coreWork = await app.Contexts.CreateAsync("Arbeit");
        var ownWork = await app.AllContexts.For(OwnContext.TypeName).CreateAsync("Arbeit");
        var sticky = await app.Actions.CaptureAsync(new CaptureContent(null, "x"), coreWork);
        var owned = await app.Actions.CaptureAsync(new CaptureContent(null, "y"), ownWork, "owned");

        var toOwned = await app.Actions.ConvertAsync(sticky, "owned", deleteSource: false);
        var toDummy = await app.Actions.ConvertAsync(sticky, "dummy", deleteSource: false);
        var toSticky = await app.Actions.ConvertAsync(owned, "stickies", deleteSource: false);

        Assert.Contains(toOwned, await app.Actions.ListInContextAsync(OwnContext.TypeName, OwnContext.DefaultId));
        Assert.Contains(toDummy, await app.Actions.ListInContextAsync(coreWork));
        Assert.Contains(toSticky, await app.Actions.ListInContextAsync(Context.DefaultId));
    }

    [Fact]
    public async Task Default_capture_target_follows_the_context_type()
    {
        await using var app = await CreateWithOwnContextsAsync();

        Assert.Equal("stickies", app.Actions.DefaultTargetFor(Context.TypeName)?.Key);
        Assert.Equal("owned", app.Actions.DefaultTargetFor(OwnContext.TypeName)?.Key);
    }

    [Fact]
    public async Task Active_context_is_kept_per_type()
    {
        await using var app = await CreateWithOwnContextsAsync();
        var active = new ActiveContext(app.Handlers);
        var changes = 0;
        active.Changed += () => { changes++; return Task.CompletedTask; };
        var ownWork = (await app.AllContexts.For(OwnContext.TypeName).GetAsync(await app.AllContexts.For(OwnContext.TypeName).CreateAsync("Arbeit")))!;

        Assert.Equal((Context.DefaultId, OwnContext.DefaultId), (active.Id, active.IdOf(OwnContext.TypeName)));
        await active.SetAsync(ownWork);

        Assert.Equal((Context.DefaultId, ownWork.Id), (active.Id, active.IdOf(OwnContext.TypeName)));
        Assert.Null(active.Current);
        Assert.Equal(1, changes);
        Assert.Equal("notes-context", ActiveContext.CookieName(Context.TypeName));
        Assert.NotEqual("notes-context", ActiveContext.CookieName(OwnContext.TypeName));
    }
}
