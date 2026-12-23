using System.Net.Http.Json;
using System.Text.Json.Nodes;
using Notes.Core.Ai;
using Notes.Core.Sync;
using Notes.Modules.Shopping;

namespace Notes.Server.Tests;

public sealed class ShoppingTextTests
{
    [Theory]
    [InlineData("Milch", null, "Milch")]
    [InlineData("2 Milch", "2", "Milch")]
    [InlineData("2x Milch", "2x", "Milch")]
    [InlineData("500 g Hackfleisch", "500 g", "Hackfleisch")]
    [InlineData("500g Hack", "500g", "Hack")]
    [InlineData("1,5 l Wasser", "1,5 l", "Wasser")]
    [InlineData("3 Liter Milch", "3 Liter", "Milch")]
    [InlineData("1 Lachs", "1", "Lachs")]
    [InlineData("  10   Eier ", "10", "Eier")]
    [InlineData("7up", null, "7up")]
    [InlineData("2", null, "2")]
    [InlineData("200ml Schmand", "200ml", "Schmand")]
    [InlineData("2 EL Senf", "2 EL", "Senf")]
    [InlineData("3 Zehen Knoblauch", "3 Zehen", "Knoblauch")]
    [InlineData("2 Elstar", "2", "Elstar")]
    [InlineData("2 el Senf", "2 el", "Senf")]
    [InlineData("2 El Tony Mate", "2", "El Tony Mate")]
    public void Quantity_is_split_off_the_front(string input, string? quantity, string name) =>
        Assert.Equal((quantity, name), ShoppingText.Split(input));

    [Fact]
    public void Product_id_is_the_uuid5_of_the_normalised_name()
    {
        // Same value as Python's uuid.uuid5(namespace, "milch"): every platform must arrive at this id.
        Assert.Equal(Guid.Parse("d3410c5f-8e56-5ffa-8fb1-b52086ed98da"), ShoppingText.ProductId("Milch"));
        Assert.Equal(ShoppingText.ProductId("Milch"), ShoppingText.ProductId("  milch "));
        Assert.Equal(ShoppingText.ProductId("Grüner  Tee"), ShoppingText.ProductId("grüner tee"));
        Assert.NotEqual(ShoppingText.ProductId("Milch"), ShoppingText.ProductId("Hafermilch"));
    }

    [Fact]
    public void Product_ids_match_the_shared_cases()
    {
        var doc = JsonNode.Parse(File.ReadAllText(Path.Combine(AppContext.BaseDirectory, "shopping-product-ids.json")))!;
        Assert.Equal(ShoppingText.ProductNamespace, Guid.Parse(doc["namespace"]!.GetValue<string>()));
        foreach (var c in doc["cases"]!.AsArray())
        {
            var name = c!["name"]!.GetValue<string>();
            Assert.Equal(c["normalized"]!.GetValue<string>(), ShoppingText.Normalize(name));
            Assert.Equal(Guid.Parse(c["id"]!.GetValue<string>()), ShoppingText.ProductId(name));
        }
    }

    [Fact]
    public void Unknown_categories_count_as_none_and_none_comes_first()
    {
        Assert.Null(ShoppingCategories.Known("coffee-bar"));
        Assert.Equal("dairy", ShoppingCategories.Known("dairy"));
        Assert.True(ShoppingCategories.Order(null) < ShoppingCategories.Order("produce"));
        Assert.Equal(0, ShoppingCategories.Order("coffee-bar"));
    }
}

public sealed class QuantityInputTests
{
    [Theory]
    [InlineData(null, "", "")]
    [InlineData("2", "2", "")]
    [InlineData("200ml", "200", "ml")]
    [InlineData("1,5 l", "1,5", "l")]
    [InlineData("2x", "2", "x")]
    [InlineData("etwas", "", "etwas")]
    [InlineData("1/2 Bund", "", "1/2 Bund")]
    [InlineData("1 1/2 Tassen", "", "1 1/2 Tassen")]
    [InlineData("2-3", "", "2-3")]
    [InlineData("2 500 g Packung", "2", "500 g Packung")]
    public void A_stored_quantity_is_split_and_kept_if_left_alone(string? stored, string number, string unit)
    {
        var input = new QuantityInput(stored);
        Assert.Equal((number, unit), (input.Number, input.Unit));
        Assert.Equal(stored, input.Text);
        Assert.True(input.Valid);
    }

    [Theory]
    [InlineData("200", "ml", "200 ml")]
    [InlineData("0.5", "l", "0,5 l")]
    [InlineData("1.500", "g", "1500 g")]
    [InlineData(" 1.500 ", "g", "1500 g")]
    [InlineData("0.125", "l", "0,125 l")]
    [InlineData("1,0005", "l", "1,001 l")]
    [InlineData("3", "", "3")]
    [InlineData("", "", null)]
    [InlineData("", "etwas", "etwas")]
    [InlineData("2", "  große  Dosen ", "2 große Dosen")]
    public void Number_and_unit_become_one_text(string number, string unit, string? text)
    {
        var input = new QuantityInput("7 kg") { Number = number, Unit = unit };
        Assert.True(input.Valid);
        Assert.Equal(text, input.Text);
    }

