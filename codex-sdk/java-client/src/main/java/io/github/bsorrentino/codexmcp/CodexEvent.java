/* Wire models for Codex events carried in MCP progress messages, not JSON-RPC envelopes.
 * Jackson maps UTF-8 JSON to passive records; these values own no process or transport
 * resources. Mutable nested lists and JSON payloads require coordination across threads. */
package io.github.bsorrentino.codexmcp;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.annotation.JsonSubTypes;
import com.fasterxml.jackson.annotation.JsonTypeInfo;
import com.fasterxml.jackson.databind.JsonNode;

import java.util.List;

/**
 * A streamed Codex event decoded by Jackson 3 using the wire {@code type} discriminator.
 * The nested records cover the event and item variants of the Codex SDK.
 * Unknown event or item types fail decoding; additional fields on known types are ignored.
 * These snapshots perform no I/O and require no lifecycle management. Lists and JSON nodes
 * in item payloads are not defensively copied; callers must coordinate their mutation.
 * Use a Jackson 3 {@code JsonMapper} with this interface as the declared read/write type;
 * no Mixins, module registration or global default typing are needed.
 */
@JsonIgnoreProperties(ignoreUnknown = true)
@JsonTypeInfo(use = JsonTypeInfo.Id.NAME, property = "type")
@JsonSubTypes({
        @JsonSubTypes.Type(value = CodexEvent.ThreadStarted.class, name = "thread.started"),
        @JsonSubTypes.Type(value = CodexEvent.TurnStarted.class, name = "turn.started"),
        @JsonSubTypes.Type(value = CodexEvent.ItemStarted.class, name = "item.started"),
        @JsonSubTypes.Type(value = CodexEvent.ItemUpdated.class, name = "item.updated"),
        @JsonSubTypes.Type(value = CodexEvent.ItemCompleted.class, name = "item.completed"),
        @JsonSubTypes.Type(value = CodexEvent.TurnCompleted.class, name = "turn.completed"),
        @JsonSubTypes.Type(value = CodexEvent.TurnFailed.class, name = "turn.failed"),
        @JsonSubTypes.Type(value = CodexEvent.StreamError.class, name = "error")
})
public sealed interface CodexEvent {
    /**
     * Persistent thread identity announced before turn events; immutable and thread-safe.
     * @param threadId persistent Codex ID, not the MCP server's local handle; null is not validated
     */
    record ThreadStarted(@JsonProperty("thread_id") String threadId) implements CodexEvent { }

    /** Turn-start marker with no payload or resources; immutable and thread-safe. */
    record TurnStarted() implements CodexEvent { }

    /**
     * Initial item snapshot; later completion is correlated by item ID, not object mutation.
     * Constructors perform no wire validation; nested payloads may be mutable.
     * @param item initial snapshot, normally non-null
     */
    record ItemStarted(Item item) implements CodexEvent { }

    /**
     * Updated item snapshot; correlate it with other snapshots using the item ID.
     * @param item updated snapshot, normally non-null; nested payloads may be mutable
     */
    record ItemUpdated(Item item) implements CodexEvent { }

    /**
     * Final item snapshot, independent of earlier values; nested payloads may be mutable.
     * Constructors perform no wire validation.
     * @param item completed snapshot, normally non-null
     */
    record ItemCompleted(Item item) implements CodexEvent { }

    /**
     * Successful turn completion carrying token accounting; immutable and thread-safe.
     * @param usage token counts, nullable when accounting is unavailable
     */
    record TurnCompleted(Usage usage) implements CodexEvent { }

    /**
     * Failed turn notification; the enclosing tool call also reports the server error.
     * @param error failure details, normally non-null
     */
    record TurnFailed(EventError error) implements CodexEvent { }

    /**
     * Fatal stream error; the enclosing tool call also reports the server error.
     * @param message diagnostic text, normally non-null
     */
    record StreamError(String message) implements CodexEvent { }

    /**
     * Error details reported by a turn or MCP tool call.
     * @param message diagnostic text, normally non-null
     */
    @JsonIgnoreProperties(ignoreUnknown = true)
    record EventError(String message) { }

