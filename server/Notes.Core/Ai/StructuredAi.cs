using System.Text.Json;
using System.Text.Json.Nodes;
using Anthropic;
using Anthropic.Exceptions;
using Anthropic.Models.Messages;
using Microsoft.Extensions.Configuration;
using Microsoft.Extensions.Logging;

namespace Notes.Core.Ai;

/// <summary>
/// Small, structured questions to a language model ("which category and emoji fit 'Milch'?"). Modules use it to fill in
/// fields the user left empty. Without an API key it is switched off and every answer is null.
/// </summary>
public interface IStructuredAi
{
    /// <summary>A key is configured.</summary>
    bool Enabled { get; }

    /// <summary>Enabled and not paused after an error that asking again would not fix (bad key, rate limit).</summary>
    bool Available { get; }

    /// <summary>The answer as JSON matching <paramref name="schema"/>, or null when switched off, paused, refused or failed.</summary>
    Task<JsonObject?> AskAsync(string instructions, string input, JsonObject schema, CancellationToken ct = default);
}

/// <summary>
/// Claude Haiku 5.5 with structured output. Key from <c>Notes:Ai:ApiKey</c> (env <c>Notes__Ai__ApiKey</c>) or <c>ANTHROPIC_API_KEY</c>.
/// Short timeout and one retry: answers are nice to have, a hanging API must not hold anything up.
/// </summary>
public sealed class ClaudeStructuredAi : IStructuredAi
{
    public const string Model = "claude-haiku-5-5";

    /// <summary>Pause after a key, permission or model error (needs someone to fix the configuration).</summary>
    public static readonly TimeSpan ConfigErrorPause = TimeSpan.FromHours(6);

    /// <summary>Pause after a rate limit, overload or a request the API refused.</summary>
    public static readonly TimeSpan BusyPause = TimeSpan.FromMinutes(10);

    /// <summary>Pause after a timeout or network error (a hanging API would otherwise cost 40 s per question).</summary>
    public static readonly TimeSpan UnreachablePause = TimeSpan.FromMinutes(2);

    private readonly IAnthropicClient? _client;
    private readonly TimeProvider _time;
    private readonly ILogger<ClaudeStructuredAi> _log;
    private long _pausedUntilTicks; // UTC ticks; read and written from any thread

    public ClaudeStructuredAi(IConfiguration? config, TimeProvider time, ILogger<ClaudeStructuredAi> log)
    {
        _time = time;
        _log = log;
        var key = config?["Notes:Ai:ApiKey"] is { } k && !string.IsNullOrWhiteSpace(k) ? k : Environment.GetEnvironmentVariable("ANTHROPIC_API_KEY");
        if (string.IsNullOrWhiteSpace(key)) return;
        _client = new AnthropicClient { ApiKey = key.Trim(), Timeout = TimeSpan.FromSeconds(20), MaxRetries = 1 };
        if (config?["Notes:Ai:BaseUrl"] is { Length: > 0 } url) _client = _client.WithOptions(o => o with { BaseUrl = url }); // proxy, tests
    }

    public bool Enabled => _client is not null;

    public bool Available => _client is not null && _time.GetUtcNow().UtcTicks >= Interlocked.Read(ref _pausedUntilTicks);

    public async Task<JsonObject?> AskAsync(string instructions, string input, JsonObject schema, CancellationToken ct = default)
    {
        if (_client is null || !Available) return null;
        try
        {
            var response = await _client.Messages.Create(new MessageCreateParams
            {
                Model = Model,
                MaxTokens = 1024,
                System = instructions,
                Messages = [new UserMessageParam { Content = input }],
                OutputConfig = new OutputConfig
                {
                    Effort = Effort.Low,
                    Format = new JsonOutputFormat
                    {
                        Schema = schema.ToDictionary(p => p.Key, p => JsonSerializer.SerializeToElement(p.Value)),
                    },
                },
            }, ct);

            if (response.StopReason != "end_turn")
            {
                _log.LogWarning("AI answer stopped with {StopReason}", response.StopReason?.ToString());
                return null;
            }
            var text = string.Concat(response.Content.Select(b => b.Value).OfType<TextBlock>().Select(t => t.Text));
            return JsonNode.Parse(text) as JsonObject;
        }
        catch (Exception ex) when (ex is AnthropicUnauthorizedException or AnthropicForbiddenException or AnthropicNotFoundException)
        {
            Pause(ConfigErrorPause, ex, "AI configuration error (key, permission or model)");
        }
        catch (Exception ex) when (ex is AnthropicRateLimitException or AnthropicOverloadedException or AnthropicBadRequestException)
        {
            Pause(BusyPause, ex, "AI rate limited, overloaded or refused the request");
        }
        catch (Exception ex) when (ex is AnthropicIOException or HttpRequestException || ex is OperationCanceledException && !ct.IsCancellationRequested)
        {
            Pause(UnreachablePause, ex, "AI not reachable");
        }
        catch (Exception ex) when (ex is AnthropicException or JsonException)
        {
            _log.LogWarning("AI request failed: {Error}", ex.Message); // server error, unusable answer
        }
        return null;
    }

    private void Pause(TimeSpan duration, Exception ex, string message)
    {
        var until = _time.GetUtcNow() + duration;
        Interlocked.Exchange(ref _pausedUntilTicks, until.UtcTicks);
        _log.LogWarning("{Message}, pausing until {Until}: {Error}", message, until, ex.Message);
    }
}
