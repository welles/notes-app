using System.Net;
using System.Net.Http.Json;
using System.Text;
using System.Text.Json.Nodes;
using Microsoft.AspNetCore.TestHost;
using Microsoft.Extensions.DependencyInjection;
using Microsoft.Extensions.DependencyInjection.Extensions;
using Notes.Core.Web;

namespace Notes.Server.Tests;

public class LinkPreviewTests
{
    private static readonly IPAddress Public = IPAddress.Parse("93.184.215.14");

    private sealed class Pages(Func<HttpRequestMessage, HttpResponseMessage> answer) : HttpMessageHandler
    {
        public int Requests;
        protected override Task<HttpResponseMessage> SendAsync(HttpRequestMessage request, CancellationToken ct)
        {
            Interlocked.Increment(ref Requests);
            var response = answer(request);
            response.RequestMessage ??= request;
            return Task.FromResult(response);
        }
    }

    private static HttpResponseMessage Html(string html) => new(HttpStatusCode.OK) { Content = new StringContent(html, Encoding.UTF8, "text/html") };

    private static LinkPreviewService Service(HttpMessageHandler handler) =>
        new((host, _) => Task.FromResult(new[] { host.EndsWith(".home") ? IPAddress.Parse("192.168.1.5") : Public }), handler);

    private static LinkPreview? Read(string html) => LinkPreview.FromHtml("https://t.example/x", new Uri("https://www.example.org/dir/page"), html);

    public static TheoryData<string, string> SharedCases()
    {
        var data = new TheoryData<string, string>();
        var doc = JsonNode.Parse(File.ReadAllText(Path.Combine(AppContext.BaseDirectory, "link-preview-cases.json")))!;
        foreach (var c in doc["cases"]!.AsArray())
            data.Add(c!["markdown"]!.GetValue<string>(), string.Join(' ', c["links"]!.AsArray().Select(l => l!.GetValue<string>())));
        return data;
    }

    /// <summary>Same cases as the clients' MarkdownTest.</summary>
    [Theory]
    [MemberData(nameof(SharedCases))]
    public void Shared_cases_match_the_clients(string markdown, string links) =>
        Assert.Equal(links, string.Join(' ', Markdown.PreviewLinks(markdown)));

    [Fact]
    public void Reads_open_graph_tags_in_any_notation()
    {
        var preview = Read("""
            <!doctype html><html><head><!-- <meta property="og:title" content="Kommentar"> -->
            <script>var x = '<meta property="og:title" content="Skript">';</script>
            <title>Seite &amp; mehr</title>
            <META content='K&uuml;che > Bad' property=og:title />
            <meta property="og:title" content="Zweiter">
            <meta name="description" content="einfach"><meta property="og:description" content="Zeile 1
              Zeile 2">
            <meta property="og:image" content="../bild.jpg?a=1&amp;b=2"><meta property="og:site_name" content="Beispiel">
            """);
        Assert.Equal(new LinkPreview("https://t.example/x", "Küche > Bad", "Zeile 1 Zeile 2", "https://www.example.org/bild.jpg?a=1&b=2", "Beispiel"), preview);
    }

    [Fact]
    public void Falls_back_to_title_and_host()
    {
        Assert.Equal(new LinkPreview("https://t.example/x", "Nur Titel", null, null, "example.org"),
            Read("<title>\n Nur  Titel </title><meta property='og:image' content='http://example.org/unverschluesselt.png'>"));
        Assert.Null(Read("<p>ohne Titel</p>"));
        Assert.Null(Read("<title> </title>"));
        Assert.Null(Read("<meta property=\"og:title\" content=\"offen"));
        Assert.Null(Read("<"));
        Assert.Equal(200, Read($"<title>{new string('a', 5000)}</title>")!.Title.Length);
    }

    [Fact]
    public void Decodes_the_charset_of_header_or_page()
    {
        var latin = Encoding.Latin1.GetBytes("<meta charset=\"windows-1252\"><title>Küche</title>");
        Assert.Contains("Küche", LinkPreview.Decode(latin, null));
        Assert.Contains("Küche", LinkPreview.Decode(latin, "iso-8859-1"));
        Assert.Contains("Küche", LinkPreview.Decode(Encoding.UTF8.GetBytes("Küche"), "gibtsnicht"));
    }

    [Theory]
    [InlineData("93.184.215.14", true)]
    [InlineData("172.32.0.1", true)]
    [InlineData("127.0.0.1", false)]
    [InlineData("10.10.2.40", false)]
    [InlineData("172.17.0.1", false)]
    [InlineData("192.168.178.1", false)]
    [InlineData("169.254.169.254", false)]
    [InlineData("100.100.1.1", false)]
    [InlineData("0.0.0.0", false)]
    [InlineData("255.255.255.255", false)]
    [InlineData("::1", false)]
    [InlineData("::ffff:127.0.0.1", false)]
    [InlineData("2a00::1", false)]
    public void Knows_public_addresses(string address, bool expected) =>
        Assert.Equal(expected, LinkPreviewService.IsPublic(IPAddress.Parse(address)));

