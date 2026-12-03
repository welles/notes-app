using MudBlazor;

namespace Notes.Core.Web;

/// <summary>
/// The full editor of a capture target in the web app. The shell opens it for "Neu" (FAB, expand icon in quick
/// capture) without knowing the module; the editor creates and saves the entity itself.
/// </summary>
public interface ICaptureEditor
{
    /// <summary>Key of the <see cref="Notes.Core.Capture.ICaptureTarget"/> this editor belongs to.</summary>
    string TargetKey { get; }

    /// <summary>Opens an empty editor in <paramref name="contextId"/>, prefilled with <paramref name="text"/>.</summary>
    Task OpenNewAsync(IDialogService dialogs, Guid contextId, string text);
}
