using System.Net;
using System.Net.Http.Json;
using System.Text.Json.Nodes;
using Microsoft.EntityFrameworkCore;
using Microsoft.Extensions.DependencyInjection;
using Notes.Core;
using Notes.Core.Ai;
using Notes.Core.Sync;
using Notes.Core.Web;
using Notes.Modules.Ideas;

namespace Notes.Server.Tests;

/// <summary>The care of ideas: hints at the idea (related, merge, release), what a client may change, "Idee von früher".</summary>
public sealed class IdeaCareTests
{
    private static async Task<TestApp> CreateAsync(IStructuredAi? ai = null)
    {
        var app = await TestApp.CreateProductionAsync(ai);
        await app.AllContexts.PrepareAsync(assignColors: false);
        return app;
    }

    private static IdeasService Ideas(TestApp app) => app.Services.GetRequiredService<IdeasService>();

    private static IdeaCare Care(TestApp app) => app.Services.GetRequiredService<IdeaCare>();

    private static async Task<Idea> GetAsync(TestApp app, Guid id) => (await Ideas(app).GetAsync(id))!;

    private static async Task<Guid> NewAsync(TestApp app, string title, string content = "")
    {
        app.Time.Advance(TimeSpan.FromSeconds(10)); // one after the other, as in life
        var id = await Ideas(app).CaptureAsync(IdeaContext.DefaultId, content);
        var idea = await GetAsync(app, id);
        await Ideas(app).SaveAsync(id, idea.Version, title, content);
        return id;
    }

    private static List<(string? Type, Guid? Other, bool Dismissed)> Hints(Idea idea) =>
        [.. IdeaSuggestions.Of(idea.Suggestions).Select(h => (IdeaSuggestions.TypeOf(h), IdeaSuggestions.IdeaOf(h), IdeaSuggestions.IsDismissed(h)))];

    /// <summary>The hints of the care job (without the day's pick).</summary>
    private static List<(string? Type, Guid? Other, bool Dismissed)> CareHints(Idea idea) => [.. Hints(idea).Where(h => h.Type != IdeaSuggestions.Revisit)];

    private static bool IsCare(JsonObject schema) => schema["properties"]!.AsObject().ContainsKey("related");

    /// <summary>Answers the care question with the given pairs (numbers as in the question: last touched first).</summary>
    private static JsonObject CareAnswer(int[][]? related = null, int[][]? merge = null, int[][]? release = null)
    {
        JsonArray Pairs(int[][]? pairs, string a, string b) =>
            [.. (pairs ?? []).Select(p => (JsonNode)new JsonObject { [a] = p[0], [b] = p[1], ["reason"] = "weil" })];
        return new JsonObject { ["related"] = Pairs(related, "a", "b"), ["merge"] = Pairs(merge, "a", "b"), ["release"] = Pairs(release, "idea", "by") };
    }