    [Theory]
    [InlineData(null, "1", null)]
    [InlineData("1", "2", null)]
    [InlineData("200 ml", "201 ml", "199 ml")]
    [InlineData("1,5 l", "2 l", "1 l")]
    [InlineData("1.000 g", "1001 g", "999 g")]
    [InlineData("etwas", "1 etwas", null)]
    public void Plus_and_minus_step_to_whole_numbers_and_keep_the_unit(string? stored, string more, string? less)
    {
        var up = new QuantityInput(stored);
        up.More();
        Assert.Equal(more, up.Text);

        var down = new QuantityInput(stored);
        Assert.Equal(less is not null, down.CanLess);
        if (less is null) return;
        down.Less();
        Assert.Equal(less, down.Text);
    }

    [Theory]
    [InlineData("1/2 Bund")]
    [InlineData("2-3")]
    public void An_amount_that_is_all_unit_has_no_steps(string stored)
    {
        var input = new QuantityInput(stored);
        Assert.False(input.CanMore);
        Assert.False(input.CanLess);
    }

    [Theory]
    [InlineData("0")]
    [InlineData("100000")]
    [InlineData("abc")]
    public void Other_numbers_are_invalid(string number) => Assert.False(new QuantityInput(null) { Number = number }.Valid);

    [Fact]
    public void A_number_far_too_large_has_no_plus() => Assert.False(new QuantityInput(null) { Number = "9999999999" }.CanMore);
}

public sealed class ShoppingServiceTests
{
    [Fact]
    public async Task Adding_creates_the_product_and_does_not_list_it_twice()
    {
        await using var app = await TestApp.CreateProductionAsync();
        var (id, existed) = await app.Shopping.AddAsync("2 Milch");
        Assert.False(existed);

        var item = (await app.Shopping.GetItemAsync(id))!;
        Assert.Equal(("Milch", "2"), (item.Name, item.Quantity));
        Assert.Null(item.Category);
        Assert.NotNull(await app.Shopping.GetProductAsync("milch"));

        var again = await app.Shopping.AddAsync("milch");
        Assert.Equal((id, true), again);
        Assert.Single(await app.Shopping.ListItemsAsync());
    }

    [Fact]
    public async Task A_known_product_brings_its_name_and_category()
    {
        await using var app = await TestApp.CreateProductionAsync();
        var (id, _) = await app.Shopping.AddAsync("Milch");
        var item = (await app.Shopping.GetItemAsync(id))!;
        await app.Shopping.UpdateAsync(item, new ShoppingItemEdit("Milch", null, "dairy", null));
        await app.Shopping.DeleteItemAsync(id);

        var (next, _) = await app.Shopping.AddAsync("milch");

        var added = (await app.Shopping.GetItemAsync(next))!;
        Assert.Equal(("Milch", "dairy"), (added.Name, added.Category));
    }

    [Fact]
    public async Task Editing_an_old_entry_does_not_undo_what_the_product_learned()
    {
        await using var app = await TestApp.CreateProductionAsync();
        var (a, _) = await app.Shopping.AddAsync("Milch");
        await app.Shopping.SetCheckedAsync((await app.Shopping.GetItemAsync(a))!, true);
        var (b, _) = await app.Shopping.AddAsync("Milch");
        await app.Shopping.UpdateAsync((await app.Shopping.GetItemAsync(b))!, new ShoppingItemEdit("Milch", null, "dairy", null));

        var old = (await app.Shopping.GetItemAsync(a))!;
        await app.Shopping.UpdateAsync(old, new ShoppingItemEdit(old.Name, "3", old.Category, old.StoreId));

        Assert.Equal("dairy", (await app.Shopping.GetProductAsync("Milch"))!.Category);
    }

    [Fact]
    public async Task Names_starting_with_a_number_survive_suggestions_and_renaming()
    {
        await using var app = await TestApp.CreateProductionAsync();
        var (id, _) = await app.Shopping.AddAsync("7 Up", split: false);
        Assert.Equal(("7 Up", null), ((await app.Shopping.GetItemAsync(id))!.Name, (await app.Shopping.GetItemAsync(id))!.Quantity));

        await app.Shopping.UpdateAsync((await app.Shopping.GetItemAsync(id))!, new ShoppingItemEdit(" 4  Käse ", null, null, null));
        Assert.Equal("4 Käse", (await app.Shopping.GetItemAsync(id))!.Name);
    }

    [Fact]
    public async Task Adding_again_with_a_quantity_updates_the_waiting_entry()
    {
        await using var app = await TestApp.CreateProductionAsync();
        var (id, _) = await app.Shopping.AddAsync("Milch");
        Assert.Equal((id, true), await app.Shopping.AddAsync("3 Milch"));
        Assert.Equal("3", (await app.Shopping.GetItemAsync(id))!.Quantity);
    }

    [Fact]
    public async Task Deleting_works_after_a_change_on_another_device()
    {
        await using var app = await TestApp.CreateProductionAsync();
        var (id, _) = await app.Shopping.AddAsync("Milch");
        await app.Shopping.SetCheckedAsync((await app.Shopping.GetItemAsync(id))!, true);

        Assert.Equal(PushStatus.Accepted, (await app.Shopping.DeleteItemAsync(id))!.Status);
        Assert.Empty(await app.Shopping.ListItemsAsync());
    }

