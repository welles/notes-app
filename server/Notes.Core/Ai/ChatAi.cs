namespace Notes.Core.Ai;

/// <summary>One message of a conversation: by the person or by Claude.</summary>
public sealed record ChatMessage(bool FromUser, string Text);

/// <summary>How a streamed answer ended.</summary>
public enum ChatEnd
{
    Done,

    /// <summary>Stopped before the end (length, searches used up): what came so far is the answer.</summary>
    Cut,

    /// <summary>The model declined to answer.</summary>
    Refused,

    /// <summary>The request failed (the model is paused, as for <see cref="IStructuredAi"/>).</summary>
    Failed,

    /// <summary>No AI or paused: nothing was asked.</summary>
    Unavailable,
}

/// <summary>What arrives while Claude answers in a conversation.</summary>
public abstract record ChatEvent
{
    /// <summary>The next piece of the answer (Markdown).</summary>
    public sealed record Text(string Delta) : ChatEvent;

    /// <summary>Claude searches the web (for <see cref="Query"/>, if known).</summary>
    public sealed record Searching(string? Query) : ChatEvent;

    /// <summary>A page the answer relies on (each once).</summary>
    public sealed record Source(string Url, string Title) : ChatEvent;

    /// <summary>Always the last event.</summary>
    public sealed record End(ChatEnd Reason) : ChatEvent;
}

/// <summary>
/// A conversation with a language model, the answer streamed (unlike <see cref="IStructuredAi"/>, which asks for JSON).
/// Shares the key and the pauses after errors with it.
/// </summary>
public interface IChatAi
{
    /// <summary>Configured and the model of <paramref name="options"/> not paused.</summary>
    bool IsAvailable(AiOptions options);

    /// <summary>
    /// Claude's answer to the last message of <paramref name="messages"/> (the first and the last are the person's), with
    /// web search if <paramref name="webSearch"/>. Ends with <see cref="ChatEvent.End"/>; never throws for the API's errors.
    /// </summary>
    IAsyncEnumerable<ChatEvent> ChatAsync(string instructions, IReadOnlyList<ChatMessage> messages, AiOptions options, bool webSearch, CancellationToken ct = default);
}

/// <summary>No AI: every conversation ends at once.</summary>
public sealed class NoChatAi : IChatAi
{
    public static readonly NoChatAi Instance = new();

    public bool IsAvailable(AiOptions options) => false;

    public async IAsyncEnumerable<ChatEvent> ChatAsync(string instructions, IReadOnlyList<ChatMessage> messages, AiOptions options, bool webSearch, [System.Runtime.CompilerServices.EnumeratorCancellation] CancellationToken ct = default)
    {
        await Task.CompletedTask;
        yield return new ChatEvent.End(ChatEnd.Unavailable);
    }
}
