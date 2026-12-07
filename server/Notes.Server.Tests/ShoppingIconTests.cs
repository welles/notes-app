using System.Text.Json.Nodes;
using Microsoft.EntityFrameworkCore;
using Notes.Core.Ai;
using Notes.Core.Sync;
using Notes.Modules.Shopping;

namespace Notes.Server.Tests;

public sealed class ShoppingIconSvgTests
{
    /// <summary>An icon as Claude Opus 5.5 drew it for "Milch" (prompt test).</summary>
    internal const string Milk = """<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 64 64"><defs><linearGradient id="a" x1="0" y1="0" x2="1" y2="0"><stop offset="0" stop-color="#ffffff"/><stop offset="1" stop-color="#dfe7f0"/></linearGradient><linearGradient id="c" x1="0" y1="0" x2="1" y2="0"><stop offset="0" stop-color="#3d8be0"/><stop offset="1" stop-color="#2a6cc0"/></linearGradient></defs><polygon points="20,16 32,16 44,16 44,9 20,9" fill="#e8eef5"/><rect x="20" y="5" width="24" height="5" rx="1.5" fill="#f4f7fb"/><polygon points="14,26 22,14 34,14 26,26" fill="url(#a)"/><rect x="14" y="38" width="12" height="16" fill="url(#c)"/><path d="M26 38 Q32 34 38 38 T50 38 V40 Q44 36 38 40 T26 40Z" fill="#ffffff" opacity=".6"/><ellipse cx="38" cy="47" rx="7" ry="4" fill="#ffffff"/><circle cx="35" cy="46" r="1.3" fill="#2a6cc0"/><path d="M14 58 h36 v0 a2 2 0 0 1 -2 2 h-32 a2 2 0 0 1 -2 -2z" fill="#9aa8b8"/></svg>""";

    /// <summary><see cref="Milk"/> as it is stored.</summary>
    internal static readonly string MilkClean = Milk.Replace("/>", " />");

    internal const string Small = """<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 64 64"><circle cx="32" cy="32" r="20" fill="#f5c542" /></svg>""";

    [Fact]
    public void A_drawn_icon_is_kept_and_canonical()
    {
        var clean = ShoppingIconSvg.Sanitize(Milk);
        Assert.Equal(MilkClean, clean);
        Assert.Equal(clean, ShoppingIconSvg.Sanitize(clean));
    }

    [Fact]
    public void Formatting_comments_and_size_are_dropped()
    {
        var svg = """
            <?xml version="1.0" encoding="UTF-8"?>
            <!-- a sun -->
            <svg width="64" height="64" viewBox="0,0,64,64" xmlns="http://www.w3.org/2000/svg">
              <g transform="translate(1 1) scale(0.9)">
                <circle cx="32" cy="32" r="20" fill="#f5c542"/>
              </g>
            </svg>
            """;
        Assert.Equal("""<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 64 64"><g transform="translate(1 1) scale(0.9)"><circle cx="32" cy="32" r="20" fill="#f5c542" /></g></svg>""",
            ShoppingIconSvg.Sanitize(svg));
    }

