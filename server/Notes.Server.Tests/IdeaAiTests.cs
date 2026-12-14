using System.Net;
using System.Net.Http.Json;
using System.Text.Json.Nodes;
using Microsoft.EntityFrameworkCore;
using Microsoft.Extensions.DependencyInjection;
using Notes.Core.Ai;
using Notes.Core.Sync;
using Notes.Modules.Ideas;

namespace Notes.Server.Tests;

/// <summary>The AI on ideas: what it still has to do (assist), the reader after capture, ordering and elaborating.</summary>
public sealed class IdeaAiTests
{
    private static async Task<TestApp> CreateAsync(IStructuredAi? ai = null, Dictionary<string, string?>? settings = null)
    {
        var app = await TestApp.CreateProductionAsync(ai, settings);
        await app.AllContexts.PrepareAsync(assignColors: false);
        return app;
    }

    private static IdeasService Ideas(TestApp app) => app.Services.GetRequiredService<IdeasService>();

    private static IdeaCaptureReader Reader(TestApp app) => app.Services.GetRequiredService<IdeaCaptureReader>();

    private static IdeaWriter Writer(TestApp app) => app.Services.GetRequiredService<IdeaWriter>();

    private static async Task<Idea> GetAsync(TestApp app, Guid id) => (await Ideas(app).GetAsync(id))!;

    private static async Task<long> AppPushAsync(TestApp app, Guid id, long? baseVersion, JsonObject data)
    {
        app.Time.Advance(TimeSpan.FromSeconds(1));
        var result = (await app.Sync.PushAsync([new PushEnvelope(Idea.TypeName, id, baseVersion, app.Time.UtcNow, false, data)], PushOrigin.Client)).Results.Single();
        Assert.NotEqual(PushStatus.Rejected, result.Status);
        return (await GetAsync(app, id)).Version;
    }

    private static JsonObject NewIdea(string content, string? title = null, Guid? context = null, params string[] assist) => new()
    {
        ["contextId"] = (context ?? IdeaContext.DefaultId).ToString(),
        ["title"] = title,
        ["content"] = content,
        ["state"] = null,
        ["icon"] = null,
        ["assist"] = assist.Length == 0 ? null : new JsonArray([.. assist.Select(a => (JsonNode)JsonValue.Create(a))]),
    };

    /// <summary>The whole idea as an app sends it after an edit: every stored field, the jobs of the AI included.</summary>
    private static async Task<JsonObject> AsSentByAppAsync(TestApp app, Guid id, Action<JsonObject> edit)
    {
        await using var db = await app.Db.CreateDbContextAsync();
        var data = app.Handlers.Get(Idea.TypeName).Serialize(await db.Set<Idea>().SingleAsync(i => i.Id == id));
        edit(data);
        return data;
    }

    private const string Dictated = "also ähm ich hätte gern ein Kräuterbeet auf dem Balkon, mit Basilikum und, äh, Minze";
    private const string Tidied = "Ich hätte gern ein Kräuterbeet auf dem Balkon, mit Basilikum und Minze.";

