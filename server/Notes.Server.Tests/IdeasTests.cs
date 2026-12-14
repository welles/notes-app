using System.Text.Json.Nodes;
using Microsoft.EntityFrameworkCore;
using Microsoft.Extensions.DependencyInjection;
using Notes.Core.Ai;
using Notes.Core.Sync;
using Notes.Modules.Ideas;

namespace Notes.Server.Tests;

public sealed class IdeasTests
{
    private static readonly string Current = IconSvg.Mark(ShoppingIconSvgTests.Small);

    private static async Task<TestApp> CreateAsync(IStructuredAi? ai = null, Dictionary<string, string?>? settings = null)
    {
        var app = await TestApp.CreateProductionAsync(ai, settings);
        await app.AllContexts.PrepareAsync(assignColors: false);
        return app;
    }

    private static readonly SyncAuthor Claude = new(SyncAuthor.Claude);

    private static IdeasService Ideas(TestApp app) => app.Services.GetRequiredService<IdeasService>();

    private static async Task<Idea> GetAsync(TestApp app, Guid id) => (await Ideas(app).GetAsync(id))!;

    private static Task<PushResponse> AppPushAsync(TestApp app, Guid id, long? baseVersion, DateTime modifiedAt, JsonObject data) =>
        app.Sync.PushAsync([new PushEnvelope(Idea.TypeName, id, baseVersion, modifiedAt, false, data)], PushOrigin.Client);

    private static JsonObject NewIdea(string content, string? title = null) => new()
    {
        ["contextId"] = IdeaContext.DefaultId.ToString(),
        ["title"] = title,
        ["content"] = content,
        ["state"] = null,
        ["icon"] = null,
    };

    [Fact]
    public async Task The_default_ideas_context_is_seeded_and_ideas_live_in_it()
    {
        await using var app = await CreateAsync();
        var privat = Assert.Single(await app.AllContexts.For(IdeaContext.TypeName).ListAsync());
        Assert.Equal((IdeaContext.DefaultId, "Privat"), (privat.Id, privat.Name));
        Assert.Equal(IdeaContext.TypeName, app.Handlers.Get(Idea.TypeName).ContextType);

        var id = await Ideas(app).CaptureAsync(IdeaContext.DefaultId, "  Kräuterbeet auf dem Balkon  ");
        var idea = await GetAsync(app, id);
        Assert.Equal(("Kräuterbeet auf dem Balkon", null, "Kräuterbeet auf dem Balkon"), (idea.Content, idea.Title, idea.DisplayTitle));
        Assert.Equal(idea.ModifiedAt, idea.TouchedAt);
        var revision = Assert.Single(await Ideas(app).RevisionsAsync(id));
        Assert.Equal((SyncAuthor.Web, false, "Kräuterbeet auf dem Balkon"), (revision.Author, revision.Lost, revision.Content));
    }

    [Fact]
    public async Task Edits_of_one_author_within_ten_minutes_are_one_version()
    {
        await using var app = await CreateAsync();
        var ideas = Ideas(app);
        var id = await ideas.CaptureAsync(IdeaContext.DefaultId, "A");
        app.Time.Advance(TimeSpan.FromMinutes(4));
        await ideas.SaveAsync(id, (await GetAsync(app, id)).Version, null, "AB");
        app.Time.Advance(TimeSpan.FromMinutes(5));
        await ideas.SaveAsync(id, (await GetAsync(app, id)).Version, "Titel", "ABC");
        Assert.Equal(["ABC"], (await ideas.RevisionsAsync(id)).Select(r => r.Content));

        app.Time.Advance(TimeSpan.FromMinutes(2)); // 11 minutes after the version started
        await ideas.SaveAsync(id, (await GetAsync(app, id)).Version, "Titel", "ABCD");
        var revisions = await ideas.RevisionsAsync(id);
        Assert.Equal(["ABCD", "ABC"], revisions.Select(r => r.Content));
        Assert.Equal("Titel", revisions[1].Title);
    }