    [Theory]
    [InlineData("""<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 64 64"><script>alert(1)</script></svg>""")]
    [InlineData("""<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 64 64" onload="alert(1)"><circle r="1"/></svg>""")]
    [InlineData("""<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 64 64"><circle r="1" onclick="alert(1)"/></svg>""")]
    [InlineData("""<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 64 64"><style>circle{fill:red}</style></svg>""")]
    [InlineData("""<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 64 64"><circle r="1" style="fill:red"/></svg>""")]
    [InlineData("""<svg xmlns="http://www.w3.org/2000/svg" xmlns:xlink="http://www.w3.org/1999/xlink" viewBox="0 0 64 64"><a xlink:href="javascript:alert(1)"><circle r="9"/></a></svg>""")]
    [InlineData("""<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 64 64"><circle r="1" href="https://example.com/x"/></svg>""")]
    [InlineData("""<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 64 64"><image href="https://example.com/x.png" width="64" height="64"/></svg>""")]
    [InlineData("""<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 64 64"><circle r="1" fill="url(https://example.com/x.svg#a)"/></svg>""")]
    [InlineData("""<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 64 64"><circle r="1" fill="url('#a')"/></svg>""")]
    [InlineData("""<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 64 64"><circle r="1" transform="url(#a)"/></svg>""")]
    [InlineData("""<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 64 64"><circle r="1" fill="javascript:alert(1)"/></svg>""")]
    [InlineData("""<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 64 64"><circle r="1" fill="&lt;x&gt;"/></svg>""")]
    [InlineData("""<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 64 64"><foreignObject><div xmlns="http://www.w3.org/1999/xhtml">x</div></foreignObject></svg>""")]
    [InlineData("""<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 64 64"><text x="1" y="9">Milch</text></svg>""")]
    [InlineData("""<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 64 64"><filter id="f"/></svg>""")]
    [InlineData("""<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 64 64"><animate attributeName="r" to="9"/></svg>""")]
    [InlineData("""<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 64 64"><g>hello</g></svg>""")]
    [InlineData("""<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 64 64"><g><![CDATA[x]]></g></svg>""")]
    [InlineData("""<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 64 64"><svg viewBox="0 0 64 64"/></svg>""")]
    [InlineData("""<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 64 64"><circle r="1" id="a b"/></svg>""")]
    [InlineData("""<!DOCTYPE svg [<!ENTITY x SYSTEM "file:///etc/passwd">]><svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 64 64"><g id="&x;"/></svg>""")]
    [InlineData("""<!DOCTYPE svg [<!ENTITY a "aaaaaaaaaa"><!ENTITY b "&a;&a;&a;&a;&a;&a;&a;&a;">]><svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 64 64"/>""")]
    [InlineData("""<svg viewBox="0 0 64 64"><circle r="1"/></svg>""")] // no SVG namespace
    [InlineData("""<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 24 24"><circle r="1"/></svg>""")]
    [InlineData("""<svg xmlns="http://www.w3.org/2000/svg"><circle r="1"/></svg>""")]
    [InlineData("""<g xmlns="http://www.w3.org/2000/svg" viewBox="0 0 64 64"/>""")]
    [InlineData("""<html><svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 64 64"/></html>""")]
    [InlineData("""<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 64 64"><circle r="1"/>""")] // not well-formed
    [InlineData("""<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 64 64"/><svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 64 64"/>""")]
    [InlineData("""<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 64 64"><circle r="9" fill="url(#missing)"/></svg>""")]
    [InlineData("""<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 64 64"><defs><linearGradient id="a"/></defs></svg>""")] // draws nothing
    [InlineData("Milch")]
    [InlineData("")]
    public void Anything_else_is_refused(string svg) => Assert.Null(ShoppingIconSvg.Sanitize(svg));

    [Fact]
    public void Harmless_extras_are_dropped_and_the_drawing_kept()
    {
        var svg = """
            <svg xmlns="http://www.w3.org/2000/svg" xmlns:xlink="http://www.w3.org/1999/xlink" version="1.1" role="img" aria-label="Sonne" viewBox="0 0 64 64">
              <title>Sonne</title><desc>Eine <b>gelbe</b> Sonne</desc><metadata><rdf:RDF xmlns:rdf="http://www.w3.org/1999/02/22-rdf-syntax-ns#"/></metadata>
              <defs><radialGradient id="g" fr="0.1"><stop offset="0" stop-color="burlywood"/><stop offset="1" stop-color="rgba(255, 200, 0, 0.5)"/></radialGradient></defs>
              <circle cx="32" cy="32" r="20" fill="url(#g)" paint-order="stroke" class="sun" data-x="1"/>
            </svg>
            """;
        Assert.Equal("""<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 64 64"><defs><radialGradient id="g"><stop offset="0" stop-color="burlywood" /><stop offset="1" stop-color="rgba(255, 200, 0, 0.5)" /></radialGradient></defs><circle cx="32" cy="32" r="20" fill="url(#g)" /></svg>""",
            ShoppingIconSvg.Sanitize(svg));
    }

    [Theory]
    [InlineData("""<svg xmlns="http://www.w3.org/2000/svg" xmlns:xlink="http://www.w3.org/1999/xlink" viewBox="0 0 64 64"><circle r="9" xlink:href="#a"/></svg>""")]
    [InlineData("""<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 64 64"><circle r="9" clip-path="url(#c)"/></svg>""")]
    [InlineData("""<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 64 64"><circle r="9" src="x.png"/></svg>""")]
    [InlineData("""<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 64 64"><circle r="9" ONMOUSEOVER="x()"/></svg>""")]
    [InlineData("""<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 64 64"><circle r="9" fill="currentColor"/></svg>""")]
    [InlineData("""<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 64 64"><circle r="9" fill="hsl(10, 50%, 50%)"/></svg>""")]
    [InlineData("""<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 64 64"><circle r="9" fill="#ff000080"/></svg>""")]
    [InlineData("""<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 64 64"><circle r="9" fill="notacolour"/></svg>""")]
    [InlineData("""<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 64 64"><circle r="9" stroke="rgb(1 2 3)"/></svg>""")]
    [InlineData("""<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 64 64"><defs><linearGradient id="g"><stop offset="0" stop-color="none"/></linearGradient></defs><circle r="9" fill="url(#g)"/></svg>""")]
    public void Suspicious_attributes_and_other_colours_are_refused(string svg) => Assert.Null(ShoppingIconSvg.Sanitize(svg));

