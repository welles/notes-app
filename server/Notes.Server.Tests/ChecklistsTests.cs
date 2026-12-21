using System.Text.Json.Nodes;
using Microsoft.Extensions.DependencyInjection;
using Notes.Core;
using Notes.Core.Sync;
using Notes.Core.Trash;
using Notes.Modules.Checklists;

namespace Notes.Server.Tests;

public sealed class ChecklistsTests
{
    private static readonly Guid Privat = ChecklistContext.DefaultId;

    private static async Task<TestApp> CreateAsync()
    {
        var app = await TestApp.CreateProductionAsync();
        await app.AllContexts.PrepareAsync(assignColors: false);
        return app;
    }

    private static ChecklistsService Checklists(TestApp app) => app.Services.GetRequiredService<ChecklistsService>();

    private static async Task<ChecklistRunTree> RunAsync(TestApp app, Guid id) => (await Checklists(app).RunTreeAsync(id))!;

    private static async Task<ChecklistTemplateTree> TemplateAsync(TestApp app, Guid id) => (await Checklists(app).TemplateTreeAsync(id))!;

    private static IEnumerable<string> Titles(ChecklistGroup group) => group.Items.Select(i => i.Title);

    private static ChecklistItem Item(ChecklistRunTree tree, string title) => tree.Groups.SelectMany(g => g.Items).Single(i => i.Title == title);

    /// <summary>"Packliste": "Pass" without a section, then "Bad" (Zahnbürste, Duschgel) and "Kleidung" (T-Shirts).</summary>
    private static async Task<(Guid Template, Guid Bad, Guid Kleidung)> PackingListAsync(TestApp app)
    {
        var c = Checklists(app);
        var template = await c.CreateTemplateAsync(Privat, "Packliste");
        var parent = ChecklistParent.OfTemplate(template);
        var bad = (await c.AddSectionAsync(parent, "Bad"))!.Value;
        var kleidung = (await c.AddSectionAsync(parent, "Kleidung"))!.Value;
        await c.AddItemAsync(parent, null, "Pass");
        await c.AddItemAsync(parent, bad, "Zahnbürste");
        await c.AddItemAsync(parent, bad, "Duschgel");
        await c.AddItemAsync(parent, kleidung, "3× T-Shirt");
        return (template, bad, kleidung);
    }

    [Fact]
    public async Task Templates_and_runs_live_in_contexts_of_their_own_sections_and_points_in_their_parent()
    {
        await using var app = await CreateAsync();
        var privat = Assert.Single(await app.AllContexts.For(ChecklistContext.TypeName).ListAsync());
        Assert.Equal((Privat, "Privat"), (privat.Id, privat.Name));
        Assert.Equal(ChecklistContext.TypeName, app.Handlers.Get(ChecklistTemplate.TypeName).ContextType);
        Assert.Equal(ChecklistContext.TypeName, app.Handlers.Get(ChecklistRun.TypeName).ContextType);
        Assert.Null(app.Handlers.Get(ChecklistSection.TypeName).ContextType);
        Assert.Null(app.Handlers.Get(ChecklistItem.TypeName).ContextType);

        var (template, _, _) = await PackingListAsync(app);
        var tree = await TemplateAsync(app, template);
        Assert.Equal([null, "Bad", "Kleidung"], tree.Groups.Select(g => g.Section?.Title));
        Assert.Equal([["Pass"], ["Zahnbürste", "Duschgel"], ["3× T-Shirt"]], tree.Groups.Select(g => Titles(g).ToArray()));
    }

