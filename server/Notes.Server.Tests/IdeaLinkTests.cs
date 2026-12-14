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
}