    [Fact]
    public void Transparent_is_written_the_way_every_renderer_knows()
    {
        var svg = """<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 64 64"><defs><linearGradient id="g"><stop offset="0" stop-color="#ff0000"/><stop offset="1" stop-color="transparent" stop-opacity="1"/></linearGradient></defs><circle r="9" fill="url(#g)" stroke="Transparent"/></svg>""";
        var clean = ShoppingIconSvg.Sanitize(svg);
        Assert.Equal("""<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 64 64"><defs><linearGradient id="g"><stop offset="0" stop-color="#ff0000" /><stop offset="1" stop-color="#000000" stop-opacity="0" /></linearGradient></defs><circle r="9" fill="url(#g)" stroke="none" /></svg>""", clean);
        Assert.Equal(clean, ShoppingIconSvg.Sanitize(clean));
    }

    [Fact]
    public void The_prompt_names_every_allowed_attribute()
    {
        // Gradients stay allowed (older icons use them) but the prompt asks for flat colours; the id is the painter's.
        string[] notAsked = ["fx", "fy", "id", "offset", "stop-color", "stop-opacity", "gradientUnits", "gradientTransform", "spreadMethod"];
        foreach (var attribute in ShoppingIconSvg.AllowedAttributes.Except(notAsked))
            Assert.Contains($" {attribute},", ShoppingIconPainter.Instructions.Replace("\n", " ").Replace(".", ","));
    }

    [Fact]
    public void Too_large_is_refused()
    {
        var circles = string.Concat(Enumerable.Repeat("""<circle cx="32" cy="32" r="20" fill="#f5c542"/>""", 200));
        Assert.Null(ShoppingIconSvg.Sanitize($"""<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 64 64">{circles}</svg>"""));
    }
}

public sealed class ShoppingIconPainterTests
{
    /// <summary>Draws from a table (null = fails); counts the drawings. <see cref="During"/> runs while "the model draws".</summary>
    private sealed class FakeAi(Dictionary<string, string?> icons) : IStructuredAi
    {
        public List<string> Asked { get; } = [];
        public List<AiOptions> Options { get; } = [];
        public bool Enabled => true;
        public bool Available { get; set; } = true;
        public bool IsAvailable(AiOptions options) => Available;
        public Func<Task>? During { get; set; }

        public async Task<JsonObject?> AskAsync(string instructions, string input, JsonObject schema, AiOptions options, CancellationToken ct = default)
        {
            // The classifier is not part of these tests: its questions get no answer.
            if (!schema["properties"]!.AsObject().ContainsKey("svg")) return null;
            Asked.Add(input);
            Options.Add(options);
            if (During is { } during) await during();
            if (Outage)
            {
                Available = false; // as the real one pauses after an API error
                return null;
            }
            return icons.GetValueOrDefault(input) is { } svg ? new JsonObject { ["svg"] = svg } : null;
        }

        /// <summary>The API gives no answer (down, rate limited, …).</summary>
        public bool Outage { get; set; }
    }

    [Fact]
    public async Task An_outage_costs_neither_attempts_nor_the_daily_cap()
    {
        var ai = new FakeAi(new() { ["Milch"] = Milk, ["Brot"] = Milk }) { Outage = true };
        await using var app = await TestApp.CreateProductionAsync(ai, new() { ["Notes:Ai:IconsPerDay"] = "2" });
        await app.Shopping.AddAsync("Milch");
        await app.Shopping.AddAsync("Brot");

        for (var hour = 0; hour < 12; hour++)
        {
            ai.Available = true; // the pause is over, the API still down
            Assert.Equal(0, await app.Painter.RunAsync());
            app.Time.Advance(TimeSpan.FromMinutes(59)); // same day throughout
        }
        Assert.Equal(12, ai.Asked.Count); // one question per pass: a paused AI ends the pass

        (ai.Outage, ai.Available) = (false, true);
        Assert.Equal(2, await app.Painter.RunAsync());
        Assert.NotNull((await app.Shopping.GetProductAsync("Milch"))!.Icon);
        Assert.NotNull((await app.Shopping.GetProductAsync("Brot"))!.Icon);
    }

