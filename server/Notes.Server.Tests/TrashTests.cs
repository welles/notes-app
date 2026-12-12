using Microsoft.Extensions.DependencyInjection;
using Notes.Core;
using Notes.Core.Contexts;
using Notes.Core.Sync;
using Notes.Core.Trash;
using Notes.Modules.Shopping;
using Notes.Modules.Stickies;
using Notes.Modules.Tasks;

namespace Notes.Server.Tests;

public sealed class TrashTests
{
    private static TrashService Trash(TestApp app) => app.Services.GetRequiredService<TrashService>();

    private static async Task<IReadOnlyList<TrashEntry>> ListAsync(TestApp app, string module) => await Trash(app).ListAsync(module);

    [Fact]
    public async Task A_deleted_sticky_is_in_the_trash_with_its_context_and_comes_back()
    {
        await using var app = await TasksTests.CreateAsync();
        var work = await app.Contexts.CreateAsync("Arbeit");
        var id = await app.Stickies.CreateAsync(work, "# Einkaufsliste\n- Milch");
        await app.Stickies.DeleteAsync(id, (await app.Stickies.GetAsync(id))!.Version);

        var entry = Assert.Single(await ListAsync(app, StickiesModule.ModuleKey));
        Assert.Equal((new EntityRef(Sticky.TypeName, id), "Sticky", "Einkaufsliste", "Arbeit"), (entry.Ref, entry.Kind, entry.Title, entry.Context));
        Assert.Equal(TrashService.Retention.Days, Trash(app).DaysLeft(entry.DeletedAt));

        Assert.True((await Trash(app).RestoreAsync(entry.Ref)).Restored);
        Assert.Null((await app.Stickies.GetAsync(id))!.DeletedAt);
        Assert.Empty(await ListAsync(app, StickiesModule.ModuleKey));
        Assert.Equal(TrashRestoreStatus.NotInTrash, (await Trash(app).RestoreAsync(entry.Ref)).Status); // not deleted any more
    }

    [Fact]
    public async Task Restoring_into_a_deleted_context_brings_the_context_back_too()
    {
        await using var app = await TasksTests.CreateAsync();
        var work = await app.Contexts.CreateAsync("Arbeit");
        var id = await app.Stickies.CreateAsync(work, "Notiz");
        await app.Stickies.DeleteAsync(id, (await app.Stickies.GetAsync(id))!.Version);
        Assert.True(await app.Contexts.TryDeleteAsync(work));

        var trash = await ListAsync(app, StickiesModule.ModuleKey);
        Assert.Equal(["Kontext", "Sticky"], trash.Select(e => e.Kind).Order());
        Assert.Equal("Arbeit", trash.Single(e => e.Kind == "Sticky").Context); // name of the deleted context

        Assert.True((await Trash(app).RestoreAsync(new EntityRef(Sticky.TypeName, id))).Restored);
        Assert.NotNull(await app.Contexts.GetAsync(work));
        Assert.Empty(await ListAsync(app, StickiesModule.ModuleKey));
    }

    [Fact]
    public async Task An_empty_sticky_does_not_go_to_the_trash()
    {
        await using var app = await TasksTests.CreateAsync();
        var id = await app.Stickies.CreateAsync(Context.DefaultId, "");
        var blank = await app.Stickies.CreateAsync(Context.DefaultId, " \n\t");
        await app.Stickies.DeleteAsync(blank, (await app.Stickies.GetAsync(blank))!.Version);
        await app.Stickies.DeleteAsync(id, (await app.Stickies.GetAsync(id))!.Version);

        Assert.Empty(await ListAsync(app, StickiesModule.ModuleKey));
        Assert.Equal(TrashRestoreStatus.NotInTrash, (await Trash(app).RestoreAsync(new EntityRef(Sticky.TypeName, blank))).Status);
    }

    [Fact]
    public async Task Only_the_last_30_days_are_shown()
    {
        await using var app = await TasksTests.CreateAsync();
        var old = await app.Stickies.CreateAsync(Context.DefaultId, "Alt");
        await app.Stickies.DeleteAsync(old, (await app.Stickies.GetAsync(old))!.Version);
        app.Time.Advance(TimeSpan.FromDays(29) + TimeSpan.FromHours(1));
        var recent = await app.Stickies.CreateAsync(Context.DefaultId, "Neu");
        await app.Stickies.DeleteAsync(recent, (await app.Stickies.GetAsync(recent))!.Version);

        var trash = await ListAsync(app, StickiesModule.ModuleKey);
        Assert.Equal(["Neu", "Alt"], trash.Select(e => e.Title)); // most recent first
        Assert.Equal(1, Trash(app).DaysLeft(trash[1].DeletedAt));

        app.Time.Advance(TimeSpan.FromHours(23) + TimeSpan.FromMinutes(1));
        Assert.Equal(["Neu"], (await ListAsync(app, StickiesModule.ModuleKey)).Select(e => e.Title));
    }