    [Fact]
    public async Task Shops_are_reordered_in_one_push()
    {
        await using var app = await TestApp.CreateProductionAsync();
        var a = await app.Shopping.CreateStoreAsync("Edeka");
        var b = await app.Shopping.CreateStoreAsync("Aldi");
        var before = await app.Sync.GetLatestVersionAsync();

        await app.Shopping.ReorderStoresAsync([b, a]);

        Assert.Equal([b, a], (await app.Shopping.ListStoresAsync()).Select(s => s.Id));
        Assert.Equal(2, (await app.Sync.PullAsync(before, 500)).Changes.Count);
    }

    [Theory]
    [InlineData("shopping.item", """{"name":""}""")]
    [InlineData("shopping.item", """{"name":null}""")]
    [InlineData("shopping.item", """{"name":"x","storeId":"nope"}""")]
    [InlineData("shopping.item", """{"name":"x","checkedAt":"gestern"}""")]
    [InlineData("shopping.product", """{"name":"x","purchaseCount":2.5}""")]
    [InlineData("shopping.product", """{"name":"x","purchaseCount":-1}""")]
    [InlineData("shopping.store", """{"name":"  "}""")]
    [InlineData("shopping.item", """{}""")]
    [InlineData("shopping.item", """{"checkedAt":"2026-12-05T08:00:00.000Z"}""")]
    [InlineData("shopping.product", """{"purchaseCount":1}""")]
    [InlineData("shopping.store", """{"color":"blue"}""")]
    public async Task Invalid_data_is_rejected(string type, string json)
    {
        await using var app = await TestApp.CreateProductionAsync();
        var result = await app.PushOneAsync(new PushEnvelope(type, Guid.CreateVersion7(), null, app.Time.UtcNow, false, JsonNode.Parse(json)!.AsObject()));
        Assert.Equal(PushStatus.Rejected, result.Status);
        Assert.StartsWith(RejectReasons.InvalidData, result.Reason);
    }

    [Fact]
    public async Task A_rejected_create_leaves_nothing_behind()
    {
        await using var app = await TestApp.CreateProductionAsync();
        var id = Guid.CreateVersion7();
        await app.PushOneAsync(new PushEnvelope(ShoppingItem.TypeName, id, null, app.Time.UtcNow, false, []));

        var r = await app.PushOneAsync(new PushEnvelope(ShoppingItem.TypeName, id, null, app.Time.UtcNow.AddSeconds(1), true, []));

        Assert.Equal(PushStatus.Rejected, r.Status);
        Assert.Null(await app.Shopping.GetItemAsync(id));
    }

    [Fact]
    public async Task Concurrent_edits_are_last_write_wins_without_copies()
    {
        await using var app = await TestApp.CreateProductionAsync();
        var (id, _) = await app.Shopping.AddAsync("Milch");
        var v = (await app.Shopping.GetItemAsync(id))!.Version;
        await app.PushOneAsync(new PushEnvelope(ShoppingItem.TypeName, id, v, app.Time.UtcNow.AddSeconds(1), false, new JsonObject { ["quantity"] = "1" }));

        var r = await app.PushOneAsync(new PushEnvelope(ShoppingItem.TypeName, id, v, app.Time.UtcNow.AddSeconds(2), false, new JsonObject { ["quantity"] = "2" }));

        Assert.Equal(PushStatus.Conflict, r.Status);
        Assert.Null(r.ConflictCopy);
        Assert.Equal("2", (await app.Shopping.GetItemAsync(id))!.Quantity);
        Assert.Single(await app.Shopping.ListItemsAsync());
    }

    [Fact]
    public async Task An_app_editing_an_old_copy_does_not_clear_the_filled_in_category()
    {
        await using var app = await TestApp.CreateProductionAsync();
        var (id, _) = await app.Shopping.AddAsync("Quark");
        var seen = (await app.Shopping.GetItemAsync(id))!;
        await app.Shopping.UpdateAsync(seen, new ShoppingItemEdit("Quark", null, "dairy", null));

        // The app sends the whole entry as it knew it: no category yet.
        await app.PushOneAsync(new PushEnvelope(ShoppingItem.TypeName, id, seen.Version, app.Time.UtcNow.AddSeconds(1), false, new JsonObject
        {
            ["name"] = "Quark", ["quantity"] = "2", ["category"] = null, ["storeId"] = null, ["checkedAt"] = null,
        }));

        var item = (await app.Shopping.GetItemAsync(id))!;
        Assert.Equal(("2", "dairy"), (item.Quantity, item.Category));
    }

