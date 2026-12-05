using System.Net;
using System.Text.Json;
using Notes.Server.Security;

namespace Notes.Server.Tests;

public sealed class DeviceTests
{
    private static readonly Dictionary<string, string> Devices = new()
    {
        ["Notes:Devices:phone:ClientId"] = "phone-id.access",
        ["Notes:Devices:phone:ClientSecret"] = "phone-secret",
        ["Notes:Devices:nico-desktop-nixos:ClientId"] = "desktop-id.access",
        ["Notes:Devices:nico-desktop-nixos:ClientSecret"] = "desktop-secret",
        ["Notes:Devices:half:ClientId"] = "only-id.access",
    };

    [Fact]
    public async Task Owner_gets_setup_json_and_qr_code()
    {
        await using var factory = new NotesWebFactory(settings: Devices);
        var http = factory.CreateClient();

        var response = await http.GetAsync("/devices/phone/setup.json");
        Assert.Equal(HttpStatusCode.OK, response.StatusCode);
        Assert.True(response.Headers.CacheControl?.NoStore);
        var setup = JsonDocument.Parse(await response.Content.ReadAsStringAsync()).RootElement;
        Assert.Equal("http://localhost", setup.GetProperty("url").GetString());
        Assert.Equal("phone-id.access", setup.GetProperty("clientId").GetString());
        Assert.Equal("phone-secret", setup.GetProperty("clientSecret").GetString());

        var qr = await http.GetAsync("/devices/phone/qr.svg");
        Assert.Equal("image/svg+xml", qr.Content.Headers.ContentType?.MediaType);
        Assert.Contains("<svg", await qr.Content.ReadAsStringAsync());
    }

    [Fact]
    public async Task Unknown_and_incomplete_devices_are_404()
    {
        await using var factory = new NotesWebFactory(settings: Devices);
        var http = factory.CreateClient();

        Assert.Equal(HttpStatusCode.NotFound, (await http.GetAsync("/devices/tablet/setup.json")).StatusCode);
        Assert.Equal(HttpStatusCode.NotFound, (await http.GetAsync("/devices/half/qr.svg")).StatusCode);
    }

    [Fact]
    public async Task Only_a_person_gets_credentials_not_a_device()
    {
        await using var factory = new NotesWebFactory(cloudflareAccess: true, settings: Devices);
        var http = factory.CreateClient();

        async Task<HttpStatusCode> Get(string jwt, string file = "setup.json")
        {
            using var request = new HttpRequestMessage(HttpMethod.Get, $"/devices/phone/{file}");
            request.Headers.Add(CloudflareAccessMiddleware.Header, jwt);
            return (await http.SendAsync(request)).StatusCode;
        }

        Assert.Equal(HttpStatusCode.OK, await Get(NotesWebFactory.CreateJwt()));
        Assert.Equal(HttpStatusCode.NotFound, await Get(NotesWebFactory.CreateJwt(email: null)));
        Assert.Equal(HttpStatusCode.NotFound, await Get(NotesWebFactory.CreateJwt(email: "")));
        Assert.Equal(HttpStatusCode.NotFound, await Get(NotesWebFactory.CreateJwt(email: " ")));
        Assert.Equal(HttpStatusCode.OK, await Get(NotesWebFactory.CreateJwt(), "qr.svg"));
        Assert.Equal(HttpStatusCode.NotFound, await Get(NotesWebFactory.CreateJwt(email: null), "qr.svg"));
    }

    [Fact]
    public async Task Settings_list_devices_without_secrets()
    {
        await using var factory = new NotesWebFactory(settings: Devices);

        var html = await factory.CreateClient().GetStringAsync("/settings");
        Assert.Contains("phone", html);
        Assert.Contains("nico-desktop-nixos", html);
        Assert.DoesNotContain(">half<", html);
        Assert.DoesNotContain("phone-secret", html);
        Assert.DoesNotContain("desktop-secret", html);
    }
}
