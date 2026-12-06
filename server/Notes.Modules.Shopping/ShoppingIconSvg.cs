using System.Text;
using System.Text.RegularExpressions;
using System.Xml;
using System.Xml.Linq;

namespace Notes.Modules.Shopping;

/// <summary>
/// The only SVG a product icon may be: basic shapes and gradients on a 64×64 canvas. Icons come from the AI and from any
/// app that pushes a product, and are shown in browsers, apps and widgets, so everything that is not on the allowlist
/// (scripts, styles, links, external references, text) is refused, and what is kept is written out anew from the parsed
/// tree. The result is canonical: sanitising it again gives the same string.
/// </summary>
public static partial class ShoppingIconSvg
{
    /// <summary>Upper limit of a stored icon (UTF-8).</summary>
    public const int MaxBytes = 8 * 1024;

    private const int MaxInputChars = 64 * 1024;
    private const int MaxElements = 400;
    private const int MaxDepth = 12;

    private static readonly XNamespace Svg = "http://www.w3.org/2000/svg";

    private static readonly HashSet<string> Elements =
    [
        "svg", "g", "defs", "path", "circle", "ellipse", "rect", "polygon", "polyline", "line", "linearGradient", "radialGradient", "stop",
    ];

    private static readonly HashSet<string> Attributes =
    [
        "viewBox", "d", "cx", "cy", "r", "rx", "ry", "x", "y", "width", "height", "x1", "y1", "x2", "y2", "fx", "fy", "points",
        "fill", "stroke", "stroke-width", "stroke-linecap", "stroke-linejoin", "stroke-dasharray", "stroke-dashoffset", "stroke-miterlimit", "fill-rule", "clip-rule", "opacity", "fill-opacity",
        "stroke-opacity", "transform", "id", "offset", "stop-color", "stop-opacity", "gradientUnits", "gradientTransform", "spreadMethod",
    ];

    private static readonly HashSet<string> Shapes = ["path", "circle", "ellipse", "rect", "polygon", "polyline", "line"];

    /// <summary>The attributes that may point at a gradient of the icon itself.</summary>
    private static readonly HashSet<string> Paint = ["fill", "stroke"];

    /// <summary>For <c>&lt;img src&gt;</c>: an SVG shown as an image runs no scripts and loads nothing, on top of the sanitising.</summary>
    public static string DataUrl(string icon) => "data:image/svg+xml;base64," + Convert.ToBase64String(Encoding.UTF8.GetBytes(icon));

    /// <summary>The canonical icon, or null if <paramref name="svg"/> is not an allowed icon.</summary>
    public static string? Sanitize(string? svg)
    {
        if (string.IsNullOrWhiteSpace(svg) || svg.Length > MaxInputChars) return null;
        XElement root;
        try
        {
            var settings = new XmlReaderSettings
            {
                DtdProcessing = DtdProcessing.Prohibit, // no entities, no external anything
                XmlResolver = null,
                IgnoreComments = true,
                IgnoreProcessingInstructions = true,
                IgnoreWhitespace = true,
                MaxCharactersInDocument = MaxInputChars,
            };
            using var reader = XmlReader.Create(new StringReader(svg.Trim()), settings);
            root = XDocument.Load(reader).Root!;
        }
        catch (XmlException)
        {
            return null;
        }

        if (root.Name != Svg + "svg" || !Canvas(root.Attribute("viewBox")?.Value)) return null;
        var count = 0;
        var clean = Copy(root, 0, ref count);
        if (clean is null || !Drawable(clean)) return null;
        // Sized by whoever shows it.
        clean.Attribute("width")?.Remove();
        clean.Attribute("height")?.Remove();
        clean.SetAttributeValue("viewBox", "0 0 64 64");
        var text = clean.ToString(SaveOptions.DisableFormatting);
        return Encoding.UTF8.GetByteCount(text) <= MaxBytes ? text : null;
    }

    /// <summary>Something is drawn, and every url(#id) points at a gradient of the icon (else it draws nothing there).</summary>
    private static bool Drawable(XElement svg)
    {
        var all = svg.Descendants().ToList();
        if (!all.Any(e => Shapes.Contains(e.Name.LocalName))) return false;
        var gradients = all.Where(e => e.Name.LocalName is "linearGradient" or "radialGradient")
            .Select(e => e.Attribute("id")?.Value).OfType<string>().ToHashSet();
        return all.SelectMany(e => e.Attributes()).Where(a => a.Value.StartsWith("url(", StringComparison.Ordinal))
            .All(a => gradients.Contains(a.Value[5..^1]));
    }

    private static XElement? Copy(XElement source, int depth, ref int count)
    {
        if (depth > MaxDepth || ++count > MaxElements) return null;
        if (source.Name.Namespace != Svg || !Elements.Contains(source.Name.LocalName)) return null;
        if (source.Name.LocalName == "svg" && depth > 0) return null;
        var copy = new XElement(Svg + source.Name.LocalName);
        if (depth == 0) copy.Add(new XAttribute("xmlns", Svg.NamespaceName)); // first, as everyone writes it
        foreach (var attribute in source.Attributes())
        {
            if (attribute.IsNamespaceDeclaration)
            {
                // Only the SVG namespace itself (no xlink and friends).
                if (attribute.Name.LocalName == "xmlns" && attribute.Value == Svg.NamespaceName) continue;
                return null;
            }
            var name = attribute.Name.LocalName;
            if (attribute.Name.Namespace != XNamespace.None || !Attributes.Contains(name) || !Value(name, attribute.Value)) return null;
            copy.SetAttributeValue(name, attribute.Value.Trim());
        }
        foreach (var node in source.Nodes())
        {
            switch (node)
            {
                case XElement child:
                    if (Copy(child, depth + 1, ref count) is not { } c) return null;
                    copy.Add(c);
                    break;
                case XText text when string.IsNullOrWhiteSpace(text.Value):
                    break;
                default:
                    return null; // text, CDATA: an icon has no words
            }
        }
        return copy;
    }

    private static bool Value(string name, string value)
    {
        if (value.Length > 4000 || !SafeChars().IsMatch(value)) return false;
        if (name == "id") return Id().IsMatch(value);
        if (value.Contains("url", StringComparison.OrdinalIgnoreCase)) return Paint.Contains(name) && LocalUrl().IsMatch(value.Trim());
        return true;
    }

    private static bool Canvas(string? viewBox) =>
        viewBox is not null && Numbers().Split(viewBox.Trim()) is var parts && parts.Length == 4
            && parts.Select(p => double.TryParse(p, System.Globalization.NumberStyles.Float, System.Globalization.CultureInfo.InvariantCulture, out var v) ? v : double.NaN)
                .SequenceEqual([0d, 0d, 64d, 64d]);

    /// <summary>Numbers, colours, ids, path data and transform functions: no quotes, colons, slashes, semicolons or markup.</summary>
    [GeneratedRegex(@"^[A-Za-z0-9#.,%()\s+\-_]*$")]
    private static partial Regex SafeChars();

    [GeneratedRegex(@"^[A-Za-z_][A-Za-z0-9_.\-]{0,63}$")]
    private static partial Regex Id();

    [GeneratedRegex(@"^url\(#[A-Za-z_][A-Za-z0-9_.\-]{0,63}\)$")]
    private static partial Regex LocalUrl();

    [GeneratedRegex(@"[\s,]+")]
    private static partial Regex Numbers();
}
