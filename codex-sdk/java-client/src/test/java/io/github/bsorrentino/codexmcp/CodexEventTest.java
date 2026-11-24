/* Jackson 3 wire-contract tests for Codex event records, not transport or live CLI tests.
 * UTF-8 fixtures are read without mutation; each test owns its values and may run independently. */
package io.github.bsorrentino.codexmcp;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.exc.InvalidTypeIdException;
import com.fasterxml.jackson.databind.json.JsonMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.junit.jupiter.api.Assertions.*;

/** Exercises immutable event snapshots with a shared, thread-safe Jackson 3 mapper and no MCP process. */
class CodexEventTest {
    /** Fully configured immutable Jackson 3 mapper; no custom modules or Mixins are installed. */
    private static final JsonMapper JSON = JsonMapper.builder().build();

    /**
     * Decodes every supplied event and checks lossless serialization against the original JSON tree.
     * Reads the repository sample as UTF-8; missing/unreadable fixtures fail the test.
     * @throws IOException if the sample cannot be read
     */
    @Test
    void roundTripsProvidedMessages() throws IOException {
        // Use the original sample so model coverage follows the actual wire contract.
        var fixture = Path.of(System.getProperty("project.basedir"), "..", ".agent", "specs", "messages.json");
        var source = JSON.readTree(Files.readString(fixture)); // Files.readString defaults to UTF-8.
        assertTrue(source.isArray());
        assertFalse(source.isEmpty());

        // Declaring the interface preserves both event and nested-item type discriminators.
        for (var node : source) {
            var event = JSON.treeToValue(node, CodexEvent.class);
            var serialized = JSON.writerFor(CodexEvent.class).writeValueAsString(event);
            assertEquals(node, JSON.readTree(serialized));
            assertEquals(event, JSON.readValue(serialized, CodexEvent.class));
        }
    }

    /** Verifies Java-style accessors, persistent identity and Unicode text without starting a client. */
    @Test
    void decodesIdentityAndAgentText() throws JsonProcessingException {
        // Snake-case wire names must bind to camel-case record components.
        var thread = assertInstanceOf(CodexEvent.ThreadStarted.class,
                JSON.readValue("""
                        {"type":"thread.started","thread_id":"persistent-id"}
                        """, CodexEvent.class));
        assertEquals("persistent-id", thread.threadId());
        assertInstanceOf(CodexEvent.TurnStarted.class,
                JSON.readValue("{\"type\":\"turn.started\"}", CodexEvent.class));

        // Nested type resolution preserves text rather than treating the item as an untyped map.
        var event = assertInstanceOf(CodexEvent.ItemCompleted.class,
                JSON.readValue("""
                        {"type":"item.completed","item":{"type":"agent_message","id":"item_0","text":"caffè ☕"}}
                        """, CodexEvent.class));
        var item = assertInstanceOf(CodexEvent.AgentMessage.class, event.item());
        assertEquals("item_0", item.id());
        assertEquals("caffè ☕", item.text());
    }

    /** Checks that running and completed snapshots distinguish a null exit code from success. */
    @Test
    void preservesCommandSnapshots() throws JsonProcessingException {
        // An in-progress command has no exit code; it must not become numeric zero.
        var started = assertInstanceOf(CodexEvent.ItemStarted.class,
                JSON.readValue("""
                        {"type":"item.started","item":{"type":"command_execution","id":"cmd",
                         "command":"pwd","aggregated_output":"","exit_code":null,"status":"in_progress"}}
                        """, CodexEvent.class));
        var initial = assertInstanceOf(CodexEvent.CommandExecution.class, started.item());
        assertNull(initial.exitCode());
        assertEquals("", initial.aggregatedOutput());
        assertEquals("in_progress", initial.status());

        // Completion yields a separate snapshot; decoding it must not mutate the initial value.
        var completed = assertInstanceOf(CodexEvent.ItemCompleted.class,
                JSON.readValue("""
                        {"type":"item.completed","item":{"type":"command_execution","id":"cmd",
                         "command":"pwd","aggregated_output":"/tmp\\n","exit_code":0,"status":"completed"}}
                        """, CodexEvent.class));
        var result = assertInstanceOf(CodexEvent.CommandExecution.class, completed.item());
        assertEquals(initial.id(), result.id());
        assertEquals("pwd", result.command());
        assertEquals("/tmp\n", result.aggregatedOutput());
        assertEquals(0, result.exitCode()); // Zero is the fixture's successful process exit status.
        assertEquals("completed", result.status());
        assertNull(initial.exitCode());
    }

