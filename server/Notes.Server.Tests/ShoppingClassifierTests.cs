using System.Text.Json.Nodes;
using Microsoft.Extensions.Configuration;
using Notes.Core.Ai;
using Notes.Core.Sync;
using Notes.Modules.Shopping;

namespace Notes.Server.Tests;

public sealed class ShoppingClassifierTests
{
    /// <summary>Answers from a table; counts the questions. <see cref="During"/> runs while "the model thinks".</summary>
    private sealed class FakeAi(Dictionary<string, (string Category, string Emoji)> answers, bool enabled = true) : IStructuredAi
    {
        public List<string> Asked { get; } = [];
        public bool Enabled { get; } = enabled;
        public bool Available { get; set; } = enabled;
        public bool IsAvailable(AiOptions options) => Available;
        public Func<Task>? During { get; set; }

        public async Task<JsonObject?> AskAsync(string instructions, string input, JsonObject schema, AiOptions options, CancellationToken ct = default)
        {
            Asked.Add(input);
            if (During is { } during) await during();
            return answers.TryGetValue(input, out var a) ? new JsonObject { ["category"] = a.Category, ["emoji"] = a.Emoji } : null;
        }
    }

    [Fact]
    public async Task The_ai_fills_item_and_product_once()
    {
        var ai = new FakeAi(new() { ["Milch"] = ("dairy", "🥛") });
        await using var app = await TestApp.CreateProductionAsync(ai);
        var (id, _) = await app.Shopping.AddAsync("2 Milch");

        Assert.Equal(1, await app.Classifier.RunAsync());

        var item = (await app.Shopping.GetItemAsync(id))!;
        Assert.Equal(("dairy", "🥛", "2"), (item.Category, item.Emoji, item.Quantity));
        var product = (await app.Shopping.GetProductAsync("milch"))!;
        Assert.Equal(("dairy", "🥛"), (product.Category, product.Emoji));

        Assert.Equal(0, await app.Classifier.RunAsync());
        Assert.Single(ai.Asked);
    }

    [Fact]
    public async Task A_value_set_by_hand_is_kept_and_only_the_gap_is_filled()
    {
        var ai = new FakeAi(new() { ["Eier"] = ("dairy", "🥚") });
        await using var app = await TestApp.CreateProductionAsync(ai);
        var (id, _) = await app.Shopping.AddAsync("Eier");
        await app.Shopping.UpdateAsync((await app.Shopping.GetItemAsync(id))!, new ShoppingItemEdit("Eier", null, "breakfast", null, null));

        await app.Classifier.RunAsync();

        var item = (await app.Shopping.GetItemAsync(id))!;
        Assert.Equal(("breakfast", "🥚"), (item.Category, item.Emoji));
        Assert.Equal(("breakfast", "🥚"), ((await app.Shopping.GetProductAsync("Eier"))!.Category, (await app.Shopping.GetProductAsync("Eier"))!.Emoji));
    }

    [Fact]
    public async Task Without_ai_entries_still_get_what_the_product_knows()
    {
        var ai = new FakeAi([], enabled: false);
        await using var app = await TestApp.CreateProductionAsync(ai);
        var (first, _) = await app.Shopping.AddAsync("Brot");
        await app.Shopping.UpdateAsync((await app.Shopping.GetItemAsync(first))!, new ShoppingItemEdit("Brot", null, "bakery", "🍞", null));
        // An entry synced from a device that did not know the product yet.
        var id = Guid.CreateVersion7();
        await app.PushOneAsync(new(ShoppingItem.TypeName, id, null, app.Time.UtcNow, false, new JsonObject { ["name"] = "brot" }));

        Assert.Equal(1, await app.Classifier.RunAsync());

        var item = (await app.Shopping.GetItemAsync(id))!;
        Assert.Equal(("bakery", "🍞"), (item.Category, item.Emoji));
        Assert.Empty(ai.Asked);
    }