    [Fact]
    public async Task The_shopping_trash_has_deleted_entries_products_and_stores_but_nothing_bought()
    {
        await using var app = await TasksTests.CreateAsync();
        var (milk, _) = await app.Shopping.AddAsync("2 Milch");
        var (bread, _) = await app.Shopping.AddAsync("Brot");
        await app.Shopping.SetCheckedAsync((await app.Shopping.GetItemAsync(bread))!, true);
        await app.Shopping.CompleteAsync();
        await app.Shopping.DeleteItemAsync(milk);
        var store = await app.Shopping.CreateStoreAsync("Markt");
        await app.Shopping.DeleteStoreAsync(store);
        var product = (await app.Shopping.GetProductAsync("Brot"))!;
        await app.Shopping.DeleteProductAsync(product.Id);

        var trash = await ListAsync(app, ShoppingModule.ModuleKey);
        Assert.Equal([("Eintrag", "Milch", "2"), ("Laden", "Markt", null), ("Produkt", "Brot", null)],
            trash.Select(e => (e.Kind, e.Title, e.Detail)).Order());
        Assert.All(trash, e => Assert.Null(e.Context));

        Assert.True((await Trash(app).RestoreAsync(new EntityRef(ShoppingItem.TypeName, milk))).Restored);
        Assert.Contains(await app.Shopping.ListItemsAsync(), i => i.Id == milk);
    }

    [Fact]
    public async Task The_tasks_trash_has_tasks_places_and_task_contexts()
    {
        await using var app = await TasksTests.CreateAsync();
        var lists = app.AllContexts.For(TaskContext.TypeName);
        var errands = await lists.CreateAsync("Besorgungen");
        var task = Guid.CreateVersion7();
        await app.PushOneAsync(TasksTests.NewTask(task, "Zahnarzt anrufen", errands));
        await app.Tasks.DeleteAsync(task);
        Assert.True(await lists.TryDeleteAsync(errands));
        var place = await app.Places.CreateAsync("Zuhause");
        await app.Places.DeleteAsync(place);
        // A sticky's context type is not the tasks': it stays out.
        var sticky = await app.Stickies.CreateAsync(Context.DefaultId, "Notiz");
        await app.Stickies.DeleteAsync(sticky, (await app.Stickies.GetAsync(sticky))!.Version);

        var trash = await ListAsync(app, TasksModule.ModuleKey);
        Assert.Equal([("Aufgabe", "Zahnarzt anrufen", "Besorgungen"), ("Kontext", "Besorgungen", null), ("Ort", "Zuhause", null)],
            trash.Select(e => (e.Kind, e.Title, e.Context)).Order());
        Assert.Equal(new HashSet<string> { TaskItem.TypeName, TaskPlace.TypeName, TaskContext.TypeName }, Trash(app).EntityTypes(TasksModule.ModuleKey));

        Assert.True((await Trash(app).RestoreAsync(new EntityRef(TaskItem.TypeName, task))).Restored);
        Assert.Null((await app.Tasks.GetAsync(task))!.DeletedAt);
        Assert.NotNull(await lists.GetAsync(errands));
    }

    [Theory]
    [InlineData("Einkauf", "Einkauf")]
    [InlineData("\n\n## Titel  \nText", "Titel")]
    [InlineData("- [ ] Milch", "Milch")]
    [InlineData("", "")]
    [InlineData("**Wichtig** morgen", "**Wichtig** morgen")]
    [InlineData("-5 Grad", "-5 Grad")]
    [InlineData("#hashtag", "#hashtag")]
    [InlineData("> - [x] Erledigt", "Erledigt")]
    [InlineData("1. Punkt", "Punkt")]
    public void The_first_line_is_a_short_title(string text, string expected) => Assert.Equal(expected, TrashExtensions.FirstLine(text));

    [Fact]
    public void A_long_first_line_is_cut()
    {
        var title = TrashExtensions.FirstLine(new string('a', 200));
        Assert.Equal(80, title.Length);
        Assert.EndsWith("…", title);
    }

    [Fact]
    public async Task An_entry_whose_product_is_on_the_list_again_stays_in_the_trash()
    {
        await using var app = await TasksTests.CreateAsync();
        var (old, _) = await app.Shopping.AddAsync("Milch");
        await app.Shopping.DeleteItemAsync(old);
        var (again, _) = await app.Shopping.AddAsync("milch");

        var result = await Trash(app).RestoreAsync(new EntityRef(ShoppingItem.TypeName, old));
        Assert.Equal((TrashRestoreStatus.Blocked, "Milch steht schon auf der Liste"), (result.Status, result.Reason));
        Assert.Equal([again], (await app.Shopping.ListItemsAsync()).Select(i => i.Id));

        await app.Shopping.DeleteItemAsync(again);
        Assert.True((await Trash(app).RestoreAsync(new EntityRef(ShoppingItem.TypeName, old))).Restored);
    }

    [Fact]
    public async Task Nothing_older_than_30_days_can_be_restored()
    {
        await using var app = await TasksTests.CreateAsync();
        var id = await app.Stickies.CreateAsync(Context.DefaultId, "Alt");
        await app.Stickies.DeleteAsync(id, (await app.Stickies.GetAsync(id))!.Version);
        app.Time.Advance(TimeSpan.FromDays(31));

        Assert.Equal(TrashRestoreStatus.NotInTrash, (await Trash(app).RestoreAsync(new EntityRef(Sticky.TypeName, id))).Status);
        Assert.NotNull((await app.Stickies.GetAsync(id))!.DeletedAt);
    }
}