    [Fact]
    public async Task Claude_and_apps_get_versions_of_their_own()
    {
        await using var app = await CreateAsync();
        var ideas = Ideas(app);
        var id = await ideas.CaptureAsync(IdeaContext.DefaultId, "roh");
        await ideas.SaveAsync(id, (await GetAsync(app, id)).Version, null, "geordnet", author: Claude);
        await ideas.SaveAsync(id, (await GetAsync(app, id)).Version, null, "noch besser geordnet", author: Claude);
        var idea = await GetAsync(app, id);
        await AppPushAsync(app, id, idea.Version, idea.ModifiedAt.AddSeconds(1), new JsonObject { ["content"] = "vom Handy" });

        Assert.Equal([(SyncAuthor.App, "vom Handy"), (SyncAuthor.Claude, "noch besser geordnet"), (SyncAuthor.Claude, "geordnet"), (SyncAuthor.Web, "roh")],
            (await ideas.RevisionsAsync(id)).Select(r => (r.Author, r.Content)));
    }

    [Fact]
    public async Task Icon_state_and_context_do_not_touch_the_idea()
    {
        await using var app = await CreateAsync();
        var ideas = Ideas(app);
        var id = await ideas.CaptureAsync(IdeaContext.DefaultId, "Idee");
        var touched = (await GetAsync(app, id)).TouchedAt;
        app.Time.Advance(TimeSpan.FromHours(1));
        await ideas.SetStateAsync(id, IdeaStates.Implemented);
        var idea = await GetAsync(app, id);
        await AppPushAsync(app, id, idea.Version, idea.ModifiedAt.AddSeconds(1), new JsonObject { ["icon"] = Current, ["touchedAt"] = "2030-01-01T00:00:00.000Z" });

        idea = await GetAsync(app, id);
        Assert.Equal((touched, Current, IdeaStates.Implemented), (idea.TouchedAt, idea.Icon, idea.State));
        Assert.True(idea.IsArchived);
        Assert.Single(await ideas.RevisionsAsync(id));
        Assert.Empty(await ideas.ListLivingAsync(IdeaContext.DefaultId));
        Assert.Single(await ideas.ListArchivedAsync(IdeaContext.DefaultId));
    }

    [Fact]
    public async Task A_change_that_loses_a_conflict_is_kept_in_the_history()
    {
        await using var app = await CreateAsync();
        var ideas = Ideas(app);
        var id = await ideas.CaptureAsync(IdeaContext.DefaultId, "Anfang");
        var shown = await GetAsync(app, id);
        app.Time.Advance(TimeSpan.FromMinutes(1));
        await ideas.SaveAsync(id, shown.Version, null, "im Web weiter");

        // An offline edit on the old version, made before the web's: the web's text stays.
        var result = (await AppPushAsync(app, id, shown.Version, shown.ModifiedAt.AddSeconds(30), new JsonObject { ["content"] = "offline am Handy" })).Results[0];
        Assert.Equal((PushStatus.Conflict, ConflictWinner.Server, null), (result.Status, result.Winner, result.ConflictCopy));
        Assert.Equal("im Web weiter", (await GetAsync(app, id)).Content);
        var lost = Assert.Single(await ideas.RevisionsAsync(id), r => r.Lost);
        Assert.Equal((SyncAuthor.App, "offline am Handy"), (lost.Author, lost.Content));

        // A newer one wins; the text it replaced is a version already.
        var current = await GetAsync(app, id);
        await AppPushAsync(app, id, shown.Version, current.ModifiedAt.AddMinutes(1), new JsonObject { ["content"] = "später am Handy" });
        Assert.Equal("später am Handy", (await GetAsync(app, id)).Content);
        Assert.Contains(await ideas.RevisionsAsync(id), r => r.Content == "im Web weiter" && !r.Lost);
    }