    [Fact]
    public async Task An_app_renaming_an_old_copy_does_not_keep_the_old_category()
    {
        await using var app = await TestApp.CreateProductionAsync();
        var (id, _) = await app.Shopping.AddAsync("Quark");
        var seen = (await app.Shopping.GetItemAsync(id))!;
        await app.Shopping.UpdateAsync(seen, new ShoppingItemEdit("Quark", null, "dairy", null));

        // Renamed in the app before the filled-in values for "Quark" arrived there: they do not fit the new name.
        await app.PushOneAsync(new PushEnvelope(ShoppingItem.TypeName, id, seen.Version, app.Time.UtcNow.AddSeconds(1), false, new JsonObject
        {
            ["name"] = "Schrauben", ["quantity"] = null, ["category"] = null, ["storeId"] = null, ["checkedAt"] = null,
        }));

        var item = (await app.Shopping.GetItemAsync(id))!;
        Assert.Equal(("Schrauben", null), (item.Name, item.Category));
    }

    [Fact]
    public async Task Only_spelling_changed_on_an_old_copy_keeps_the_category()
    {
        await using var app = await TestApp.CreateProductionAsync();
        var (id, _) = await app.Shopping.AddAsync("Quark");
        var seen = (await app.Shopping.GetItemAsync(id))!;
        await app.Shopping.UpdateAsync(seen, new ShoppingItemEdit("Quark", null, "dairy", null));

        // Same product (case and spaces only): the filled-in values still fit.
        await app.PushOneAsync(new PushEnvelope(ShoppingItem.TypeName, id, seen.Version, app.Time.UtcNow.AddSeconds(1), false, new JsonObject
        {
            ["name"] = " quark ", ["quantity"] = null, ["category"] = null, ["storeId"] = null, ["checkedAt"] = null,
        }));

        var item = (await app.Shopping.GetItemAsync(id))!;
        Assert.Equal("dairy", item.Category);
    }

    [Fact]
    public async Task An_old_copy_with_the_name_before_a_rename_elsewhere_does_not_keep_the_new_category()
    {
        await using var app = await TestApp.CreateProductionAsync();
        var (id, _) = await app.Shopping.AddAsync("Quark");
        var seen = (await app.Shopping.GetItemAsync(id))!;
        // Renamed on the web, with values for the new name.
        await app.Shopping.UpdateAsync(seen, new ShoppingItemEdit("Schrauben", null, "household", null));

        // The app still has "Quark" and wins last-write-wins: the values of "Schrauben" do not fit, the AI fills in.
        await app.PushOneAsync(new PushEnvelope(ShoppingItem.TypeName, id, seen.Version, app.Time.UtcNow.AddSeconds(1), false, new JsonObject
        {
            ["name"] = "Quark", ["quantity"] = null, ["category"] = null, ["storeId"] = null, ["checkedAt"] = null,
        }));

        var item = (await app.Shopping.GetItemAsync(id))!;
        Assert.Equal(("Quark", null), (item.Name, item.Category));
    }

    [Fact]
    public async Task Renaming_onto_a_known_product_takes_its_values_and_keeps_them()
    {
        await using var app = await TestApp.CreateProductionAsync();
        var (milk, _) = await app.Shopping.AddAsync("Milch");
        await app.Shopping.UpdateAsync((await app.Shopping.GetItemAsync(milk))!, new ShoppingItemEdit("Milch", null, "dairy", null));
        var (typo, _) = await app.Shopping.AddAsync("Mlich");

        await app.Shopping.UpdateAsync((await app.Shopping.GetItemAsync(typo))!, new ShoppingItemEdit("Milch", null, null, null));

        Assert.Equal("dairy", (await app.Shopping.GetItemAsync(typo))!.Category);
        Assert.Equal("dairy", (await app.Shopping.GetProductAsync("Milch"))!.Category);
    }

    [Fact]
    public async Task Clearing_while_renaming_only_clears_the_entry()
    {
        await using var app = await TestApp.CreateProductionAsync();
        var (milk, _) = await app.Shopping.AddAsync("Milch");
        await app.Shopping.UpdateAsync((await app.Shopping.GetItemAsync(milk))!, new ShoppingItemEdit("Milch", null, "dairy", null));
        var (typo, _) = await app.Shopping.AddAsync("Mlich");
        await app.Shopping.UpdateAsync((await app.Shopping.GetItemAsync(typo))!, new ShoppingItemEdit("Mlich", null, "frozen", null));

        await app.Shopping.UpdateAsync((await app.Shopping.GetItemAsync(typo))!, new ShoppingItemEdit("Milch", null, null, null));

        Assert.Null((await app.Shopping.GetItemAsync(typo))!.Category);
        Assert.Equal("dairy", (await app.Shopping.GetProductAsync("Milch"))!.Category);
    }

    [Fact]
    public async Task Completing_puts_checked_items_away_and_counts_them_as_bought()
    {
        await using var app = await TestApp.CreateProductionAsync();
        var store = await app.Shopping.CreateStoreAsync("Aldi");
        var (milk, _) = await app.Shopping.AddAsync("Milch", store);
        var (bread, _) = await app.Shopping.AddAsync("Brot");
        await app.Shopping.SetCheckedAsync((await app.Shopping.GetItemAsync(milk))!, true);

        Assert.Equal(1, await app.Shopping.CompleteAsync());

        Assert.Equal([bread], (await app.Shopping.ListItemsAsync()).Select(i => i.Id));
        var product = (await app.Shopping.GetProductAsync("Milch"))!;
        Assert.Equal((1, store), (product.PurchaseCount, product.LastStoreId));
        Assert.Equal(app.Time.UtcNow, product.LastPurchasedAt);
    }

