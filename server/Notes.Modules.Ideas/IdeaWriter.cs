using System.Text.Json;
using System.Text.Json.Nodes;
using Microsoft.EntityFrameworkCore;
using Microsoft.Extensions.Configuration;
using Microsoft.Extensions.Logging;
using Notes.Core.Ai;
using Notes.Core.Data;
using Notes.Core.Sync;
using Notes.Core.Web;

namespace Notes.Modules.Ideas;

public enum IdeaWriteStatus
{
    Done,

    /// <summary>No such idea (or deleted).</summary>
    NotFound,

    /// <summary>The idea is not (or no longer) at the version asked about: changed elsewhere, or by typing meanwhile.</summary>
    Changed,

    /// <summary>Nothing to work with (empty), or longer than <see cref="IdeaWriter.MaxLength"/>.</summary>
    Unsuitable,

    /// <summary>No AI, paused, or today's cap reached.</summary>
    Unavailable,

    /// <summary>Asked, but no usable answer.</summary>
    Failed,
}

/// <summary>An answer to one of the questions of <see cref="IdeaWriter.QuestionsAsync"/>.</summary>
public sealed record IdeaAnswer(string Question, string Answer);

/// <summary>
/// Claude works on an idea when asked (the large model): orders notes that grew over time into a document, asks the
/// questions that take an idea further and writes the answers in. Each result is a version of its own by <c>claude</c>,
/// undone through the history. Only on the version the person saw (<see cref="IdeaWriteStatus.Changed"/> otherwise), and
/// written only if it is still the idea's version when the answer comes. Own daily cap <c>Notes:Ai:IdeaAssistPerDay</c>.
/// </summary>
public sealed class IdeaWriter(
    IDbContextFactory<NotesDbContext> dbFactory,
    SyncService sync,
    IStructuredAi ai,
    IChatAi chat,
    IdeasService ideas,
    TimeProvider time,
    ILogger<IdeaWriter> log,
    IConfiguration? config = null)
{
    /// <summary>Longer texts are not worked on (an answer writes the whole text out again).</summary>
    public const int MaxLength = 30_000;

    public const int MaxAnswerLength = 5_000;

    /// <summary>Opus; writing a long text out takes a few minutes.</summary>
    public static readonly AiOptions Options = new("claude-opus-5-5", AiEffort.Medium, TimeSpan.FromMinutes(5), 20_000);

    internal const string ArrangeInstructions = """
        Du bringst eine Idee in Form. Du bekommst ihren Titel und ihren Text (Markdown): Notizen, Anhängsel und
        Stichworte, wie sie über die Zeit dazugekommen sind. Mach daraus ein gegliedertes Dokument.
        - Nichts erfinden und nichts weglassen: Jeder Gedanke des Texts kommt vor. Nur sortieren und zusammenfassen, was
          doppelt ist.
        - Zusammengehöriges zusammen, vom Kern zu den Einzelheiten. Offene Fragen und Ungeklärtes ans Ende.
        - Dezentes Markdown: Absätze, Listen, wo es Aufzählungen sind, Zwischenüberschriften (##) nur, wenn der Text lang
          genug dafür ist. Kein Fettdruck zur Zierde, keine Emojis, keine Einleitung und kein Schlusswort.
        - Sprache, Ton und möglichst auch den Wortlaut des Texts beibehalten.
        - Links und Bilder (etwa ![](image:…), [Text](https://…) oder Verweise auf andere Ideen wie [Titel](idea:…)) unverändert übernehmen.
        - Den Titel nicht als Überschrift an den Anfang setzen: Er steht schon darüber.
        - title (nur wenn verlangt): ein knapper Titel (2 bis 6 Wörter), der den Gegenstand benennt.
        """;

    internal const string QuestionInstructions = """
        Du hilfst, eine Idee weiterzudenken. Du bekommst ihren Titel und ihren Text. Stell zwei bis vier Fragen, die die
        Idee am meisten weiterbringen: was noch offen oder unklar ist, worauf es ankommt, was der nächste Schritt wäre.
        Jede Frage kurz, konkret und für sich zu beantworten; keine, die der Text schon beantwortet. Du-Form, in der
        Sprache des Texts.
        """;

    internal const string AnswerInstructions = """
        Du arbeitest Antworten in eine Idee ein. Du bekommst Titel und Text der Idee (Markdown) und Fragen dazu mit den
        Antworten, getippt oder diktiert. Gib den ganzen Text zurück, mit den Antworten an der passenden Stelle
        eingearbeitet.
        - Der bisherige Text bleibt, wie er ist, bis auf das, was eine Antwort ergänzt oder ändert.
        - Die Antworten im Stil des Texts, als Sätze oder Listenpunkte; Füllwörter und Versprecher aus Diktaten raus,
          inhaltlich aber genau das, was geantwortet wurde. Nichts dazu erfinden.
        - Die Fragen selbst kommen nicht in den Text, Fragen ohne Antwort fallen weg.
        - Dezentes Markdown, keine Emojis. Links und Bilder unverändert übernehmen.
        """;

    /// <summary>Opus for the conversation, with web search; a short answer, streamed.</summary>
    public static readonly AiOptions ChatOptions = new("claude-opus-5-5", AiEffort.Medium, TimeSpan.FromMinutes(5), 8_000);

    public const int MaxChatMessages = 40;
    /// <summary>Longest message of the person.</summary>
    public const int MaxChatMessageLength = 10_000;

    /// <summary>Longest answer of Claude (with its sources), well above what <see cref="ChatOptions"/> lets it write.</summary>
    public const int MaxChatAnswerLength = 60_000;

    internal const string ChatInstructions = """
        Du sprichst mit jemandem über eine seiner Ideen. Unten stehen die Idee (Titel und Text), die Ideen, mit denen sie
        verknüpft ist, und die Titel der anderen Ideen im selben Kontext.
        - Denk mit: Rückfragen, Einwände, Möglichkeiten, nächste Schritte. Nicht loben und nicht wiederholen, was im Text
          schon steht.
        - Knapp und im Gesprächston, in der Sprache der Person, Du-Form. Sparsames Markdown, keine Emojis.
        - Bei Fakten, die du nicht sicher weißt (etwa „Gibt es das schon?“, Preise, Anbieter, Aktuelles), such im Web und
          sag, woher du es hast.
        - Du änderst den Text der Idee nicht. Das Ergebnis des Gesprächs kann die Person danach einarbeiten lassen.
        """;

    internal const string AdoptInstructions = """
        Du arbeitest das Ergebnis eines Gesprächs in eine Idee ein. Du bekommst Titel und Text der Idee (Markdown) und das
        Gespräch darüber zwischen der Person und Claude. Gib den ganzen Text zurück, ergänzt um das, was dabei
        herausgekommen ist: Entscheidungen, neue Gedanken, Antworten, gefundene Fakten mit ihren Links.
        - Der bisherige Text bleibt, wie er ist, bis auf das, was das Gespräch ergänzt oder ändert.
        - Nur, was die Person gesagt, gewählt oder bestätigt hat, und gefundene Fakten. Vorschläge, die sie abgelehnt
          oder nicht aufgegriffen hat, fallen weg; was offen geblieben ist, kommt als offene Frage hinein.
        - Kein Protokoll und keine Gesprächsform („im Gespräch kam heraus …“), sondern im Stil des Texts.
        - Dezentes Markdown, keine Emojis. Links und Bilder unverändert übernehmen.
        """;

    internal const string MergeInstructions = """
        Du führst zwei Ideen zusammen, die dieselbe Idee sind. Du bekommst Titel und Text (Markdown) beider. Gib einen Text
        zurück, der alles aus beiden enthält.
        - Nichts erfinden und nichts weglassen: Jeder Gedanke aus beiden Texten kommt vor. Was doppelt ist, nur einmal.
        - Die erste Idee ist die Grundlage: ihr Aufbau, ihr Ton, möglichst ihr Wortlaut. Das Neue aus der zweiten kommt an
          die passende Stelle.
        - Dezentes Markdown, keine Emojis, keine Einleitung. Links und Bilder unverändert übernehmen; einen Verweis der
          einen Idee auf die andere weglassen.
        - Den Titel nicht als Überschrift an den Anfang setzen.
        """;

    private readonly Lock _countLock = new();
    private DateOnly _day;
    private int _askedToday;

    /// <summary>Questions a day at most.</summary>
    public int PerDay { get; } = config?.GetValue<int?>("Notes:Ai:IdeaAssistPerDay") is { } n ? Math.Max(0, n) : 40;

    /// <summary>AI configured and not paused (the buttons can be offered).</summary>
    public bool Available => ai.IsAvailable(Options);

    /// <summary>Orders the text into a document (and gives it a title if it has none).</summary>
    public async Task<IdeaWriteStatus> ArrangeAsync(Guid id, long version, CancellationToken ct = default)
    {
        var (status, idea) = await CheckAsync(id, version, ct);
        if (idea is null) return status;
        var properties = new JsonObject { ["content"] = new JsonObject { ["type"] = "string" } };
        if (idea.Title is null) properties["title"] = new JsonObject { ["type"] = "string" };
        var answer = await ai.AskAsync(ArrangeInstructions, Input(idea) + (idea.Title is null ? "\n\n(title verlangt)" : ""), Schema(properties), Options, ct);
        if (answer is null) return IdeaWriteStatus.Failed;
        // Ordered, not shortened: an answer that lost much of the text is not used.
        if (Text(answer, "content")?.Trim() is not { Length: > 0 } content || content.Length < idea.Content.Trim().Length * 2 / 5) return IdeaWriteStatus.Failed;
        var title = idea.Title is null && Text(answer, "title")?.Trim().Trim('"', '„', '“').TrimEnd('.') is { Length: > 0 and <= 80 } t ? t : null;
        log.LogInformation("Claude arranged an idea");
        return await WriteAsync(idea, title, content, ct);
    }

    /// <summary>
    /// "Zusammenführen" (hint <see cref="IdeaSuggestions.Merge"/>): Claude writes <paramref name="other"/> into the idea at
    /// <paramref name="version"/>; the other is let go with a line linking here. Both as versions by claude, written only
    /// if neither changed meanwhile.
    /// </summary>
    public async Task<IdeaWriteStatus> MergeAsync(Guid id, long version, Guid other, CancellationToken ct = default)
    {
        if (id == other) return IdeaWriteStatus.Unsuitable;
        Idea? second;
        await using (var db = await dbFactory.CreateDbContextAsync(ct))
            second = await db.Set<Idea>().AsNoTracking().FirstOrDefaultAsync(i => i.Id == other && i.DeletedAt == null, ct);
        if (second is null || second.IsArchived) return IdeaWriteStatus.NotFound;
        if (second.Content.Length > MaxLength) return IdeaWriteStatus.Unsuitable;
        var (status, idea) = await CheckAsync(id, version, ct, allowEmpty: true);
        if (idea is null) return status;
        if (idea.Content.Length + second.Content.Length > MaxLength || second.ContextId != idea.ContextId) return IdeaWriteStatus.Unsuitable;
        var input = "Erste Idee:\n" + Input(idea) + "\n\nZweite Idee:\n" + Input(second);
        var answer = await ai.AskAsync(MergeInstructions, input, Schema(new JsonObject { ["content"] = new JsonObject { ["type"] = "string" } }), Options, ct);
        if (answer is null) return IdeaWriteStatus.Failed;
        var length = Math.Max(idea.Content.Trim().Length, second.Content.Trim().Length);
        if (Text(answer, "content")?.Trim() is not { Length: > 0 } content || content.Length < length * 3 / 5) return IdeaWriteStatus.Failed;
        log.LogInformation("Claude merged two ideas");

        var written = false;
        var response = await sync.PushCurrentAsync(async token =>
        {
            await using var db = await dbFactory.CreateDbContextAsync(token);
            var now = await db.Set<Idea>().AsNoTracking().Where(i => (i.Id == id || i.Id == other) && i.DeletedAt == null).ToDictionaryAsync(i => i.Id, token);
            if (!now.TryGetValue(id, out var first) || !now.TryGetValue(other, out var rest)
                || first.Content != idea.Content || first.Title != idea.Title || rest.Content != second.Content || rest.IsArchived) return [];
            var line = "Zusammengeführt in " + new ItemLink(ItemLink.Idea, id).ToMarkdown(first.Title ?? ItemLink.TitleFrom(content));
            var at = SyncTime.Now(time);
            written = true;
            return
            [
                new PushEnvelope(Idea.TypeName, id, first.Version, at, false, new JsonObject
                {
                    ["content"] = content,
                    ["suggestions"] = new JsonArray([.. IdeaSuggestions.Dismissed(first.Suggestions, IdeaSuggestions.Merge, other)]),
                }),
                new PushEnvelope(Idea.TypeName, other, rest.Version, at, false, new JsonObject
                {
                    ["content"] = rest.Content.TrimEnd() is { Length: > 0 } text ? text + "\n\n" + line : line,
                    ["state"] = IdeaStates.Released,
                    ["suggestions"] = new JsonArray([.. IdeaSuggestions.Dismissed(rest.Suggestions, IdeaSuggestions.Merge, id)]),
                }),
            ];
        }, ct, new SyncAuthor(SyncAuthor.Claude, NewVersion: true));
        return written && response.Results.All(r => r.Status == PushStatus.Accepted) ? IdeaWriteStatus.Done : IdeaWriteStatus.Changed;
    }

    /// <summary>AI configured for conversations and not paused.</summary>
    public bool ChatAvailable => chat.IsAvailable(ChatOptions);

    /// <summary>
    /// Claude's answer in a conversation about the idea (nothing is written; the conversation is kept by whoever shows
    /// it). Claude knows the idea as it is now, the ideas it is linked with and the titles of the others in its context.
    /// Checked before anything is streamed: a status other than <see cref="IdeaWriteStatus.Done"/> comes without answer.
    /// </summary>
    public async Task<(IdeaWriteStatus Status, IAsyncEnumerable<ChatEvent>? Answer)> ChatAsync(Guid id, IReadOnlyList<ChatMessage> messages, CancellationToken ct = default)
    {
        if (!ValidConversation(messages) || !messages[^1].FromUser) return (IdeaWriteStatus.Unsuitable, null);
        Idea? idea;
        await using (var db = await dbFactory.CreateDbContextAsync(ct))
            idea = await db.Set<Idea>().AsNoTracking().FirstOrDefaultAsync(i => i.Id == id && i.DeletedAt == null, ct);
        if (idea is null) return (IdeaWriteStatus.NotFound, null);
        if (idea.Content.Length > MaxLength) return (IdeaWriteStatus.Unsuitable, null);
        if (!chat.IsAvailable(ChatOptions) || !CountToday()) return (IdeaWriteStatus.Unavailable, null);
        var context = await ChatContextAsync(idea, ct);
        log.LogInformation("Claude talks about an idea ({Count} messages)", messages.Count);
        return (IdeaWriteStatus.Done, chat.ChatAsync(ChatInstructions + "\n\n" + context, messages, ChatOptions, webSearch: true, ct));
    }

    /// <summary>Claude writes what came out of the conversation into the text (as <see cref="AnswerAsync"/>).</summary>
    public async Task<IdeaWriteStatus> AdoptAsync(Guid id, long version, IReadOnlyList<ChatMessage> messages, CancellationToken ct = default)
    {
        if (!ValidConversation(messages)) return IdeaWriteStatus.Unsuitable;
        var (status, idea) = await CheckAsync(id, version, ct, allowEmpty: true);
        if (idea is null) return status;
        var input = Input(idea) + "\n\nGespräch:\n" + string.Join("\n\n", messages.Select(m => (m.FromUser ? "Person: " : "Claude: ") + m.Text.Trim()));
        var answer = await ai.AskAsync(AdoptInstructions, input, Schema(new JsonObject { ["content"] = new JsonObject { ["type"] = "string" } }), Options, ct);
        if (answer is null) return IdeaWriteStatus.Failed;
        if (Text(answer, "content")?.Trim() is not { Length: > 0 } content || content.Length < idea.Content.Trim().Length * 2 / 5) return IdeaWriteStatus.Failed;
        log.LogInformation("Claude wrote a conversation into an idea");
        return await WriteAsync(idea, null, content, ct);
    }

    /// <summary>Starts with the person, at most <see cref="MaxChatMessages"/> messages that are not empty and not too long (see <see cref="MaxChatAnswerLength"/>).</summary>
    private static bool ValidConversation(IReadOnlyList<ChatMessage>? messages) =>
        messages is { Count: > 0 and <= MaxChatMessages } && messages[0].FromUser
        && messages.All(m => m is { Text: { } text } && text.Trim().Length > 0 && text.Length <= (m.FromUser ? MaxChatMessageLength : MaxChatAnswerLength));

    /// <summary>What Claude knows in a conversation, besides the conversation.</summary>
    private async Task<string> ChatContextAsync(Idea idea, CancellationToken ct)
    {
        const int linkedChars = 3_000, maxLinked = 5, maxTitles = 150;
        var text = new System.Text.StringBuilder("Die Idee:\n").Append(Input(idea));
        // Links may cross contexts: only what is in the idea's own context goes to Claude.
        var linked = (await ideas.LinkedAsync(idea.Id, idea.Content, ct)).Where(o => o.ContextId == idea.ContextId).Take(maxLinked).ToList();
        foreach (var other in linked)
        {
            var content = other.Content.Length <= linkedChars ? other.Content : other.Content[..linkedChars] + " …";
            text.Append($"\n\nVerknüpfte Idee „{other.DisplayTitle}“{(other.IsArchived ? " (archiviert)" : "")}:\n{content}");
        }
        var skip = linked.Select(l => l.Id).Append(idea.Id).ToHashSet();
        var titles = (await ideas.ListLivingAsync(idea.ContextId, ct)).Where(i => !skip.Contains(i.Id)).Take(maxTitles).Select(i => "- " + i.DisplayTitle).ToList();
        if (titles.Count > 0) text.Append("\n\nAndere Ideen im selben Kontext:\n").AppendJoin('\n', titles);
        return text.ToString();
    }

    /// <summary>Two to four questions that take the idea further (nothing is written).</summary>
    public async Task<(IdeaWriteStatus Status, IReadOnlyList<string> Questions)> QuestionsAsync(Guid id, long version, CancellationToken ct = default)
    {
        var (status, idea) = await CheckAsync(id, version, ct, allowEmpty: true);
        if (idea is null) return (status, []);
        if (idea.Title is null && string.IsNullOrWhiteSpace(idea.Content)) return (IdeaWriteStatus.Unsuitable, []);
        var schema = Schema(new JsonObject
        {
            ["questions"] = new JsonObject { ["type"] = "array", ["items"] = new JsonObject { ["type"] = "string" } },
        });
        var answer = await ai.AskAsync(QuestionInstructions, Input(idea), schema, Options with { MaxTokens = 8_000, Timeout = TimeSpan.FromMinutes(2) }, ct);
        var questions = (answer?["questions"] as JsonArray)?
            .Select(q => q?.GetValueKind() == JsonValueKind.String ? q.GetValue<string>().Trim() : "")
            .Where(q => q.Length is > 0 and <= 500).Take(4).ToList() ?? [];
        if (questions.Count == 0) return (IdeaWriteStatus.Failed, []);
        log.LogInformation("Claude asked {Count} questions about an idea", questions.Count);
        return (IdeaWriteStatus.Done, questions);
    }

    /// <summary>Writes the answers into the text.</summary>
    public async Task<IdeaWriteStatus> AnswerAsync(Guid id, long version, IReadOnlyList<IdeaAnswer> answers, CancellationToken ct = default)
    {
        var given = answers.Where(a => a is { Question: not null } && !string.IsNullOrWhiteSpace(a.Answer))
            .Select(a => new IdeaAnswer(a.Question.Trim(), a.Answer.Trim())).ToList();
        if (given.Count == 0 || given.Count > 10 || given.Any(a => a.Question.Length > 500 || a.Answer.Length > MaxAnswerLength)) return IdeaWriteStatus.Unsuitable;
        var (status, idea) = await CheckAsync(id, version, ct, allowEmpty: true);
        if (idea is null) return status;
        var input = Input(idea) + "\n\nFragen und Antworten:\n" + string.Join("\n\n", given.Select(a => $"Frage: {a.Question}\nAntwort: {a.Answer}"));
        var answer = await ai.AskAsync(AnswerInstructions, input, Schema(new JsonObject { ["content"] = new JsonObject { ["type"] = "string" } }), Options, ct);
        if (answer is null) return IdeaWriteStatus.Failed;
        if (Text(answer, "content")?.Trim() is not { Length: > 0 } content || content.Length < idea.Content.Trim().Length * 2 / 5) return IdeaWriteStatus.Failed;
        log.LogInformation("Claude wrote {Count} answers into an idea", given.Count);
        return await WriteAsync(idea, null, content, ct);
    }

    /// <summary>The idea at <paramref name="version"/>, if it can be worked on now (null: why not).</summary>
    private async Task<(IdeaWriteStatus, Idea?)> CheckAsync(Guid id, long version, CancellationToken ct, bool allowEmpty = false)
    {
        Idea? idea;
        await using (var db = await dbFactory.CreateDbContextAsync(ct))
            idea = await db.Set<Idea>().AsNoTracking().FirstOrDefaultAsync(i => i.Id == id && i.DeletedAt == null, ct);
        if (idea is null) return (IdeaWriteStatus.NotFound, null);
        if (idea.Version != version) return (IdeaWriteStatus.Changed, null);
        if ((!allowEmpty && string.IsNullOrWhiteSpace(idea.Content)) || idea.Content.Length > MaxLength) return (IdeaWriteStatus.Unsuitable, null);
        if (!ai.IsAvailable(Options) || !CountToday()) return (IdeaWriteStatus.Unavailable, null);
        return (IdeaWriteStatus.Done, idea);
    }

    /// <summary>
    /// Writes the result as a version by claude, if title and text are still what Claude read (the AI in the background may
    /// have drawn an icon or ended a job meanwhile); a title only if there still is none.
    /// </summary>
    private async Task<IdeaWriteStatus> WriteAsync(Idea asked, string? title, string content, CancellationToken ct)
    {
        var data = new JsonObject { ["content"] = content };
        if (title is not null) data["title"] = title;
        var changed = false;
        var response = await sync.PushCurrentAsync(async token =>
        {
            await using var db = await dbFactory.CreateDbContextAsync(token);
            var idea = await db.Set<Idea>().AsNoTracking().FirstOrDefaultAsync(i => i.Id == asked.Id && i.DeletedAt == null, token);
            if (idea is null || idea.Content != asked.Content || idea.Title != asked.Title)
            {
                changed = true;
                return [];
            }
            if (idea.Title is not null) data.Remove("title");
            if (idea.Content == content && !data.ContainsKey("title")) return [];
            return [new PushEnvelope(Idea.TypeName, idea.Id, idea.Version, SyncTime.Now(time), false, data)];
        }, ct, new SyncAuthor(SyncAuthor.Claude, NewVersion: true));
        if (changed) return IdeaWriteStatus.Changed;
        return response.Results.All(r => r.Status == PushStatus.Accepted) ? IdeaWriteStatus.Done : IdeaWriteStatus.Changed;
    }

    private bool CountToday()
    {
        lock (_countLock)
        {
            var today = DateOnly.FromDateTime(time.GetUtcNow().UtcDateTime);
            if (today != _day) (_day, _askedToday) = (today, 0);
            if (_askedToday >= PerDay)
            {
                if (_askedToday == PerDay) log.LogWarning("Claude worked on {Count} ideas today, no more until tomorrow (Notes:Ai:IdeaAssistPerDay)", PerDay);
                _askedToday = PerDay + 1; // warn once
                return false;
            }
            _askedToday++;
            return true;
        }
    }

    private static string Input(Idea idea) => $"Titel: {idea.Title ?? "(keiner)"}\n\nText:\n{idea.Content}";

    private static JsonObject Schema(JsonObject properties) => new()
    {
        ["type"] = "object",
        ["properties"] = properties,
        ["required"] = new JsonArray([.. properties.Select(p => (JsonNode)JsonValue.Create(p.Key))]),
        ["additionalProperties"] = false,
    };

    private static string? Text(JsonObject answer, string name) =>
        answer[name]?.GetValueKind() == JsonValueKind.String ? answer[name]!.GetValue<string>() : null;
}
