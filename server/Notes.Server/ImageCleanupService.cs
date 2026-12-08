using Notes.Core.Images;

namespace Notes.Server;

/// <summary>Deletes uploaded images nothing refers to any more, once a day (see <see cref="ImageCleanup"/>).</summary>
internal sealed class ImageCleanupService(ImageCleanup cleanup, ILogger<ImageCleanupService> log) : BackgroundService
{
    protected override async Task ExecuteAsync(CancellationToken ct)
    {
        using var timer = new PeriodicTimer(TimeSpan.FromDays(1));
        do
        {
            try
            {
                var deleted = await cleanup.RunAsync(ImageCleanup.MinAge, ct);
                if (deleted > 0) log.LogInformation("Deleted {Count} unused images", deleted);
            }
            catch (Exception ex) when (ex is not OperationCanceledException)
            {
                log.LogError(ex, "Image cleanup failed");
            }
        } while (await timer.WaitForNextTickAsync(ct));
    }
}