    [Fact]
    public async Task A_new_idea_without_a_title_waits_for_one_and_edits_end_what_the_ai_would_change()
    {
        await using var app = await CreateAsync();
        var untitled = await Ideas(app).CaptureAsync(IdeaContext.DefaultId, "Kräuterbeet");
        Assert.Equal(IdeaAssist.Title, (await GetAsync(app, untitled)).Assist);
        var titled = Guid.CreateVersion7();
        await AppPushAsync(app, titled, null, NewIdea("Text", title: "Balkon"));
        Assert.Null((await GetAsync(app, titled)).Assist);
        var archived = Guid.CreateVersion7();
        var data = NewIdea("Alt");
        data["state"] = IdeaStates.Released;
        await AppPushAsync(app, archived, null, data);
        Assert.Null((await GetAsync(app, archived)).Assist);

        var dictated = Guid.CreateVersion7();
        var version = await AppPushAsync(app, dictated, null, NewIdea(Dictated, null, null, IdeaAssist.Tidy, IdeaAssist.Context));
        Assert.Equal("tidy,context,title", (await GetAsync(app, dictated)).Assist);
        // The jobs come along unchanged with an edit of the state: nothing ends.
        version = await AppPushAsync(app, dictated, version, await AsSentByAppAsync(app, dictated, d => d["state"] = "someday"));
        Assert.Equal("tidy,context,title", (await GetAsync(app, dictated)).Assist);
        // Typed on: the text is no longer the dictation, and the person chose where it goes.
        version = await AppPushAsync(app, dictated, version, await AsSentByAppAsync(app, dictated, d => d["content"] = Dictated + " und Thymian"));
        Assert.Equal(IdeaAssist.Title, (await GetAsync(app, dictated)).Assist);
        await AppPushAsync(app, dictated, version, await AsSentByAppAsync(app, dictated, d => d["title"] = "Kräuter"));
        Assert.Null((await GetAsync(app, dictated)).Assist);

        // After creation a write cannot set jobs: not bring back one that ended, not end one by leaving it out.
        var later = Guid.CreateVersion7();
        version = await AppPushAsync(app, later, null, NewIdea("Podcast\nmit Interviews", null, null, IdeaAssist.Tidy));
        version = await AppPushAsync(app, later, version, await AsSentByAppAsync(app, later, d => d["assist"] = new JsonArray("tidy", "context")));
        Assert.Equal("tidy,title", (await GetAsync(app, later)).Assist);
        await AppPushAsync(app, later, version, await AsSentByAppAsync(app, later, d => d["assist"] = null));
        Assert.Equal("tidy,title", (await GetAsync(app, later)).Assist);

        // Unknown jobs are kept; nonsense is refused.
        var other = Guid.CreateVersion7();
        await AppPushAsync(app, other, null, NewIdea("x", "y", null, "later.job"));
        Assert.Equal("later.job", (await GetAsync(app, other)).Assist);
        var bad = await app.Sync.PushAsync([new PushEnvelope(Idea.TypeName, Guid.CreateVersion7(), null, app.Time.UtcNow, false, NewIdea("x", "y", null, "a,b"))], PushOrigin.Client);
        Assert.Equal(PushStatus.Rejected, bad.Results.Single().Status);
    }

    [Fact]
    public async Task Stale_writes_keep_the_stored_jobs()
    {
        await using var app = await CreateAsync();
        var id = Guid.CreateVersion7();
        var version = await AppPushAsync(app, id, null, NewIdea(Dictated, null, null, IdeaAssist.Tidy));
        var old = await AsSentByAppAsync(app, id, d => d["state"] = "someday");
        // The AI ends the jobs meanwhile.
        await app.Sync.PushAsync([new PushEnvelope(Idea.TypeName, id, version, app.Time.UtcNow, false, new JsonObject { [IdeaAssist.DoneField] = new JsonArray("tidy", "title") })], PushOrigin.Local,
            author: new SyncAuthor(SyncAuthor.Claude, NewVersion: true));
        await AppPushAsync(app, id, version, old);
        Assert.Null((await GetAsync(app, id)).Assist);
    }

    [Fact]
    public async Task A_write_on_an_old_version_does_not_clear_a_title_given_meanwhile()
    {
        await using var app = await CreateAsync();
        var id = Guid.CreateVersion7();
        var version = await AppPushAsync(app, id, null, NewIdea("Podcast\nmit Interviews"));
        var old = await AsSentByAppAsync(app, id, d => d["content"] = "Podcast\nmit Interviews und Musik");
        await app.Sync.PushAsync([new PushEnvelope(Idea.TypeName, id, version, app.Time.UtcNow, false, new JsonObject { ["title"] = "Podcast", [IdeaAssist.DoneField] = new JsonArray("title") })],
            PushOrigin.Local, author: new SyncAuthor(SyncAuthor.Claude, NewVersion: true));
        await AppPushAsync(app, id, version, old);
        var idea = await GetAsync(app, id);
        Assert.Equal(("Podcast", "Podcast\nmit Interviews und Musik"), (idea.Title, idea.Content));
    }