    /** Verifies 64-bit token counts, optional counters and additive-field compatibility. */
    @Test
    void preservesUsageAndIgnoresAdditionalFields() throws JsonProcessingException {
        // A count beyond signed 32-bit range must not be truncated by the record mapping.
        var event = assertInstanceOf(CodexEvent.TurnCompleted.class,
                JSON.readValue("""
                        {"type":"turn.completed","future_field":true,"usage":{"input_tokens":3000000000,
                         "cached_input_tokens":0,"output_tokens":12,"future_counter":7}}
                        """, CodexEvent.class));
        assertEquals(3_000_000_000L, event.usage().inputTokens()); // Deliberately exceeds Integer.MAX_VALUE.
        assertEquals(0L, event.usage().cachedInputTokens()); // Explicit zero remains a known count.
        assertEquals(12L, event.usage().outputTokens()); // The fixture reports twelve output tokens.
        assertNull(event.usage().cacheWriteInputTokens());
        assertNull(event.usage().reasoningOutputTokens());

        // Unknown fields on nested known items are also safe to ignore.
        var itemEvent = assertInstanceOf(CodexEvent.ItemCompleted.class,
                JSON.readValue("""
                        {"type":"item.completed","item":{"type":"agent_message","id":"a","text":"ok","extra":true}}
                        """, CodexEvent.class));
        assertEquals(new CodexEvent.AgentMessage("a", "ok"), itemEvent.item());
    }

    /**
     * Exercises all additional SDK event and item kinds through polymorphic round trips.
     * @param payload JSON for an SDK event not present in the sample fixture
     */
    @ParameterizedTest
    @ValueSource(strings = {
            "{\"type\":\"item.updated\",\"item\":{\"type\":\"reasoning\",\"id\":\"r\",\"text\":\"thinking\"}}",
            "{\"type\":\"item.completed\",\"item\":{\"type\":\"file_change\",\"id\":\"f\",\"changes\":[{\"path\":\"a\",\"kind\":\"update\"}],\"status\":\"completed\"}}",
            "{\"type\":\"item.completed\",\"item\":{\"type\":\"mcp_tool_call\",\"id\":\"m\",\"server\":\"s\",\"tool\":\"t\",\"arguments\":{\"x\":1},\"result\":{\"structured_content\":{\"y\":2}},\"error\":{\"message\":\"oops\"},\"status\":\"failed\"}}",
            "{\"type\":\"item.completed\",\"item\":{\"type\":\"web_search\",\"id\":\"w\",\"query\":\"test\"}}",
            "{\"type\":\"item.completed\",\"item\":{\"type\":\"todo_list\",\"id\":\"l\",\"items\":[{\"text\":\"task\",\"completed\":true}]}}",
            "{\"type\":\"item.completed\",\"item\":{\"type\":\"error\",\"id\":\"e\",\"message\":\"warning\"}}",
            "{\"type\":\"turn.failed\",\"error\":{\"message\":\"failed\"}}",
            "{\"type\":\"error\",\"message\":\"fatal\"}"
    })
    void roundTripsOtherSdkEvents(String payload) throws JsonProcessingException {
        var event = JSON.readValue(payload, CodexEvent.class);
        assertEquals(JSON.readTree(payload), JSON.readTree(JSON.writerFor(CodexEvent.class).writeValueAsString(event)));
    }

    /** Future fields inside nested SDK records do not make an otherwise known event unreadable. */
    @Test
    void ignoresAdditionalFieldsInNestedRecords() throws JsonProcessingException {
        var failure = assertInstanceOf(CodexEvent.TurnFailed.class, JSON.readValue(
                "{\"type\":\"turn.failed\",\"error\":{\"message\":\"failed\",\"extra\":true}}", CodexEvent.class));
        assertEquals("failed", failure.error().message());
        var completed = assertInstanceOf(CodexEvent.ItemCompleted.class, JSON.readValue(
                "{\"type\":\"item.completed\",\"item\":{\"type\":\"file_change\",\"id\":\"f\","
                        + "\"changes\":[{\"path\":\"a\",\"kind\":\"add\",\"extra\":true}],\"status\":\"completed\"}}",
                CodexEvent.class));
        assertEquals("a", assertInstanceOf(CodexEvent.FileChange.class, completed.item()).changes().get(0).path());
    }

    /**
     * Rejects missing or unsupported discriminators instead of producing an ambiguous event.
     * @param payload valid JSON with an absent or unknown event/item type
     */
    @ParameterizedTest
    @ValueSource(strings = {
            "{}", "{\"type\":\"future.event\"}",
            "{\"type\":\"item.completed\",\"item\":{}}",
            "{\"type\":\"item.completed\",\"item\":{\"type\":\"future_item\"}}"
    })
    void rejectsUnsupportedTypes(String payload) {
        assertThrows(InvalidTypeIdException.class, () -> JSON.readValue(payload, CodexEvent.class));
    }
}
