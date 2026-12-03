using MudBlazor;

namespace Notes.Server.Components.Layout;

/// <summary>
/// Design tokens of the web app ("Rahmen und Papier", docs/ui.md): a neutral frame, colour only on the paper
/// and the active context's accent. One font family for every text style, no upper-case buttons.
/// </summary>
public static class NotesTheme
{
    private static readonly string[] Font = ["system-ui", "-apple-system", "Segoe UI", "Roboto", "Noto Sans", "sans-serif"];

    private static T Style<T>(string size, string lineHeight, string weight, string letterSpacing = "normal") where T : BaseTypography, new() =>
        new() { FontFamily = Font, FontSize = size, LineHeight = lineHeight, FontWeight = weight, LetterSpacing = letterSpacing, TextTransform = "none" };

    public static MudTheme Theme { get; } = new()
    {
        PaletteLight = new PaletteLight
        {
            Primary = "#4f5bd5",
            Background = "#f7f7f9",
            Surface = "#ffffff",
            AppbarBackground = "#ffffff",
            AppbarText = "#1d1e24",
            DrawerBackground = "#ffffff",
            TextPrimary = "#1d1e24",
            TextSecondary = "#5c5f6e",
            LinesDefault = "#d5d7e0",
            LinesInputs = "#c4c7d2",
            Divider = "#d5d7e0",
            Error = "#c62828",
            Warning = "#b26a00",
        },
        PaletteDark = new PaletteDark
        {
            Primary = "#8c96ff",
            Background = "#1b1c22",
            Surface = "#24252d",
            AppbarBackground = "#24252d",
            AppbarText = "#e6e6ec",
            DrawerBackground = "#24252d",
            TextPrimary = "#e6e6ec",
            TextSecondary = "#a9acba",
            LinesDefault = "#44464f",
            LinesInputs = "#5a5c66",
            Divider = "#44464f",
            Error = "#ff8a80",
            Warning = "#ffb74d",
        },
        LayoutProperties = new LayoutProperties { DefaultBorderRadius = "8px", AppbarHeight = "56px" },
        Typography = new Typography
        {
            Default = Style<DefaultTypography>("0.875rem", "1.43", "400"),
            H1 = Style<H1Typography>("1.25rem", "1.4", "500"),
            H2 = Style<H2Typography>("1.25rem", "1.4", "500"),
            H3 = Style<H3Typography>("1.25rem", "1.4", "500"),
            H4 = Style<H4Typography>("1.25rem", "1.4", "500"),
            H5 = Style<H5Typography>("1.25rem", "1.4", "500"),
            H6 = Style<H6Typography>("1.25rem", "1.4", "500"),
            Subtitle1 = Style<Subtitle1Typography>("1rem", "1.5", "500"),
            Subtitle2 = Style<Subtitle2Typography>("0.875rem", "1.43", "500"),
            Body1 = Style<Body1Typography>("1rem", "1.5", "400"),
            Body2 = Style<Body2Typography>("0.875rem", "1.43", "400"),
            Button = Style<ButtonTypography>("0.875rem", "1.43", "500"),
            Caption = Style<CaptionTypography>("0.75rem", "1.33", "400"),
            Overline = Style<OverlineTypography>("0.75rem", "1.33", "500", "0.03em"),
        },
    };
}
