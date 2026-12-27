using System.Collections.Concurrent;
using System.Net;
using System.Net.Sockets;
using Microsoft.Extensions.Caching.Memory;

namespace Notes.Core.Web;

/// <summary>
/// Fetches the pages behind links for their preview cards and remembers the results in memory. The addresses come from
/// notes and the pages may redirect anywhere, so only public hosts on the web's ports are reached, never this server or
/// the home network: checked on the addresses a connection really goes to, for every redirect again.
/// </summary>
public sealed class LinkPreviewService : IDisposable
{
    private const int MaxUrlLength = 2000;
    private const int MaxPageBytes = 1024 * 1024;
    private static readonly TimeSpan Timeout = TimeSpan.FromSeconds(8);
    private static readonly TimeSpan KeepFound = TimeSpan.FromDays(7);
    private static readonly TimeSpan KeepMissing = TimeSpan.FromHours(1);
    /// <summary>Timeout, DNS, no connection: soon asked again.</summary>
    internal static readonly TimeSpan KeepFailed = TimeSpan.FromMinutes(5);

    /// <summary>The IPv4 addresses of a host.</summary>
    public delegate Task<IPAddress[]> Resolver(string host, CancellationToken ct);

    private readonly Resolver _resolve;
    private readonly HttpClient _http;
    private readonly MemoryCache _cache;
    private readonly ConcurrentDictionary<string, Lazy<Task<LinkPreview?>>> _running = new();
    private readonly SemaphoreSlim _slots = new(6);

    /// <summary>Tests bring their own <paramref name="resolve"/>, <paramref name="handler"/> and <paramref name="time"/>.</summary>
    public LinkPreviewService(Resolver? resolve = null, HttpMessageHandler? handler = null, TimeProvider? time = null)
    {
        _cache = new MemoryCache(new MemoryCacheOptions { SizeLimit = 2000, Clock = new CacheClock(time ?? TimeProvider.System) });
        // IPv4 only: devices at home can have public IPv6 addresses, which nothing here could tell from the web's.
        _resolve = resolve ?? ((host, ct) => Dns.GetHostAddressesAsync(host, AddressFamily.InterNetwork, ct));
        _http = new HttpClient(handler ?? new SocketsHttpHandler
        {
            ConnectCallback = ConnectAsync,
            UseProxy = false, // a proxy would connect on its own, past the check
            UseCookies = false,
            AllowAutoRedirect = true,
            MaxAutomaticRedirections = 5,
            AutomaticDecompression = DecompressionMethods.All,
            PooledConnectionLifetime = TimeSpan.FromMinutes(2),
        }) { Timeout = System.Threading.Timeout.InfiniteTimeSpan };
        _http.DefaultRequestHeaders.TryAddWithoutValidation("User-Agent", "Mozilla/5.0 (compatible; LinkPreview/1.0)");
        _http.DefaultRequestHeaders.TryAddWithoutValidation("Accept", "text/html,application/xhtml+xml;q=0.9");
        _http.DefaultRequestHeaders.TryAddWithoutValidation("Accept-Language", "de,en;q=0.7");
    }

    /// <summary>The preview of <paramref name="url"/>, null if it has none (or is not to be fetched).</summary>
    public async Task<LinkPreview?> GetAsync(string url, CancellationToken ct = default)
    {
        if (!IsFetchable(url, out var address)) return null;
        if (_cache.TryGetValue(url, out LinkPreview? known)) return known;
        // One download for everybody who asks; one who leaves does not cancel it for the others.
        return await _running.GetOrAdd(url, _ => new(() => Task.Run(() => LoadAsync(url, address)))).Value.WaitAsync(ct);
    }

    private static bool IsFetchable(string url, out Uri address) =>
        Uri.TryCreate(url, UriKind.Absolute, out address!) && url.Length <= MaxUrlLength &&
        (address.Scheme == Uri.UriSchemeHttp || address.Scheme == Uri.UriSchemeHttps) && address.UserInfo.Length == 0;

