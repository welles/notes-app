using Microsoft.EntityFrameworkCore;
using Microsoft.EntityFrameworkCore.Design;
using Notes.Core;
using Notes.Core.Data;
using Notes.Core.Images;
using Notes.Core.Modules;
using Notes.Modules.Shopping;
using Notes.Modules.Stickies;
using Notes.Modules.Checklists;
using Notes.Modules.Ideas;
using Notes.Modules.Tasks;

namespace Notes.Server;

/// <summary>Composition root: the one place that lists the modules of this host.</summary>
public static class NotesComposition
{
    public const string DefaultConnectionString = "Data Source=/data/notes.db";

    public static IModule[] Modules() => [new StickiesModule(), new ShoppingModule(), new TasksModule(), new IdeasModule(), new ChecklistsModule()];

    public static IServiceCollection AddNotes(this IServiceCollection services) =>
        services.AddNotesCore(
                (sp, o) => ConfigureDb(o, ConnectionString(sp.GetRequiredService<IConfiguration>())),
                Modules())
            .AddSingleton(sp => new ImageStorage(ImagePath(sp.GetRequiredService<IConfiguration>())))
            .AddSingleton<ImageCleanup>();

    public static string ConnectionString(IConfiguration config) => config.GetConnectionString("Default") ?? DefaultConnectionString;

    /// <summary>Uploaded images: <c>Notes:ImagePath</c>, by default <c>images/</c> next to the database (<c>/data/images</c>).</summary>
    public static string ImagePath(IConfiguration config) =>
        config["Notes:ImagePath"] is { Length: > 0 } path ? path : ImagePathNextTo(ConnectionString(config));

    public static string ImagePathNextTo(string connectionString)
    {
        var database = Path.GetFullPath(new Microsoft.Data.Sqlite.SqliteConnectionStringBuilder(connectionString).DataSource);
        return Path.Combine(Path.GetDirectoryName(database) ?? ".", "images");
    }

    public static void ConfigureDb(DbContextOptionsBuilder o, string connectionString) =>
        o.UseSqlite(connectionString, s => s.MigrationsAssembly(typeof(NotesComposition).Assembly.GetName().Name));
}

/// <summary>Used by <c>dotnet ef</c> to create migrations.</summary>
internal sealed class DesignTimeDbContextFactory : IDesignTimeDbContextFactory<NotesDbContext>
{
    public NotesDbContext CreateDbContext(string[] args)
    {
        var o = new DbContextOptionsBuilder<NotesDbContext>();
        NotesComposition.ConfigureDb(o, "Data Source=design.db");
        o.ReplaceService<Microsoft.EntityFrameworkCore.Infrastructure.IModelCacheKeyFactory, ModuleModelCacheKeyFactory>();
        return new NotesDbContext(o.Options, new ModuleSet(NotesComposition.Modules()));
    }
}
