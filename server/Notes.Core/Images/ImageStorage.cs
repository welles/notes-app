using System.Security.Cryptography;
using Notes.Core.Web;

namespace Notes.Core.Images;

/// <summary>Outcome of <see cref="ImageStorage.SaveAsync"/>.</summary>
public enum ImageSaveResult { Saved, TooLarge, HashMismatch, TypeMismatch }

/// <summary>
/// Uploaded images as files: <c>&lt;root&gt;/&lt;first two hex digits&gt;/&lt;sha256&gt;.&lt;ext&gt;</c>. Files are written to
/// <c>tmp/</c> first and moved in place only after size, hash and type are checked, so a stored image is always whole
/// and matches its name.
/// </summary>
public sealed class ImageStorage(string root)
{
    /// <summary>Largest accepted upload (clients shrink photos to well below this).</summary>
    public const long MaxBytes = 10 * 1024 * 1024;

    public string Root { get; } = Path.GetFullPath(root);

    // Between putting an upload in place and the cleanup's check-and-delete: an image uploaded again must not vanish.
    private readonly Lock _gate = new();

    private string TempDir => Path.Combine(Root, "tmp");

    public string PathOf(ImageRef image) => Path.Combine(Root, image.Sha256[..2], image.FileName);

    public bool Exists(ImageRef image) => File.Exists(PathOf(image));

    public async Task<ImageSaveResult> SaveAsync(ImageRef image, Stream body, CancellationToken ct = default)
    {
        var target = PathOf(image);
        Directory.CreateDirectory(TempDir);
        var temp = Path.Combine(TempDir, $"{Guid.NewGuid():N}.part");
        try
        {
            var header = new byte[12];
            var headerLength = 0;
            long length = 0;
            using var sha = IncrementalHash.CreateHash(HashAlgorithmName.SHA256);
            await using (var file = new FileStream(temp, FileMode.CreateNew, FileAccess.Write, FileShare.None, 81920, useAsync: true))
            {
                var buffer = new byte[81920];
                int read;
                while ((read = await body.ReadAsync(buffer, ct)) > 0)
                {
                    length += read;
                    if (length > MaxBytes) return ImageSaveResult.TooLarge;
                    if (headerLength < header.Length)
                    {
                        var n = Math.Min(read, header.Length - headerLength);
                        Array.Copy(buffer, 0, header, headerLength, n);
                        headerLength += n;
                    }
                    sha.AppendData(buffer, 0, read);
                    await file.WriteAsync(buffer.AsMemory(0, read), ct);
                }
            }
            if (Convert.ToHexStringLower(sha.GetHashAndReset()) != image.Sha256) return ImageSaveResult.HashMismatch;
            if (Sniff(header.AsSpan(0, headerLength)) != image.Extension) return ImageSaveResult.TypeMismatch;
            Directory.CreateDirectory(Path.GetDirectoryName(target)!);
            lock (_gate)
            {
                // Same name, same bytes: replacing an existing file (or one a parallel upload just put there) is harmless,
                // and the new write time makes it fresh again for the cleanup.
                File.Move(temp, target, overwrite: true);
            }
            return ImageSaveResult.Saved;
        }
        finally
        {
            File.Delete(temp);
        }
    }

    /// <summary>The file type by its first bytes, or null for anything that is not an accepted image.</summary>
    public static string? Sniff(ReadOnlySpan<byte> h)
    {
        if (h.Length >= 12 && h[..4].SequenceEqual("RIFF"u8) && h[8..12].SequenceEqual("WEBP"u8)) return "webp";
        if (h.Length >= 3 && h[0] == 0xFF && h[1] == 0xD8 && h[2] == 0xFF) return "jpg";
        if (h.Length >= 8 && h[..8].SequenceEqual(new byte[] { 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A })) return "png";
        if (h.Length >= 6 && (h[..6].SequenceEqual("GIF87a"u8) || h[..6].SequenceEqual("GIF89a"u8))) return "gif";
        return null;
    }

    /// <summary>All stored images with their last write time (upload, or the last repeated upload).</summary>
    public IEnumerable<(ImageRef Image, DateTime WrittenUtc)> All()
    {
        if (!Directory.Exists(Root)) yield break;
        foreach (var dir in Directory.EnumerateDirectories(Root))
        {
            if (Path.GetFileName(dir) is not { Length: 2 } prefix) continue;
            foreach (var file in Directory.EnumerateFiles(dir))
            {
                if (ImageRef.TryParseFileName(Path.GetFileName(file), out var image) && image.Sha256.StartsWith(prefix, StringComparison.Ordinal))
                    yield return (image, File.GetLastWriteTimeUtc(file));
            }
        }
    }

    /// <summary>Marks an image as just used (see <see cref="ImageCleanup"/>).</summary>
    public void Touch(ImageRef image)
    {
        lock (_gate)
        {
            try { File.SetLastWriteTimeUtc(PathOf(image), DateTime.UtcNow); }
            catch (FileNotFoundException) { }
        }
    }

    /// <summary>Deletes an image unless it was written (uploaded again) within <paramref name="minAge"/>.</summary>
    public bool DeleteIfOlder(ImageRef image, TimeSpan minAge)
    {
        lock (_gate)
        {
            var file = new FileInfo(PathOf(image));
            if (!file.Exists || DateTime.UtcNow - file.LastWriteTimeUtc <= minAge) return false;
            file.Delete();
            return true;
        }
    }

    /// <summary>Removes uploads that were cut off (a crash between writing and moving).</summary>
    public void DeleteStaleTempFiles(TimeSpan maxAge)
    {
        if (!Directory.Exists(TempDir)) return;
        foreach (var file in Directory.EnumerateFiles(TempDir))
            if (DateTime.UtcNow - File.GetLastWriteTimeUtc(file) > maxAge) File.Delete(file);
    }
}