    [Fact]
    public async Task Care_writes_hints_on_both_ideas_and_a_client_only_dismisses_them()
    {
        var ai = new ScriptedAi(_ => null);
        await using var app = await CreateAsync(ai);
        var old = await NewAsync(app, "Hochbeet aus Paletten");
        app.Time.Advance(TimeSpan.FromDays(100));
        var balcony = await NewAsync(app, "Kräuterbeet auf dem Balkon");
        var herbs = await NewAsync(app, "Kräuter auf dem Balkon");
        var linked = await NewAsync(app, "Gießkanne", $"[Beet](idea:{balcony})");
        // Order in the question: last touched first: linked 1, herbs 2, balcony 3, old 4.
        ai.Answer = schema => IsCare(schema) ? CareAnswer(related: [[3, 1], [2, 4]], merge: [[2, 3]], release: [[4, 3], [3, 4]]) : null;
        app.Time.Advance(IdeaCare.Settle);

        Assert.True(await Care(app).RunAsync() > 0);
        Assert.Contains("Schon verknüpft: 1–3", ai.Inputs.Single(i => i.StartsWith("Ideen:")));
        Assert.Equal([(IdeaSuggestions.Merge, herbs, false)], CareHints(await GetAsync(app, balcony)));
        // The pair that is linked already gets no hint.
        Assert.Empty(CareHints(await GetAsync(app, linked)));
        Assert.Equal([(IdeaSuggestions.Merge, balcony, false), (IdeaSuggestions.Related, old, false)], CareHints(await GetAsync(app, herbs)));
        // Released only what rested long, overtaken by a newer one.
        Assert.Equal([(IdeaSuggestions.Related, herbs, false), (IdeaSuggestions.Release, balcony, false)], CareHints(await GetAsync(app, old)));
        // Not a touch and not a version.
        var touched = (await GetAsync(app, balcony)).TouchedAt;
        Assert.Single(await Ideas(app).RevisionsAsync(balcony));

        // An app sends the whole idea: an invented hint and a dismissal. Only the dismissal counts.
        var idea = await GetAsync(app, balcony);
        await using (var db = await app.Db.CreateDbContextAsync())
        {
            var data = app.Handlers.Get(Idea.TypeName).Serialize(await db.Set<Idea>().SingleAsync(i => i.Id == balcony));
            data["suggestions"] = new JsonArray(
                new JsonObject { ["type"] = IdeaSuggestions.Merge, ["ideaId"] = herbs.ToString(), ["dismissed"] = true },
                new JsonObject { ["type"] = IdeaSuggestions.Related, ["ideaId"] = Guid.NewGuid().ToString() });
            app.Time.Advance(TimeSpan.FromSeconds(1));
            Assert.Equal(PushStatus.Accepted, (await app.Sync.PushAsync([new PushEnvelope(Idea.TypeName, balcony, idea.Version, app.Time.UtcNow, false, data)], PushOrigin.Client)).Results.Single().Status);
        }
        Assert.Equal([(IdeaSuggestions.Merge, herbs, true)], CareHints(await GetAsync(app, balcony)));
        Assert.Equal(touched, (await GetAsync(app, balcony)).TouchedAt);
        Assert.Empty(await Ideas(app).HintsAsync(await GetAsync(app, balcony)));
        Assert.Equal([old], (await Ideas(app).HintsAsync(await GetAsync(app, herbs))).Where(h => h.Type == IdeaSuggestions.Related).Select(h => h.Other.Id));

        // Not again before a change and Every; then a dismissed hint does not come back, the rest is as found now.
        Assert.Equal(0, await Care(app).RunAsync());
        await Ideas(app).SaveAsync(herbs, (await GetAsync(app, herbs)).Version, "Kräuter auf dem Balkon", "Basilikum");
        app.Time.Advance(IdeaCare.Every);
        ai.Answer = schema => IsCare(schema) ? CareAnswer(merge: [[1, 3]]) : null; // herbs is 1 now
        Assert.True(await Care(app).RunAsync() > 0);
        Assert.Equal(2, ai.Inputs.Count(i => i.StartsWith("Ideen:")));
        Assert.Equal([(IdeaSuggestions.Merge, herbs, true)], CareHints(await GetAsync(app, balcony)));
        // Dismissed on one side (the app's): not written on the other side either.
        Assert.Empty(CareHints(await GetAsync(app, herbs)));
        Assert.Empty(CareHints(await GetAsync(app, old)));
    }

    [Fact]
    public async Task Web_dismissal_covers_both_sides_keeps_the_time_and_a_moved_idea_is_looked_at_again()
    {
        var ai = new ScriptedAi(_ => null);
        await using var app = await CreateAsync(ai);
        var a = await NewAsync(app, "Balkon");
        var b = await NewAsync(app, "Kräuter");
        ai.Answer = schema => IsCare(schema) ? CareAnswer(related: [[1, 2]]) : null;
        app.Time.Advance(IdeaCare.Settle);
        Assert.True(await Care(app).RunAsync() > 0);
        var modified = (await GetAsync(app, a)).ModifiedAt;

        app.Time.Advance(TimeSpan.FromMinutes(1));
        await Ideas(app).DismissAsync(a, IdeaSuggestions.Related, b);
        Assert.Equal([(IdeaSuggestions.Related, b, true)], CareHints(await GetAsync(app, a)));
        Assert.Equal([(IdeaSuggestions.Related, a, true)], CareHints(await GetAsync(app, b)));
        // A hint is no edit: an older offline edit of the text still wins.
        Assert.True((await GetAsync(app, a)).ModifiedAt - modified < TimeSpan.FromSeconds(1)); // its own (the sync adds a millisecond)

        // An idea moved in from another context: looked at again without a newer touch (after Every).
        var other = await app.AllContexts.For(IdeaContext.TypeName).CreateAsync("Arbeit");
        var c = await NewAsync(app, "Kräuterspirale");
        await app.Actions.MoveToContextAsync(new EntityRef(Idea.TypeName, c), other);
        app.Time.Advance(IdeaCare.Every);
        ai.Answer = schema => IsCare(schema) ? CareAnswer() : null;
        await Care(app).RunAsync();
        var asked = ai.Inputs.Count(i => i.StartsWith("Ideen:"));
        await app.Actions.MoveToContextAsync(new EntityRef(Idea.TypeName, c), IdeaContext.DefaultId);
        app.Time.Advance(IdeaCare.Every);
        await Care(app).RunAsync();
        Assert.True(ai.Inputs.Count(i => i.StartsWith("Ideen:")) > asked);
    }