    private static async Task<ShoppingProduct> BoughtMilkAsync(TestApp app, Guid store)
    {
        var (milk, _) = await app.Shopping.AddAsync("Milch", store);
        await app.Shopping.UpdateAsync((await app.Shopping.GetItemAsync(milk))!, new ShoppingItemEdit("Milch", null, "dairy", store));
        await app.Shopping.SetCheckedAsync((await app.Shopping.GetItemAsync(milk))!, true);
        await app.Shopping.CompleteAsync();
        return (await app.Shopping.GetProductAsync("Milch"))!;
    }

    [Fact]
    public async Task An_app_creating_a_product_that_exists_does_not_unlearn_it()
    {
        await using var app = await TestApp.CreateProductionAsync();
        var store = await app.Shopping.CreateStoreAsync("Aldi");
        var known = await BoughtMilkAsync(app, store);
        app.Time.Advance(TimeSpan.FromMinutes(1));

        // An app that added "milch" offline: it did not know the product and sends its defaults, later than the web.
        var r = await app.PushOneAsync(new PushEnvelope(ShoppingProduct.TypeName, known.Id, null, app.Time.UtcNow, false, new JsonObject
        {
            ["name"] = "milch", ["category"] = null, ["purchaseCount"] = 0, ["lastPurchasedAt"] = null, ["lastStoreId"] = null,
        }));

        Assert.NotEqual(PushStatus.Rejected, r.Status);
        var product = (await app.Shopping.GetProductAsync("Milch"))!;
        Assert.Equal(("Milch", "dairy"), (product.Name, product.Category));
        Assert.Equal((1, known.LastPurchasedAt, store), (product.PurchaseCount, product.LastPurchasedAt, product.LastStoreId));
        Assert.Contains(await app.Shopping.SuggestAsync(null), p => p.Id == known.Id);
    }

    [Fact]
    public async Task A_purchase_counted_on_an_old_copy_only_moves_forward()
    {
        await using var app = await TestApp.CreateProductionAsync();
        var store = await app.Shopping.CreateStoreAsync("Aldi");
        var known = await BoughtMilkAsync(app, store);
        var bought = known.LastPurchasedAt!.Value;
        await BoughtMilkAsync(app, store);
        app.Time.Advance(TimeSpan.FromMinutes(1));

        // Old base, count 1 + 1 = 2 against the server's 2, an older purchase time and a chosen category.
        await app.PushOneAsync(new PushEnvelope(ShoppingProduct.TypeName, known.Id, known.Version, app.Time.UtcNow, false, new JsonObject
        {
            ["purchaseCount"] = 2, ["lastPurchasedAt"] = JsonFields.Value(bought.AddSeconds(-1)), ["lastStoreId"] = null, ["category"] = "none",
        }));

        var product = (await app.Shopping.GetProductAsync("Milch"))!;
        Assert.Equal((2, store, "none"), (product.PurchaseCount, product.LastStoreId, product.Category));
        Assert.True(product.LastPurchasedAt >= bought);
    }

    [Fact]
    public async Task A_deleted_product_is_revived_with_what_the_app_sends()
    {
        await using var app = await TestApp.CreateProductionAsync();
        var store = await app.Shopping.CreateStoreAsync("Aldi");
        var known = await BoughtMilkAsync(app, store);
        await app.PushOneAsync(TestApp.Delete(ShoppingProduct.TypeName, known.Id, known.Version, app.Time.UtcNow.AddSeconds(1)));
        app.Time.Advance(TimeSpan.FromMinutes(1));

        await app.PushOneAsync(new PushEnvelope(ShoppingProduct.TypeName, known.Id, null, app.Time.UtcNow, false, new JsonObject
        {
            ["name"] = "milch", ["category"] = null, ["purchaseCount"] = 0, ["lastPurchasedAt"] = null, ["lastStoreId"] = null,
        }));

        var product = (await app.Shopping.GetProductAsync("Milch"))!;
        Assert.Equal(("milch", null, 0, null), (product.Name, product.Category, product.PurchaseCount, product.LastPurchasedAt));
    }

    [Fact]
    public async Task Only_leftovers_are_put_away_automatically()
    {
        await using var app = await TestApp.CreateProductionAsync();
        var (old, _) = await app.Shopping.AddAsync("Milch");
        await app.Shopping.SetCheckedAsync((await app.Shopping.GetItemAsync(old))!, true);
        app.Time.Advance(ShoppingService.LeftoverAfter + TimeSpan.FromSeconds(1));
        var (fresh, _) = await app.Shopping.AddAsync("Brot");
        await app.Shopping.SetCheckedAsync((await app.Shopping.GetItemAsync(fresh))!, true);

        Assert.Equal(1, await app.Shopping.CompleteAsync(app.Time.UtcNow - ShoppingService.LeftoverAfter));
        Assert.Equal([fresh], (await app.Shopping.ListItemsAsync()).Select(i => i.Id));
    }

