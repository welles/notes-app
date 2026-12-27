using System.Net;
using System.Text;

namespace Notes.Core.Web;

/// <summary>What a card for <paramref name="Url"/> shows. <paramref name="Image"/> is an https URL.</summary>
public sealed record LinkPreview(string Url, string Title, string? Description, string? Image, string Site)
{
    private const int MaxTitle = 200, MaxDescription = 300, MaxSite = 80;

    /// <summary>
    /// From the page's OpenGraph (else Twitter or plain) meta tags; null without any title. <paramref name="address"/>:
    /// where the page was in the end (after redirects), for relative image addresses and the site's name.
    /// </summary>
    public static LinkPreview? FromHtml(string url, Uri address, string html)
    {
        var (meta, title) = ReadHead(html);
        string? First(params string[] names) => names.Select(n => Clean(meta.GetValueOrDefault(n))).FirstOrDefault(v => v is not null);

        if ((First("og:title", "twitter:title") ?? Clean(title)) is not { } shown) return null;
        var image = First("og:image:secure_url", "og:image", "og:image:url", "twitter:image", "twitter:image:src");
        var host = address.IdnHost.StartsWith("www.", StringComparison.OrdinalIgnoreCase) ? address.IdnHost[4..] : address.IdnHost;
        return new LinkPreview(
            url,
            Cut(shown, MaxTitle),
            First("og:description", "twitter:description", "description") is { } d ? Cut(d, MaxDescription) : null,
            image is not null && Uri.TryCreate(address, image, out var i) && i.Scheme == Uri.UriSchemeHttps && i.AbsoluteUri.Length <= 2000 ? i.AbsoluteUri : null,
            Cut(First("og:site_name") ?? host, MaxSite));
    }

    private static string? Clean(string? value) =>
        value is null ? null : string.Join(' ', value.Split((char[]?)null, StringSplitOptions.RemoveEmptyEntries)) is { Length: > 0 } s ? s : null;

    private static string Cut(string s, int max)
    {
        if (s.Length <= max) return s;
        var end = max - 1;
        if (char.IsHighSurrogate(s[end - 1])) end--;
        return s[..end].TrimEnd() + "…";
    }

    /// <summary>
    /// The meta tags (first of each name) and the first title, read in one pass over the text: the page is foreign, so
    /// nothing here may take longer than its length.
    /// </summary>
    private static (Dictionary<string, string> Meta, string? Title) ReadHead(string html)
    {
        var meta = new Dictionary<string, string>(StringComparer.OrdinalIgnoreCase);
        string? title = null;
        var pos = 0;
        while (pos < html.Length && (pos = html.IndexOf('<', pos)) >= 0)
        {
            if (string.CompareOrdinal(html, pos, "<!--", 0, 4) == 0)
            {
                var close = html.IndexOf("-->", pos + 4, StringComparison.Ordinal);
                if (close < 0) break;
                pos = close + 3;
                continue;
            }
            var start = ++pos;
            while (pos < html.Length && char.IsAsciiLetterOrDigit(html[pos])) pos++;
            if (pos == start) continue;
            var tag = html[start..pos].ToLowerInvariant();
            var attributes = ReadAttributes(html, ref pos);
            switch (tag)
            {
                case "meta":
                    if ((attributes.GetValueOrDefault("property") ?? attributes.GetValueOrDefault("name")) is { } name &&
                        attributes.GetValueOrDefault("content") is { } content && !string.IsNullOrWhiteSpace(content))
                        meta.TryAdd(name.Trim(), content);
                    break;
                // Their content is no markup.
                case "title" or "script" or "style" or "textarea":
                    var end = html.IndexOf("</" + tag, pos, StringComparison.OrdinalIgnoreCase);
                    if (end < 0) return (meta, title);
                    if (tag == "title") title ??= WebUtility.HtmlDecode(html[pos..end]);
                    pos = end + 2;
                    break;
            }
        }
        return (meta, title);
    }

    /// <summary>Reads from after a tag's name to after its <c>&gt;</c>.</summary>
    private static Dictionary<string, string> ReadAttributes(string html, ref int pos)
    {
        var found = new Dictionary<string, string>(StringComparer.OrdinalIgnoreCase);
        while (pos < html.Length)
        {
            var c = html[pos];
            if (c == '>') { pos++; break; }
            if (char.IsWhiteSpace(c) || c is '/' or '=') { pos++; continue; }
            var start = pos;
            while (pos < html.Length && !char.IsWhiteSpace(html[pos]) && html[pos] is not ('=' or '>' or '/')) pos++;
            var name = html[start..pos];
            while (pos < html.Length && char.IsWhiteSpace(html[pos])) pos++;
            if (pos >= html.Length || html[pos] != '=') continue;
            pos++;
            while (pos < html.Length && char.IsWhiteSpace(html[pos])) pos++;
            if (pos >= html.Length) break;
            string value;
            if (html[pos] is '"' or '\'')
            {
                var close = html.IndexOf(html[pos], pos + 1);
                if (close < 0) { pos = html.Length; break; }
                value = html[(pos + 1)..close];
                pos = close + 1;
            }
            else
            {
                start = pos;
                while (pos < html.Length && !char.IsWhiteSpace(html[pos]) && html[pos] != '>') pos++;
                value = html[start..pos];
            }
            found.TryAdd(name, WebUtility.HtmlDecode(value));
        }
        return found;
    }

    /// <summary>The page's text in the charset of its header, else of its first meta tags, else UTF-8.</summary>
    public static string Decode(byte[] bytes, string? charset)
    {
        if (charset is null)
        {
            var head = Encoding.Latin1.GetString(bytes, 0, Math.Min(bytes.Length, 2048));
            var at = head.IndexOf("charset=", StringComparison.OrdinalIgnoreCase);
            if (at >= 0) charset = new string(head[(at + 8)..].TrimStart('"', '\'').TakeWhile(c => char.IsAsciiLetterOrDigit(c) || c is '-' or '_').ToArray());
        }
        var encoding = Encoding.UTF8;
        try
        {
            if (charset?.Trim('"', '\'', ' ') is { Length: > 0 } name)
                encoding = CodePagesEncodingProvider.Instance.GetEncoding(name) ?? Encoding.GetEncoding(name);
        }
        catch (ArgumentException) { /* unknown: UTF-8 */ }
        return encoding.GetString(bytes);
    }
}