    [Fact]
    public async Task Failed_or_unusable_answers_are_retried_only_after_a_while()
    {
        var ai = new FakeAi(new() { ["Geschenk"] = ("toys", "a present") });
        await using var app = await TestApp.CreateProductionAsync(ai);
        var (id, _) = await app.Shopping.AddAsync("Geschenk");

        Assert.Equal(0, await app.Classifier.RunAsync());
        Assert.Equal(0, await app.Classifier.RunAsync());
        Assert.Single(ai.Asked);
        var item = (await app.Shopping.GetItemAsync(id))!;
        Assert.Equal((null, null), (item.Category, item.Emoji));

        app.Time.Advance(ShoppingClassifier.RetryAfter);
        await app.Classifier.RunAsync();
        Assert.Equal(2, ai.Asked.Count);
    }

    [Theory]
    [InlineData("🥛", "🥛")]
    [InlineData(" 🧑‍🍳 ", "🧑‍🍳")]
    [InlineData("milk 🥛", null)]
    [InlineData("", null)]
    [InlineData("!!!", null)]
    [InlineData("–", null)]
    [InlineData("Öl", null)]
    [InlineData("牛乳", null)]
    [InlineData("🥛🧀", null)]
    [InlineData("☕", "☕")]
    public void Emoji_answers_are_checked(string answer, string? expected) =>
        Assert.Equal(expected, ShoppingClassifier.Emoji(answer));

    [Fact]
    public void The_schema_offers_every_category_and_none()
    {
        var keys = ShoppingClassifier.Schema["properties"]!["category"]!["enum"]!.AsArray().Select(n => n!.GetValue<string>()).ToList();
        Assert.Equal([.. ShoppingCategories.All.Select(c => c.Key), "none"], keys);
    }

    [Fact]
    public async Task None_is_an_answer_and_is_not_asked_again()
    {
        var ai = new FakeAi(new() { ["Geschenkpapier"] = ("none", "🎁") });
        await using var app = await TestApp.CreateProductionAsync(ai);
        var (id, _) = await app.Shopping.AddAsync("Geschenkpapier");

        await app.Classifier.RunAsync();
        app.Time.Advance(ShoppingClassifier.RetryAfter * 3);
        await app.Classifier.RunAsync();

        Assert.Single(ai.Asked);
        var item = (await app.Shopping.GetItemAsync(id))!;
        Assert.Equal(("none", "🎁"), (item.Category, item.Emoji));
        Assert.Equal(0, ShoppingCategories.Order(item.Category));
    }

    [Fact]
    public async Task An_entry_deleted_while_asking_stays_deleted()
    {
        var ai = new FakeAi(new() { ["Milch"] = ("dairy", "🥛") });
        await using var app = await TestApp.CreateProductionAsync(ai);
        var (id, _) = await app.Shopping.AddAsync("Milch");
        ai.During = async () => await app.Shopping.DeleteItemAsync(id);

        Assert.Equal(0, await app.Classifier.RunAsync());

        Assert.NotNull((await app.Shopping.GetItemAsync(id))!.DeletedAt);
        Assert.Equal("dairy", (await app.Shopping.GetProductAsync("Milch"))!.Category);
    }

    [Fact]
    public async Task A_category_set_while_asking_is_kept()
    {
        var ai = new FakeAi(new() { ["Eier"] = ("dairy", "🥚") });
        await using var app = await TestApp.CreateProductionAsync(ai);
        var (id, _) = await app.Shopping.AddAsync("Eier");
        ai.During = async () =>
            await app.Shopping.UpdateAsync((await app.Shopping.GetItemAsync(id))!, new ShoppingItemEdit("Eier", null, "breakfast", null, null));

        await app.Classifier.RunAsync();

        var item = (await app.Shopping.GetItemAsync(id))!;
        Assert.Equal(("breakfast", "🥚"), (item.Category, item.Emoji));
        Assert.Equal("breakfast", (await app.Shopping.GetProductAsync("Eier"))!.Category);
    }

    [Fact]
    public async Task A_trip_completed_while_asking_is_not_undone()
    {
        var ai = new FakeAi(new() { ["Brot"] = ("bakery", "🍞") });
        await using var app = await TestApp.CreateProductionAsync(ai);
        var (id, _) = await app.Shopping.AddAsync("Brot");
        await app.Shopping.SetCheckedAsync((await app.Shopping.GetItemAsync(id))!, true);
        ai.During = async () => await app.Shopping.CompleteAsync(null);

        await app.Classifier.RunAsync();

        Assert.NotNull((await app.Shopping.GetItemAsync(id))!.DeletedAt);
        var product = (await app.Shopping.GetProductAsync("Brot"))!;
        Assert.Equal((1, "bakery"), (product.PurchaseCount, product.Category));
    }

