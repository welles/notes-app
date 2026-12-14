using System.Net.Http.Json;
using System.Text.Json.Nodes;

namespace Notes.Server.Tests;

/// <summary>Every published fixture must round-trip: unknown fields and enum values survive the server.</summary>
public sealed class ContractFixtureTests
{
    private static readonly (string Type, string Field)[] AddedLater = [("shopping.product", "icon"), ("ideas.idea", "assist")];

    /// <summary>Fields the server sets by its own clock (a value sent is ignored): only that they come back is checked.</summary>
    private static readonly (string Type, string Field)[] SetByServer = [("ideas.idea", "touchedAt")];

    /// <summary>
    /// Fields only the server writes (a client's push cannot set them, so they come back empty here); clients must still
    /// keep what they get (their own fixture tests).
    /// </summary>
    private static readonly (string Type, string Field)[] ServerOnly = [("ideas.idea", "suggestions")];

    /// <summary>Fields the server no longer knows: kept as unknown fields, but an explicit null of one is not stored.</summary>
    private static readonly (string Type, string Field)[] RemovedLater = [("shopping.item", "emoji"), ("shopping.product", "emoji")];

    public static TheoryData<string> Fixtures()
    {
        var data = new TheoryData<string>();
        foreach (var f in Directory.GetFiles(Path.Combine(AppContext.BaseDirectory, "fixtures"), "*.json", SearchOption.AllDirectories).Order())
            data.Add(Path.GetRelativePath(Path.Combine(AppContext.BaseDirectory, "fixtures"), f));
        return data;
    }

    [Theory]
    [MemberData(nameof(Fixtures))]
    public async Task Fixture_round_trips(string fixture)
    {
        var doc = JsonNode.Parse(await File.ReadAllTextAsync(Path.Combine(AppContext.BaseDirectory, "fixtures", fixture)))!.AsObject();
        var envelope = doc["envelope"]!.AsObject();
        var data = envelope["data"]!.AsObject();
        await using var factory = new NotesWebFactory();
        var http = factory.CreateClient();

        var push = new JsonObject
        {
            ["changes"] = new JsonArray(new JsonObject
            {
                ["entityType"] = envelope["entityType"]!.DeepClone(),
                ["id"] = envelope["id"]!.DeepClone(),
                ["baseVersion"] = null,
                ["modifiedAt"] = data["modifiedAt"]!.DeepClone(),
                ["deleted"] = envelope["deleted"]!.DeepClone(),
                ["data"] = data.DeepClone(),
            }),
        };
        var result = (await (await http.PostAsJsonAsync("/api/sync/push", push)).Content.ReadFromJsonAsync<JsonObject>())!["results"]![0]!;

        switch (doc["expect"]!.GetValue<string>())
        {
            case "rejected_unknown_type":
                Assert.Equal("rejected", result["status"]!.GetValue<string>());
                Assert.Equal("unknown_type", result["reason"]!.GetValue<string>());
                break;
            case "roundtrip":
                Assert.Equal("accepted", result["status"]!.GetValue<string>());
                // Startup publishes seeded contexts too: only the fixture's own entity.
                var pulled = (await http.GetFromJsonAsync<JsonObject>("/api/sync/changes?since=0"))!["changes"]!.AsArray()
                    .Single(c => c!["id"]!.GetValue<string>() == envelope["id"]!.GetValue<string>())!;
                Assert.Equal(envelope["deleted"]!.GetValue<bool>(), pulled["deleted"]!.GetValue<bool>());
                var expected = (JsonObject)data.DeepClone();
                var actual = (JsonObject)pulled["data"]!.DeepClone();
                expected.Remove("version");
                actual.Remove("version");
                // Fields added after the fixture was published come back empty; only these, anything else must match.
                foreach (var (type, key) in AddedLater)
                    if (envelope["entityType"]!.GetValue<string>() == type && !expected.ContainsKey(key) && actual[key] is null) actual.Remove(key);
                foreach (var (type, key) in RemovedLater)
                    if (envelope["entityType"]!.GetValue<string>() == type && expected.TryGetPropertyValue(key, out var old) && old is null && !actual.ContainsKey(key)) expected.Remove(key);
                foreach (var (type, key) in ServerOnly)
                    if (envelope["entityType"]!.GetValue<string>() == type)
                    {
                        Assert.Null(actual[key]);
                        expected.Remove(key);
                        actual.Remove(key);
                    }
                foreach (var (type, key) in SetByServer)
                    if (envelope["entityType"]!.GetValue<string>() == type)
                    {
                        Assert.NotNull(actual[key]);
                        (expected[key], actual[key]) = (null, null);
                    }
                Assert.Equal(Normalize(expected), Normalize(actual));
                break;
            default:
                throw new InvalidOperationException("Unknown expectation.");
        }
    }

    private static string Normalize(JsonObject o) =>
        new JsonObject(o.OrderBy(p => p.Key).Select(p => KeyValuePair.Create(p.Key, p.Value?.DeepClone()))).ToJsonString();
}
