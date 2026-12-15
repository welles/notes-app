using System.Diagnostics.CodeAnalysis;
using System.Text.RegularExpressions;

namespace Notes.Core.Web;

/// <summary>
/// A link from one item to another as Markdown refers to it: <c>[Titel](idea:&lt;id&gt;)</c> – the same as the clients'
/// <c>core/model/ItemLink.kt</c>. The id is a lowercase GUID with hyphens. Modules do not know each other: the core knows
/// the kinds and where the web shows them.
/// </summary>
public sealed partial record ItemLink(string Kind, Guid Id)
{
    public const string Idea = "idea";
    public const string Task = "task";

    /// <summary>Kinds and the web page of an item of that kind.</summary>
    private static readonly IReadOnlyDictionary<string, string> Pages = new Dictionary<string, string>
    {
        [Idea] = "/ideas/",
        [Task] = "/tasks?task=",
    };

    [GeneratedRegex("^([a-z]+):([0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12})\\z")] private static partial Regex Rx();

    /// <summary>Where the web shows the item.</summary>
    public string Path => Pages[Kind] + Id.ToString("D");

    public override string ToString() => $"{Kind}:{Id:D}";

    /// <summary>The Markdown of a link, e.g. <c>[Podcast](idea:…)</c>; brackets in the title are dropped.</summary>
    public string ToMarkdown(string title) =>
        $"[{(title.Replace("[", "").Replace("]", "").Replace('\n', ' ').Trim() is { Length: > 0 } t ? t : "…")}]({this})";

    /// <summary>
    /// A title for a link from free text (an item without title): its first line without any markup, at most 80
    /// characters (same as the clients' <c>ItemLink.titleFrom</c>).
    /// </summary>
    public static string TitleFrom(string? text)
    {
        var line = (text ?? "").Split('\n').Select(l => l.Trim()).FirstOrDefault(l => l.Length > 0) ?? "";
        var plain = Markdown.ToPlainText(line).TrimStart('•', '☐', '☑', ' ').Trim();
        return plain.Length <= 80 ? plain : plain[..79].TrimEnd() + "…";
    }

    public static bool TryParse(string url, [NotNullWhen(true)] out ItemLink? link)
    {
        var m = Rx().Match(url);
        link = m.Success && Pages.ContainsKey(m.Groups[1].Value) ? new ItemLink(m.Groups[1].Value, Guid.Parse(m.Groups[2].Value)) : null;
        return link is not null;
    }

    [GeneratedRegex(@"(?<!!)\[([^\[\]\n]+)\]\(([a-z]+:[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12})\)")]
    private static partial Regex LinkRx();

    [GeneratedRegex(@"\[\[([^\[\]\n]+)\]\]")] private static partial Regex ShortRx();

    /// <summary>What a title written as <c>[[Titel]]</c> in the stored text stands for in an editor's map: text, no link.</summary>
    public const string Text = "";

    /// <summary>
    /// The text as an editor shows it: each item link as <c>[[Titel]]</c>, without its id (same as the clients'
    /// <c>ItemLink.shorten</c>). <paramref name="known"/> gets each title's link, for <see cref="Expand"/>. A link stays
    /// whole where its short form would not come back as itself: a title already standing for another link, or written
    /// as <c>[[Titel]]</c> in the text already.
    /// </summary>
    public static string Shorten(string markdown, IDictionary<string, string> known)
    {
        // [[Titel]] already in the text is text: known as such (empty), it never becomes a link.
        var literal = markdown.Contains("[[", StringComparison.Ordinal) ? ShortRx().Matches(markdown).Select(m => m.Groups[1].Value).ToHashSet() : [];
        foreach (var title in literal) known[title] = Text;
        if (!markdown.Contains("](", StringComparison.Ordinal)) return markdown;
        return LinkRx().Replace(markdown, m =>
        {
            var (title, url) = (m.Groups[1].Value, m.Groups[2].Value);
            if (!TryParse(url, out _) || literal.Contains(title)) return m.Value;
            if (known.TryGetValue(title, out var other) && other != url) return m.Value;
            known[title] = url;
            return $"[[{title}]]";
            // (a literal title is known as Text already, so its link stays whole)
        });
    }

    /// <summary>
    /// The editor's text back as stored: <c>[[Titel]]</c> of a <paramref name="known"/> title as its link, else the link
    /// <paramref name="resolve"/> finds for it (e.g. the one idea of that title: copied from another idea, or typed); any
    /// other stays as typed.
    /// </summary>
    public static string Expand(string text, IReadOnlyDictionary<string, string> known, Func<string, string?>? resolve = null) =>
        !text.Contains("[[", StringComparison.Ordinal) ? text
            : ShortRx().Replace(text, m => (known.TryGetValue(m.Groups[1].Value, out var url) ? url : resolve?.Invoke(m.Groups[1].Value)) is { Length: > 0 } found
                ? $"[{m.Groups[1].Value}]({found})" : m.Value);

    /// <summary>Titles written as <c>[[Titel]]</c> that <paramref name="known"/> has no link for.</summary>
    public static IReadOnlyList<string> Unknown(string text, IReadOnlyDictionary<string, string> known) =>
        !text.Contains("[[", StringComparison.Ordinal) ? []
            : ShortRx().Matches(text).Select(m => m.Groups[1].Value).Where(t => !known.ContainsKey(t)).Distinct().ToList();

    /// <summary>
    /// What an editor inserts for a link to this item titled <paramref name="title"/>: the short form, known
    /// from now on, or the whole link if the title already stands for another one.
    /// </summary>
    public string ToEditor(string title, IDictionary<string, string> known)
    {
        var markdown = ToMarkdown(title);
        var shortTitle = markdown[1..markdown.IndexOf("](", StringComparison.Ordinal)];
        if (known.TryGetValue(shortTitle, out var other) && other != ToString()) return markdown;
        known[shortTitle] = ToString();
        return $"[[{shortTitle}]]";
    }

    /// <summary>All item links of a Markdown text, in order (each once).</summary>
    public static IReadOnlyList<ItemLink> In(string? markdown)
    {
        var found = new List<ItemLink>();
        if (string.IsNullOrEmpty(markdown) || !markdown.Contains("](", StringComparison.Ordinal)) return found;
        foreach (var block in Markdown.Parse(markdown))
        {
            var inlines = block switch
            {
                Markdown.Heading h => h.Inlines,
                Markdown.ListItem l => l.Inlines,
                Markdown.Line l => l.Inlines,
                _ => [],
            };
            Collect(inlines, found);
        }
        return found;
    }

    private static void Collect(IEnumerable<Markdown.Inline> inlines, List<ItemLink> found)
    {
        foreach (var n in inlines)
        {
            switch (n)
            {
                case Markdown.Link l when TryParse(l.Url, out var link):
                    if (!found.Contains(link)) found.Add(link);
                    break;
                case Markdown.Styled st: Collect(st.Children, found); break;
            }
        }
    }
}