    [Fact]
    public async Task An_older_offline_edit_still_wins_over_the_fill_in()
    {
        var ai = new FakeAi(new() { ["Käse"] = ("dairy", "🧀") });
        await using var app = await TestApp.CreateProductionAsync(ai);
        var (id, _) = await app.Shopping.AddAsync("Käse");
        var seen = (await app.Shopping.GetItemAsync(id))!;
        app.Time.Advance(TimeSpan.FromMinutes(1));
        var offlineEdit = app.Time.UtcNow; // made on the phone before the server filled anything in
        app.Time.Advance(TimeSpan.FromMinutes(1));

        await app.Classifier.RunAsync();
        await app.PushOneAsync(new(ShoppingItem.TypeName, id, seen.Version, offlineEdit, false,
            new JsonObject { ["category"] = "frozen", ["checkedAt"] = JsonFields.Value(offlineEdit) }));

        var item = (await app.Shopping.GetItemAsync(id))!;
        Assert.Equal(("frozen", "🧀"), (item.Category, item.Emoji));
        Assert.NotNull(item.CheckedAt);
    }

    [Fact]
    public async Task An_unavailable_ai_ends_the_questions_but_not_the_pass()
    {
        var ai = new FakeAi([]);
        await using var app = await TestApp.CreateProductionAsync(ai);
        var (first, _) = await app.Shopping.AddAsync("Brot");
        await app.Shopping.UpdateAsync((await app.Shopping.GetItemAsync(first))!, new ShoppingItemEdit("Brot", null, "bakery", "🍞", null));
        var known = Guid.CreateVersion7();
        await app.PushOneAsync(new(ShoppingItem.TypeName, known, null, app.Time.UtcNow, false, new JsonObject { ["name"] = "Brot" }));
        await app.Shopping.AddAsync("Apfel");
        await app.Shopping.AddAsync("Birne");
        ai.During = () => { ai.Available = false; return Task.CompletedTask; };

        await app.Classifier.RunAsync();

        Assert.Single(ai.Asked);
        Assert.Equal("bakery", (await app.Shopping.GetItemAsync(known))!.Category);
    }

    [Fact]
    public async Task A_category_from_an_entry_is_not_overruled_by_the_answer()
    {
        var ai = new FakeAi(new() { ["Eier"] = ("dairy", "🥚") });
        await using var app = await TestApp.CreateProductionAsync(ai);
        var id = Guid.CreateVersion7();
        await app.PushOneAsync(new(ShoppingItem.TypeName, id, null, app.Time.UtcNow, false, new JsonObject { ["name"] = "Eier", ["category"] = "breakfast" }));

        await app.Classifier.RunAsync();

        Assert.Equal(("breakfast", "🥚"), ((await app.Shopping.GetItemAsync(id))!.Category, (await app.Shopping.GetItemAsync(id))!.Emoji));
        Assert.Null((await app.Shopping.GetProductAsync("Eier"))!.Category);
    }

    [Fact]
    public async Task A_deleted_product_comes_back_without_its_old_values()
    {
        var ai = new FakeAi(new() { ["Erbsen"] = ("none", "🫛") });
        await using var app = await TestApp.CreateProductionAsync(ai);
        var productId = ShoppingText.ProductId("Erbsen");
        await app.PushOneAsync(new(ShoppingProduct.TypeName, productId, null, app.Time.UtcNow, true,
            new JsonObject { ["name"] = "Erbsen", ["category"] = "frozen", ["purchaseCount"] = 3 }));
        var id = Guid.CreateVersion7();
        app.Time.Advance(TimeSpan.FromSeconds(1));
        await app.PushOneAsync(new(ShoppingItem.TypeName, id, null, app.Time.UtcNow, false, new JsonObject { ["name"] = "Erbsen", ["category"] = "pantry" }));

        await app.Classifier.RunAsync();
        await app.Classifier.RunAsync();

        var product = (await app.Shopping.GetProductAsync("Erbsen"))!;
        Assert.Null(product.DeletedAt);
        Assert.Equal((null, "🫛", 0), (product.Category, product.Emoji, product.PurchaseCount));
        Assert.Equal("pantry", (await app.Shopping.GetItemAsync(id))!.Category);
    }

