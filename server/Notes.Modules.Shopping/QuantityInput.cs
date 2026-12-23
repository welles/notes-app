using System.Globalization;
using System.Text.RegularExpressions;

namespace Notes.Modules.Shopping;

/// <summary>
/// An entry's quantity as the dialog edits it: a number (with − / +) and a free unit. Stored it stays one text
/// ("200 ml", "2", "etwas"), see <see cref="ShoppingItem.Quantity"/>. The app has the same (<c>QuantityInput.kt</c>).
/// </summary>
public sealed partial class QuantityInput
{
    public const int MaxNumber = 99_999;
    public const int NumberLength = 10;
    public const int UnitLength = 40;

    private static readonly CultureInfo German = CultureInfo.GetCultureInfo("de-DE");

    private readonly string? _stored;
    private readonly string _storedNumber;
    private readonly string _storedUnit;

    /// <summary>Text that does not start with a plain number ("etwas", "1/2 Bund", "2-3") is all unit.</summary>
    public QuantityInput(string? stored)
    {
        _stored = stored;
        var text = ShoppingText.Clean(stored ?? "");
        var m = Parts().Match(text);
        (Number, Unit) = m.Success ? (m.Groups["n"].Value, m.Groups["u"].Value) : ("", text);
        (_storedNumber, _storedUnit) = (Number, Unit);
    }

    /// <summary>As typed ("0,5"); empty = no number.</summary>
    public string? Number { get; set; }

    /// <summary>Free text; empty = pieces.</summary>
    public string? Unit { get; set; }

    /// <summary>The number typed, valid or not; null if there is none. A point is a decimal point ("0.5") except in "1.500": that is 1500 in German.</summary>
    private decimal? Value =>
        decimal.TryParse(Thousands().IsMatch(Number?.Trim() ?? "") ? Number!.Replace(".", "") : Number?.Trim().Replace(',', '.'), NumberStyles.AllowDecimalPoint, CultureInfo.InvariantCulture, out var v)
            ? Math.Round(v, 3, MidpointRounding.AwayFromZero) : null;

    /// <summary>No number, or one above 0 up to <see cref="MaxNumber"/>. What was stored stays valid.</summary>
    public bool Valid => Untouched || string.IsNullOrWhiteSpace(Number) || Value is > 0 and <= MaxNumber;

    public bool CanLess => Value > 1;

    /// <summary>Not for an amount that is all unit ("1/2 Bund", "2-3"): a 1 in front would change what it says.</summary>
    public bool CanMore => Value is { } v ? v < MaxNumber : !(string.IsNullOrWhiteSpace(Number) && Unit?.TrimStart() is [>= '0' and <= '9', ..]);

    /// <summary>The next whole number; 1 without one.</summary>
    public void More() => Number = Format(Math.Clamp(Math.Floor(Value ?? 0) + 1, 1, MaxNumber));

    /// <summary>The previous whole number, down to 1.</summary>
    public void Less() => Number = Format(Math.Clamp(Math.Ceiling(Value ?? 2) - 1, 1, MaxNumber));

    /// <summary>The text to store, null for none. Left alone, it is exactly what was stored ("500g").</summary>
    public string? Text
    {
        get
        {
            if (Untouched) return _stored;
            var text = ShoppingText.Clean($"{(Value is { } v ? Format(v) : "")} {Unit}");
            return text.Length == 0 ? null : text;
        }
    }

    private bool Untouched => (Number ?? "") == _storedNumber && (Unit ?? "") == _storedUnit;

    private static string Format(decimal value) => value.ToString("0.###", German);

    [GeneratedRegex(@"^[1-9][0-9]{0,2}\.[0-9]{3}$", RegexOptions.CultureInvariant)]
    private static partial Regex Thousands();

    // A unit may start with a digit ("2 500 g Packung"), but "1 1/2" is no number with a unit.
    [GeneratedRegex(@"^(?<n>[0-9]+(?:[.,][0-9]+)?)\s*(?<u>(?:(?<=\s)[0-9](?![0-9]*/)|[\p{L}×(]).*)?$", RegexOptions.CultureInvariant)]
    private static partial Regex Parts();
}
