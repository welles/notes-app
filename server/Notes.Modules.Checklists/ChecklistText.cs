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
    /// NFC, trimmed, a leading count ("3×", "2 x") dropped, inner whitespace collapsed to one space, lower case (invariant):
    /// "3× T-Shirt" draws the same as "T-Shirt".
    /// </summary>
    public static string Normalize(string text)
    {
        var clean = Whitespace().Replace(text.Normalize(NormalizationForm.FormC).Trim(), " ");
        var bare = Count().Replace(clean, "");
        return (bare.Length > 0 ? bare : clean).ToLowerInvariant();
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

    [GeneratedRegex(@"\s+")]
    private static partial Regex Whitespace();

    [GeneratedRegex(@"^\d+\s?(?:×\s?|x\s)(?=\S)", RegexOptions.IgnoreCase)]
    private static partial Regex Count();
}