    [Fact]
    public async Task Linking_and_merging_from_a_hint()
    {
        var ai = new ScriptedAi(_ => null);
        await using var app = await CreateAsync(ai);
        var a = await NewAsync(app, "Balkon", "Kräuter");
        var b = await NewAsync(app, "Kräuter", "Basilikum");
        Assert.True(await Ideas(app).LinkAsync(a, b));
        Assert.Contains($"Siehe auch: [Kräuter](idea:{b})", (await GetAsync(app, a)).Content);
        Assert.Contains($"Siehe auch: [Balkon](idea:{a})", (await GetAsync(app, b)).Content);
        // Linked already: no second line.
        Assert.True(await Ideas(app).LinkAsync(a, b));
        Assert.Single(ItemLink.In((await GetAsync(app, a)).Content));
        Assert.False(await Ideas(app).LinkAsync(a, Guid.NewGuid()));

        var c = await NewAsync(app, "Kräuter doppelt", "Minze");
        var together = (await GetAsync(app, a)).Content + "\n\nMinze";
        ai.Answer = _ => new JsonObject { ["content"] = together };
        var version = (await GetAsync(app, a)).Version;
        Assert.Equal(IdeaWriteStatus.Done, await app.Services.GetRequiredService<IdeaWriter>().MergeAsync(a, version, c));
        Assert.Equal(together, (await GetAsync(app, a)).Content);
        var merged = await GetAsync(app, c);
        Assert.Equal(IdeaStates.Released, merged.State);
        Assert.EndsWith($"Zusammengeführt in [Balkon](idea:{a})", merged.Content);
        Assert.Equal(SyncAuthor.Claude, (await Ideas(app).RevisionsAsync(c))[0].Author);
        // Archived now: no second merge.
        Assert.Equal(IdeaWriteStatus.NotFound, await app.Services.GetRequiredService<IdeaWriter>().MergeAsync(a, (await GetAsync(app, a)).Version, c));
    }

    [Fact]
    public async Task Link_and_merge_over_http()
    {
        var ai = new ScriptedAi(_ => new JsonObject { ["content"] = new string('x', 200) });
        await using var factory = new NotesWebFactory(ai: ai);
        var http = factory.CreateClient();
        var ideas = factory.Services.GetRequiredService<IdeasService>();
        var a = await ideas.CaptureAsync(IdeaContext.DefaultId, "Kräuter");
        var b = await ideas.CaptureAsync(IdeaContext.DefaultId, "Basilikum");
        Assert.Equal(HttpStatusCode.NoContent, (await http.PostAsJsonAsync($"/api/ideas/{a}/link", new { ideaId = b })).StatusCode);
        Assert.Contains($"(idea:{b})", (await ideas.GetAsync(a))!.Content);
        Assert.Equal(HttpStatusCode.NotFound, (await http.PostAsJsonAsync($"/api/ideas/{a}/link", new { ideaId = Guid.NewGuid() })).StatusCode);
        var version = (await ideas.GetAsync(a))!.Version;
        Assert.Equal(HttpStatusCode.Conflict, (await http.PostAsJsonAsync($"/api/ideas/{a}/merge", new { ideaId = b, version = version - 1 })).StatusCode);
        Assert.Equal(HttpStatusCode.NoContent, (await http.PostAsJsonAsync($"/api/ideas/{a}/merge", new { ideaId = b, version })).StatusCode);
        Assert.Equal(IdeaStates.Released, (await ideas.GetAsync(b))!.State);

        // Dismissing: 204 even with nothing to dismiss, 404 for an idea that is gone.
        Assert.Equal(HttpStatusCode.NoContent, (await http.PostAsJsonAsync($"/api/ideas/{a}/dismiss", new { type = IdeaSuggestions.Related, ideaId = b })).StatusCode);
        Assert.Equal(HttpStatusCode.NotFound, (await http.PostAsJsonAsync($"/api/ideas/{Guid.NewGuid()}/dismiss", new { type = IdeaSuggestions.Related, ideaId = b })).StatusCode);
    }