    [Fact]
    public async Task A_run_is_a_copy_of_the_template_that_later_changes_do_not_reach()
    {
        await using var app = await CreateAsync();
        var c = Checklists(app);
        var (template, bad, _) = await PackingListAsync(app);

        var id = (await c.StartRunAsync(template, "Packliste – Mallorca"))!.Value;
        await c.AddItemAsync(ChecklistParent.OfTemplate(template), bad, "Sonnencreme");
        await c.RenameTemplateAsync(template, "Packliste Strand");

        var run = await RunAsync(app, id);
        Assert.Equal(("Packliste – Mallorca", template, Privat), (run.Run.Title, run.Run.TemplateId, run.Run.ContextId));
        Assert.Equal([["Pass"], ["Zahnbürste", "Duschgel"], ["3× T-Shirt"]], run.Groups.Select(g => Titles(g).ToArray()));
        Assert.Equal((0, 4), (run.Checked, run.Total));
        // Linked point by point, section by section.
        var templateTree = await TemplateAsync(app, template);
        Assert.Equal(templateTree.Groups[1].Section!.Id, run.Groups[1].Section!.TemplateSectionId);
        Assert.Equal(templateTree.Groups[1].Items[0].Id, Item(run, "Zahnbürste").TemplateItemId);
        Assert.All(run.Groups.SelectMany(g => g.Items), i => Assert.NotNull(run.CounterpartOf(i)));

        var overview = await c.OverviewAsync(Privat);
        Assert.Equal([(id, 0, 4)], overview.Runs.Select(r => (r.Run.Id, r.Checked, r.Total)));
        Assert.Equal(["Packliste Strand"], overview.Templates.Select(t => t.Title));
    }

    [Fact]
    public async Task Points_are_done_skipped_or_open_and_a_tick_can_be_undone()
    {
        await using var app = await CreateAsync();
        var c = Checklists(app);
        var (template, _, _) = await PackingListAsync(app);
        var id = (await c.StartRunAsync(template, "Reise"))!.Value;
        var pass = Item(await RunAsync(app, id), "Pass");

        var before = await c.SetStateAsync(pass.Id, ChecklistStates.Done);
        Assert.Equal(new ChecklistTick(pass.Id, null, null), before);
        var done = Item(await RunAsync(app, id), "Pass");
        Assert.Equal((ChecklistStates.Done, true), (done.State, done.CheckedAt is not null));

        await c.SetStateAsync(pass.Id, ChecklistStates.Skipped);
        var tree = await RunAsync(app, id);
        Assert.Equal((ChecklistStates.Skipped, 1), (Item(tree, "Pass").State, tree.Checked)); // skipped counts as ticked off

        await c.UndoAsync([before!]);
        var open = Item(await RunAsync(app, id), "Pass");
        Assert.Equal((null, null), (open.State, open.CheckedAt));
    }

    [Fact]
    public async Task All_open_points_of_a_section_can_be_skipped_at_once()
    {
        await using var app = await CreateAsync();
        var c = Checklists(app);
        var (template, _, _) = await PackingListAsync(app);
        var id = (await c.StartRunAsync(template, "Reise"))!.Value;
        var tree = await RunAsync(app, id);
        await c.SetStateAsync(Item(tree, "Zahnbürste").Id, ChecklistStates.Done);

        var ticks = await c.SkipOpenAsync(id, tree.Groups[1].Section!.Id);
        Assert.Equal([Item(tree, "Duschgel").Id], ticks.Select(t => t.ItemId));
        tree = await RunAsync(app, id);
        Assert.Equal([ChecklistStates.Done, ChecklistStates.Skipped], tree.Groups[1].Items.Select(i => i.State));
        Assert.Null(Item(tree, "Pass").State); // other sections untouched

        await c.UndoAsync(ticks);
        Assert.Null(Item(await RunAsync(app, id), "Duschgel").State);
    }

    [Fact]
    public async Task A_point_added_to_a_run_goes_into_the_template_after_its_predecessor()
    {
        await using var app = await CreateAsync();
        var c = Checklists(app);
        var (template, bad, _) = await PackingListAsync(app);
        var id = (await c.StartRunAsync(template, "Reise"))!.Value;
        var runBad = (await RunAsync(app, id)).Groups[1].Section!.Id;
        // The template grew meanwhile, after the run's last point of the section.
        await c.AddItemAsync(ChecklistParent.OfTemplate(template), bad, "Kamm");

        var added = (await c.AddItemAsync(ChecklistParent.OfRun(id), runBad, "Sonnencreme", alsoInTemplate: true))!.Value;
        await c.AddItemAsync(ChecklistParent.OfRun(id), runBad, "Nur diesmal");

        Assert.Equal(["Zahnbürste", "Duschgel", "Sonnencreme", "Kamm"], Titles((await TemplateAsync(app, template)).Groups[1]));
        var run = await RunAsync(app, id);
        Assert.Equal(["Zahnbürste", "Duschgel", "Sonnencreme", "Nur diesmal"], Titles(run.Groups[1]));
        Assert.NotNull(run.CounterpartOf(Item(run, "Sonnencreme")));
        Assert.Null(run.CounterpartOf(Item(run, "Nur diesmal")));
        Assert.Equal(added, Item(run, "Sonnencreme").Id);
    }