    [Fact]
    public async Task Suggestions_offer_last_bought_first_and_skip_what_is_on_the_list()
    {
        await using var app = await TestApp.CreateProductionAsync();
        foreach (var name in new[] { "Milch", "Butter", "Buttermilch" })
        {
            var (id, _) = await app.Shopping.AddAsync(name);
            await app.Shopping.SetCheckedAsync((await app.Shopping.GetItemAsync(id))!, true);
            await app.Shopping.CompleteAsync();
            app.Time.Advance(TimeSpan.FromMinutes(1));
        }
        await app.Shopping.AddAsync("Milch");
        var (typo, _) = await app.Shopping.AddAsync("Butterkeks"); // removed again without buying: no suggestion
        await app.Shopping.DeleteItemAsync(typo);

        Assert.Equal(["Buttermilch", "Butter"], (await app.Shopping.SuggestAsync(null)).Select(p => p.Name));
        Assert.Equal(["Buttermilch", "Butter"], (await app.Shopping.SuggestAsync("butt")).Select(p => p.Name));
        Assert.Equal(["Buttermilch"], (await app.Shopping.SuggestAsync("2 milch")).Select(p => p.Name));
    }

    [Fact]
    public async Task Deleting_a_store_can_be_undone()
    {
        await using var app = await TestApp.CreateProductionAsync();
        var a = await app.Shopping.CreateStoreAsync("Edeka", "blue");
        var b = await app.Shopping.CreateStoreAsync("Aldi");
        await app.Shopping.DeleteStoreAsync(a);
        Assert.Equal([b], (await app.Shopping.ListStoresAsync()).Select(s => s.Id));

        await app.Shopping.RestoreStoreAsync(a);
        Assert.Equal([a, b], (await app.Shopping.ListStoresAsync()).Select(s => s.Id));
    }

    [Fact]
    public async Task Items_are_not_bound_to_a_context()
    {
        await using var app = await TestApp.CreateProductionAsync();
        var id = Guid.CreateVersion7();
        var result = await app.PushOneAsync(new PushEnvelope(ShoppingItem.TypeName, id, null, app.Time.UtcNow, false,
            new JsonObject { ["name"] = "Kaffee", ["contextId"] = Guid.NewGuid().ToString() }));

        Assert.Equal(PushStatus.Accepted, result.Status);
        Assert.False((await app.PullAllAsync()).Single(e => e.Id == id).Data.ContainsKey("contextId"));
    }

    [Fact]
    public async Task Completing_by_id_puts_away_only_that_item()
    {
        await using var app = await TestApp.CreateProductionAsync();
        var (milk, _) = await app.Shopping.AddAsync("Milch");
        var (bread, _) = await app.Shopping.AddAsync("Brot");
        await app.Shopping.SetCheckedAsync((await app.Shopping.GetItemAsync(milk))!, true);
        await app.Shopping.SetCheckedAsync((await app.Shopping.GetItemAsync(bread))!, true);

        Assert.Equal(1, await app.Shopping.CompleteAsync(ids: [milk]));
        Assert.Equal(0, await app.Shopping.CompleteAsync(ids: [milk]));

        Assert.Equal([bread], (await app.Shopping.ListItemsAsync()).Select(i => i.Id));
        Assert.Equal(1, (await app.Shopping.GetProductAsync("Milch"))!.PurchaseCount);
    }

    [Fact]
    public async Task An_unticked_item_is_not_put_away()
    {
        await using var app = await TestApp.CreateProductionAsync();
        var (milk, _) = await app.Shopping.AddAsync("Milch");
        await app.Shopping.SetCheckedAsync((await app.Shopping.GetItemAsync(milk))!, true);
        await app.Shopping.SetCheckedAsync((await app.Shopping.GetItemAsync(milk))!, false);

        Assert.Equal(0, await app.Shopping.CompleteAsync(ids: [milk]));
        Assert.Null((await app.Shopping.GetItemAsync(milk))!.DeletedAt);
    }

    [Fact]
    public async Task An_old_app_sending_an_emoji_is_still_accepted()
    {
        await using var app = await TestApp.CreateProductionAsync();
        var id = Guid.CreateVersion7();
        var r = await app.PushOneAsync(new PushEnvelope(ShoppingItem.TypeName, id, null, app.Time.UtcNow, false, new JsonObject
        {
            ["name"] = "Milch", ["quantity"] = null, ["category"] = null, ["emoji"] = "🥛", ["storeId"] = null, ["checkedAt"] = null,
        }));

        Assert.Equal(PushStatus.Accepted, r.Status);
        Assert.Equal("Milch", (await app.Shopping.GetItemAsync(id))!.Name);
    }

    [Fact]
    public async Task Editing_a_product_with_the_same_name_changes_it_in_place()
    {
        await using var app = await TestApp.CreateProductionAsync();
        var product = await BoughtMilkAsync(app, await app.Shopping.CreateStoreAsync("Aldi"));

        await app.Shopping.UpdateProductAsync(product, " milch ", "drinks");

        var now = (await app.Shopping.GetProductAsync("Milch"))!;
        Assert.Equal((product.Id, "milch", "drinks", 1), (now.Id, now.Name, now.Category, now.PurchaseCount));
    }