    private async Task<LinkPreview?> LoadAsync(string url, Uri address)
    {
        // Another download may have ended between the caller's look into the cache and this one's start.
        if (_cache.TryGetValue(url, out LinkPreview? known))
        {
            _running.TryRemove(url, out _);
            return known;
        }
        LinkPreview? preview = null;
        var keep = KeepFailed;
        await _slots.WaitAsync();
        try
        {
            using var timeout = new CancellationTokenSource(Timeout);
            preview = await FetchAsync(url, address, timeout.Token);
            keep = preview is null ? KeepMissing : KeepFound;
        }
        // Whatever is wrong with a foreign page: there is no card.
        catch (Exception) { }
        finally
        {
            _slots.Release();
        }
        _cache.Set(url, preview, new MemoryCacheEntryOptions { Size = 1, AbsoluteExpirationRelativeToNow = keep });
        _running.TryRemove(url, out _);
        return preview;
    }

    private async Task<LinkPreview?> FetchAsync(string url, Uri address, CancellationToken ct)
    {
        using var response = await _http.GetAsync(address, HttpCompletionOption.ResponseHeadersRead, ct);
        var type = response.Content.Headers.ContentType;
        if (!response.IsSuccessStatusCode || type?.MediaType is not ("text/html" or "application/xhtml+xml")) return null;

        // The tags are at the beginning: of a longer page only that is read.
        await using var body = await response.Content.ReadAsStreamAsync(ct);
        var buffer = new byte[MaxPageBytes];
        var length = await body.ReadAtLeastAsync(buffer, buffer.Length, throwOnEndOfStream: false, ct);

        var final = response.RequestMessage?.RequestUri ?? address;
        var preview = LinkPreview.FromHtml(url, final, LinkPreview.Decode(buffer[..length], type.CharSet));
        // The devices load the image themselves: a page must not point them into the home network either.
        if (preview?.Image is { } image && !await IsPublicAsync(new Uri(image), ct)) preview = preview with { Image = null };
        return preview;
    }

    private async Task<bool> IsPublicAsync(Uri address, CancellationToken ct)
    {
        try
        {
            return address.IsDefaultPort && address.UserInfo.Length == 0 && (await PublicAddressesAsync(address.IdnHost, ct)).Length > 0;
        }
        // Too slow a lookup as well: then the card has no image.
        catch (Exception ex) when (ex is IOException or SocketException or ArgumentException or OperationCanceledException) { return false; }
    }

    private async Task<IPAddress[]> PublicAddressesAsync(string host, CancellationToken ct)
    {
        var addresses = await _resolve(host, ct);
        return addresses.Length > 0 && addresses.All(IsPublic) ? addresses : throw new IOException("Not a public host");
    }

    internal async ValueTask<Stream> ConnectAsync(SocketsHttpConnectionContext context, CancellationToken ct)
    {
        var target = context.DnsEndPoint;
        if (target.Port is not (80 or 443)) throw new IOException("Not a port of the web");
        // Connected to the very addresses checked, not to the name again: it could resolve differently a second time.
        var addresses = await PublicAddressesAsync(target.Host, ct);
        var socket = new Socket(AddressFamily.InterNetwork, SocketType.Stream, ProtocolType.Tcp) { NoDelay = true };
        try
        {
            await socket.ConnectAsync(addresses, target.Port, ct);
            return new NetworkStream(socket, ownsSocket: true);
        }
        catch
        {
            socket.Dispose();
            throw;
        }
    }

    private static readonly IPNetwork[] NotPublic =
    [
        .. new[]
        {
            "0.0.0.0/8", "10.0.0.0/8", "100.64.0.0/10", "127.0.0.0/8", "169.254.0.0/16", "172.16.0.0/12", "192.0.0.0/24", "192.0.2.0/24",
            "192.88.99.0/24", "192.168.0.0/16", "198.18.0.0/15", "198.51.100.0/24", "203.0.113.0/24", "224.0.0.0/4", "240.0.0.0/4",
        }.Select(n => IPNetwork.Parse(n)),
    ];

    /// <summary>An IPv4 address of the internet: not private, local, shared, reserved or multicast.</summary>
    public static bool IsPublic(IPAddress address) =>
        address.AddressFamily == AddressFamily.InterNetwork && !NotPublic.Any(n => n.Contains(address));

    private sealed class CacheClock(TimeProvider time) : Microsoft.Extensions.Internal.ISystemClock
    {
        public DateTimeOffset UtcNow => time.GetUtcNow();
    }

    public void Dispose()
    {
        _http.Dispose();
        _cache.Dispose();
    }
}