    /// <summary>With the real connection code: a local server is never asked, by whatever name.</summary>
    [Fact]
    public async Task Never_connects_to_this_machine()
    {
        using var listener = new System.Net.Sockets.TcpListener(IPAddress.Loopback, 0);
        listener.Start();
        var port = ((IPEndPoint)listener.LocalEndpoint).Port;
        using var previews = new LinkPreviewService();
        foreach (var url in new[] { $"http://127.0.0.1:{port}/", $"http://localhost:{port}/", $"http://[::1]:{port}/", $"http://2130706433:{port}/", "http://127.0.0.1/" })
            Assert.Null(await previews.GetAsync(url));
        Assert.False(listener.Pending());

        // The port of the web as well, with a name that leads home.
        using var renamed = new LinkPreviewService((_, _) => Task.FromResult(new[] { Public, IPAddress.Loopback }));
        Assert.Null(await renamed.GetAsync("http://rebind.example/"));
    }

    [Fact]
    public async Task Fetches_a_page_once()
    {
        var pages = new Pages(_ => Html("<title>Hallo</title>"));
        using var previews = Service(pages);
        var all = await Task.WhenAll(Enumerable.Range(0, 5).Select(_ => previews.GetAsync("https://a.example/")));
        Assert.All(all, p => Assert.Equal("Hallo", p!.Title));
        await previews.GetAsync("https://a.example/");
        Assert.Equal(1, pages.Requests);
    }

    [Fact]
    public async Task Pages_without_preview_are_remembered_too()
    {
        var pages = new Pages(r => r.RequestUri!.AbsolutePath switch
        {
            "/403" => new HttpResponseMessage(HttpStatusCode.Forbidden) { Content = new StringContent("<title>Just a moment</title>", Encoding.UTF8, "text/html") },
            "/pdf" => new HttpResponseMessage(HttpStatusCode.OK) { Content = new StringContent("<title>x</title>", Encoding.UTF8, "application/pdf") },
            _ => throw new HttpRequestException("weg"),
        });
        using var previews = Service(pages);
        foreach (var path in new[] { "403", "pdf", "weg", "weg" }) Assert.Null(await previews.GetAsync("https://a.example/" + path));
        Assert.Equal(3, pages.Requests);

        foreach (var url in new[] { "ftp://a.example/", "https://user:pw@a.example/", "/relativ", "" }) Assert.Null(await previews.GetAsync(url));
        Assert.Equal(3, pages.Requests);
    }

    private sealed class Clock : TimeProvider
    {
        public DateTimeOffset Now = new(2026, 12, 27, 12, 0, 0, TimeSpan.Zero);
        public override DateTimeOffset GetUtcNow() => Now;
    }

    [Fact]
    public async Task A_failure_is_asked_for_again_sooner_than_a_page_without_preview()
    {
        var clock = new Clock();
        var pages = new Pages(r => r.RequestUri!.AbsolutePath == "/leer" ? Html("") : throw new HttpRequestException("weg"));
        using var previews = new LinkPreviewService((_, _) => Task.FromResult(new[] { Public }), pages, clock);
        async Task AskBoth() { await previews.GetAsync("https://a.example/leer"); await previews.GetAsync("https://a.example/weg"); }
        await AskBoth();
        clock.Now += TimeSpan.FromMinutes(6);
        await AskBoth();
        Assert.Equal(3, pages.Requests);
        clock.Now += TimeSpan.FromMinutes(61);
        await AskBoth();
        Assert.Equal(5, pages.Requests);
    }

    [Fact]
    public async Task Images_in_the_home_network_are_left_out()
    {
        using var previews = Service(new Pages(r => Html($"<title>x</title><meta property='og:image' content='{Uri.UnescapeDataString(r.RequestUri!.Query[1..])}'>")));
        Assert.Null((await previews.GetAsync("https://a.example/?https://nas.home/a.png"))!.Image);
        Assert.Null((await previews.GetAsync("https://a.example/?https://b.example:8443/a.png"))!.Image);
        Assert.Equal("https://b.example/a.png", (await previews.GetAsync("https://a.example/?https://b.example/a.png"))!.Image);
    }

    [Fact]
    public async Task Endpoint_answers_with_the_preview_or_404()
    {
        await using var factory = new NotesWebFactory();
        var http = factory.WithWebHostBuilder(b => b.ConfigureTestServices(s =>
            s.Replace(ServiceDescriptor.Singleton(Service(new Pages(r => Html(r.RequestUri!.AbsolutePath == "/da" ? "<title>Da</title>" : ""))))))).CreateClient();

        var preview = await http.GetFromJsonAsync<JsonObject>("/api/link-preview?url=" + Uri.EscapeDataString("https://a.example/da"));
        Assert.Equal("Da", preview!["title"]!.GetValue<string>());
        Assert.Equal("a.example", preview["site"]!.GetValue<string>());
        Assert.Equal(HttpStatusCode.NotFound, (await http.GetAsync("/api/link-preview?url=https://a.example/leer")).StatusCode);
    }
}
