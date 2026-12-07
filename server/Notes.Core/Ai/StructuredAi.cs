using System.Collections.Concurrent;
using System.Text.Json;
using System.Text.Json.Nodes;
using Anthropic;
using Anthropic.Exceptions;
using Anthropic.Models.Messages;
using Microsoft.Extensions.Configuration;
using Microsoft.Extensions.Logging;

namespace Notes.Core.Ai;

/// <summary>
/// Small, structured questions to a language model ("which supermarket section is 'Milch' in?"). Modules use it to fill in
/// fields the user left empty. Without an API key it is switched off and every answer is null.
/// </summary>
public interface IStructuredAi
{
    /// <summary>A key is configured.</summary>
    bool Enabled { get; }

    /// <summary>
    /// Enabled and the model of <paramref name="options"/> not paused after an error that asking again would not fix (bad key,
    /// rate limit). Per model: a model that is missing or busy does not stop questions to another one.
    /// </summary>
    bool IsAvailable(AiOptions options);

    /// <summary>
    /// The answer as JSON matching <paramref name="schema"/>, or null when switched off, paused, refused or failed. A failed
    /// request (no answer from the model) leaves the model paused (<see cref="IsAvailable"/> false); an unusable answer does not.
    /// </summary>
    Task<JsonObject?> AskAsync(string instructions, string input, JsonObject schema, AiOptions options, CancellationToken ct = default);

    /// <summary>A quick question (<see cref="AiOptions.Quick"/>).</summary>
    Task<JsonObject?> AskAsync(string instructions, string input, JsonObject schema, CancellationToken ct = default) =>
        AskAsync(instructions, input, schema, AiOptions.Quick, ct);
}

public enum AiEffort { Low, Medium, High }

/// <summary>Model and limits of one question.</summary>
public sealed record AiOptions(string Model, AiEffort Effort, TimeSpan Timeout, int MaxTokens)
{
    /// <summary>Small and cheap: short answers that are nice to have, a hanging API must not hold anything up.</summary>
    public static readonly AiOptions Quick = new("claude-haiku-5-5", AiEffort.Low, TimeSpan.FromSeconds(20), 1024);
}

/// <summary>
/// Claude with structured output (model and limits per question, <see cref="AiOptions"/>). Key from <c>Notes:Ai:ApiKey</c>
/// (env <c>Notes__Ai__ApiKey</c>) or <c>ANTHROPIC_API_KEY</c>. One retry: answers are nice to have.
/// </summary>
public sealed class ClaudeStructuredAi : IStructuredAi
{
    /// <summary>Pause after a key, permission or model error (needs someone to fix the configuration).</summary>
    public static readonly TimeSpan ConfigErrorPause = TimeSpan.FromHours(6);

    /// <summary>Pause after a rate limit, overload or a request the API refused.</summary>
    public static readonly TimeSpan BusyPause = TimeSpan.FromMinutes(10);

    /// <summary>Pause after a timeout or network error (a hanging API would otherwise cost two timeouts per question).</summary>
    public static readonly TimeSpan UnreachablePause = TimeSpan.FromMinutes(2);

    private readonly IAnthropicClient? _client;
    private readonly TimeProvider _time;
    private readonly ILogger<ClaudeStructuredAi> _log;
    /// <summary>UTC ticks per model; <see cref="AllModels"/> for errors of the key or the connection.</summary>
    private readonly ConcurrentDictionary<string, long> _pausedUntil = new();
    private const string AllModels = "";

    public ClaudeStructuredAi(IConfiguration? config, TimeProvider time, ILogger<ClaudeStructuredAi> log)
    {
        _time = time;
        _log = log;
        var key = config?["Notes:Ai:ApiKey"] is { } k && !string.IsNullOrWhiteSpace(k) ? k : Environment.GetEnvironmentVariable("ANTHROPIC_API_KEY");
        if (string.IsNullOrWhiteSpace(key)) return;
        _client = new AnthropicClient { ApiKey = key.Trim(), Timeout = AiOptions.Quick.Timeout, MaxRetries = 1 };
        if (config?["Notes:Ai:BaseUrl"] is { Length: > 0 } url) _client = _client.WithOptions(o => o with { BaseUrl = url }); // proxy, tests
    }

    public bool Enabled => _client is not null;

    public bool IsAvailable(AiOptions options)
    {
        if (_client is null) return false;
        var now = _time.GetUtcNow().UtcTicks;
        return now >= _pausedUntil.GetValueOrDefault(AllModels) && now >= _pausedUntil.GetValueOrDefault(options.Model);
    }

    public Task<JsonObject?> AskAsync(string instructions, string input, JsonObject schema, CancellationToken ct = default) =>
        AskAsync(instructions, input, schema, AiOptions.Quick, ct);

    public async Task<JsonObject?> AskAsync(string instructions, string input, JsonObject schema, AiOptions options, CancellationToken ct = default)
    {
        if (_client is null || !IsAvailable(options)) return null;
        try
        {
            var client = options.Timeout == AiOptions.Quick.Timeout ? _client : _client.WithOptions(o => o with { Timeout = options.Timeout });
            // No thinking parameter: newer models think adaptively and refuse to switch it off; effort steers it.
            var response = await client.Messages.Create(new MessageCreateParams
            {
                Model = options.Model,
                MaxTokens = options.MaxTokens,
                System = instructions,
                Messages = [new UserMessageParam { Content = input }],
                OutputConfig = new OutputConfig
                {
                    Effort = options.Effort switch { AiEffort.Medium => Effort.Medium, AiEffort.High => Effort.High, _ => Effort.Low },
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
        catch (AnthropicUnauthorizedException ex)
        {
            Pause(AllModels, ConfigErrorPause, ex, "AI key rejected");
        }
        catch (Exception ex) when (ex is AnthropicForbiddenException or AnthropicNotFoundException)
        {
            Pause(options.Model, ConfigErrorPause, ex, $"AI configuration error (permission or model {options.Model})");
        }
        catch (Exception ex) when (ex is AnthropicRateLimitException or AnthropicOverloadedException or AnthropicBadRequestException)
        {
            Pause(options.Model, BusyPause, ex, $"AI ({options.Model}) rate limited, overloaded or refused the request");
        }
        catch (Exception ex) when (ex is OperationCanceledException && !ct.IsCancellationRequested)
        {
            // Each question has its own timeout: a slow model must not hold up the quick ones.
            Pause(options.Model, UnreachablePause, ex, $"AI ({options.Model}) timed out");
        }
        catch (Exception ex) when (ex is AnthropicIOException or HttpRequestException)
        {
            Pause(AllModels, UnreachablePause, ex, "AI not reachable");
        }
        catch (AnthropicException ex)
        {
            // Server error: briefly, so callers can tell "no answer" (paused) from "an answer that was no use" (not).
            Pause(options.Model, UnreachablePause, ex, $"AI ({options.Model}) request failed");
        }
        catch (JsonException ex)
        {
            _log.LogWarning("AI answer was not JSON: {Error}", ex.Message);
        }
        return null;
    }

    private void Pause(string model, TimeSpan duration, Exception ex, string message)
    {
        var until = _time.GetUtcNow() + duration;
        _pausedUntil[model] = until.UtcTicks;
        _log.LogWarning("{Message}, pausing until {Until}: {Error}", message, until, ex.Message);
    }
}
