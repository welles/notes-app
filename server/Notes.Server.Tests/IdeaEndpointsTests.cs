using System.Net;
using System.Net.Http.Json;
using System.Text.Json.Nodes;
using Notes.Modules.Ideas;

namespace Notes.Server.Tests;

public sealed class IdeaEndpointsTests
{
    private static async Task PushAsync(HttpClient http, Guid id, long? baseVersion, string modifiedAt, JsonObject data)
    {
        var push = new JsonObject
        {
            ["changes"] = new JsonArray(new JsonObject
            {
                ["entityType"] = Idea.TypeName, ["id"] = id.ToString(), ["baseVersion"] = baseVersion, ["modifiedAt"] = modifiedAt, ["deleted"] = false, ["data"] = data,
            }),
        };
        var result = (await (await http.PostAsJsonAsync("/api/sync/push", push)).Content.ReadFromJsonAsync<JsonObject>())!["results"]![0]!;
        Assert.NotEqual("rejected", result["status"]!.GetValue<string>());
    }

    [Fact]
    public async Task Apps_read_the_history_and_bring_back_a_version()
    {
        await using var factory = new NotesWebFactory();
        var http = factory.CreateClient();
        var id = Guid.CreateVersion7();
        await PushAsync(http, id, null, "2026-12-14T08:00:00.000Z", new JsonObject
        {
            ["contextId"] = IdeaContext.DefaultId.ToString(), ["title"] = null, ["content"] = "erste Fassung", ["state"] = null, ["icon"] = null,
        });
        await PushAsync(http, id, 1, "2026-12-14T08:01:00.000Z", new JsonObject { ["content"] = "ganz anders, vom Handy" });

        var revisions = (await http.GetFromJsonAsync<JsonArray>($"/api/ideas/{id}/revisions"))!;
        Assert.Equal(["ganz anders, vom Handy", "erste Fassung"], revisions.Select(r => r!["content"]!.GetValue<string>()));
        Assert.Equal(["app", "app"], revisions.Select(r => r!["author"]!.GetValue<string>()));
        var first = revisions[1]!["id"]!.GetValue<string>();

        Assert.Equal(HttpStatusCode.NoContent, (await http.PostAsync($"/api/ideas/{id}/revisions/{first}/restore", null)).StatusCode);

        revisions = (await http.GetFromJsonAsync<JsonArray>($"/api/ideas/{id}/revisions"))!;
        Assert.Equal(["erste Fassung", "ganz anders, vom Handy", "erste Fassung"], revisions.Select(r => r!["content"]!.GetValue<string>()));
        Assert.Equal([3, 2, 1], revisions.Select(r => r!["seq"]!.GetValue<int>()));
    }

    [Fact]
    public async Task Unknown_ideas_and_versions_are_not_found()
    {
        await using var factory = new NotesWebFactory();
        var http = factory.CreateClient();
        Assert.Equal(HttpStatusCode.NotFound, (await http.GetAsync($"/api/ideas/{Guid.NewGuid()}/revisions")).StatusCode);
        Assert.Equal(HttpStatusCode.NotFound, (await http.PostAsync($"/api/ideas/{Guid.NewGuid()}/revisions/{Guid.NewGuid()}/restore", null)).StatusCode);
    }
}