    [Fact]
    public async Task An_idea_from_earlier_is_picked_once_a_day()
    {
        await using var app = await CreateAsync();
        var old1 = await NewAsync(app, "Alt eins");
        var old2 = await NewAsync(app, "Alt zwei");
        app.Time.Advance(IdeaCare.RevisitAfter + TimeSpan.FromDays(1));
        var fresh = await NewAsync(app, "Neu");

        await Care(app).RunAsync();
        Idea[] ideas = [await GetAsync(app, old1), await GetAsync(app, old2), await GetAsync(app, fresh)];
        var picked = ideas.Where(i => Hints(i).Any(h => h.Type == IdeaSuggestions.Revisit)).ToList();
        Assert.Single(picked);
        Assert.NotEqual(fresh, picked[0].Id);
        Assert.Equal(0, await Care(app).RunAsync()); // the same all day

        // Touched today: no longer from earlier, the other one is picked.
        await Ideas(app).SaveAsync(picked[0].Id, picked[0].Version, picked[0].Title, "Wieder dran");
        await Care(app).RunAsync();
        var other = picked[0].Id == old1 ? old2 : old1;
        Assert.Contains(Hints(await GetAsync(app, other)), h => h.Type == IdeaSuggestions.Revisit);
        Assert.DoesNotContain(Hints(await GetAsync(app, picked[0].Id)), h => h.Type == IdeaSuggestions.Revisit);
    }

    [Fact]
    public async Task With_ai_the_idea_from_earlier_fits_the_recent_ones()
    {
        var ai = new ScriptedAi(schema => IsCare(schema) ? CareAnswer() : new JsonObject { ["idea"] = 2, ["reason"] = "passt" });
        await using var app = await CreateAsync(ai);
        var old1 = await NewAsync(app, "Alt eins");
        app.Time.Advance(TimeSpan.FromMinutes(1));
        await NewAsync(app, "Alt zwei");
        app.Time.Advance(IdeaCare.RevisitAfter + TimeSpan.FromDays(1));
        await NewAsync(app, "Neu");
        await Care(app).RunAsync();
        // The older ones last touched first: 2 is "Alt eins".
        var hint = IdeaSuggestions.Of((await GetAsync(app, old1)).Suggestions).Single(h => IdeaSuggestions.TypeOf(h) == IdeaSuggestions.Revisit);
        Assert.Equal("passt", IdeaSuggestions.ReasonOf(hint));
        Assert.StartsWith("Zuletzt bearbeitet:\n- Neu\n\nÄltere Ideen:\n1. Alt zwei", ai.Inputs.Single(i => i.StartsWith("Zuletzt")));
    }

    private sealed class ScriptedAi(Func<JsonObject, JsonObject?> answer) : IStructuredAi
    {
        public Func<JsonObject, JsonObject?> Answer { get; set; } = answer;
        public List<string> Inputs { get; } = [];
        public bool Enabled => true;
        public bool IsAvailable(AiOptions options) => true;

        public Task<JsonObject?> AskAsync(string instructions, string input, JsonObject schema, AiOptions options, CancellationToken ct = default)
        {
            var properties = schema["properties"]!.AsObject();
            // Icons and the capture reader are not what is tested here.
            if (properties.ContainsKey("svg") || properties.ContainsKey("title")) return Task.FromResult<JsonObject?>(null);
            Inputs.Add(input);
            return Task.FromResult(Answer(schema));
        }
    }
}
