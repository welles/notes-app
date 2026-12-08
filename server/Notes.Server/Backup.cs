using Microsoft.Data.Sqlite;

namespace Notes.Server;

/// <summary>
/// Consistent online backup of the database while the server keeps running (<c>VACUUM INTO</c>), plus the uploaded
/// images into a folder next to it (<c>backup.db</c> → <c>backup-images/</c>). Images never change, so copying them
/// after the database misses at most images uploaded meanwhile, which the backup does not refer to yet.
/// </summary>
internal static class Backup
{
    public static async Task<int> RunAsync(string target)
    {
        var connectionString = Environment.GetEnvironmentVariable("ConnectionStrings__Default") ?? NotesComposition.DefaultConnectionString;
        if (File.Exists(target))
        {
            Console.Error.WriteLine($"{target} already exists.");
            return 1;
        }
        await using var connection = new SqliteConnection(connectionString);
        await connection.OpenAsync();
        await using var cmd = connection.CreateCommand();
        cmd.CommandText = "VACUUM INTO $target";
        cmd.Parameters.AddWithValue("$target", Path.GetFullPath(target));
        await cmd.ExecuteNonQueryAsync();
        Console.WriteLine($"Backup written to {Path.GetFullPath(target)}");
        CopyImages(Environment.GetEnvironmentVariable("Notes__ImagePath") is { Length: > 0 } images ? images : NotesComposition.ImagePathNextTo(connectionString),
            ImagesTarget(target));
        return 0;
    }

    public static string ImagesTarget(string target) =>
        Path.Combine(Path.GetDirectoryName(Path.GetFullPath(target)) ?? ".", Path.GetFileNameWithoutExtension(target) + "-images");

    public static int CopyImages(string source, string target)
    {
        if (!Directory.Exists(source))
        {
            Console.WriteLine($"No images folder at {source}: no images copied.");
            return 0;
        }
        var copied = 0;
        foreach (var dir in Directory.EnumerateDirectories(source).Where(d => Path.GetFileName(d).Length == 2))
        {
            var to = Path.Combine(target, Path.GetFileName(dir));
            Directory.CreateDirectory(to);
            foreach (var file in Directory.EnumerateFiles(dir))
            {
                File.Copy(file, Path.Combine(to, Path.GetFileName(file)), overwrite: true);
                copied++;
            }
        }
        Console.WriteLine($"{copied} images copied to {target}");
        return copied;
    }
}
