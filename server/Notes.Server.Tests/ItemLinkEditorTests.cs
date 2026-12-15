using Notes.Core.Web;

namespace Notes.Server.Tests;

/// <summary>Links in an editor as <c>[[Titel]]</c>, stored with their id.</summary>
public class ItemLinkEditorTests
{
    private const string A = "idea:01a276f3-9db3-741a-8f90-0faeb6674db1";
    private const string B = "task:01a276f3-8305-70f8-a1f5-1ec443733533";

    [Fact]
    public void Links_show_without_their_id_and_come_back_as_they_were()
    {
        var stored = $"Im [Workshop]({A}) bauen\n- [Holz kaufen]({B})\n![Bild](image:{new string('a', 64)}.webp) [Web](https://example.org)";
        var known = new Dictionary<string, string>();
        var shown = ItemLink.Shorten(stored, known);
        Assert.Equal($"Im [[Workshop]] bauen\n- [[Holz kaufen]]\n![Bild](image:{new string('a', 64)}.webp) [Web](https://example.org)", shown);
        Assert.Equal(stored, ItemLink.Expand(shown, known));
        Assert.Equal(stored.Replace(" bauen", " zusammen bauen"), ItemLink.Expand(shown.Replace(" bauen", " zusammen bauen"), known));
    }

    [Fact]
    public void A_link_stays_whole_where_its_short_form_would_not_come_back()
    {
        var known = new Dictionary<string, string>();
        // The same title for two links, and a title written as [[…]] already.
        var stored = $"[Plan]({A}) und [Plan]({B}), [Notiz]({A}) neben [[Notiz]]";
        var shown = ItemLink.Shorten(stored, known);
        Assert.Equal($"[[Plan]] und [Plan]({B}), [Notiz]({A}) neben [[Notiz]]", shown);
        Assert.Equal(stored, ItemLink.Expand(shown, known));
    }

    [Fact]
    public void A_copied_title_finds_its_link_and_text_stays_text()
    {
        var known = new Dictionary<string, string>();
        Assert.Equal($"Siehe [Workshop]({A}) und [[Neu]]", ItemLink.Expand("Siehe [[Workshop]] und [[Neu]]", known, t => t == "Workshop" ? A : null));
        Assert.Equal(["Workshop", "Neu"], ItemLink.Unknown("[[Workshop]] [[Neu]] [[Workshop]]", known));
        // Known from before, then [[Plan]] arrives as text from elsewhere: it stays text.
        known["Plan"] = A;
        Assert.Equal($"[[Plan]] neben [Plan]({A})", ItemLink.Shorten($"[[Plan]] neben [Plan]({A})", known));
        Assert.Equal($"[[Plan]] neben [Plan]({A})", ItemLink.Expand($"[[Plan]] neben [Plan]({A})", known));
    }

    [Fact]
    public void Inside_a_short_link_is_no_search_for_a_new_one()
    {
        const string text = "a [[Plan]] b [[x";
        Assert.False(ItemLink.InShortLink(text, 3)); // right after the first [
        Assert.True(ItemLink.InShortLink(text, 4));  // right after [[
        Assert.True(ItemLink.InShortLink(text, 8));  // before ]]
        Assert.False(ItemLink.InShortLink(text, 10)); // after ]]
        Assert.False(ItemLink.InShortLink(text, text.Length));
    }

    [Fact]
    public void An_unknown_title_stays_as_typed_and_a_picked_one_is_known()
    {
        var known = new Dictionary<string, string>();
        Assert.Equal("[[Neu]]", ItemLink.Expand("[[Neu]]", known));
        Assert.True(ItemLink.TryParse(A, out var link));
        Assert.Equal("[[Workshop]]", link.ToEditor("Work[shop]", known));
        Assert.Equal($"Siehe [Workshop]({A})", ItemLink.Expand("Siehe [[Workshop]]", known));
        Assert.True(ItemLink.TryParse(B, out var other));
        Assert.Equal($"[Workshop]({B})", other.ToEditor("Workshop", known));
    }
}
