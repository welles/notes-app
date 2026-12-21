using System.Text.Json.Nodes;
using Microsoft.Extensions.DependencyInjection;
using Notes.Core;
using Notes.Core.Ai;
using Notes.Core.Sync;
using Notes.Modules.Checklists;

namespace Notes.Server.Tests;

public sealed class ChecklistIconTests
{
    private static readonly Guid Privat = ChecklistContext.DefaultId;
    private static readonly string Drawn = IconSvg.Mark(ShoppingIconSvgTests.Small);

    private sealed class FakeAi : IStructuredAi
    {
        public List<string> Asked { get; } = [];
        public HashSet<string> Fails { get; } = [];
        public string Prompt { get; private set; } = "";
        public bool Enabled => true;
        public bool IsAvailable(AiOptions options) => true;

        public Task<JsonObject?> AskAsync(string instructions, string input, JsonObject schema, AiOptions options, CancellationToken ct = default)
        {
            if (!schema["properties"]!.AsObject().ContainsKey("svg")) return Task.FromResult<JsonObject?>(null);
            Asked.Add(input);
            Prompt = instructions;
            return Task.FromResult<JsonObject?>(new JsonObject { ["svg"] = Fails.Contains(input) ? "kein svg" : ShoppingIconSvgTests.Small });
        }
    }

    private static async Task<(TestApp App, FakeAi Ai)> CreateAsync()
    {
        var ai = new FakeAi();
        var app = await TestApp.CreateProductionAsync(ai);
        await app.AllContexts.PrepareAsync(assignColors: false);
        return (app, ai);
    }

    private static ChecklistsService Checklists(TestApp app) => app.Services.GetRequiredService<ChecklistsService>();

    private static ChecklistIconPainter Painter(TestApp app) => app.Services.GetRequiredService<ChecklistIconPainter>();

    [Fact]
    public void Icon_ids_match_the_shared_cases()
    {
        var doc = JsonNode.Parse(File.ReadAllText(Path.Combine(AppContext.BaseDirectory, "checklist-icon-ids.json")))!;
        Assert.Equal(ChecklistText.IconNamespace, Guid.Parse(doc["namespace"]!.GetValue<string>()));
        foreach (var c in doc["cases"]!.AsArray())
        {
            var text = c!["text"]!.GetValue<string>();
            Assert.Equal(c["normalized"]!.GetValue<string>(), ChecklistText.Normalize(text));
            Assert.Equal(Guid.Parse(c["id"]!.GetValue<string>()), ChecklistText.IconId(text));
        }
    }

    [Fact]
    public async Task Templates_runs_without_a_template_and_each_text_once_get_an_icon()
    {
        var (app, ai) = await CreateAsync();
        await using var _ = app;
        var c = Checklists(app);
        var template = await c.CreateTemplateAsync(Privat, "Packliste");
        var bad = (await c.AddSectionAsync(ChecklistParent.OfTemplate(template), "Bad"))!.Value;
        await c.AddItemAsync(ChecklistParent.OfTemplate(template), bad, "Zahnbürste");
        await c.AddItemAsync(ChecklistParent.OfTemplate(template), null, "3× T-Shirt");
        var run = (await c.StartRunAsync(template, "Mallorca"))!.Value; // before the template's icon: gets it when drawn
        var empty = await c.CreateEmptyRunAsync(Privat, "Umzug");
        await c.AddItemAsync(ChecklistParent.OfRun(empty), null, "T-Shirt"); // same icon as "3× T-Shirt"
        await c.AddItemAsync(ChecklistParent.OfRun(empty), null, " zahnbürste ");
        // Things of a deleted template are not drawn.
        var gone = await c.CreateTemplateAsync(Privat, "Alt");
        await c.AddItemAsync(ChecklistParent.OfTemplate(gone), null, "Schlitten");
        await c.DeleteTemplateAsync(gone);

        Assert.Equal(5, await Painter(app).RunAsync());
        Assert.Equal(["Packliste", "Umzug", "Bad", "Zahnbürste", "T-Shirt"], ai.Asked); // without the count
        Assert.Contains("Checklisten", ai.Prompt);
        Assert.Equal(0, await Painter(app).RunAsync());

        Assert.Equal(Drawn, (await c.GetTemplateAsync(template))!.Icon);
        Assert.Equal(Drawn, (await c.GetRunAsync(run))!.Icon);
        Assert.Equal(Drawn, (await c.GetRunAsync(empty))!.Icon);
        var tree = (await c.RunTreeAsync(empty))!;
        Assert.All(tree.Groups.SelectMany(g => g.Items), i => Assert.Equal(Drawn, tree.Icons.Of(i.Title)));
        var templateTree = (await c.TemplateTreeAsync(template))!;
        Assert.Equal(Drawn, templateTree.Icons.Of("Bad"));
        Assert.Null(templateTree.Icons.Of("Schlitten"));
    }

