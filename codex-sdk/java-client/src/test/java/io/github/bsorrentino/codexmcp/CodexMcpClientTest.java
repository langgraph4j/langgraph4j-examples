/* Unit tests for tool payload decoding; no process, network or Codex credentials are used.
 * Test instances hold no shared mutable state and can run independently on JUnit threads. */
package io.github.bsorrentino.codexmcp;

import io.modelcontextprotocol.spec.McpSchema;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static org.junit.jupiter.api.Assertions.*;

/** Exercises object decoding and error boundaries without substituting SDK internals. */
class CodexMcpClientTest {
    /** Structured content takes precedence over text, preserving nullable server fields. */
    @Test
    void structuredContentWins() {
        var result = new McpSchema.CallToolResult(List.of(new McpSchema.TextContent("invalid")), false,
                Map.of("handle", "local"), null);
        CodexMcpClient.decode(result)
                .map( p -> p.path("handle").asText())
                .subscribe(value -> assertEquals("local", value));
    }

    /** Text-only peers remain compatible and preserve Unicode and null identities. */
    @Test
    void decodesTextFallback() {
        var result = McpSchema.CallToolResult.builder()
                .addTextContent("{\"handle\":\"caffè ☕\",\"threadId\":null}")
                .isError(false)
                .build();
        CodexMcpClient.decode(result).subscribe(payload -> {
            assertEquals("caffè ☕", payload.path("handle").asText());
            assertTrue(payload.path("threadId").isNull());
        });
    }

    /** Tool errors retain diagnostics even when a structured success-looking payload exists. */
    @Test
    void rejectsToolErrors() {
        var result = new McpSchema.CallToolResult(List.of(new McpSchema.TextContent("CLI failure")), true,
                Map.of("handle", "unused"), null);
        assertEquals("CLI failure",
                assertThrows(ToolExecutionException.class,
                        () -> CodexMcpClient.decode(result).block()).getMessage());
    }

    /**
     * Rejects malformed, absent and non-object text instead of returning misleading JSON.
     * @param text invalid tool payload; empty text represents a missing payload
     */
    @ParameterizedTest
    @ValueSource(strings = {"", "bad json", "null", "[]", "true", "42"})
    void rejectsInvalidPayload(String text) {

        var result = McpSchema.CallToolResult.builder()
                .addTextContent(text)
                .isError(false)
                .build();

        assertThrows(IllegalArgumentException.class,
                () -> CodexMcpClient.decode(result).block());
    }

    /** Decoding preserves correlation and metadata while exposing an event rather than JSON text. */
    @Test
    void decodesTypedProgress() {
        var metadata = Map.<String, Object>of("source", "test");
        var wire = new McpSchema.ProgressNotification(
                "token",
                2.0,
                4.0,
                """
                {"type":"thread.started","thread_id":"saved"}\
                """, metadata);
        CodexMcpClient.decodeProgress(wire).subscribe(result -> {
            assertEquals("token", result.progressToken());
            assertEquals(2.0, result.progress()); // The fixture reports the second progress event.
            assertEquals(4.0, result.total()); // The fixture declares four events in total.
            assertEquals(metadata, result.meta());
            assertEquals("saved", assertInstanceOf(CodexEvent.ThreadStarted.class, result.message()).threadId());
        });
    }

    /**
     * Invalid, null and unsupported messages fail decoding instead of reaching the listener.
     * @param message invalid or unsupported JSON progress message
     */
    @ParameterizedTest
    @ValueSource(strings = {"", "null", "[]", "bad json", "{}", "{\"type\":\"future.event\"}"})
    void rejectsInvalidProgress(String message) {
        var wire = new McpSchema.ProgressNotification("token", 1.0, null, message);
        assertThrows(IllegalArgumentException.class, () -> CodexMcpClient.decodeProgress(wire).block());
    }

    /** MCP permits an absent message, but a streamed Codex event cannot be decoded without one. */
    @Test
    void rejectsMissingProgressMessage() {
        var wire = new McpSchema.ProgressNotification("token", 1.0, null, null);
        assertThrows(IllegalArgumentException.class, () -> CodexMcpClient.decodeProgress(wire).block());
    }

    /** Invalid timeouts fail before allocating or launching a server process. */
    @Test
    void rejectsInvalidTimeouts() {
        var parameters = io.modelcontextprotocol.client.transport.ServerParameters.builder("unused").build();
        assertThrows(IllegalArgumentException.class, () -> CodexMcpClient.connect(parameters, Duration.ZERO));
        assertThrows(IllegalArgumentException.class,
                () -> CodexMcpClient.connect(parameters, Duration.ofSeconds(-1))); // Negative duration is invalid.
    }
}