    [Fact]
    public async Task Claude_s_answer_is_written_when_only_the_icon_or_a_job_changed_meanwhile()
    {
        TestApp? running = null;
        Guid id = default;
        var ai = new ScriptedAi(_ =>
        {
            var idea = GetAsync(running!, id).GetAwaiter().GetResult();
            running!.Sync.PushAsync([new PushEnvelope(Idea.TypeName, id, idea.Version, idea.ModifiedAt, false, new JsonObject { ["title"] = "Kräuter", [IdeaAssist.DoneField] = new JsonArray("title") })],
                PushOrigin.Local, author: new SyncAuthor(SyncAuthor.Claude, NewVersion: true)).GetAwaiter().GetResult();
            return new JsonObject { ["content"] = "Minze\nBasilikum", ["title"] = "Anders" };
        });
        await using var app = await CreateAsync(ai);
        running = app;
        id = await Ideas(app).CaptureAsync(IdeaContext.DefaultId, "Basilikum\nMinze");
        // The title given meanwhile changes what Claude read: not written.
        Assert.Equal(IdeaWriteStatus.Changed, await Writer(app).ArrangeAsync(id, (await GetAsync(app, id)).Version));
        // An icon (or an ended job) does not.
        ai.Answer = _ =>
        {
            var idea = GetAsync(running!, id).GetAwaiter().GetResult();
            running!.Sync.PushAsync([new PushEnvelope(Idea.TypeName, id, idea.Version, idea.ModifiedAt, false, new JsonObject { ["icon"] = null, [IdeaAssist.DoneField] = new JsonArray("tidy") })],
                PushOrigin.Local, author: new SyncAuthor(SyncAuthor.Claude)).GetAwaiter().GetResult();
            return new JsonObject { ["content"] = "Minze\nBasilikum" };
        };
        Assert.Equal(IdeaWriteStatus.Done, await Writer(app).ArrangeAsync(id, (await GetAsync(app, id)).Version));
        Assert.Equal(("Kräuter", "Minze\nBasilikum"), ((await GetAsync(app, id)).Title, (await GetAsync(app, id)).Content));
    }

    [Fact]
    public async Task Dictation_is_cleaned_up_titled_and_moved_to_the_guessed_context_as_a_version_by_claude()
    {
        var ai = new ScriptedAi(_ => new JsonObject { ["content"] = Tidied, ["title"] = "Kräuterbeet auf dem Balkon", ["context"] = "arbeit" });
        await using var app = await CreateAsync(ai);
        var work = await app.AllContexts.For(IdeaContext.TypeName).CreateAsync("Arbeit");
        var id = Guid.CreateVersion7();
        await AppPushAsync(app, id, null, NewIdea(Dictated, null, null, IdeaAssist.Tidy, IdeaAssist.Context));

        Assert.Equal(1, await Reader(app).RunAsync());
        var idea = await GetAsync(app, id);
        Assert.Equal((Tidied, "Kräuterbeet auf dem Balkon", work, (string?)null), (idea.Content, idea.Title, idea.ContextId, idea.Assist));
        var question = Assert.Single(ai.Inputs);
        Assert.Contains("Aufgaben: content, context, title", question);
        Assert.Contains("Bereiche: Privat, Arbeit", question);
        Assert.Equal(["content", "context", "title"], ai.Schemas[0]["required"]!.AsArray().Select(r => r!.GetValue<string>()));
        // What was dictated stays in the history.
        var revisions = await Ideas(app).RevisionsAsync(id);
        Assert.Equal([(SyncAuthor.Claude, Tidied), (SyncAuthor.App, Dictated)], revisions.Select(r => (r.Author, r.Content)));

        Assert.Equal(0, await Reader(app).RunAsync());
        Assert.Single(ai.Inputs);
    }