    [Fact]
    public async Task Icons_are_drawn_anew_on_request_or_after_a_rename_of_the_template()
    {
        var (app, ai) = await CreateAsync();
        await using var _ = app;
        var c = Checklists(app);
        var template = await c.CreateTemplateAsync(Privat, "Packliste");
        await c.AddItemAsync(ChecklistParent.OfTemplate(template), null, "Pass");
        var run = (await c.StartRunAsync(template, "Reise"))!.Value;
        await Painter(app).RunAsync();
        ai.Asked.Clear();

        await c.RedrawTextIconAsync("PASS");
        await c.RenameTemplateAsync(template, "Packliste Strand");
        Assert.Null((await c.GetTemplateAsync(template))!.Icon);
        Assert.Equal(2, await Painter(app).RunAsync());
        Assert.Equal(["Packliste Strand", "Pass"], ai.Asked);
        Assert.Equal(Drawn, (await c.GetRunAsync(run))!.Icon); // a run keeps the icon it has

        ai.Asked.Clear();
        await c.RedrawTemplateIconAsync(template);
        Assert.Equal(1, await Painter(app).RunAsync());
        Assert.Equal(["Packliste Strand"], ai.Asked);
    }

    [Fact]
    public async Task A_run_restored_after_its_template_was_drawn_gets_the_template_icon_without_drawing()
    {
        var (app, ai) = await CreateAsync();
        await using var _ = app;
        var c = Checklists(app);
        var template = await c.CreateTemplateAsync(Privat, "Packliste");
        var run = (await c.StartRunAsync(template, "Reise"))!.Value;
        await c.CloseRunAsync(run);
        Assert.Equal(1, await Painter(app).RunAsync());
        Assert.True((await app.Services.GetRequiredService<Notes.Core.Trash.TrashService>().RestoreAsync(new EntityRef(ChecklistRun.TypeName, run))).Restored);
        Assert.Null((await c.GetRunAsync(run))!.Icon);

        ai.Asked.Clear();
        Assert.Equal(0, await Painter(app).RunAsync());
        Assert.Empty(ai.Asked);
        Assert.Equal(Drawn, (await c.GetRunAsync(run))!.Icon);
    }

    [Fact]
    public async Task Redrawing_a_text_whose_drawing_failed_tries_again_at_once()
    {
        var (app, ai) = await CreateAsync();
        await using var _ = app;
        var c = Checklists(app);
        var template = await c.CreateTemplateAsync(Privat, "Packliste");
        await c.AddItemAsync(ChecklistParent.OfTemplate(template), null, "Pass");
        ai.Fails.Add("Pass");
        Assert.Equal(1, await Painter(app).RunAsync()); // the template; "Pass" failed
        ai.Asked.Clear();
        Assert.Equal(0, await Painter(app).RunAsync());
        Assert.Empty(ai.Asked); // waits after the failure

        ai.Fails.Clear();
        await c.RedrawTextIconAsync("Pass");
        Assert.Equal(1, await Painter(app).RunAsync());
        Assert.Equal(["Pass"], ai.Asked);
        Assert.Equal(Drawn, (await c.TemplateTreeAsync(template))!.Icons.Of("Pass"));
    }

