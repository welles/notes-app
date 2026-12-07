using Microsoft.Extensions.Hosting;
using Microsoft.Extensions.Logging;

namespace Notes.Modules.Shopping;

/// <summary>Puts away checked items the checking device left behind (<see cref="ShoppingService.LeftoverAfter"/>), e.g. when it was closed right after the tap.</summary>
internal sealed class ShoppingTripService(ShoppingService shopping, TimeProvider time, ILogger<ShoppingTripService> log) : BackgroundService
{
    protected override async Task ExecuteAsync(CancellationToken ct)
    {
        // Not right at start: the build-time OpenAPI run starts the host without a database.
        await Task.Delay(TimeSpan.FromMinutes(1), time, ct);
        using var timer = new PeriodicTimer(TimeSpan.FromMinutes(1), time);
        do
        {
            try
            {
                var done = await shopping.CompleteAsync(time.GetUtcNow().UtcDateTime - ShoppingService.LeftoverAfter, ct: ct);
                if (done > 0) log.LogInformation("Put away {Count} bought items", done);
            }
            catch (Exception ex) when (ex is not OperationCanceledException)
            {
                log.LogError(ex, "Putting away checked items failed");
            }
        } while (await timer.WaitForNextTickAsync(ct));
    }
}