    [Fact]
    public async Task A_stale_change_that_wins_never_merges_into_the_version_it_replaces()
    {
        await using var app = await CreateAsync();
        var ideas = Ideas(app);
        var t0 = app.Time.GetUtcNow().UtcDateTime;
        var id = Guid.CreateVersion7();
        await AppPushAsync(app, id, null, t0, NewIdea("Anfang"));
        var shown = await GetAsync(app, id);
        app.Time.Advance(TimeSpan.FromMinutes(20));

        // The phone edits, then the tablet (same author "app", on the old version, later): the phone's text stays a version.
        await AppPushAsync(app, id, shown.Version, t0.AddMinutes(20), new JsonObject { ["content"] = "Handy: langer Text" });
        app.Time.Advance(TimeSpan.FromMinutes(3));
        var result = (await AppPushAsync(app, id, shown.Version, t0.AddMinutes(23), new JsonObject { ["content"] = "Tablet: anderer Text" })).Results[0];

        Assert.Equal((PushStatus.Conflict, ConflictWinner.Client), (result.Status, result.Winner));
        Assert.Equal(["Tablet: anderer Text", "Handy: langer Text", "Anfang"], (await ideas.RevisionsAsync(id)).Select(r => r.Content));

        // Going on from the winner merges as usual.
        app.Time.Advance(TimeSpan.FromMinutes(1));
        await AppPushAsync(app, id, (await GetAsync(app, id)).Version, t0.AddMinutes(24), new JsonObject { ["content"] = "Tablet: anderer Text, weiter" });
        Assert.Equal(["Tablet: anderer Text, weiter", "Handy: langer Text", "Anfang"], (await ideas.RevisionsAsync(id)).Select(r => r.Content));
    }

    [Fact]
    public async Task The_history_keeps_the_order_it_was_written_in_whatever_the_device_clocks_say()
    {
        await using var app = await CreateAsync();
        var ideas = Ideas(app);
        var id = await ideas.CaptureAsync(IdeaContext.DefaultId, "im Web");
        var idea = await GetAsync(app, id);
        app.Time.Advance(TimeSpan.FromMinutes(1));

        // A phone whose clock is a day behind: accepted (made on the stored version), and the newest version.
        await AppPushAsync(app, id, idea.Version, idea.ModifiedAt.AddDays(-1), new JsonObject { ["content"] = "vom Handy" });

        Assert.Equal(["vom Handy", "im Web"], (await ideas.RevisionsAsync(id)).Select(r => r.Content));
        Assert.Equal(app.Time.GetUtcNow().UtcDateTime, (await GetAsync(app, id)).TouchedAt, TimeSpan.FromMilliseconds(1));
    }

    [Fact]
    public async Task A_save_that_is_too_long_is_rejected_and_stores_nothing()
    {
        await using var app = await CreateAsync();
        var ideas = Ideas(app);
        var id = await ideas.CaptureAsync(IdeaContext.DefaultId, "kurz");

        var result = await ideas.SaveAsync(id, (await GetAsync(app, id)).Version, null, new string('x', IdeaSyncHandler.MaxContentLength + 1));

        Assert.Equal(PushStatus.Rejected, result.Status);
        Assert.Equal("kurz", (await GetAsync(app, id)).Content);
        Assert.Single(await ideas.RevisionsAsync(id));
    }

    [Fact]
    public async Task Bringing_back_a_version_never_overwrites_a_recent_edit_of_the_same_author()
    {
        await using var app = await CreateAsync();
        var ideas = Ideas(app);
        var id = await ideas.CaptureAsync(IdeaContext.DefaultId, "erste Fassung");
        app.Time.Advance(TimeSpan.FromMinutes(20));
        await ideas.SaveAsync(id, (await GetAsync(app, id)).Version, null, "fünf Minuten Arbeit");
        app.Time.Advance(TimeSpan.FromMinutes(2));
        var first = (await ideas.RevisionsAsync(id)).Single(r => r.Content == "erste Fassung");

        await ideas.RestoreRevisionAsync(id, first.Id);
        Assert.Equal(["erste Fassung", "fünf Minuten Arbeit", "erste Fassung"], (await ideas.RevisionsAsync(id)).Select(r => r.Content));

        // Typing on after it merges into the restored version, as any edit of the same author.
        app.Time.Advance(TimeSpan.FromMinutes(1));
        await ideas.SaveAsync(id, (await GetAsync(app, id)).Version, null, "erste Fassung, ergänzt");
        Assert.Equal(["erste Fassung, ergänzt", "fünf Minuten Arbeit", "erste Fassung"], (await ideas.RevisionsAsync(id)).Select(r => r.Content));
    }

