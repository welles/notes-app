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
    bool Enabled { get; }

    /// <summary>The answer as JSON matching <paramref name="schema"/>, or null when switched off, refused or failed.</summary>
    Task<JsonObject?> AskAsync(string instructions, string input, JsonObject schema, CancellationToken ct = default);
}

/// <summary>
/// Claude Haiku 5.5 with structured output. Key from <c>Notes:Ai:ApiKey</c> (env <c>Notes__Ai__ApiKey</c>) or <c>ANTHROPIC_API_KEY</c>.
/// </summary>
public sealed class ClaudeStructuredAi : IStructuredAi
{
    public const string Model = "claude-haiku-5-5";

    private readonly AnthropicClient? _client;
    private readonly ILogger<ClaudeStructuredAi> _log;

    public ClaudeStructuredAi(IConfiguration? config, ILogger<ClaudeStructuredAi> log)
    {
        _log = log;
        var key = config?["Notes:Ai:ApiKey"] is { Length: > 0 } k ? k : Environment.GetEnvironmentVariable("ANTHROPIC_API_KEY");
        if (!string.IsNullOrWhiteSpace(key)) _client = new AnthropicClient { ApiKey = key };
    }

    public bool Enabled => _client is not null;

    public async Task<JsonObject?> AskAsync(string instructions, string input, JsonObject schema, CancellationToken ct = default)
    {
        if (_client is null) return null;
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
        catch (AnthropicRateLimitException ex)
        {
            _log.LogWarning(ex, "AI rate limited");
        }
        catch (AnthropicApiException ex)
        {
            _log.LogWarning(ex, "AI request failed");
        }
        catch (HttpRequestException ex)
        {
            _log.LogWarning(ex, "AI not reachable");
        }
        catch (JsonException ex)
        {
            _log.LogWarning(ex, "AI answer is not JSON");
        }
        return null;
    }
}
