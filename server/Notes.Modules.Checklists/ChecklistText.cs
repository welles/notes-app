using System.Security.Cryptography;
using System.Text;
using System.Text.RegularExpressions;

namespace Notes.Modules.Checklists;

/// <summary>
/// The key of a point's or section's icon (<see cref="ChecklistIcon"/>): the same text has the same icon in every template
/// and run, on every device. Shared cases: <c>api/checklist-icon-ids.json</c>.
/// </summary>
public static partial class ChecklistText
{
    /// <summary>Namespace of the icon ids (UUIDv5).</summary>
    public static readonly Guid IconNamespace = new("774fa3bc-2fb2-4fa3-a49e-85905deaa772");

    /// <summary>
    /// NFC; every run of white space (the characters of <see cref="Space"/>, the same set on every platform) to one space,
    /// trimmed; the leading counts of ASCII digits with "×" or "x" ("3×", "3 x", "3X ", also several) dropped unless nothing would be left;
    /// lower case per character (invariant, simple mapping). "3× T-Shirt" draws the same as "T-Shirt".
    /// </summary>
    public static string Normalize(string text) => Bare(text).ToLowerInvariant();

    /// <summary>
    /// The text as it is drawn and stored for its icon: <see cref="Normalize"/> without the lower case ("3× T-Shirt" →
    /// "T-Shirt"), so a count never ends up in the picture.
    /// </summary>
    public static string Bare(string text)
    {
        var clean = Whitespace().Replace(text.Normalize(NormalizationForm.FormC), " ").Trim(' ');
        var bare = Count().Replace(clean, "");
        return bare.Length > 0 ? bare : clean;
    }

    /// <summary>Id of the <see cref="ChecklistIcon"/> for a title.</summary>
    public static Guid IconId(string text)
    {
        var ns = IconNamespace.ToByteArray(bigEndian: true);
        var hash = SHA1.HashData([.. ns, .. Encoding.UTF8.GetBytes(Normalize(text))]);
        hash[6] = (byte)((hash[6] & 0x0F) | 0x50);
        hash[8] = (byte)((hash[8] & 0x3F) | 0x80);
        return new Guid(hash.AsSpan(0, 16), bigEndian: true);
    }

    /// <summary>White space as .NET's <c>\s</c> knows it, spelled out so that other platforms use exactly the same.</summary>
    public const string Space = "\t\n\u000B\f\r \u0085\u00A0\u1680\u2000-\u200A\u2028\u2029\u202F\u205F\u3000";

    [GeneratedRegex("[" + Space + "]+", RegexOptions.CultureInvariant)]
    private static partial Regex Whitespace();

    // All leading counts ("2× 3× Socken" → "Socken"): stripping again changes nothing, so the id of the bare text is the id of the title.
    [GeneratedRegex(@"^(?:[0-9]+ ?(?:× ?|[xX] ))+(?=[^ ])", RegexOptions.CultureInvariant)]
    private static partial Regex Count();
}