    private static readonly string Milk = ShoppingIconSvgTests.Milk;
    private static readonly string Drawn = ShoppingIconSvg.Mark(ShoppingIconSvgTests.MilkClean);

    /// <summary>An icon in today's style (as the painter stores it).</summary>
    private static readonly string Current = ShoppingIconSvg.Mark(ShoppingIconSvgTests.Small);

    [Fact]
    public async Task An_icon_is_drawn_once_with_opus()
    {
        var ai = new FakeAi(new() { ["Milch"] = Milk });
        await using var app = await TestApp.CreateProductionAsync(ai);
        await app.Shopping.AddAsync("2 Milch");

        Assert.Equal(1, await app.Painter.RunAsync());
        Assert.Equal(Drawn, (await app.Shopping.GetProductAsync("milch"))!.Icon);

        app.Time.Advance(TimeSpan.FromDays(3));
        Assert.Equal(0, await app.Painter.RunAsync());
        await app.Shopping.AddAsync("Milch"); // still the same product
        Assert.Equal(0, await app.Painter.RunAsync());
        Assert.Single(ai.Asked);
        Assert.Equal(("claude-opus-5-5", AiEffort.Medium, 16000), (ai.Options[0].Model, ai.Options[0].Effort, ai.Options[0].MaxTokens));
    }

    [Fact]
    public async Task A_product_that_does_not_exist_yet_is_created()
    {
        var ai = new FakeAi(new() { ["Hafermilch"] = Milk });
        await using var app = await TestApp.CreateProductionAsync(ai);
        await app.PushOneAsync(new(ShoppingItem.TypeName, Guid.CreateVersion7(), null, app.Time.UtcNow, false, new JsonObject { ["name"] = "Hafermilch" }));

        await app.Painter.RunAsync();

        var product = (await app.Shopping.GetProductAsync("hafermilch"))!;
        Assert.Equal(("Hafermilch", Drawn, 0), (product.Name, product.Icon, product.PurchaseCount));
    }

    [Fact]
    public async Task Clearing_the_icon_has_it_drawn_again()
    {
        var ai = new FakeAi(new() { ["Milch"] = Milk });
        await using var app = await TestApp.CreateProductionAsync(ai);
        await app.Shopping.AddAsync("Milch");
        await app.Painter.RunAsync();

        ai.Asked.Clear();
        await app.Shopping.ClearIconAsync("Milch");
        Assert.Null((await app.Shopping.GetProductAsync("Milch"))!.Icon);

        Assert.Equal(1, await app.Painter.RunAsync());
        Assert.Equal(["Milch"], ai.Asked);
        Assert.Equal(Drawn, (await app.Shopping.GetProductAsync("Milch"))!.Icon);
    }

    [Fact]
    public async Task A_renamed_entry_gets_the_icon_of_its_new_name()
    {
        var ai = new FakeAi(new() { ["Milch"] = Milk, ["Sahne"] = ShoppingIconSvgTests.Small });
        await using var app = await TestApp.CreateProductionAsync(ai);
        var (id, _) = await app.Shopping.AddAsync("Milch");
        await app.Painter.RunAsync();

        await app.Shopping.UpdateAsync((await app.Shopping.GetItemAsync(id))!, new ShoppingItemEdit("Sahne", null, null, null));
        await app.Painter.RunAsync();

        Assert.Equal(["Milch", "Sahne"], ai.Asked);
        Assert.Equal(Drawn, (await app.Shopping.GetProductAsync("Milch"))!.Icon);
        Assert.Equal(Current, (await app.Shopping.GetProductAsync("Sahne"))!.Icon);
    }

    [Fact]
    public async Task An_icon_in_an_older_style_is_drawn_anew_once_its_product_is_on_the_list_after_those_without()
    {
        var ai = new FakeAi(new() { ["Milch"] = Milk, ["Brot"] = Milk });
        await using var app = await TestApp.CreateProductionAsync(ai);
        foreach (var name in new[] { "Milch", "Butter" })
            await app.PushOneAsync(new(ShoppingProduct.TypeName, ShoppingText.ProductId(name), null, app.Time.UtcNow, false, new JsonObject
            {
                ["name"] = name, ["purchaseCount"] = 0, ["icon"] = ShoppingIconSvgTests.Small,
            }));
        await app.Shopping.AddAsync("Milch");
        await app.Shopping.AddAsync("Brot");

        Assert.Equal(2, await app.Painter.RunAsync());
        Assert.Equal(["Brot", "Milch"], ai.Asked); // Butter is not on the list
        Assert.Equal(Drawn, (await app.Shopping.GetProductAsync("Milch"))!.Icon);
        Assert.True(ShoppingIconSvg.IsCurrent(Drawn));
        Assert.Equal(ShoppingIconSvgTests.Small, (await app.Shopping.GetProductAsync("Butter"))!.Icon);
        Assert.Equal(0, await app.Painter.RunAsync());
    }