    [Fact]
    public async Task A_section_added_to_a_run_is_made_in_the_template_too_and_linked()
    {
        await using var app = await CreateAsync();
        var c = Checklists(app);
        var (template, _, _) = await PackingListAsync(app);
        var id = (await c.StartRunAsync(template, "Reise"))!.Value;

        var section = (await c.AddSectionAsync(ChecklistParent.OfRun(id), "Strand", alsoInTemplate: true))!.Value;
        await c.AddItemAsync(ChecklistParent.OfRun(id), section, "Handtuch", alsoInTemplate: true);
        // A section only in the run: adopting a point into the template makes it there, after "Strand".
        var only = (await c.AddSectionAsync(ChecklistParent.OfRun(id), "Technik"))!.Value;
        var ladekabel = (await c.AddItemAsync(ChecklistParent.OfRun(id), only, "Ladekabel"))!.Value;
        Assert.True(await c.AdoptAsync(ladekabel));
        Assert.False(await c.AdoptAsync(ladekabel)); // has a counterpart now

        var templateTree = await TemplateAsync(app, template);
        Assert.Equal([null, "Bad", "Kleidung", "Strand", "Technik"], templateTree.Groups.Select(g => g.Section?.Title));
        Assert.Equal(["Handtuch"], Titles(templateTree.Groups[3]));
        Assert.Equal(["Ladekabel"], Titles(templateTree.Groups[4]));
        var run = await RunAsync(app, id);
        Assert.Equal(templateTree.Groups[4].Section!.Id, run.Groups[4].Section!.TemplateSectionId);
    }

    [Fact]
    public async Task A_point_of_a_run_changes_or_leaves_its_counterpart_in_the_template()
    {
        await using var app = await CreateAsync();
        var c = Checklists(app);
        var (template, _, _) = await PackingListAsync(app);
        var id = (await c.StartRunAsync(template, "Reise"))!.Value;
        var shirt = Item(await RunAsync(app, id), "3× T-Shirt");

        await c.UpdateItemAsync(shirt.Id, "5× T-Shirt", "die bunten");
        var run = await RunAsync(app, id);
        Assert.True(run.DiffersFromTemplate(Item(run, "5× T-Shirt")));
        Assert.Equal(["3× T-Shirt"], Titles((await TemplateAsync(app, template)).Groups[2])); // only the run

        Assert.True(await c.UpdateInTemplateAsync(shirt.Id));
        var counterpart = (await TemplateAsync(app, template)).Groups[2].Items.Single();
        Assert.Equal(("5× T-Shirt", "die bunten"), (counterpart.Title, counterpart.Note));
        var updated = await RunAsync(app, id);
        Assert.False(updated.DiffersFromTemplate(Item(updated, "5× T-Shirt")));

        Assert.True(await c.RemoveFromTemplateAsync(shirt.Id));
        Assert.Empty((await TemplateAsync(app, template)).Groups[2].Items);
        run = await RunAsync(app, id);
        Assert.Null(run.CounterpartOf(Item(run, "5× T-Shirt"))); // stays in the run; can be taken over again
        Assert.True(await c.AdoptAsync(shirt.Id));
    }

