namespace Notes.Core.Modules;

/// <summary>
/// A module's launcher artwork as an icon for the web app (sidebar, empty states), so the module looks the same as its
/// app on the phone. The markup uses the adaptive icon's 108×108 canvas (the same path data as the app's
/// <c>ic_launcher_foreground.xml</c>, with its colours); the icon shows the safe zone (21..87) in MudBlazor's 24×24 box.
/// Shapes without a fill need <c>fill="none"</c>, otherwise they take the text colour.
/// </summary>
public static class AppIcon
{
    public static string FromLauncher(string markup) => $"<g transform=\"scale(0.363636) translate(-21 -21)\">{markup}</g>";
}