    [Fact]
    public async Task A_change_that_throws_away_most_of_the_text_starts_a_version_of_its_own()
    {
        await using var app = await CreateAsync();
        var ideas = Ideas(app);
        var id = await ideas.CaptureAsync(IdeaContext.DefaultId, "Neun Minuten Schreiben über den Podcast");
        app.Time.Advance(TimeSpan.FromMinutes(1));
        await ideas.SaveAsync(id, (await GetAsync(app, id)).Version, null, "Neun Minuten Schreiben über den Podcast und die Folgen");
        Assert.Single(await ideas.RevisionsAsync(id));

        // Everything selected and typed over, within the window: the text before stays a version.
        await ideas.SaveAsync(id, (await GetAsync(app, id)).Version, null, "x");
        Assert.Equal(["x", "Neun Minuten Schreiben über den Podcast und die Folgen"], (await ideas.RevisionsAsync(id)).Select(r => r.Content));
    }

    [Theory]
    [InlineData("kurz", "", false)]
    [InlineData("Ein Absatz über den Podcast", "Ein Absatz über den Podcast, länger", false)]
    [InlineData("Ein Absatz über den Podcast und Folgen", "Ein Absatz über Folgen", false)]
    [InlineData("Ein Absatz über den Podcast und Folgen", "Tablet: etwas ganz anderes", true)]
    [InlineData("Ein Absatz über den Podcast und Folgen", "x", true)]
    public void Discarding_is_most_of_the_text_gone(string before, string after, bool discards) =>
        Assert.Equal(discards, IdeaRevisions.Discards(before, after));

    [Fact]
    public async Task An_old_version_comes_back_as_a_new_one()
    {
        await using var app = await CreateAsync();
        var ideas = Ideas(app);
        var id = await ideas.CaptureAsync(IdeaContext.DefaultId, "erste Fassung");
        await ideas.SaveAsync(id, (await GetAsync(app, id)).Version, "Titel", "umgeschrieben", author: Claude);
        var first = (await ideas.RevisionsAsync(id)).Single(r => r.Content == "erste Fassung");

        await ideas.RestoreRevisionAsync(id, first.Id);

        var idea = await GetAsync(app, id);
        Assert.Equal((null, "erste Fassung"), (idea.Title, idea.Content));
        Assert.Equal(["erste Fassung", "umgeschrieben", "erste Fassung"], (await ideas.RevisionsAsync(id)).Select(r => r.Content));
    }

    [Fact]
    public async Task A_new_title_clears_the_icon_but_an_old_copy_cannot()
    {
        await using var app = await CreateAsync();
        var id = Guid.CreateVersion7();
        var t0 = app.Time.UtcNow;
        await AppPushAsync(app, id, null, t0, NewIdea("Text", "Titel"));
        var v1 = (await GetAsync(app, id)).Version;
        await AppPushAsync(app, id, v1, t0.AddSeconds(1), new JsonObject { ["icon"] = Current });
        var stored = await GetAsync(app, id);

        // An old copy (without the icon) changes the text only: the icon stays.
        await AppPushAsync(app, id, v1, t0.AddSeconds(2), new JsonObject { ["content"] = "Mehr Text", ["icon"] = null });
        Assert.Equal(Current, (await GetAsync(app, id)).Icon);

        stored = await GetAsync(app, id);
        await AppPushAsync(app, id, stored.Version, t0.AddSeconds(3), new JsonObject { ["title"] = "Neuer Titel", ["icon"] = Current });
        Assert.Null((await GetAsync(app, id)).Icon);
    }