    [Fact]
    public async Task An_empty_run_can_be_saved_as_a_template_and_is_linked_to_it()
    {
        await using var app = await CreateAsync();
        var c = Checklists(app);
        var id = await c.CreateEmptyRunAsync(Privat, "Umzug");
        var kueche = (await c.AddSectionAsync(ChecklistParent.OfRun(id), "Küche", alsoInTemplate: true))!.Value; // no template: only the run
        await c.AddItemAsync(ChecklistParent.OfRun(id), kueche, "Kühlschrank abtauen", alsoInTemplate: true);
        await c.AddItemAsync(ChecklistParent.OfRun(id), null, "Nachsendeauftrag");
        await c.SetStateAsync(Item(await RunAsync(app, id), "Nachsendeauftrag").Id, ChecklistStates.Done);
        Assert.Null((await RunAsync(app, id)).Template);

        var template = (await c.SaveAsTemplateAsync(id, "Umzug"))!.Value;

        var templateTree = await TemplateAsync(app, template);
        Assert.Equal([["Nachsendeauftrag"], ["Kühlschrank abtauen"]], templateTree.Groups.Select(g => Titles(g).ToArray()));
        Assert.All(templateTree.Groups.SelectMany(g => g.Items), i => Assert.Null(i.State));
        var run = await RunAsync(app, id);
        Assert.Equal(template, run.Template?.Id);
        Assert.All(run.Groups.SelectMany(g => g.Items), i => Assert.False(run.DiffersFromTemplate(i)));
        Assert.All(run.Groups.SelectMany(g => g.Items), i => Assert.NotNull(run.CounterpartOf(i)));
        Assert.Equal(ChecklistStates.Done, Item(run, "Nachsendeauftrag").State);
    }

    [Fact]
    public async Task Closing_a_run_puts_it_into_the_trash_whole_and_its_points_go_once_it_left_the_trash()
    {
        await using var app = await CreateAsync();
        var c = Checklists(app);
        var trash = app.Services.GetRequiredService<TrashService>();
        var (template, _, _) = await PackingListAsync(app);
        var id = (await c.StartRunAsync(template, "Reise"))!.Value;
        await c.SetStateAsync(Item(await RunAsync(app, id), "Pass").Id, ChecklistStates.Done);

        Assert.True(await c.CloseRunAsync(id));
        Assert.Null(await c.RunTreeAsync(id));
        Assert.Empty((await c.OverviewAsync(Privat)).Runs);
        var entry = Assert.Single(await trash.ListAsync(ChecklistsModule.ModuleKey));
        Assert.Equal(("Lauf", "Reise", "Privat"), (entry.Kind, entry.Title, entry.Context));

        Assert.True((await trash.RestoreAsync(entry.Ref)).Restored);
        var back = await RunAsync(app, id);
        Assert.Equal((1, 4), (back.Checked, back.Total));

        await c.CloseRunAsync(id);
        var cleanup = app.Services.GetRequiredService<ChecklistCleanup>();
        app.Time.Advance(TrashService.Retention - TimeSpan.FromHours(1));
        Assert.Equal(0, await cleanup.RunAsync());
        app.Time.Advance(TimeSpan.FromHours(2));
        Assert.Equal(6, await cleanup.RunAsync()); // two sections, four points; the template's stay
        Assert.Equal(4, (await TemplateAsync(app, template)).Groups.Sum(g => g.Items.Count));
        Assert.Equal(0, await cleanup.RunAsync());
    }

    [Fact]
    public async Task The_cleanup_takes_points_of_a_template_out_of_the_trash_and_of_parents_that_do_not_exist()
    {
        await using var app = await CreateAsync();
        var c = Checklists(app);
        var cleanup = app.Services.GetRequiredService<ChecklistCleanup>();
        var (template, _, _) = await PackingListAsync(app);
        var other = await c.CreateTemplateAsync(Privat, "Andere");
        await c.AddItemAsync(ChecklistParent.OfTemplate(other), null, "Bleibt");
        // A point pushed for a run this server never saw (e.g. one gone for good).
        var stray = await app.PushOneAsync(new PushEnvelope(ChecklistItem.TypeName, Guid.CreateVersion7(), null, SyncTime.Now(app.Time), false, new JsonObject
        {
            ["templateId"] = null, ["runId"] = Guid.CreateVersion7().ToString(), ["sectionId"] = null, ["templateItemId"] = null,
            ["title"] = "Verwaist", ["note"] = null, ["position"] = 0, ["state"] = null, ["checkedAt"] = null,
        }));
        Assert.Equal(PushStatus.Accepted, stray.Status);
        Assert.Equal(1, await cleanup.RunAsync());

        await c.DeleteTemplateAsync(template);
        Assert.Equal(0, await cleanup.RunAsync()); // still in the trash
        app.Time.Advance(TrashService.Retention + TimeSpan.FromHours(1));
        Assert.Equal(6, await cleanup.RunAsync()); // two sections, four points
        Assert.Equal(["Bleibt"], (await TemplateAsync(app, other)).Groups.SelectMany(Titles));
        Assert.Equal(0, await cleanup.RunAsync());
    }