    [Fact]
    public async Task A_title_waits_until_the_text_is_long_enough_and_has_rested()
    {
        var ai = new ScriptedAi(_ => new JsonObject { ["title"] = "„Podcast über Stadtgeschichte.“" });
        await using var app = await CreateAsync(ai);
        var ideas = Ideas(app);
        var shortOne = await ideas.CaptureAsync(IdeaContext.DefaultId, "Podcast");
        var longOne = await ideas.CaptureAsync(IdeaContext.DefaultId, "Podcast\nmit Interviews aus der Altstadt");

        Assert.Equal(0, await Reader(app).RunAsync());
        Assert.Empty(ai.Inputs);
        app.Time.Advance(IdeaCaptureReader.Settle);
        Assert.Equal(1, await Reader(app).RunAsync());
        Assert.Equal("Aufgaben: title\nText:\nPodcast\nmit Interviews aus der Altstadt", Assert.Single(ai.Inputs));
        Assert.Equal(("Podcast über Stadtgeschichte", (string?)null), ((await GetAsync(app, longOne)).Title, (await GetAsync(app, longOne)).Assist));
        // The short one keeps waiting (its first line is its title for now) and is not asked about.
        Assert.Equal(IdeaAssist.Title, (await GetAsync(app, shortOne)).Assist);
        Assert.Equal(0, await Reader(app).RunAsync());
        Assert.Single(ai.Inputs);
    }

    [Fact]
    public async Task Nothing_is_written_over_an_edit_made_while_the_ai_was_asked()
    {
        TestApp? running = null;
        Guid id = default;
        var ai = new ScriptedAi(_ =>
        {
            // Typed on in an app while the AI thinks.
            var version = GetAsync(running!, id).GetAwaiter().GetResult().Version;
            var edit = AsSentByAppAsync(running!, id, d => d["content"] = Dictated + " und Thymian").GetAwaiter().GetResult();
            AppPushAsync(running!, id, version, edit).GetAwaiter().GetResult();
            return new JsonObject { ["content"] = Tidied, ["title"] = "Kräuter" };
        });
        await using var app = await CreateAsync(ai);
        running = app;
        id = Guid.CreateVersion7();
        await AppPushAsync(app, id, null, NewIdea(Dictated, null, null, IdeaAssist.Tidy));

        await Reader(app).RunAsync();
        var idea = await GetAsync(app, id);
        Assert.Equal((Dictated + " und Thymian", (string?)null), (idea.Content, idea.Title));
        Assert.Equal(IdeaAssist.Title, idea.Assist); // a title still comes, for the new text
    }

    [Fact]
    public async Task A_rewrite_instead_of_a_clean_up_is_not_used_and_without_ai_the_jobs_end()
    {
        var ai = new ScriptedAi(_ => new JsonObject { ["content"] = "Kräuter.", ["title"] = "Kräuterbeet" });
        await using (var app = await CreateAsync(ai))
        {
            var id = Guid.CreateVersion7();
            await AppPushAsync(app, id, null, NewIdea(Dictated, null, null, IdeaAssist.Tidy));
            await Reader(app).RunAsync();
            var idea = await GetAsync(app, id);
            Assert.Equal((Dictated, "Kräuterbeet", (string?)null), (idea.Content, idea.Title, idea.Assist));
        }
        await using (var app = await CreateAsync())
        {
            var id = Guid.CreateVersion7();
            await AppPushAsync(app, id, null, NewIdea(Dictated, null, null, IdeaAssist.Tidy, IdeaAssist.Context));
            Assert.Equal(1, await Reader(app).RunAsync());
            var idea = await GetAsync(app, id);
            Assert.Equal((Dictated, (string?)null), (idea.Content, idea.Assist));
            Assert.Single(await Ideas(app).RevisionsAsync(id));
        }
    }

    [Fact]
    public async Task The_icon_waits_for_a_title_on_its_way()
    {
        await using var app = await CreateAsync(new ScriptedAi(_ => null));
        var painter = app.Services.GetRequiredService<IdeaIconPainter>();
        var id = await Ideas(app).CaptureAsync(IdeaContext.DefaultId, "Podcast\nmit Interviews");
        app.Time.Advance(IdeaIconPainter.Settle);
        Assert.True(IdeaCaptureReader.WaitsForAi(await GetAsync(app, id)));
        Assert.Equal(0, await painter.RunAsync());
    }

