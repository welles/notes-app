using System.Text.Json.Nodes;
using Notes.Core.Ai;
using Notes.Modules.Shopping;

namespace Notes.Server.Tests;

public sealed class ShoppingClassifierTests
{
    /// <summary>Answers from a table; counts the questions.</summary>
    private sealed class FakeAi(Dictionary<string, (string Category, string Emoji)> answers, bool enabled = true) : IStructuredAi
    {
        public List<string> Asked { get; } = [];
        public bool Enabled => enabled;

        public Task<JsonObject?> AskAsync(string instructions, string input, JsonObject schema, CancellationToken ct = default)
        {
            Asked.Add(input);
            return Task.FromResult(answers.TryGetValue(input, out var a)
                ? new JsonObject { ["category"] = a.Category, ["emoji"] = a.Emoji }
                : null);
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
    public void Emoji_answers_are_checked(string answer, string? expected) =>
        Assert.Equal(expected, ShoppingClassifier.Emoji(answer));

    [Fact]
    public void The_schema_offers_every_category_and_none()
    {
        var keys = ShoppingClassifier.Schema["properties"]!["category"]!["enum"]!.AsArray().Select(n => n!.GetValue<string>()).ToList();
        Assert.Equal([.. ShoppingCategories.All.Select(c => c.Key), "none"], keys);
    }
}