    [Fact]
    public async Task Deleting_a_template_keeps_its_runs()
    {
        await using var app = await CreateAsync();
        var c = Checklists(app);
        var (template, _, _) = await PackingListAsync(app);
        var id = (await c.StartRunAsync(template, "Reise"))!.Value;

        Assert.True(await c.DeleteTemplateAsync(template));
        var run = await RunAsync(app, id);
        Assert.Null(run.Template);
        Assert.Equal(4, run.Total);
        Assert.Null(await c.StartRunAsync(template, "Noch eine"));
        var entry = Assert.Single(await app.Services.GetRequiredService<TrashService>().ListAsync(ChecklistsModule.ModuleKey));
        Assert.Equal(("Vorlage", "Packliste"), (entry.Kind, entry.Title));
    }

    [Fact]
    public async Task Moving_a_template_to_another_context_leaves_its_runs_and_a_used_context_cannot_be_deleted()
    {
        await using var app = await CreateAsync();
        var c = Checklists(app);
        var contexts = app.AllContexts.For(ChecklistContext.TypeName);
        var arbeit = await contexts.CreateAsync("Arbeit");
        var (template, _, _) = await PackingListAsync(app);
        var id = (await c.StartRunAsync(template, "Reise"))!.Value;

        await c.MoveTemplateAsync(template, arbeit);
        Assert.Equal(arbeit, (await c.GetTemplateAsync(template))!.ContextId);
        Assert.Equal(Privat, (await c.GetRunAsync(id))!.ContextId);
        Assert.Equal(["Packliste"], (await c.OverviewAsync(arbeit)).Templates.Select(t => t.Title));
        Assert.False(await contexts.TryDeleteAsync(arbeit));
    }

    [Fact]
    public async Task Points_move_between_sections_and_sections_move_up_and_down()
    {
        await using var app = await CreateAsync();
        var c = Checklists(app);
        var (template, bad, kleidung) = await PackingListAsync(app);
        var tree = await TemplateAsync(app, template);
        var duschgel = tree.Groups[1].Items[1];

        await c.MoveItemAsync(duschgel.Id, kleidung, null, tree.Groups[2].Items[0].Id);
        await c.MoveSectionAsync(kleidung, -1);
        tree = await TemplateAsync(app, template);
        Assert.Equal([null, "Kleidung", "Bad"], tree.Groups.Select(g => g.Section?.Title));
        Assert.Equal(["Duschgel", "3× T-Shirt"], Titles(tree.Groups[1]));

        await c.MoveItemAsync(duschgel.Id, null, tree.Groups[0].Items[0].Id, null);
        await c.MoveSectionAsync(bad, -1);
        await c.MoveSectionAsync(bad, -1); // already first: nothing
        tree = await TemplateAsync(app, template);
        Assert.Equal([null, "Bad", "Kleidung"], tree.Groups.Select(g => g.Section?.Title));
        Assert.Equal(["Pass", "Duschgel"], Titles(tree.Groups[0]));

        // A section deleted with its points; a point whose section is gone shows above the first section.
        await c.DeleteSectionAsync(bad);
        tree = await TemplateAsync(app, template);
        Assert.Equal([null, "Kleidung"], tree.Groups.Select(g => g.Section?.Title));
        Assert.DoesNotContain("Zahnbürste", tree.Groups.SelectMany(Titles));
        var sections = tree.Groups.Where(g => g.Section is not null).Select(g => g.Section!).ToList();
        var regrouped = ChecklistsService.Group(sections, [.. tree.Groups.SelectMany(g => g.Items), Loose("x", Guid.CreateVersion7())]);
        Assert.Equal(["Pass", "Duschgel", "x"], Titles(regrouped[0]));
        Assert.Equal(["3× T-Shirt"], Titles(regrouped[1]));
    }

    private static ChecklistItem Loose(string title, Guid sectionId) => new() { Id = Guid.CreateVersion7(), Title = title, SectionId = sectionId, Position = 99 };

    private static readonly string Icon = Notes.Core.Ai.IconSvg.Mark(ShoppingIconSvgTests.Small);