    [Fact]
    public async Task Claude_orders_an_idea_on_the_version_seen_as_a_version_of_its_own()
    {
        var ordered = "Ein Kräuterbeet auf dem Balkon.\n\n- Basilikum\n- Minze";
        var ai = new ScriptedAi(_ => new JsonObject { ["content"] = ordered, ["title"] = "Kräuterbeet" });
        await using var app = await CreateAsync(ai);
        var id = await Ideas(app).CaptureAsync(IdeaContext.DefaultId, "Minze\nKräuterbeet auf dem Balkon\nBasilikum");
        var version = (await GetAsync(app, id)).Version;

        Assert.Equal(IdeaWriteStatus.Changed, await Writer(app).ArrangeAsync(id, version - 1));
        Assert.Equal(IdeaWriteStatus.NotFound, await Writer(app).ArrangeAsync(Guid.CreateVersion7(), 1));
        Assert.Empty(ai.Inputs);
        Assert.Equal(IdeaWriteStatus.Done, await Writer(app).ArrangeAsync(id, version));
        var idea = await GetAsync(app, id);
        Assert.Equal((ordered, "Kräuterbeet"), (idea.Content, idea.Title));
        Assert.Equal("claude-opus-5-5", ai.Options[0].Model);
        Assert.Contains("(title verlangt)", ai.Inputs[0]);
        Assert.Equal([SyncAuthor.Claude, SyncAuthor.Web], (await Ideas(app).RevisionsAsync(id)).Select(r => r.Author));

        // An answer that lost most of the text is not used.
        ai.Answer = _ => new JsonObject { ["content"] = "Kräuter" };
        Assert.Equal(IdeaWriteStatus.Failed, await Writer(app).ArrangeAsync(id, idea.Version));
        Assert.Equal(ordered, (await GetAsync(app, id)).Content);
    }

    [Fact]
    public async Task Claude_asks_and_writes_the_answers_in()
    {
        var ai = new ScriptedAi(schema => schema["properties"]!.AsObject().ContainsKey("questions")
            ? new JsonObject { ["questions"] = new JsonArray("Wie viel Sonne?", " ", "Welche Kräuter?", "Wann?", "Wo?", "Wer gießt?") }
            : new JsonObject { ["content"] = "Kräuterbeet auf dem Balkon, Südseite, volle Sonne." });
        await using var app = await CreateAsync(ai);
        var id = await Ideas(app).CaptureAsync(IdeaContext.DefaultId, "Kräuterbeet auf dem Balkon");
        var version = (await GetAsync(app, id)).Version;

        var (status, questions) = await Writer(app).QuestionsAsync(id, version);
        Assert.Equal(IdeaWriteStatus.Done, status);
        Assert.Equal(["Wie viel Sonne?", "Welche Kräuter?", "Wann?", "Wo?"], questions);
        Assert.Equal(version, (await GetAsync(app, id)).Version);

        Assert.Equal(IdeaWriteStatus.Unsuitable, await Writer(app).AnswerAsync(id, version, [new("Wie viel Sonne?", "  ")]));
        Assert.Equal(IdeaWriteStatus.Done, await Writer(app).AnswerAsync(id, version, [new("Wie viel Sonne?", "Südseite, volle Sonne"), new("Wann?", "")]));
        Assert.Equal("Kräuterbeet auf dem Balkon, Südseite, volle Sonne.", (await GetAsync(app, id)).Content);
        Assert.Contains("Frage: Wie viel Sonne?\nAntwort: Südseite, volle Sonne", ai.Inputs[^1]);
        Assert.DoesNotContain("Wann?", ai.Inputs[^1]);
    }

    [Fact]
    public async Task Without_ai_or_over_the_daily_cap_claude_does_not_work_on_ideas()
    {
        await using (var app = await CreateAsync())
        {
            var id = await Ideas(app).CaptureAsync(IdeaContext.DefaultId, "Kräuter");
            Assert.False(Writer(app).Available);
            Assert.Equal(IdeaWriteStatus.Unavailable, await Writer(app).ArrangeAsync(id, (await GetAsync(app, id)).Version));
        }
        var ai = new ScriptedAi(_ => new JsonObject { ["questions"] = new JsonArray("Warum?") });
        await using (var app = await CreateAsync(ai, new() { ["Notes:Ai:IdeaAssistPerDay"] = "1" }))
        {
            var id = await Ideas(app).CaptureAsync(IdeaContext.DefaultId, "Kräuter");
            var version = (await GetAsync(app, id)).Version;
            Assert.Equal(IdeaWriteStatus.Done, (await Writer(app).QuestionsAsync(id, version)).Status);
            Assert.Equal(IdeaWriteStatus.Unavailable, (await Writer(app).QuestionsAsync(id, version)).Status);
            app.Time.Advance(TimeSpan.FromDays(1));
            Assert.Equal(IdeaWriteStatus.Done, (await Writer(app).QuestionsAsync(id, version)).Status);
        }
    }