    [Fact]
    public async Task Renaming_a_product_moves_it_and_renames_open_entries()
    {
        await using var app = await TestApp.CreateProductionAsync();
        var store = await app.Shopping.CreateStoreAsync("Aldi");
        var product = await BoughtMilkAsync(app, store);
        var (open, _) = await app.Shopping.AddAsync("2 milch");

        await app.Shopping.UpdateProductAsync(product, "Vollmilch", product.Category);

        Assert.Null(await app.Shopping.GetProductAsync("Milch"));
        var moved = (await app.Shopping.GetProductAsync("Vollmilch"))!;
        Assert.Equal(("Vollmilch", "dairy", 1, store), (moved.Name, moved.Category, moved.PurchaseCount, moved.LastStoreId));
        Assert.Equal(product.LastPurchasedAt, moved.LastPurchasedAt);
        var item = (await app.Shopping.GetItemAsync(open))!;
        Assert.Equal(("Vollmilch", "2"), (item.Name, item.Quantity));
    }

    [Fact]
    public async Task Renaming_onto_a_known_product_merges_them()
    {
        await using var app = await TestApp.CreateProductionAsync();
        var store = await app.Shopping.CreateStoreAsync("Aldi");
        var typo = await BoughtMilkAsync(app, store);
        app.Time.Advance(TimeSpan.FromMinutes(1));
        var (other, _) = await app.Shopping.AddAsync("Vollmilch");
        await app.Shopping.SetCheckedAsync((await app.Shopping.GetItemAsync(other))!, true);
        await app.Shopping.CompleteAsync();
        typo = (await app.Shopping.GetProductAsync("Milch"))!;

        await app.Shopping.UpdateProductAsync(typo, "Vollmilch", typo.Category);

        Assert.Null(await app.Shopping.GetProductAsync("Milch"));
        var merged = (await app.Shopping.GetProductAsync("Vollmilch"))!;
        // The target has no category yet: it takes the moved one's; the later purchase (the target's) stays the last one.
        Assert.Equal(("Vollmilch", "dairy", 2, null), (merged.Name, merged.Category, merged.PurchaseCount, merged.LastStoreId));
        Assert.Equal(app.Time.UtcNow, merged.LastPurchasedAt);
    }

    [Fact]
    public async Task A_later_completion_on_an_old_copy_still_removes_the_item()
    {
        await using var app = await TestApp.CreateProductionAsync();
        var (id, _) = await app.Shopping.AddAsync("Quark");
        var seen = (await app.Shopping.GetItemAsync(id))!;
        // Filled in on the server meanwhile (the app did not pull it before ticking).
        await app.Shopping.UpdateAsync(seen, new ShoppingItemEdit("Quark", null, "dairy", null));
        app.Time.Advance(TimeSpan.FromMinutes(1));

        var r = await app.PushOneAsync(TestApp.Delete(ShoppingItem.TypeName, id, seen.Version, app.Time.UtcNow));

        Assert.Equal(ConflictWinner.Client, r.Winner);
        Assert.NotNull((await app.Shopping.GetItemAsync(id))!.DeletedAt);
    }

    [Fact]
    public async Task An_earlier_delete_on_an_old_copy_loses_to_a_later_edit()
    {
        await using var app = await TestApp.CreateProductionAsync();
        var (id, _) = await app.Shopping.AddAsync("Quark");
        var seen = (await app.Shopping.GetItemAsync(id))!;
        var deletedAt = app.Time.UtcNow.AddSeconds(1);
        app.Time.Advance(TimeSpan.FromMinutes(1));
        await app.Shopping.UpdateAsync(seen, new ShoppingItemEdit("Quark", "2", null, null));

        await app.PushOneAsync(TestApp.Delete(ShoppingItem.TypeName, id, seen.Version, deletedAt));

        Assert.Null((await app.Shopping.GetItemAsync(id))!.DeletedAt);
    }

    [Fact]
    public async Task Saving_a_product_after_its_icon_changed_still_works()
    {
        await using var app = await TestApp.CreateProductionAsync();
        var product = await BoughtMilkAsync(app, await app.Shopping.CreateStoreAsync("Aldi"));
        await app.PushOneAsync(new PushEnvelope(ShoppingProduct.TypeName, product.Id, product.Version, app.Time.UtcNow.AddSeconds(1), false,
            new JsonObject { ["icon"] = ShoppingIconSvgTests.Small }));
        await app.Shopping.ClearIconAsync("Milch");

        // The dialog still shows the version it opened with.
        await app.Shopping.UpdateProductAsync(product, "Vollmilch", "drinks");

        var moved = (await app.Shopping.GetProductAsync("Vollmilch"))!;
        Assert.Equal(("drinks", 1), (moved.Category, moved.PurchaseCount));
        Assert.Null(await app.Shopping.GetProductAsync("Milch"));
    }

    [Fact]
    public async Task A_category_chosen_for_a_product_sorts_its_waiting_entries()
    {
        await using var app = await TestApp.CreateProductionAsync();
        var (milk, _) = await app.Shopping.AddAsync("Milch");

        await app.Shopping.UpdateProductAsync((await app.Shopping.GetProductAsync("Milch"))!, "Milch", "dairy");

        Assert.Equal("dairy", (await app.Shopping.GetItemAsync(milk))!.Category);
    }