    /// <summary>The server draws an icon (as the painter will): a write on the current version.</summary>
    private static async Task<SyncEntity> DrawAsync(TestApp app, string type, Guid id)
    {
        var stored = (await app.Sync.GetAsync(new EntityRef(type, id)))!;
        var result = (await app.Sync.PushAsync([new PushEnvelope(type, id, stored.Version, JsonFields.DateTime(stored.Data["modifiedAt"], "modifiedAt")!.Value.AddSeconds(1), false,
            new JsonObject { ["icon"] = Icon })], PushOrigin.Local)).Results.Single();
        Assert.Equal(PushStatus.Accepted, result.Status);
        await using var db = await app.Db.CreateDbContextAsync();
        return (await app.Handlers.Get(type).FindAsync(db, id, default))!;
    }

    [Fact]
    public async Task A_write_on_an_old_copy_of_a_template_keeps_its_icon_unless_it_renames_it()
    {
        await using var app = await CreateAsync();
        var id = await Checklists(app).CreateTemplateAsync(Privat, "Packliste");
        var old = (await Checklists(app).GetTemplateAsync(id))!;
        var drawn = await DrawAsync(app, ChecklistTemplate.TypeName, id);

        // An app that has not seen the icon moves the template (and sends the icon it knows: none).
        var moved = await app.PushOneAsync(new PushEnvelope(ChecklistTemplate.TypeName, id, old.Version, drawn.ModifiedAt.AddSeconds(1), false,
            new JsonObject { ["title"] = "Packliste", ["icon"] = null, ["position"] = 7 }));
        Assert.Equal((PushStatus.Conflict, ConflictWinner.Client), (moved.Status, moved.Winner));
        var template = (await Checklists(app).GetTemplateAsync(id))!;
        Assert.Equal((7.0, Icon), (template.Position, template.Icon));

        // Renamed on an old copy: the icon showed the old title and is drawn anew.
        await app.PushOneAsync(new PushEnvelope(ChecklistTemplate.TypeName, id, old.Version, template.ModifiedAt.AddSeconds(1), false,
            new JsonObject { ["title"] = "Packliste Strand", ["icon"] = null }));
        template = (await Checklists(app).GetTemplateAsync(id))!;
        Assert.Equal(("Packliste Strand", null), (template.Title, template.Icon));

        // A rejected icon on an old copy does not cost the rest of the write.
        var bad = await app.PushOneAsync(new PushEnvelope(ChecklistTemplate.TypeName, id, old.Version, template.ModifiedAt.AddSeconds(1), false,
            new JsonObject { ["title"] = "Packliste Strand", ["icon"] = "<svg><script/></svg>", ["position"] = 9 }));
        Assert.NotEqual(PushStatus.Rejected, bad.Status);
        Assert.Equal(9.0, (await Checklists(app).GetTemplateAsync(id))!.Position);
        // On the current version it is refused.
        var now = (await Checklists(app).GetTemplateAsync(id))!;
        Assert.Equal(PushStatus.Rejected, (await app.PushOneAsync(new PushEnvelope(ChecklistTemplate.TypeName, id, now.Version, now.ModifiedAt.AddSeconds(1), false,
            new JsonObject { ["icon"] = "<svg><script/></svg>" }))).Status);
    }

    [Fact]
    public async Task A_run_renamed_on_an_old_copy_keeps_the_icon_of_its_template()
    {
        await using var app = await CreateAsync();
        var id = await Checklists(app).CreateEmptyRunAsync(Privat, "Umzug");
        var old = (await Checklists(app).GetRunAsync(id))!;
        var drawn = await DrawAsync(app, ChecklistRun.TypeName, id);

        await app.PushOneAsync(new PushEnvelope(ChecklistRun.TypeName, id, old.Version, drawn.ModifiedAt.AddSeconds(1), false,
            new JsonObject { ["title"] = "Umzug Berlin", ["icon"] = null }));
        var run = (await Checklists(app).GetRunAsync(id))!;
        Assert.Equal(("Umzug Berlin", Icon), (run.Title, run.Icon));
    }

