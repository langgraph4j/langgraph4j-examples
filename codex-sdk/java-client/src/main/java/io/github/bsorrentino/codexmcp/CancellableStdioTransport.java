/* Stdio transport extension for request cancellation; JSON encoding and process ownership
 * remain with the official SDK. Correlation state is concurrent and lasts one tool call. */
package io.github.bsorrentino.codexmcp;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.modelcontextprotocol.client.transport.ServerParameters;
import io.modelcontextprotocol.client.transport.StdioClientTransport;
import io.modelcontextprotocol.json.jackson2.JacksonMcpJsonMapper;
import io.modelcontextprotocol.spec.McpSchema;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import reactor.core.publisher.Mono;

/**
 * Associates tool progress tokens with SDK request IDs for cancellation notifications.
 * The SDK owns stdio I/O; callers must forget completed tokens. Safe across Reactor threads.
 */
final class CancellableStdioTransport extends StdioClientTransport {
    /** Active tool token to JSON-RPC request ID; values are never persisted. */
    private final Map<Object, Object> requests = new ConcurrentHashMap<>();

    /**
     * Configures a process transport without launching it until SDK initialization.
     * @param parameters non-null executable, arguments and environment for the child
     */
    CancellableStdioTransport(ServerParameters parameters) {
        super(parameters, new JacksonMcpJsonMapper(new ObjectMapper()));
    }

    /**
     * Captures tool request identity before delegating UTF-8 protocol output to the SDK.
     * @param message non-null outgoing protocol message; other message kinds pass through
     * @return SDK send completion or transport failure; subscription performs I/O
     */
    @Override
    public Mono<Void> sendMessage(McpSchema.JSONRPCMessage message) {
        // Only tool calls carry the per-subscription tokens created by the facade.
        if (message instanceof McpSchema.JSONRPCRequest request
                && request.params() instanceof McpSchema.CallToolRequest tool) {
            requests.put(tool.meta().get("progressToken"), request.id()); // Capture before enqueueing to preserve send/cancel ordering.
        }
        return super.sendMessage(message);
    }

    /**
     * Sends cancellation once for a pending token, if its request was already sent.
     * @param token non-null unique token assigned to one subscription
     * @return empty completion for an unsent/completed request, otherwise send completion
     */
    Mono<Void> cancel(Object token) {
        return Mono.defer(() -> {
            Object id = requests.remove(token); // Atomic removal ensures only one cancellation is sent per token.
            if (id == null) return Mono.empty(); // Unsent or completed calls cannot be cancelled.
            // MCP requires the original request ID, rather than its progress token.
            return super.sendMessage(new McpSchema.JSONRPCNotification(
                    McpSchema.JSONRPC_VERSION, "notifications/cancelled",
                    Map.of("requestId", id, "reason", "Java caller cancelled or timed out")));
        });
    }

    /** Removes a completed token; safe if cancellation already removed it. */
    void forget(Object token) {
        requests.remove(token);
    }
}