    [Fact]
    public async Task Purging_a_tombstone_takes_the_history_with_it()
    {
        await using var app = await CreateAsync();
        var ideas = Ideas(app);
        var id = await ideas.CaptureAsync(IdeaContext.DefaultId, "weg damit");
        Assert.True(await ideas.DeleteAsync(id));
        Assert.NotEmpty(await ideas.RevisionsAsync(id));

        app.Time.Advance(TimeSpan.FromDays(100));
        await app.Sync.PurgeTombstonesAsync(TimeSpan.FromDays(90));

        Assert.Null(await ideas.GetAsync(id));
        await using var db = await app.Db.CreateDbContextAsync();
        Assert.False(await db.Set<IdeaRevision>().AnyAsync(r => r.IdeaId == id));
    }

    [Fact]
    public async Task A_sticky_becomes_an_idea_in_the_default_ideas_context()
    {
        await using var app = await CreateAsync();
        var sticky = await app.Stickies.CreateAsync(Notes.Core.Contexts.Context.DefaultId, "# Balkon\nKräuter pflanzen");
        var idea = await app.Actions.ConvertAsync(new Notes.Core.EntityRef(Notes.Modules.Stickies.Sticky.TypeName, sticky), IdeasModule.ModuleKey, deleteSource: true);

        var stored = await GetAsync(app, idea.Id);
        Assert.Equal((IdeaContext.DefaultId, "Balkon", "Kräuter pflanzen"), (stored.ContextId, stored.Title, stored.Content));
        Assert.Single(await Ideas(app).RevisionsAsync(idea.Id));
    }

    [Fact]
    public void A_line_that_only_repeats_the_title_is_not_previewed()
    {
        Assert.True(Idea.RepeatsTitle("Werkstatt für Kinder", "werkstatt für Kinder:"));
        Assert.False(Idea.RepeatsTitle("Werkstatt", "Werkstatt für Kinder"));
        Assert.False(Idea.RepeatsTitle(null, "Werkstatt"));
    }

    [Fact]
    public async Task Icons_are_drawn_once_an_idea_has_rested()
    {
        var ai = new FakeAi(ShoppingIconSvgTests.Small);
        await using var app = await CreateAsync(ai);
        var painter = app.Services.GetRequiredService<IdeaIconPainter>();
        var ideas = Ideas(app);
        var untitled = await ideas.CaptureAsync(IdeaContext.DefaultId, "## Podcast über Stadtgeschichte"); // short: no title on its way
        var archived = await ideas.CaptureAsync(IdeaContext.DefaultId, "Losgelassen");
        await ideas.SetStateAsync(archived, IdeaStates.Released);

        Assert.Equal(0, await painter.RunAsync());
        // The service sleeps until the idea has rested, not until the next change.
        Assert.Equal((await GetAsync(app, untitled)).TouchedAt + IdeaIconPainter.Settle, await painter.NextRestedAsync(default));
        app.Time.Advance(IdeaIconPainter.Settle);
        Assert.Equal(1, await painter.RunAsync());
        app.Time.Advance(TimeSpan.FromSeconds(5));
        Assert.Null(await painter.NextRestedAsync(default));
        Assert.Equal(["Podcast über Stadtgeschichte"], ai.Asked);
        Assert.Contains("Ideensammlung", ai.Prompts[0]);
        Assert.Equal(Current, (await GetAsync(app, untitled)).Icon);
        Assert.Single(await ideas.RevisionsAsync(untitled)); // an icon is no new version
    }

    private sealed class FakeAi(string svg) : IStructuredAi
    {
        public List<string> Asked { get; } = [];
        public List<string> Prompts { get; } = [];
        public bool Enabled => true;
        public bool IsAvailable(AiOptions options) => true;

        public Task<JsonObject?> AskAsync(string instructions, string input, JsonObject schema, AiOptions options, CancellationToken ct = default)
        {
            if (!schema["properties"]!.AsObject().ContainsKey("svg")) return Task.FromResult<JsonObject?>(null);
            Asked.Add(input);
            Prompts.Add(instructions);
            return Task.FromResult<JsonObject?>(new JsonObject { ["svg"] = svg });
        }
    }
}