    [Theory]
    [InlineData(ChecklistTemplate.TypeName)]
    [InlineData(ChecklistRun.TypeName)]
    public async Task A_delete_on_an_old_copy_wins_by_last_write(string type)
    {
        await using var app = await CreateAsync();
        var c = Checklists(app);
        var id = type == ChecklistTemplate.TypeName ? await c.CreateTemplateAsync(Privat, "A") : await c.CreateEmptyRunAsync(Privat, "A");
        var oldVersion = (await app.Sync.GetAsync(new EntityRef(type, id)))!.Version;
        var drawn = await DrawAsync(app, type, id);

        // Made before the icon was drawn: the newer change stays.
        var older = await app.PushOneAsync(new PushEnvelope(type, id, oldVersion, drawn.ModifiedAt.AddSeconds(-1), true, null));
        Assert.Equal(ConflictWinner.Server, older.Winner);
        Assert.False((await app.Sync.GetAsync(new EntityRef(type, id)))!.Deleted);

        // Closed or deleted after it: gone, the icon does not bring it back.
        var newer = await app.PushOneAsync(new PushEnvelope(type, id, oldVersion, drawn.ModifiedAt.AddSeconds(1), true, null));
        Assert.Equal(ConflictWinner.Client, newer.Winner);
        Assert.True((await app.Sync.GetAsync(new EntityRef(type, id)))!.Deleted);
    }

    [Fact]
    public async Task A_refused_write_throws_instead_of_reporting_success()
    {
        await using var app = await CreateAsync();
        await Assert.ThrowsAsync<SyncRejectedException>(() => Checklists(app).CreateEmptyRunAsync(Guid.CreateVersion7(), "Ohne Kontext"));
        Assert.Empty((await Checklists(app).OverviewAsync(Privat)).Runs);
    }

    [Fact]
    public async Task Templates_are_ordered_by_hand()
    {
        await using var app = await CreateAsync();
        var c = Checklists(app);
        var a = await c.CreateTemplateAsync(Privat, "A");
        var b = await c.CreateTemplateAsync(Privat, "B");
        var d = await c.CreateTemplateAsync(Privat, "C");
        await c.ReorderTemplateAsync(d, null, a);
        await c.ReorderTemplateAsync(a, d, b);
        Assert.Equal(["C", "A", "B"], (await c.OverviewAsync(Privat)).Templates.Select(t => t.Title));
    }

    [Fact]
    public async Task The_sync_takes_points_of_exactly_one_parent_and_keeps_states_it_does_not_know()
    {
        await using var app = await CreateAsync();
        var t0 = new DateTime(2026, 12, 21, 9, 0, 0, DateTimeKind.Utc);
        JsonObject Point(Guid? template, Guid? run, string title = "Pass", string? state = null) => new()
        {
            ["templateId"] = template?.ToString(), ["runId"] = run?.ToString(), ["sectionId"] = null, ["templateItemId"] = null,
            ["title"] = title, ["note"] = null, ["position"] = 0, ["state"] = state, ["checkedAt"] = null,
        };
        PushEnvelope New(JsonObject data) => new(ChecklistItem.TypeName, Guid.CreateVersion7(), null, t0, false, data);

        Assert.Equal(PushStatus.Rejected, (await app.PushOneAsync(New(Point(null, null)))).Status);
        Assert.Equal(PushStatus.Rejected, (await app.PushOneAsync(New(Point(Guid.NewGuid(), Guid.NewGuid())))).Status);
        Assert.Equal(PushStatus.Rejected, (await app.PushOneAsync(New(Point(Guid.NewGuid(), null, title: "  ")))).Status);
        var tooLong = Point(Guid.NewGuid(), null);
        tooLong["note"] = new string('x', ChecklistLimits.MaxNoteLength + 1);
        Assert.Equal(PushStatus.Rejected, (await app.PushOneAsync(New(tooLong))).Status);

        // A run and a point of it made offline, in one push (parent first).
        var run = Guid.CreateVersion7();
        var later = New(Point(null, run, state: "later"));
        var response = await app.PushAsync(
            new PushEnvelope(ChecklistRun.TypeName, run, null, t0, false, new JsonObject { ["contextId"] = Privat.ToString(), ["templateId"] = null, ["title"] = "Offline", ["icon"] = null }),
            later);
        Assert.All(response.Results, r => Assert.Equal(PushStatus.Accepted, r.Status));
        var tree = await RunAsync(app, run);
        var item = Assert.Single(tree.Groups.Single().Items);
        Assert.Equal(("later", false, 0), (item.State, item.IsChecked, tree.Checked));
    }
}
