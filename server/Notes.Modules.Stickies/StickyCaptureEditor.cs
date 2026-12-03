using MudBlazor;
using Notes.Core.Web;

namespace Notes.Modules.Stickies;

/// <summary>"Neu" in the web shell opens the post-it editor.</summary>
internal sealed class StickyCaptureEditor : ICaptureEditor
{
    public string TargetKey => StickiesModule.ModuleKey;

    public Task OpenNewAsync(IDialogService dialogs, Guid contextId, string text) => StickyEditDialog.OpenNewAsync(dialogs, contextId, text);
}
