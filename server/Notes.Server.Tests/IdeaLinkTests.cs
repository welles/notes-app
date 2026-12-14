using Microsoft.Extensions.DependencyInjection;
using Notes.Core.Web;
using Notes.Modules.Ideas;

namespace Notes.Server.Tests;

/// <summary>Links between ideas: "[[" search and the ideas shown as linked under an idea.</summary>
public sealed class IdeaLinkTests
{
    private static async Task<TestApp> CreateAsync()
    {
        var app = await TestApp.CreateProductionAsync();
        await app.AllContexts.PrepareAsync(assignColors: false);
        return app;
    }

    private static IdeasService Ideas(TestApp app) => app.Services.GetRequiredService<IdeasService>();

    private static async Task<Guid> NewAsync(TestApp app, string text)
    {
        app.Time.Advance(TimeSpan.FromSeconds(1));
        return await Ideas(app).CaptureAsync(IdeaContext.DefaultId, text);
    }

    private static string Link(Guid id, string title) => new ItemLink(ItemLink.Idea, id).ToMarkdown(title);

    [Fact]
    public async Task Search_finds_by_title_living_first_and_never_the_idea_itself()
    {
        await using var app = await CreateAsync();
        var garden = await NewAsync(app, "Gartenhaus bauen");
        var old = await NewAsync(app, "Garten umgraben");
        var other = await NewAsync(app, "Podcast");
        var self = await NewAsync(app, "Gartenparty");
        await Ideas(app).SetStateAsync(old, IdeaStates.Released);

        var found = await Ideas(app).SearchAsync("garten", self);
        Assert.Equal([garden, old], found.Select(i => i.Id));
        Assert.DoesNotContain(other, found.Select(i => i.Id));
    }

    [Fact]
    public async Task Linked_ideas_are_those_linked_to_then_those_linking_here()
    {
        await using var app = await CreateAsync();
        var podcast = await NewAsync(app, "Podcast");
        var garden = await NewAsync(app, "Garten");
        var gone = await NewAsync(app, "Weg");
        var text = $"Mit {Link(garden, "Garten")} und {Link(gone, "Weg")}";
        var idea = await NewAsync(app, text);
        var back = await NewAsync(app, $"Siehe {Link(idea, "Idee")}");
        var mentions = await NewAsync(app, $"Nur der Text idea:{idea:D}");
        await Ideas(app).DeleteAsync(gone);

        var linked = await Ideas(app).LinkedAsync(idea, text);
        Assert.Equal([garden, back], linked.Select(i => i.Id));
        Assert.DoesNotContain(podcast, linked.Select(i => i.Id));
        Assert.DoesNotContain(mentions, linked.Select(i => i.Id));
    }

    [Fact]
    public async Task Making_a_task_links_both_ways()
    {
        await using var app = await CreateAsync();
        var idea = await NewAsync(app, "Gartenhaus\nmit Fenstern");
        var tasks = app.Services.GetRequiredService<Notes.Modules.Tasks.TasksService>();
        var work = await app.AllContexts.For(Notes.Modules.Tasks.TaskContext.TypeName).CreateAsync("Arbeit");

        var task = await Ideas(app).MakeTaskAsync(idea, "Holz bestellen", work);
        Assert.NotNull(task);
        var made = (await tasks.GetAsync(task.Value))!;
        Assert.Equal(("Holz bestellen", work), (made.Title, made.ContextId));
        Assert.Equal([new ItemLink(ItemLink.Idea, idea)], ItemLink.In(made.Description));
        var content = (await Ideas(app).GetAsync(idea))!.Content;
        Assert.StartsWith("Gartenhaus\nmit Fenstern\n\nAufgabe: ", content);
        var items = await Ideas(app).LinkedItemsAsync(content);
        Assert.Equal(("Holz bestellen", false), (Assert.Single(items).Title, items[0].Done));
        Assert.Equal($"/tasks?task={task:D}", items[0].Link.Path);

        // An unknown context: the default one of tasks; no idea: nothing.
        var other = await Ideas(app).MakeTaskAsync(idea, "Streichen", Guid.CreateVersion7());
        Assert.Equal(Notes.Modules.Tasks.TaskContext.DefaultId, (await tasks.GetAsync(other!.Value))!.ContextId);
        Assert.Null(await Ideas(app).MakeTaskAsync(Guid.CreateVersion7(), "Nichts"));
    }

    [Fact]
    public async Task A_sticky_can_become_a_task()
    {
        await using var app = await CreateAsync();
        var actions = app.Services.GetRequiredService<Notes.Core.Capture.EntityActions>();
        var sticky = await actions.CaptureAsync(new Notes.Core.Capture.CaptureContent(null, "Reifen wechseln\nVor dem ersten Frost"), Notes.Core.Contexts.Context.DefaultId);
        var task = await actions.ConvertAsync(sticky, IdeasService.TaskTarget, deleteSource: true);
        var made = (await app.Services.GetRequiredService<Notes.Modules.Tasks.TasksService>().GetAsync(task.Id))!;
        Assert.Equal(("Reifen wechseln", "Vor dem ersten Frost", Notes.Modules.Tasks.TaskContext.DefaultId), (made.Title, made.Description, made.ContextId));
    }

    [Fact]
    public async Task No_task_without_room_for_its_line_or_with_a_long_name()
    {
        await using var app = await CreateAsync();
        var full = await NewAsync(app, new string('a', IdeaSyncHandler.MaxContentLength - 20));
        Assert.Null(await Ideas(app).MakeTaskAsync(full, "Holz"));
        var idea = await NewAsync(app, "Gartenhaus");
        Assert.Null(await Ideas(app).MakeTaskAsync(idea, new string('x', IdeasService.MaxTaskTitleLength + 1)));
        Assert.Empty(await app.Services.GetRequiredService<Notes.Modules.Tasks.TasksService>().ListOpenAsync(Notes.Modules.Tasks.TaskContext.DefaultId));
    }

    [Fact]
    public async Task Pages_with_their_own_field_have_no_shell_capture()
    {
        await using var app = await CreateAsync();
        var actions = app.Services.GetRequiredService<Notes.Core.Capture.EntityActions>();
        Assert.Null(actions.DefaultTargetFor(Notes.Modules.Tasks.TaskContext.TypeName));
        Assert.Null(actions.DefaultTargetFor(IdeaContext.TypeName));
    }
}