    [Fact]
    public async Task Apps_ask_claude_over_http()
    {
        await using var factory = new NotesWebFactory();
        var http = factory.CreateClient();
        Assert.Equal(HttpStatusCode.NotFound, (await http.PostAsJsonAsync($"/api/ideas/{Guid.CreateVersion7()}/arrange", new { version = 1 })).StatusCode);
        var id = Guid.CreateVersion7();
        var push = new JsonObject
        {
            ["changes"] = new JsonArray(new JsonObject
            {
                ["entityType"] = Idea.TypeName, ["id"] = id.ToString(), ["baseVersion"] = null, ["modifiedAt"] = "2026-12-14T08:00:00.000Z",
                ["deleted"] = false, ["data"] = NewIdea("Kräuterbeet"),
            }),
        };
        var version = (await (await http.PostAsJsonAsync("/api/sync/push", push)).Content.ReadFromJsonAsync<JsonObject>())!["results"]![0]!["server"]!["version"]!.GetValue<long>();
        Assert.Equal(HttpStatusCode.Conflict, (await http.PostAsJsonAsync($"/api/ideas/{id}/arrange", new { version = version + 1 })).StatusCode);
        Assert.Equal(HttpStatusCode.ServiceUnavailable, (await http.PostAsJsonAsync($"/api/ideas/{id}/arrange", new { version })).StatusCode);
        Assert.Equal(HttpStatusCode.ServiceUnavailable, (await http.PostAsJsonAsync($"/api/ideas/{id}/questions", new { version })).StatusCode);
        Assert.Equal(HttpStatusCode.UnprocessableEntity, (await http.PostAsJsonAsync($"/api/ideas/{id}/answers", new { version, answers = Array.Empty<object>() })).StatusCode);
    }

    [Fact]
    public async Task Claude_talks_about_an_idea_knowing_its_links_and_the_others_in_its_context()
    {
        var ai = new ScriptedAi(_ => null)
        {
            Reply = [new ChatEvent.Searching("Kräuterturm kaufen"), new ChatEvent.Text("Gibt es"), new ChatEvent.Text(" schon."),
                new ChatEvent.Source("https://example.com/turm", "Turm"), new ChatEvent.End(ChatEnd.Done)],
        };
        await using var app = await CreateAsync(ai);
        var other = await Ideas(app).CaptureAsync(IdeaContext.DefaultId, "Gartenhaus bauen\nmit Fenstern");
        await Ideas(app).CaptureAsync(IdeaContext.DefaultId, "Hochbeet");
        var id = await Ideas(app).CaptureAsync(IdeaContext.DefaultId, $"Kräuterturm, wie [Gartenhaus](idea:{other})");
        var hidden = await app.AllContexts.For(IdeaContext.TypeName).CreateAsync("Arbeit");
        await Ideas(app).CaptureAsync(hidden, "Geheimprojekt");

        var (status, answer) = await Writer(app).ChatAsync(id, [new(true, "Gibt es das schon?")]);
        Assert.Equal(IdeaWriteStatus.Done, status);
        var events = new List<ChatEvent>();
        await foreach (var e in answer!) events.Add(e);
        Assert.Equal(ai.Reply, events);
        var (instructions, messages, webSearch) = Assert.Single(ai.Chats);
        Assert.True(webSearch);
        Assert.Equal([new ChatMessage(true, "Gibt es das schon?")], messages);
        Assert.Contains("Kräuterturm, wie [Gartenhaus]", instructions);
        Assert.Contains("mit Fenstern", instructions);   // the linked idea's text
        Assert.Contains("- Hochbeet", instructions);     // titles of the others
        Assert.DoesNotContain("Geheimprojekt", instructions);

        // A link into another context does not take that idea's text along.
        var secret = await Ideas(app).CaptureAsync(hidden, "Gehaltsverhandlung\nmit Zahlen");
        var linkedAway = await Ideas(app).CaptureAsync(IdeaContext.DefaultId, $"Siehe [Geheim](idea:{secret})");
        await foreach (var _ in (await Writer(app).ChatAsync(linkedAway, [new(true, "Und?")])).Answer!) { }
        Assert.DoesNotContain("mit Zahlen", ai.Chats[^1].Instructions);

        // Claude may answer at length; the person may not write as much.
        var longAnswer = new string('x', IdeaWriter.MaxChatMessageLength + 1);
        Assert.Equal(IdeaWriteStatus.Done, (await Writer(app).ChatAsync(id, [new(true, "Plan?"), new(false, longAnswer), new(true, "Danke")])).Status);
        Assert.Equal(IdeaWriteStatus.Unsuitable, (await Writer(app).ChatAsync(id, [new(true, longAnswer)])).Status);

        Assert.Equal(IdeaWriteStatus.Unsuitable, (await Writer(app).ChatAsync(id, [])).Status);
        Assert.Equal(IdeaWriteStatus.Unsuitable, (await Writer(app).ChatAsync(id, [new(false, "Hallo"), new(true, "Und?")])).Status);
        Assert.Equal(IdeaWriteStatus.Unsuitable, (await Writer(app).ChatAsync(id, [new(true, "Gibt es das?"), new(false, "Ja.")])).Status);
        Assert.Equal(IdeaWriteStatus.Unsuitable, (await Writer(app).ChatAsync(id, [new(true, "  ")])).Status);
        Assert.Equal(IdeaWriteStatus.NotFound, (await Writer(app).ChatAsync(Guid.CreateVersion7(), [new(true, "Hallo")])).Status);
    }