    [Fact]
    public async Task An_entry_added_during_a_redraw_goes_first_and_redraws_take_half_the_day_at_most()
    {
        var ai = new FakeAi(new() { ["Milch"] = Milk, ["Butter"] = Milk, ["Käse"] = null, ["Brot"] = Milk });
        await using var app = await TestApp.CreateProductionAsync(ai, new() { ["Notes:Ai:IconsPerDay"] = "4" });
        foreach (var name in new[] { "Milch", "Butter", "Käse" })
        {
            await app.PushOneAsync(new(ShoppingProduct.TypeName, ShoppingText.ProductId(name), null, app.Time.UtcNow, false, new JsonObject
            {
                ["name"] = name, ["purchaseCount"] = 0, ["icon"] = ShoppingIconSvgTests.Small,
            }));
            await app.Shopping.AddAsync(name);
        }
        ai.During = async () =>
        {
            if (ai.Asked.Count == 1) await app.Shopping.AddAsync("Brot");
        };

        Assert.Equal(3, await app.Painter.RunAsync());
        Assert.Equal(["Milch", "Brot", "Butter"], ai.Asked); // Käse: two redraws of four a day
        Assert.Equal(ShoppingIconSvgTests.Small, (await app.Shopping.GetProductAsync("Käse"))!.Icon);

        app.Time.Advance(TimeSpan.FromDays(1));
        Assert.Equal(0, await app.Painter.RunAsync()); // fails: the old icon stays
        Assert.Equal(ShoppingIconSvgTests.Small, (await app.Shopping.GetProductAsync("Käse"))!.Icon);
        Assert.Equal(4, ai.Asked.Count);
    }

    [Fact]
    public void The_style_mark_keeps_the_icon_canonical()
    {
        Assert.False(ShoppingIconSvg.IsCurrent(ShoppingIconSvgTests.Small));
        Assert.Equal(Current, ShoppingIconSvg.Sanitize(Current));
        Assert.Equal(Current, ShoppingIconSvg.Mark(Current));
        var withId = ShoppingIconSvg.Sanitize(ShoppingIconSvgTests.Small.Replace("<svg ", "<svg id=\"x\" "))!;
        Assert.True(ShoppingIconSvg.IsCurrent(ShoppingIconSvg.Mark(withId)));
        Assert.DoesNotContain("id=\"x\"", ShoppingIconSvg.Mark(withId));
        Assert.Equal(ShoppingIconSvg.Mark(withId), ShoppingIconSvg.Sanitize(ShoppingIconSvg.Mark(withId)));
    }

    [Fact]
    public async Task A_failed_or_unusable_drawing_waits_before_the_next_try()
    {
        var ai = new FakeAi(new() { ["Milch"] = "<svg><script>alert(1)</script></svg>", ["Brot"] = null });
        await using var app = await TestApp.CreateProductionAsync(ai);
        await app.Shopping.AddAsync("Milch");
        await app.Shopping.AddAsync("Brot");

        Assert.Equal(0, await app.Painter.RunAsync());
        Assert.Equal(0, await app.Painter.RunAsync());
        Assert.Equal(["Milch", "Brot"], ai.Asked);
        Assert.Null((await app.Shopping.GetProductAsync("Milch"))!.Icon);

        app.Time.Advance(ShoppingIconPainter.RetryAfter);
        await app.Painter.RunAsync();
        Assert.Equal(4, ai.Asked.Count);
    }