    [Fact]
    public async Task Choosing_no_category_is_remembered()
    {
        var ai = new FakeAi(new() { ["Kerzen"] = ("household", "🕯️") });
        await using var app = await TestApp.CreateProductionAsync(ai);
        var (id, _) = await app.Shopping.AddAsync("Kerzen");
        await app.Classifier.RunAsync();
        await app.Shopping.UpdateAsync((await app.Shopping.GetItemAsync(id))!, new ShoppingItemEdit("Kerzen", null, ShoppingCategories.None, "🕯️", null));

        app.Time.Advance(ShoppingClassifier.RetryAfter * 2);
        await app.Classifier.RunAsync();

        Assert.Equal(ShoppingCategories.None, (await app.Shopping.GetItemAsync(id))!.Category);
        Assert.Single(ai.Asked);
    }
}

/// <summary>The real client against a local stand-in for the API (never the real one).</summary>
public sealed class ClaudeStructuredAiTests
{
    private static readonly JsonObject Schema = new() { ["type"] = "object" };

    private static (ClaudeStructuredAi Ai, ManualTimeProvider Time) Create(string baseUrl)
    {
        var config = new ConfigurationBuilder().AddInMemoryCollection(new Dictionary<string, string?>
        {
            ["Notes:Ai:ApiKey"] = "test-key",
            ["Notes:Ai:BaseUrl"] = baseUrl,
        }).Build();
        var time = new ManualTimeProvider();
        return (new ClaudeStructuredAi(config, time, Microsoft.Extensions.Logging.Abstractions.NullLogger<ClaudeStructuredAi>.Instance), time);
    }

    private static int FreePort()
    {
        var l = new System.Net.Sockets.TcpListener(System.Net.IPAddress.Loopback, 0);
        l.Start();
        var port = ((System.Net.IPEndPoint)l.LocalEndpoint).Port;
        l.Stop();
        return port;
    }

    /// <summary>Answers every request with <paramref name="status"/> and <paramref name="body"/>; records the request bodies.</summary>
    private sealed class FakeApi : IDisposable
    {
        private readonly System.Net.HttpListener _listener = new();
        public List<string> Requests { get; } = [];
        public string Url { get; }

        public FakeApi(int status, string body)
        {
            Url = $"http://127.0.0.1:{FreePort()}/";
            _listener.Prefixes.Add(Url);
            _listener.Start();
            _ = Task.Run(async () =>
            {
                while (_listener.IsListening)
                {
                    System.Net.HttpListenerContext ctx;
                    try { ctx = await _listener.GetContextAsync(); } catch { return; }
                    using (var reader = new StreamReader(ctx.Request.InputStream)) lock (Requests) Requests.Add(reader.ReadToEnd());
                    ctx.Response.StatusCode = status;
                    ctx.Response.ContentType = "application/json";
                    var bytes = System.Text.Encoding.UTF8.GetBytes(body);
                    await ctx.Response.OutputStream.WriteAsync(bytes);
                    ctx.Response.Close();
                }
            });
        }

        public void Dispose() => _listener.Close();
    }

    [Fact]
    public async Task A_structured_answer_is_returned()
    {
        var text = System.Text.Json.JsonSerializer.Serialize("""{"category":"dairy","emoji":"🥛"}""");
        using var api = new FakeApi(200, $$$"""
            {"id":"msg_1","type":"message","role":"assistant","model":"claude-haiku-5-5",
             "content":[{"type":"text","text":{{{text}}}}],"stop_reason":"end_turn","stop_sequence":null,
             "usage":{"input_tokens":10,"output_tokens":5}}
            """);
        var (ai, _) = Create(api.Url);

        var answer = await ai.AskAsync("sort it", "Milch", Schema);

        Assert.Equal("dairy", answer?["category"]?.GetValue<string>());
        var request = JsonNode.Parse(Assert.Single(api.Requests))!;
        Assert.Equal(AiOptions.Quick.Model, request["model"]!.GetValue<string>());
        Assert.Equal("json_schema", request["output_config"]!["format"]!["type"]!.GetValue<string>());
    }