    [Fact]
    public async Task What_came_out_of_a_conversation_is_written_in_as_a_version_by_claude()
    {
        var ai = new ScriptedAi(_ => new JsonObject { ["content"] = "Kräuterturm aus Lärche, gibt es fertig bei Example." });
        await using var app = await CreateAsync(ai);
        var id = await Ideas(app).CaptureAsync(IdeaContext.DefaultId, "Kräuterturm");
        var version = (await GetAsync(app, id)).Version;
        List<ChatMessage> conversation = [new(true, "Gibt es das schon?"), new(false, "Ja, bei Example.\n\nQuellen:\n- [Turm](https://example.com/turm)"), new(true, "Dann Lärche.")];

        Assert.Equal(IdeaWriteStatus.Changed, await Writer(app).AdoptAsync(id, version + 1, conversation));
        Assert.Equal(IdeaWriteStatus.Unsuitable, await Writer(app).AdoptAsync(id, version, []));
        Assert.Equal(IdeaWriteStatus.Done, await Writer(app).AdoptAsync(id, version, conversation));
        Assert.Equal("Kräuterturm aus Lärche, gibt es fertig bei Example.", (await GetAsync(app, id)).Content);
        Assert.Contains("Claude: Ja, bei Example.", ai.Inputs[^1]);
        Assert.Contains("Person: Dann Lärche.", ai.Inputs[^1]);
        Assert.Equal(SyncAuthor.Claude, (await Ideas(app).RevisionsAsync(id))[0].Author);
    }