    [Fact]
    public async Task Redrawing_a_template_or_run_whose_drawing_failed_tries_again_at_once()
    {
        var (app, ai) = await CreateAsync();
        await using var _ = app;
        var c = Checklists(app);
        var template = await c.CreateTemplateAsync(Privat, "Packliste");
        var run = await c.CreateEmptyRunAsync(Privat, "Umzug");
        ai.Fails.UnionWith(["Packliste", "Umzug"]);
        Assert.Equal(0, await Painter(app).RunAsync());
        ai.Asked.Clear();
        Assert.Equal(0, await Painter(app).RunAsync());
        Assert.Empty(ai.Asked);

        ai.Fails.Clear();
        await c.RedrawTemplateIconAsync(template);
        await c.RedrawRunIconAsync(run);
        Assert.Equal(2, await Painter(app).RunAsync());
        Assert.Equal((Drawn, Drawn), ((await c.GetTemplateAsync(template))!.Icon, (await c.GetRunAsync(run))!.Icon));
    }

    [Fact]
    public async Task A_title_with_several_counts_is_drawn_bare_and_can_be_redrawn()
    {
        var (app, ai) = await CreateAsync();
        await using var _ = app;
        var c = Checklists(app);
        var run = await c.CreateEmptyRunAsync(Privat, "Umzug");
        await c.AddItemAsync(ChecklistParent.OfRun(run), null, "2× 3× Socken");
        Assert.Equal(2, await Painter(app).RunAsync());
        Assert.Equal(["Umzug", "Socken"], ai.Asked);
        var tree = (await c.RunTreeAsync(run))!;
        Assert.Equal(Drawn, tree.Icons.Of("2× 3× Socken"));
        Assert.Equal(Drawn, tree.Icons.Of("Socken"));

        await c.RedrawTextIconAsync("2× 3× Socken"); // must not be refused
        ai.Asked.Clear();
        Assert.Equal(1, await Painter(app).RunAsync());
        Assert.Equal(["Socken"], ai.Asked);
    }

    [Fact]
    public async Task An_icon_belongs_to_the_id_of_its_text_and_an_old_copy_keeps_the_drawn_one()
    {
        var (app, _) = await CreateAsync();
        await using var __ = app;
        var t0 = new DateTime(2026, 12, 21, 9, 0, 0, DateTimeKind.Utc);
        JsonObject Data(string text, string? icon) => new() { ["text"] = text, ["icon"] = icon };

        Assert.Equal(PushStatus.Rejected, (await app.PushOneAsync(new PushEnvelope(ChecklistIcon.TypeName, Guid.CreateVersion7(), null, t0, false, Data("Pass", null)))).Status);

        var id = ChecklistText.IconId("Pass");
        var created = await app.PushOneAsync(new PushEnvelope(ChecklistIcon.TypeName, id, null, t0, false, Data("Pass", null)));
        Assert.Equal(PushStatus.Accepted, created.Status);
        var drawn = await app.PushOneAsync(new PushEnvelope(ChecklistIcon.TypeName, id, created.Server!.Version, t0.AddMinutes(1), false, Data("Pass", Drawn)));
        Assert.Equal(PushStatus.Accepted, drawn.Status);

        // An app that has not seen the icon sends its copy again (later): the icon stays.
        var stale = await app.PushOneAsync(new PushEnvelope(ChecklistIcon.TypeName, id, created.Server.Version, t0.AddMinutes(2), false, Data("pass", null)));
        Assert.NotEqual(PushStatus.Rejected, stale.Status);
        Assert.Equal(Drawn, (await app.Sync.GetAsync(new EntityRef(ChecklistIcon.TypeName, id)))!.Data["icon"]!.GetValue<string>());

        // Another text under this id is refused, on the current version as on an old one.
        var current = (await app.Sync.GetAsync(new EntityRef(ChecklistIcon.TypeName, id)))!;
        Assert.Equal(PushStatus.Rejected, (await app.PushOneAsync(new PushEnvelope(ChecklistIcon.TypeName, id, current.Version, t0.AddMinutes(3), false, Data("Bad", null)))).Status);
        Assert.Equal(PushStatus.Rejected, (await app.PushOneAsync(new PushEnvelope(ChecklistIcon.TypeName, id, created.Server.Version, t0.AddMinutes(4), false, Data("Bad", null)))).Status);
        // The same text again (only the icon) passes.
        Assert.Equal(PushStatus.Accepted, (await app.PushOneAsync(new PushEnvelope(ChecklistIcon.TypeName, id, current.Version, t0.AddMinutes(5), false, Data("Pass", null)))).Status);
    }
}