    [Fact]
    public async Task A_product_that_cannot_be_drawn_waits_longer_each_time_and_is_given_up()
    {
        var ai = new FakeAi(new() { ["Brot"] = null });
        await using var app = await TestApp.CreateProductionAsync(ai);
        await app.Shopping.AddAsync("Brot");

        // 1 h, 2 h, 4 h, then no more.
        foreach (var hours in new[] { 1, 2, 4, 8, 16, 32 })
        {
            await app.Painter.RunAsync();
            app.Time.Advance(TimeSpan.FromHours(hours) - TimeSpan.FromMinutes(1));
            await app.Painter.RunAsync();
            app.Time.Advance(TimeSpan.FromMinutes(1));
        }
        Assert.Equal(ShoppingIconPainter.MaxAttempts, ai.Asked.Count);

        // Changed by hand (here: renamed in its spelling): worth another try.
        var product = (await app.Shopping.GetProductAsync("Brot"))!;
        await app.PushOneAsync(new(ShoppingProduct.TypeName, product.Id, product.Version, app.Time.UtcNow, false, new JsonObject { ["name"] = "BROT" }));
        await app.Painter.RunAsync();
        Assert.Equal(ShoppingIconPainter.MaxAttempts + 1, ai.Asked.Count);
    }

    [Fact]
    public async Task What_was_settled_while_others_were_drawn_is_not_drawn()
    {
        var ai = new FakeAi(new() { ["Milch"] = Milk, ["Brot"] = Milk, ["Eier"] = Milk });
        await using var app = await TestApp.CreateProductionAsync(ai);
        await app.Shopping.AddAsync("Milch");
        var (brot, _) = await app.Shopping.AddAsync("Brot");
        await app.Shopping.AddAsync("Eier");
        var eier = ShoppingText.ProductId("Eier");
        ai.During = async () =>
        {
            if (ai.Asked.Count != 1) return;
            await app.Shopping.DeleteItemAsync(brot);
            var p = (await app.Shopping.GetProductAsync("Eier"))!;
            await app.PushOneAsync(new(ShoppingProduct.TypeName, eier, p.Version, app.Time.UtcNow, false, new JsonObject { ["icon"] = Current }));
        };

        Assert.Equal(1, await app.Painter.RunAsync());
        Assert.Equal(["Milch"], ai.Asked);
    }

    [Fact]
    public async Task No_more_than_the_daily_cap_is_drawn()
    {
        var ai = new FakeAi(new() { ["Milch"] = Milk, ["Brot"] = null, ["Eier"] = Milk });
        await using var app = await TestApp.CreateProductionAsync(ai, new() { ["Notes:Ai:IconsPerDay"] = "2" });
        await app.Shopping.AddAsync("Milch");
        await app.Shopping.AddAsync("Brot");
        await app.Shopping.AddAsync("Eier");

        Assert.Equal(2, app.Painter.PerDay);
        await app.Painter.RunAsync();
        app.Time.Advance(ShoppingIconPainter.RetryAfter * 2);
        await app.Painter.RunAsync();
        Assert.Equal(["Milch", "Brot"], ai.Asked); // failed ones count too
        Assert.Null((await app.Shopping.GetProductAsync("Eier"))!.Icon);

        app.Time.Advance(TimeSpan.FromDays(1));
        await app.Painter.RunAsync();
        Assert.NotNull((await app.Shopping.GetProductAsync("Eier"))!.Icon);
    }

    [Fact]
    public async Task Deleted_entries_and_products_with_an_icon_are_not_drawn()
    {
        var ai = new FakeAi(new() { ["Milch"] = Milk });
        await using var app = await TestApp.CreateProductionAsync(ai);
        var (id, _) = await app.Shopping.AddAsync("Milch");
        await app.Shopping.DeleteItemAsync(id);
        var brot = ShoppingText.ProductId("Brot");
        await app.PushOneAsync(new(ShoppingProduct.TypeName, brot, null, app.Time.UtcNow, false, new JsonObject
        {
            ["name"] = "Brot", ["purchaseCount"] = 0, ["icon"] = Current,
        }));
        await app.Shopping.AddAsync("Brot");

        Assert.Equal(0, await app.Painter.RunAsync());
        Assert.Empty(ai.Asked);
    }

    [Fact]
    public async Task An_icon_set_while_drawing_is_kept()
    {
        var ai = new FakeAi(new() { ["Milch"] = Milk });
        await using var app = await TestApp.CreateProductionAsync(ai);
        await app.Shopping.AddAsync("Milch");
        var id = ShoppingText.ProductId("Milch");
        ai.During = async () =>
        {
            var p = (await app.Shopping.GetProductAsync("Milch"))!;
            await app.PushOneAsync(new(ShoppingProduct.TypeName, id, p.Version, app.Time.UtcNow, false, new JsonObject { ["icon"] = Current }));
        };

        Assert.Equal(0, await app.Painter.RunAsync());
        Assert.Equal(Current, (await app.Shopping.GetProductAsync("Milch"))!.Icon);
    }