    [Fact]
    public async Task Apps_talk_with_claude_over_server_sent_events()
    {
        var ai = new ScriptedAi(_ => new JsonObject { ["content"] = "Kräuterturm, gibt es fertig." })
        {
            Reply = [new ChatEvent.Searching(null), new ChatEvent.Text("Gibt \"es\"\nschon."), new ChatEvent.Source("https://example.com", "Ex"), new ChatEvent.End(ChatEnd.Cut)],
        };
        await using var factory = new NotesWebFactory(ai: ai);
        var http = factory.CreateClient();
        var id = await factory.Services.GetRequiredService<IdeasService>().CaptureAsync(IdeaContext.DefaultId, "Kräuterturm");

        var response = await http.PostAsJsonAsync($"/api/ideas/{id}/chat", new { messages = new[] { new { role = "user", text = "Gibt es das?" } } });
        Assert.Equal(HttpStatusCode.OK, response.StatusCode);
        Assert.Equal("text/event-stream", response.Content.Headers.ContentType?.MediaType);
        Assert.Equal(
            ": ok\n\n" +
            "event: search\ndata: {\"query\":null}\n\n" +
            "event: text\ndata: {\"text\":\"Gibt \\u0022es\\u0022\\nschon.\"}\n\n" +
            "event: source\ndata: {\"url\":\"https://example.com\",\"title\":\"Ex\"}\n\n" +
            "event: end\ndata: {\"reason\":\"cut\"}\n\n",
            await response.Content.ReadAsStringAsync());

        Assert.Equal(HttpStatusCode.UnprocessableEntity, (await http.PostAsJsonAsync($"/api/ideas/{id}/chat", new { messages = new[] { new { role = "system", text = "x" } } })).StatusCode);
        Assert.Equal(HttpStatusCode.NotFound, (await http.PostAsJsonAsync($"/api/ideas/{Guid.CreateVersion7()}/chat", new { messages = new[] { new { role = "user", text = "x" } } })).StatusCode);

        var version = (await factory.Services.GetRequiredService<IdeasService>().GetAsync(id))!.Version;
        var adopt = await http.PostAsJsonAsync($"/api/ideas/{id}/chat/adopt", new { version, messages = new[] { new { role = "user", text = "Gibt es das?" }, new { role = "assistant", text = "Ja." } } });
        Assert.Equal(HttpStatusCode.NoContent, adopt.StatusCode);
        Assert.Equal("Kräuterturm, gibt es fertig.", (await factory.Services.GetRequiredService<IdeasService>().GetAsync(id))!.Content);
    }

    [Fact]
    public async Task Without_chat_ai_there_is_no_conversation()
    {
        await using var factory = new NotesWebFactory();
        var http = factory.CreateClient();
        var id = await factory.Services.GetRequiredService<IdeasService>().CaptureAsync(IdeaContext.DefaultId, "Kräuterturm");
        Assert.False(factory.Services.GetRequiredService<IdeaWriter>().ChatAvailable);
        Assert.Equal(HttpStatusCode.ServiceUnavailable, (await http.PostAsJsonAsync($"/api/ideas/{id}/chat", new { messages = new[] { new { role = "user", text = "x" } } })).StatusCode);
    }

    /// <summary>Answers by the schema asked for; records what was asked.</summary>
    private sealed class ScriptedAi(Func<JsonObject, JsonObject?> answer) : IStructuredAi, IChatAi
    {
        public List<ChatEvent> Reply { get; set; } = [new ChatEvent.Text("Ja."), new ChatEvent.End(ChatEnd.Done)];
        public List<(string Instructions, IReadOnlyList<ChatMessage> Messages, bool WebSearch)> Chats { get; } = [];

        public async IAsyncEnumerable<ChatEvent> ChatAsync(string instructions, IReadOnlyList<ChatMessage> messages, AiOptions options, bool webSearch,
            [System.Runtime.CompilerServices.EnumeratorCancellation] CancellationToken ct = default)
        {
            Chats.Add((instructions, messages, webSearch));
            foreach (var e in Reply)
            {
                await Task.Yield();
                yield return e;
            }
        }

        public Func<JsonObject, JsonObject?> Answer { get; set; } = answer;
        public List<string> Inputs { get; } = [];
        public List<JsonObject> Schemas { get; } = [];
        public List<AiOptions> Options { get; } = [];
        public bool Enabled => true;
        public bool IsAvailable(AiOptions options) => true;

        public Task<JsonObject?> AskAsync(string instructions, string input, JsonObject schema, AiOptions options, CancellationToken ct = default)
        {
            if (schema["properties"]!.AsObject().ContainsKey("svg")) return Task.FromResult<JsonObject?>(null);
            Inputs.Add(input);
            Schemas.Add(schema);
            Options.Add(options);
            var full = Answer(schema);
            // Only what was asked for, as structured output would.
            var reply = full is null ? null : new JsonObject(full.Where(p => schema["properties"]!.AsObject().ContainsKey(p.Key)).Select(p => KeyValuePair.Create(p.Key, p.Value?.DeepClone())));
            return Task.FromResult(reply);
        }
    }
}
