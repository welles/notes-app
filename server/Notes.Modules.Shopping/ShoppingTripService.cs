using Microsoft.Extensions.Hosting;
using Microsoft.Extensions.Logging;

namespace Notes.Modules.Shopping;

/// <summary>Puts checked items away once the trip is over (<see cref="ShoppingService.TripLength"/>), also when nobody taps "Fertig".</summary>
internal sealed class ShoppingTripService(ShoppingService shopping, TimeProvider time, ILogger<ShoppingTripService> log) : BackgroundService
{
    protected override async Task ExecuteAsync(CancellationToken ct)
    {
        // Not right at start: the build-time OpenAPI run starts the host without a database.
        await Task.Delay(TimeSpan.FromMinutes(1), time, ct);
        using var timer = new PeriodicTimer(TimeSpan.FromMinutes(15), time);
        do
        {
            try
            {
                var done = await shopping.CompleteAsync(time.GetUtcNow().UtcDateTime - ShoppingService.TripLength, ct);
                if (done > 0) log.LogInformation("Put away {Count} bought items", done);
            }
            catch (Exception ex) when (ex is not OperationCanceledException)
            {
                log.LogError(ex, "Completing the shopping trip failed");
            }
        } while (await timer.WaitForNextTickAsync(ct));
    }
}