    [Fact]
    public async Task An_entry_deleted_while_drawing_still_leaves_the_icon_on_its_product()
    {
        var ai = new FakeAi(new() { ["Milch"] = Milk });
        await using var app = await TestApp.CreateProductionAsync(ai);
        var (id, _) = await app.Shopping.AddAsync("Milch");
        ai.During = async () => await app.Shopping.DeleteItemAsync(id);

        Assert.Equal(1, await app.Painter.RunAsync());
        Assert.Equal(Drawn, (await app.Shopping.GetProductAsync("Milch"))!.Icon);
    }

    [Fact]
    public async Task Without_ai_nothing_is_drawn()
    {
        await using var app = await TestApp.CreateProductionAsync();
        await app.Shopping.AddAsync("Milch");
        Assert.Equal(0, await app.Painter.RunAsync());
    }
}

public sealed class ShoppingIconSyncTests
{
    private static readonly Guid Milk = ShoppingText.ProductId("Milch");

    private static JsonObject Product(string? icon, int count = 1) => new()
    {
        ["createdAt"] = "2026-11-20T12:00:00.000Z", ["name"] = "Milch", ["category"] = "dairy",
        ["purchaseCount"] = count, ["lastPurchasedAt"] = null, ["lastStoreId"] = null, ["icon"] = icon,
    };

    [Fact]
    public async Task The_icon_syncs_in_its_canonical_form()
    {
        await using var app = await TestApp.CreateProductionAsync();
        var spaced = ShoppingIconSvgTests.Small.Replace("><", ">\n  <");

        Assert.Equal(PushStatus.Accepted, (await app.PushOneAsync(new(ShoppingProduct.TypeName, Milk, null, app.Time.UtcNow, false, Product(spaced)))).Status);

        var pulled = (await app.PullAllAsync()).Single(e => e.Id == Milk);
        Assert.Equal(ShoppingIconSvg.Sanitize(spaced), pulled.Data!["icon"]!.GetValue<string>());
    }

    [Fact]
    public async Task A_bad_icon_is_rejected()
    {
        await using var app = await TestApp.CreateProductionAsync();
        var result = await app.PushOneAsync(new(ShoppingProduct.TypeName, Milk, null, app.Time.UtcNow, false,
            Product("""<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 64 64" onload="alert(1)"/>""")));
        Assert.Equal(PushStatus.Rejected, result.Status);
        Assert.Null(await app.Shopping.GetProductAsync("Milch"));
    }

    [Fact]
    public async Task A_stale_push_without_the_icon_keeps_it_and_an_old_client_leaves_it_alone()
    {
        await using var app = await TestApp.CreateProductionAsync();
        await app.PushOneAsync(new(ShoppingProduct.TypeName, Milk, null, app.Time.UtcNow, false, Product(null)));
        var seen = (await app.Shopping.GetProductAsync("Milch"))!.Version;
        app.Time.Advance(TimeSpan.FromMinutes(1));
        await app.PushOneAsync(new(ShoppingProduct.TypeName, Milk, seen, app.Time.UtcNow, false, new JsonObject { ["icon"] = ShoppingIconSvgTests.Small }));

        // An app that had not seen the icon yet counts a purchase on its old copy.
        app.Time.Advance(TimeSpan.FromMinutes(1));
        await app.PushOneAsync(new(ShoppingProduct.TypeName, Milk, seen, app.Time.UtcNow, false, Product(null, count: 2)));
        var product = (await app.Shopping.GetProductAsync("Milch"))!;
        Assert.Equal((2, ShoppingIconSvgTests.Small), (product.PurchaseCount, product.Icon));

        // An app that does not know the field yet.
        app.Time.Advance(TimeSpan.FromMinutes(1));
        await app.PushOneAsync(new(ShoppingProduct.TypeName, Milk, product.Version, app.Time.UtcNow, false, new JsonObject { ["purchaseCount"] = 3 }));
        Assert.Equal(ShoppingIconSvgTests.Small, (await app.Shopping.GetProductAsync("Milch"))!.Icon);
    }