    [Fact]
    public async Task Model_effort_and_tokens_come_from_the_options()
    {
        using var api = new FakeApi(200, """
            {"id":"msg_1","type":"message","role":"assistant","model":"claude-opus-5-5",
             "content":[{"type":"thinking","thinking":"","signature":"x"},{"type":"text","text":"{\"svg\":\"<svg/>\"}"}],
             "stop_reason":"end_turn","stop_sequence":null,"usage":{"input_tokens":10,"output_tokens":5}}
            """);
        var (ai, _) = Create(api.Url);

        var answer = await ai.AskAsync("draw it", "Milch", Schema, new AiOptions("claude-opus-5-5", AiEffort.Medium, TimeSpan.FromSeconds(120), 16000));

        Assert.Equal("<svg/>", answer?["svg"]?.GetValue<string>());
        var request = JsonNode.Parse(Assert.Single(api.Requests))!;
        Assert.Equal("claude-opus-5-5", request["model"]!.GetValue<string>());
        Assert.Equal(16000, request["max_tokens"]!.GetValue<int>());
        Assert.Equal("medium", request["output_config"]!["effort"]!.GetValue<string>());
        Assert.Null(request["thinking"]); // cannot be switched off on Opus 5.5, so it is not sent
    }

    [Fact]
    public async Task A_key_error_pauses_without_further_calls()
    {
        using var api = new FakeApi(401, """{"type":"error","error":{"type":"authentication_error","message":"invalid x-api-key"}}""");
        var (ai, time) = Create(api.Url);

        Assert.Null(await ai.AskAsync("sort it", "Milch", Schema));
        Assert.False(ai.IsAvailable(AiOptions.Quick));
        Assert.Null(await ai.AskAsync("sort it", "Brot", Schema));
        Assert.Single(api.Requests);

        time.Advance(ClaudeStructuredAi.ConfigErrorPause);
        Assert.True(ai.IsAvailable(AiOptions.Quick));
    }

    [Fact]
    public async Task A_model_error_pauses_only_that_model_and_a_key_error_all()
    {
        var opus = new AiOptions("claude-opus-5-5", AiEffort.Medium, TimeSpan.FromSeconds(120), 16000);
        using (var api = new FakeApi(404, """{"type":"error","error":{"type":"not_found_error","message":"model: claude-opus-5-5"}}"""))
        {
            var (ai, _) = Create(api.Url);
            Assert.Null(await ai.AskAsync("draw it", "Milch", Schema, opus));
            Assert.False(ai.IsAvailable(opus));
            Assert.True(ai.IsAvailable(AiOptions.Quick));
        }
        using (var api = new FakeApi(429, """{"type":"error","error":{"type":"rate_limit_error","message":"slow down"}}"""))
        {
            var (ai, _) = Create(api.Url);
            Assert.Null(await ai.AskAsync("draw it", "Milch", Schema, opus));
            Assert.False(ai.IsAvailable(opus));
            Assert.True(ai.IsAvailable(AiOptions.Quick));
        }
        using (var api = new FakeApi(500, """{"type":"error","error":{"type":"api_error","message":"internal"}}"""))
        {
            var (ai, time) = Create(api.Url);
            Assert.Null(await ai.AskAsync("draw it", "Milch", Schema, opus));
            Assert.False(ai.IsAvailable(opus)); // no answer: briefly, so the painter does not count it against the product
            Assert.True(ai.IsAvailable(AiOptions.Quick));
            time.Advance(ClaudeStructuredAi.UnreachablePause);
            Assert.True(ai.IsAvailable(opus));
        }
        using (var api = new FakeApi(401, """{"type":"error","error":{"type":"authentication_error","message":"invalid x-api-key"}}"""))
        {
            var (ai, _) = Create(api.Url);
            Assert.Null(await ai.AskAsync("draw it", "Milch", Schema, opus));
            Assert.False(ai.IsAvailable(AiOptions.Quick));
        }
    }

    [Fact]
    public async Task An_unreachable_api_gives_no_answer_and_pauses_briefly()
    {
        var (ai, time) = Create($"http://127.0.0.1:{FreePort()}/");

        Assert.Null(await ai.AskAsync("sort it", "Milch", Schema));
        Assert.False(ai.IsAvailable(AiOptions.Quick));
        time.Advance(ClaudeStructuredAi.UnreachablePause);
        Assert.True(ai.IsAvailable(AiOptions.Quick));
    }
}