    [Fact]
    public async Task Renaming_onto_a_product_on_the_list_does_not_list_it_twice()
    {
        await using var app = await TestApp.CreateProductionAsync();
        var (typo, _) = await app.Shopping.AddAsync("Mlich");
        var (milk, _) = await app.Shopping.AddAsync("Milch");

        await app.Shopping.UpdateProductAsync((await app.Shopping.GetProductAsync("Mlich"))!, "Milch", null);

        Assert.Equal([milk], (await app.Shopping.ListItemsAsync()).Select(i => i.Id));
        Assert.NotNull((await app.Shopping.GetItemAsync(typo))!.DeletedAt);
    }

    [Fact]
    public async Task A_deleted_product_can_be_restored_and_comes_back_when_added_again()
    {
        await using var app = await TestApp.CreateProductionAsync();
        var product = await BoughtMilkAsync(app, await app.Shopping.CreateStoreAsync("Aldi"));

        await app.Shopping.DeleteProductAsync(product.Id);
        Assert.Null(await app.Shopping.GetProductAsync("Milch"));
        Assert.DoesNotContain(await app.Shopping.ListProductsAsync(), p => p.Id == product.Id);

        await app.Shopping.RestoreProductAsync(product.Id);
        Assert.Equal(1, (await app.Shopping.GetProductAsync("Milch"))!.PurchaseCount);

        await app.Shopping.DeleteProductAsync(product.Id);
        await app.Shopping.AddAsync("Milch");
        Assert.Equal(0, (await app.Shopping.GetProductAsync("Milch"))!.PurchaseCount);
    }
}

public sealed class PullTypeFilterTests
{
    [Fact]
    public async Task Only_the_wanted_types_come_back_and_the_cursor_moves_past_the_rest()
    {
        await using var app = await TestApp.CreateProductionAsync();
        var (item, _) = await app.Shopping.AddAsync("Milch");
        await app.Stickies.CreateAsync(Notes.Core.Contexts.Context.DefaultId, "Sticky");
        var latest = await app.Sync.GetLatestVersionAsync();

        var page = await app.Sync.PullAsync(0, 500, types: [ShoppingItem.TypeName]);

        Assert.Equal([item], page.Changes.Select(c => c.Id));
        Assert.Equal(latest, page.Cursor);
        Assert.False(page.HasMore);

        var nothing = await app.Sync.PullAsync(page.Cursor, 500, types: [ShoppingItem.TypeName]);
        Assert.Empty(nothing.Changes);
        Assert.Equal(latest, nothing.Cursor);
    }

    [Fact]
    public async Task A_full_page_keeps_the_cursor_at_the_last_returned_change()
    {
        await using var app = await TestApp.CreateProductionAsync();
        var (first, _) = await app.Shopping.AddAsync("Milch");
        await app.Shopping.AddAsync("Brot");

        var page = await app.Sync.PullAsync(0, 1, types: [ShoppingItem.TypeName]);

        Assert.True(page.HasMore);
        Assert.Equal(page.Changes.Single().Version, page.Cursor);
        Assert.Equal(first, page.Changes.Single().Id);
    }

    [Fact]
    public async Task Pull_over_http_takes_the_types_parameter()
    {
        await using var factory = new NotesWebFactory();
        var http = factory.CreateClient();
        await http.PostAsJsonAsync("/api/sync/push", new JsonObject
        {
            ["changes"] = new JsonArray(
                new JsonObject { ["entityType"] = ShoppingItem.TypeName, ["id"] = Guid.CreateVersion7().ToString(), ["baseVersion"] = null,
                    ["modifiedAt"] = "2026-12-05T08:00:00.000Z", ["deleted"] = false, ["data"] = new JsonObject { ["name"] = "Milch" } },
                new JsonObject { ["entityType"] = ShoppingStore.TypeName, ["id"] = Guid.CreateVersion7().ToString(), ["baseVersion"] = null,
                    ["modifiedAt"] = "2026-12-05T08:00:00.000Z", ["deleted"] = false, ["data"] = new JsonObject { ["name"] = "Aldi" } }),
        });

        var page = (await http.GetFromJsonAsync<JsonObject>($"/api/sync/changes?since=0&types={ShoppingStore.TypeName}"))!;

        Assert.Equal([ShoppingStore.TypeName], page["changes"]!.AsArray().Select(c => c!["entityType"]!.GetValue<string>()));
        var all = (await http.GetFromJsonAsync<JsonObject>("/api/sync/changes?since=0"))!;
        Assert.Equal(all["cursor"]!.GetValue<long>(), page["cursor"]!.GetValue<long>());
    }

    [Fact]
    public void Types_parameter_ignores_blanks()
    {
        Assert.Null(Api.SyncEndpoints.ParseTypes(null));
        Assert.Null(Api.SyncEndpoints.ParseTypes(" , "));
        Assert.Equal(["a.b", "c.d"], Api.SyncEndpoints.ParseTypes("a.b, c.d")!.Order());
    }
}