    [Fact]
    public async Task An_old_copy_cannot_bring_back_an_icon_cleared_for_redrawing()
    {
        await using var app = await TestApp.CreateProductionAsync();
        await app.PushOneAsync(new(ShoppingProduct.TypeName, Milk, null, app.Time.UtcNow, false, Product(ShoppingIconSvgTests.Small)));
        var seen = (await app.Shopping.GetProductAsync("Milch"))!.Version;
        app.Time.Advance(TimeSpan.FromMinutes(1));
        await app.Shopping.ClearIconAsync("Milch");

        app.Time.Advance(TimeSpan.FromMinutes(1));
        await app.PushOneAsync(new(ShoppingProduct.TypeName, Milk, seen, app.Time.UtcNow, false, Product(ShoppingIconSvgTests.Small, count: 2)));

        var product = (await app.Shopping.GetProductAsync("Milch"))!;
        Assert.Equal((2, null), (product.PurchaseCount, product.Icon));
    }

    [Fact]
    public async Task An_old_copy_with_an_icon_no_longer_allowed_still_counts_its_purchase()
    {
        await using var app = await TestApp.CreateProductionAsync();
        await app.PushOneAsync(new(ShoppingProduct.TypeName, Milk, null, app.Time.UtcNow, false, Product(ShoppingIconSvgTests.Small)));
        var seen = (await app.Shopping.GetProductAsync("Milch"))!.Version;
        app.Time.Advance(TimeSpan.FromMinutes(1));
        await app.Shopping.ClearIconAsync("Milch");

        // The phone still has an icon from before the allowlist became stricter.
        app.Time.Advance(TimeSpan.FromMinutes(1));
        const string old = """<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 64 64"><circle r="9" fill="currentColor" /></svg>""";
        var result = await app.PushOneAsync(new(ShoppingProduct.TypeName, Milk, seen, app.Time.UtcNow, false, Product(old, count: 2)));

        Assert.NotEqual(PushStatus.Rejected, result.Status); // a conflict the phone wins
        var product = (await app.Shopping.GetProductAsync("Milch"))!;
        Assert.Equal((2, null), (product.PurchaseCount, product.Icon));
    }

    [Fact]
    public async Task A_stored_icon_the_allowlist_no_longer_takes_does_not_block_the_product()
    {
        await using var app = await TestApp.CreateProductionAsync();
        await app.PushOneAsync(new(ShoppingProduct.TypeName, Milk, null, app.Time.UtcNow, false, Product(ShoppingIconSvgTests.Small)));
        // As if it had been stored under an older, more lenient allowlist.
        const string old = """<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 64 64"><circle r="9" fill="currentColor" /></svg>""";
        await using (var db = await app.Db.CreateDbContextAsync())
        {
            var stored = await db.Set<ShoppingProduct>().SingleAsync();
            stored.Icon = old;
            await db.SaveChangesAsync();
        }
        var version = (await app.Shopping.GetProductAsync("Milch"))!.Version;

        // An app sends the whole product back, icon included; the web edits only one field.
        app.Time.Advance(TimeSpan.FromMinutes(1));
        Assert.Equal(PushStatus.Accepted, (await app.PushOneAsync(new(ShoppingProduct.TypeName, Milk, version, app.Time.UtcNow, false, Product(old, count: 2)))).Status);
        version = (await app.Shopping.GetProductAsync("Milch"))!.Version;
        app.Time.Advance(TimeSpan.FromMinutes(1));
        Assert.Equal(PushStatus.Accepted, (await app.PushOneAsync(new(ShoppingProduct.TypeName, Milk, version, app.Time.UtcNow, false, new JsonObject { ["purchaseCount"] = 3 }))).Status);
        Assert.Equal(old, (await app.Shopping.GetProductAsync("Milch"))!.Icon);

        // A new icon still has to pass.
        version = (await app.Shopping.GetProductAsync("Milch"))!.Version;
        app.Time.Advance(TimeSpan.FromMinutes(1));
        Assert.Equal(PushStatus.Rejected, (await app.PushOneAsync(new(ShoppingProduct.TypeName, Milk, version, app.Time.UtcNow, false,
            new JsonObject { ["icon"] = old.Replace("r=\"9\"", "r=\"8\"") }))).Status);
    }

    [Fact]
    public async Task A_current_push_with_null_clears_the_icon()
    {
        await using var app = await TestApp.CreateProductionAsync();
        await app.PushOneAsync(new(ShoppingProduct.TypeName, Milk, null, app.Time.UtcNow, false, Product(ShoppingIconSvgTests.Small)));
        var version = (await app.Shopping.GetProductAsync("Milch"))!.Version;
        app.Time.Advance(TimeSpan.FromMinutes(1));

        await app.PushOneAsync(new(ShoppingProduct.TypeName, Milk, version, app.Time.UtcNow, false, new JsonObject { ["icon"] = null }));

        Assert.Null((await app.Shopping.GetProductAsync("Milch"))!.Icon);
    }
}
