using System.Security.Cryptography;
using System.Text;
using System.Text.RegularExpressions;

namespace Notes.Modules.Shopping;

/// <summary>The fixed category set, in the order one walks through a typical supermarket.</summary>
public static class ShoppingCategories
{
    public static readonly IReadOnlyList<(string Key, string Label)> All =
    [
        ("produce", "Obst & Gemüse"),
        ("bakery", "Brot & Backwaren"),
        ("dairy", "Kühlregal"),
        ("meat", "Fleisch, Wurst & Fisch"),
        ("frozen", "Tiefkühl"),
        ("pantry", "Nudeln, Reis & Konserven"),
        ("baking", "Backen & Gewürze"),
        ("breakfast", "Frühstück"),
        ("sweets", "Süßes & Snacks"),
        ("drinks", "Getränke"),
        ("drugstore", "Drogerie"),
        ("household", "Haushalt"),
    ];

    /// <summary>Deliberately no category (chosen by the user or answered by the AI): shown like none, never filled in.</summary>
    public const string None = "none";

    /// <summary>Known key or null: unknown keys (from newer versions) are shown as no category but kept in the data.</summary>
    public static string? Known(string? key) => key is not null && All.Any(c => c.Key == key) ? key : null;

    public static string Label(string key) => All.FirstOrDefault(c => c.Key == key).Label ?? key;

    /// <summary>Sort index; no category comes first.</summary>
    public static int Order(string? key) => Known(key) is { } k ? All.ToList().FindIndex(c => c.Key == k) + 1 : 0;
}

/// <summary>Text rules shared with the clients (same results on every platform).</summary>
public static partial class ShoppingText
{
    /// <summary>Namespace of the product ids (UUIDv5).</summary>
    public static readonly Guid ProductNamespace = new("7566c10e-064b-4eff-a3a0-2ba5474a3cd6");

    /// <summary>NFC, trimmed, inner whitespace collapsed to one space, lower case (invariant).</summary>
    public static string Normalize(string name) =>
        Whitespace().Replace(name.Normalize(NormalizationForm.FormC).Trim(), " ").ToLowerInvariant();

    /// <summary>"Milch" and " milch " are the same product on every device.</summary>
    public static Guid ProductId(string name)
    {
        var ns = ProductNamespace.ToByteArray(bigEndian: true);
        var bytes = Encoding.UTF8.GetBytes(Normalize(name));
        var hash = SHA1.HashData([.. ns, .. bytes]);
        hash[6] = (byte)((hash[6] & 0x0F) | 0x50);
        hash[8] = (byte)((hash[8] & 0x3F) | 0x80);
        return new Guid(hash.AsSpan(0, 16), bigEndian: true);
    }

    /// <summary>Trimmed, inner whitespace collapsed (how names are stored).</summary>
    public static string Clean(string input) => Whitespace().Replace(input.Trim(), " ");

    /// <summary>"2 Milch" → ("2", "Milch"), "500 g Hack" → ("500 g", "Hack"); otherwise no quantity.</summary>
    public static (string? Quantity, string Name) Split(string input)
    {
        var text = Clean(input);
        var m = QuantityPrefix().Match(text);
        return m.Success ? (m.Groups["q"].Value, m.Groups["n"].Value) : (null, text);
    }

    [GeneratedRegex(@"\s+")]
    private static partial Regex Whitespace();

    // "El" is a name ("2 El Tony Mate"), EL a spoon.
    [GeneratedRegex(@"^(?<q>\d+(?:[.,]\d+)?\s?(?:x|×|g|kg|mg|ml|cl|l|liter|stk\.?|stück|pck\.?|pkg\.?|packungen|packung|pack|dosen|dose|flaschen|flasche|becher|bund|gläser|glas|beutel|tüten|tüte|kisten|kiste|netz|rollen|rolle|(?-i:EL|el|TL|tl)|dl|prisen|prise|zehen|zehe|scheiben|scheibe|stangen|stange|würfel|tassen|tasse)?)\s(?<n>\S.*)$",
        RegexOptions.IgnoreCase | RegexOptions.CultureInvariant)]
    private static partial Regex QuantityPrefix();
}