    /**
     * Nested item snapshot selected by its own {@code type}, independently of the event type.
     * Values are passive and do not execute commands; lists and JSON payloads may be mutable.
     * Missing or unknown discriminators fail Jackson decoding, while extra fields are ignored.
     */
    @JsonIgnoreProperties(ignoreUnknown = true)
    @JsonTypeInfo(use = JsonTypeInfo.Id.NAME, property = "type")
    @JsonSubTypes({
            @JsonSubTypes.Type(value = AgentMessage.class, name = "agent_message"),
            @JsonSubTypes.Type(value = CommandExecution.class, name = "command_execution"),
            @JsonSubTypes.Type(value = Reasoning.class, name = "reasoning"),
            @JsonSubTypes.Type(value = FileChange.class, name = "file_change"),
            @JsonSubTypes.Type(value = McpToolCall.class, name = "mcp_tool_call"),
            @JsonSubTypes.Type(value = WebSearch.class, name = "web_search"),
            @JsonSubTypes.Type(value = TodoList.class, name = "todo_list"),
            @JsonSubTypes.Type(value = ErrorItem.class, name = "error")
    })
    sealed interface Item { }

    /**
     * Agent-authored text snapshot; immutable, thread-safe and independent of transport lifetime.
     * Components preserve wire text verbatim without validation or normalization.
     * @param id item identity used to correlate snapshots, normally non-null
     * @param text message text including Unicode and line breaks, normally non-null
     */
    record AgentMessage(String id, String text) implements Item { }

    /**
     * Observed command execution; a passive immutable, thread-safe value, never a command runner.
     * No validation or normalization is applied to command output or status.
     * @param id item identity used to correlate snapshots, normally non-null
     * @param command command line exactly as reported by Codex, normally non-null
     * @param aggregatedOutput accumulated stdout/stderr text; empty while no output is available
     * @param exitCode process exit code; null while running, zero usually indicates success
     * @param status wire status such as in_progress or completed; retained as text for extensibility
     */
    record CommandExecution(String id, String command,
                            @JsonProperty("aggregated_output") String aggregatedOutput,
                            @JsonProperty("exit_code") Integer exitCode,
                            String status) implements Item { }

    /**
     * Agent reasoning summary, retained as reported by Codex.
     * @param id item correlation ID
     * @param text reasoning summary
     */
    record Reasoning(String id, String text) implements Item { }

    /**
     * A completed or failed patch and its reported file changes.
     * @param id item correlation ID
     * @param changes file changes; list is not defensively copied
     * @param status reported patch status
     */
    record FileChange(String id, List<FileUpdate> changes, String status) implements Item { }

    /**
     * One path affected by a patch.
     * @param path affected path as reported by Codex
     * @param kind change kind, such as add, delete or update
     */
    @JsonIgnoreProperties(ignoreUnknown = true)
    record FileUpdate(String path, String kind) { }

    /**
     * MCP tool call snapshot; arbitrary arguments and result remain JSON values.
     * @param id item correlation ID
     * @param server target MCP server name
     * @param tool target tool name
     * @param arguments arbitrary JSON arguments, potentially mutable
     * @param result optional arbitrary JSON result, potentially mutable
     * @param error optional failure details
     * @param status reported call status
     */
    record McpToolCall(String id, String server, String tool, JsonNode arguments,
                       JsonNode result, EventError error, String status) implements Item { }

    /**
     * Web search request snapshot.
     * @param id item correlation ID
     * @param query search query
     */
    record WebSearch(String id, String query) implements Item { }

    /**
     * Agent todo-list snapshot.
     * @param id item correlation ID
     * @param items reported entries; list is not defensively copied
     */
    record TodoList(String id, List<Todo> items) implements Item { }

    /**
     * One agent todo entry.
     * @param text description of the work
     * @param completed whether the agent marked it complete
     */
    @JsonIgnoreProperties(ignoreUnknown = true)
    record Todo(String text, boolean completed) { }

    /**
     * Nonfatal error surfaced as an item rather than a stream failure.
     * @param id item correlation ID
     * @param message diagnostic text
     */
    record ErrorItem(String id, String message) implements Item { }

    /**
     * Token accounting snapshot, immutable and thread-safe; counts are not range-validated.
     * Boxed longs preserve absent counters as null rather than conflating them with zero.
     * @param inputTokens input token count, normally nonnegative; null if absent
     * @param cachedInputTokens cached input token count, normally nonnegative; null if absent
     * @param cacheWriteInputTokens cache-write token count, normally nonnegative; null if absent
     * @param outputTokens output token count, normally nonnegative; null if absent
     * @param reasoningOutputTokens reasoning output token count, normally nonnegative; null if absent
     */
    @JsonIgnoreProperties(ignoreUnknown = true)
    record Usage(@JsonProperty("input_tokens") Long inputTokens,
                 @JsonProperty("cached_input_tokens") Long cachedInputTokens,
                 @JsonProperty("cache_write_input_tokens") Long cacheWriteInputTokens,
                 @JsonProperty("output_tokens") Long outputTokens,
                 @JsonProperty("reasoning_output_tokens") Long reasoningOutputTokens) { }
}
