/* Application facade for the local Codex MCP server, not an authentication or CLI layer.
 * UTF-8 JSON and process I/O belong to the official SDK. Instances own one child process;
 * async calls may overlap across handles, while each server handle permits one active run. */
package io.github.bsorrentino.codexmcp;

import com.fasterxml.jackson.core.JacksonException;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.json.JsonMapper;
import io.modelcontextprotocol.client.McpAsyncClient;
import io.modelcontextprotocol.client.McpClient;
import io.modelcontextprotocol.client.transport.ServerParameters;
import io.modelcontextprotocol.spec.McpSchema;

import java.nio.file.Path;
import java.time.Duration;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;
import java.util.stream.Stream;

import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.publisher.Sinks;

import static java.util.Objects.requireNonNull;

/**
 * Initialized, closeable Java facade over thread.start, thread.resume and thread.run.
 * Buffered JSON results retain items, usage and optional output; Flux streams expose typed events.
 * Methods return cold publishers: every subscription performs a new call. Do not mutate argument
 * maps after passing them. Close outside active calls and outside Reactor event threads.
 */
public final class CodexMcpClient implements AutoCloseable {
    /** Shared immutable-after-construction JSON codec, safe for concurrent decoding. */
    private static final ObjectMapper JSON = new ObjectMapper();
    /** Jackson 3 codec for the annotated Codex event hierarchy, shared across callbacks. */
    private static final JsonMapper EVENT_JSON = JsonMapper.builder().build();
    /** SDK peer owning initialization, request timeouts and protocol dispatch. */
    private final McpAsyncClient client;
    /** Process transport also supporting explicit MCP cancellation. */
    private final CancellableStdioTransport transport;
    /** Callback registry scoped to active streaming subscriptions, keyed by unique tokens. */
    private final Map<Object, Consumer<McpSchema.ProgressNotification>> listeners = new ConcurrentHashMap<>();

    public record ClientSettings(Map<String, Object> map) {

        public ClientSettings {
            requireNonNull(map, "settings map cannot be null");
        }

        public static ClientSettings empty() {
            return new ClientSettings(Map.of());
        }

        public static class Builder {
            private final Map<String, Object> client = new HashMap<>();

            public Builder put(String key, Object value) {
                requireNonNull(key, "key");
                requireNonNull(value, "value");
                client.put(key, value);
                return this;
            }

            public Builder env(Map<String, String> env) {
                return put("env", env);
            }
            public Builder config(Map<String, Object> config) {
                return put("config", config);
            }
            public Builder configOverrides(String... overrides) {
                return put("configOverrides", overrides);
            }
            public Builder codexPathOverride(Path path) {
                return put("codexPathOverride", path.toAbsolutePath().normalize().toString());
            }
            public Builder baseUrl(String url) {
                return put("baseUrl", url);
            }
            public Builder apiKey(String key) {
                return put("apiKey", key);
            }

            public ClientSettings build() {
                return new ClientSettings(client);
            }
        }

        static Builder builder() {
            return new Builder();
        }
    }

    public record ThreadOptions( Map<String,Object> map) {

        public ThreadOptions {
            requireNonNull(map, "options map cannot be null");
        }

        public enum ApprovalPolicy {
            //'never', 'on-request', 'on-failure', 'untrusted'
            NEVER("never"),
            ON_REQUEST("on-request"),
            ON_FAILURE("on-failure"),
            UNTRUSTED("untrusted");

            private final String value;

            ApprovalPolicy(String value) {
                this.value = value;
            }

            @Override
            public String toString() {
                return value;
            }
        }

        public enum SandboxMode {
            //'read-only', 'workspace-write', 'danger-full-access'
            READ_ONLY("read-only"),
            WORKSPACE_WRITE("workspace-write"),
            DANGER_FULL_ACCESS("danger-full-access");

            private final String value;

            SandboxMode(String value) {
                this.value = value;
            }

            @Override
            public String toString() {
                return value;
            }
        }
        public static ThreadOptions empty() {
            return new ThreadOptions(Map.of());
        }

        public static class Builder {
            private final Map<String, Object> options = new HashMap<>();

            public Builder put(String key, Object value) {
                requireNonNull(key, "key");
                requireNonNull(value, "value");
                options.put(key, value);
                return this;
            }

            public Builder workingDirectory(Path path) {
                return put("workingDirectory", path.toAbsolutePath().normalize().toString());
            }
            public Builder skipGitRepoCheck(boolean skip) {
                return put("skipGitRepoCheck", skip);
            }
            public Builder additionalDirectories(Path... paths) {
                return put("additionalDirectories", Stream.of(paths)
                        .map(path -> path.toAbsolutePath().normalize().toString())
                        .toList());
            }
            public Builder model(String model) {
                return put("model", model);
            }
            public Builder sandboxMode(SandboxMode mode) {
                return put("sandboxMode", mode.toString());
            }
            public Builder approvalPolicy(ApprovalPolicy policy) {
                return put("approvalPolicy", policy.toString());
            }
            public Builder networkAccessEnabled(boolean enabled) {
                return put("networkAccessEnabled", enabled);
            }

            public ThreadOptions build() {
                return new ThreadOptions(options);
            }
        }

        public static Builder builder() {
            return new Builder();
        }
    }
    /**
     * Builds the SDK peer without starting the subprocess.
     * @param parameters non-null process launch settings
     * @param timeout positive per-request and initialization timeout
     */
    private CodexMcpClient(ServerParameters parameters, Duration timeout) {
        transport = new CancellableStdioTransport(parameters);
        // The SDK sends diagnostics to stderr so stdout remains exclusively JSON-RPC.
        transport.setStdErrorHandler(System.err::println);
        client = McpClient.async(transport).requestTimeout(timeout).initializationTimeout(timeout)
                .clientInfo(new McpSchema.Implementation("codex-cli-mcp-java-client", "0.1.0"))
                // SDK notification callbacks run asynchronously; consumers must remain nonblocking.
                .progressConsumer(progress -> Mono.fromRunnable(() -> {
                    var listener = listeners.get(progress.progressToken());
                    if (listener != null) listener.accept(progress); // Ignore late or unrelated progress.
                })).build();
    }

    /**
     * Launches a local MCP server and completes SDK initialization before returning.
     * @param parameters non-null executable, absolute server path and optional environment;
     *                   use env to explicitly forward credentials beyond SDK safe defaults
     * @param timeout positive duration per request, including initialization; allow long Codex turns
     * @return initialized client owning the subprocess; caller must close it
     * @throws RuntimeException if launching or initialization fails; transport is closed on failure
     */
    public static CodexMcpClient connect(ServerParameters parameters, Duration timeout) {
        // Validate before allocating transport state or launching an external process.
        requireNonNull(parameters, "parameters");
        requireNonNull(timeout, "timeout");
        if (timeout.isNegative() || timeout.isZero()) {
            throw new IllegalArgumentException("timeout must be positive"); // Avoid unusable SDK timers.
        }
        // Ensure failed handshakes cannot leak a child process.
        var facade = new CodexMcpClient(parameters, timeout);
        try {
            facade.client.initialize().block(); // Initialization launches the child and negotiates MCP capabilities.
            return facade;
        } catch (RuntimeException error) {
            facade.client.close(); // Immediate cleanup preserves the initialization failure.
            throw error;
        }
    }

    /**
     * Installs the JAR-bundled server and connects the Java SDK to it.
     * @param timeout positive initialization and request timeout; allow enough time for Codex turns
     * @return initialized client owning the installed server subprocess
     * @throws java.io.IOException if the per-user bundle cannot be written
     * @throws RuntimeException if Node is unavailable or SDK initialization fails
     */
    public static CodexMcpClient connectInstalled(Duration timeout) throws java.io.IOException {
        final var server = CodexMcpInstaller.install();
        final var parameters = ServerParameters.builder("node")
                .args(server.toString())
                .env(System.getenv())
                .build();
        return connect(parameters, timeout);
    }

    /**
     * Discovers the server's advertised tools through the SDK.
     * @return cold publisher with tool names and schemas; protocol/timeout failures propagate
     */
    public Mono<McpSchema.ListToolsResult> listTools() {
        return client.listTools();
    }

    /**
     * Allocates a local thread handle without executing a prompt.
     * @param clientSettings non-null SDK settings object; empty means server defaults
     * @param options non-null thread settings object; empty means server defaults
     * @return cold JSON result with handle and initially null threadId; tool errors fail the publisher
     */
    public Mono<JsonNode> start(ClientSettings clientSettings, ThreadOptions options) {
        return callTool("thread.start",
                Map.of("client", clientSettings.map(), "options", options.map()));
    }

    /**
     * Creates a fresh local handle for a persisted Codex conversation.
     * @param threadId nonempty persistent ID saved from a completed turn, never a local handle
     * @param clientSettings non-null SDK settings; empty means server defaults
     * @param options non-null thread settings; empty means server defaults
     * @return cold JSON result with handle and threadId; actual session validation occurs on run
     */
    public Mono<JsonNode> resume(String threadId, ClientSettings clientSettings, ThreadOptions options) {
        return callTool("thread.resume",
                Map.of("threadId", threadId,
                        "client", clientSettings.map(),
                        "options", options.map()));
    }

    /**
     * Executes one buffered turn on a server-local handle.
     * @param handle nonempty handle returned by start/resume in this server process
     * @param input nonempty prompt text, preserved verbatim including Unicode
     * @param outputSchema nullable JSON Schema object; null requests ordinary text
     * @return cold final JSON including threadId, finalResponse, items, usage and optional output;
     *         tool/protocol/timeout errors propagate, cancellation is forwarded to the server
     */
    public Mono<JsonNode> run(String handle, String input, Map<String, Object> outputSchema) {
        return callTool("thread.run", runArguments(handle, input, outputSchema, false));
    }

    /**
     * Executes a turn as a demand-aware stream of correlated Codex progress notifications.
     * Each subscription starts a new run; notifications are buffered until requested and delivered
     * serially on SDK or requesting threads. Subscribers must remain nonblocking. Completion means
     * the final tool response succeeded; that buffered JSON response is not a stream element.
     * @param handle nonempty handle returned by start/resume
     * @param input nonempty prompt text
     * @param outputSchema nullable JSON Schema object; null requests ordinary text
     * @return cold publisher of typed progress; tool, protocol, timeout and decoding failures
     *         signal onError; cancelling the subscription cancels the remote request
     */
    public Flux<ProgressNotification> runStreamed(String handle, String input,
                                                  Map<String, Object> outputSchema) {
        return execute("thread.run", runArguments(handle, input, outputSchema, true));
    }

    /**
     * Calls a server tool directly for extensibility and protocol validation.
     * @param name non-null advertised tool name
     * @param arguments non-null JSON argument object; validation belongs to the server
     * @return cold decoded success result; isError becomes ToolExecutionException,
     *         protocol errors remain SDK errors; cancellation/timeouts send MCP cancellation
     */
    public Mono<JsonNode> callTool(String name, Map<String, Object> arguments) {
        return Mono.defer(() -> {
            Object token = UUID.randomUUID().toString();
            // Allocate correlation per subscription; buffered calls do not register progress listeners.
            return request(name, arguments, token)
                    .doFinally(signal -> transport.forget(token));
        });
    }

    /**
     * Builds run arguments without conflating absent structured output with an empty schema.
     * @param handle server-local handle, non-null
     * @param input prompt text, non-null
     * @param schema nullable JSON schema
     * @param stream whether the server must emit progress
     * @return fresh mutable argument object, owned by this call
     */
    private static Map<String, Object> runArguments(String handle,
                                                    String input,
                                                    Map<String, Object> schema,
                                                    boolean stream)
    {
        final var initMap = Map.<String,Object>of("handle", handle, "input", input, "stream", stream);

        if (schema == null) {
            return initMap;
        }
        final var arguments = new HashMap<>(initMap);
        arguments.put("outputSchema", schema);
        return arguments; // Omission preserves plain-text responses.
    }

    /**
     * Bridges correlated SDK notifications into a cold Reactor Flux.
     * A per-subscription unicast queue retains notifications when downstream demand is zero;
     * MCP notifications cannot be backpressured at the wire. Queue memory grows with pending events.
     * @param name non-null tool name
     * @param arguments non-null JSON arguments, not mutated while subscribed
     * @return typed notifications followed by completion or tool/decoding/transport error;
     *         cancellation is the best effort on closed stdio and releases correlation state
     */
    private Flux<ProgressNotification> execute(String name, Map<String, Object> arguments) {
        return Flux.defer(() -> {
            final var token = UUID.randomUUID().toString();
            Sinks.Many<ProgressNotification> progress = Sinks.many().unicast().onBackpressureBuffer();
            // Register before subscribing to the request so even the first notification is retained.
            listeners.put(token, notification ->
                decodeProgress(notification).subscribe(
                        progress::tryEmitNext,
                        progress::tryEmitError));
            // Subscribe to the queue first; success closes it only after validating the tool response.
            final var completion = request(name, arguments, token)
                    // SDK response success ends the queue; pending values still wait for demand.
                    .doOnSuccess(result -> progress.tryEmitComplete())
                    .thenMany(Flux.<ProgressNotification>empty());
            return Flux.merge(progress.asFlux(), completion)
                    .onErrorResume(error -> transport.cancel(token)
                            .onErrorComplete()
                            .thenMany(Flux.error(error)))
                    .doFinally(signal -> {
                        // Every terminal path detaches late progress and drops request correlation.
                        listeners.remove(token);
                        transport.forget(token);
                    });
        });
    }

    /**
     * Sends one tool request with shared response validation and remote cancellation handling.
     * @param name non-null advertised tool name
     * @param arguments non-null JSON arguments; validation belongs to the server
     * @param token unique non-null progress token owned by the enclosing subscription
     * @return decoded success JSON or tool/protocol/timeout error; cancellation sends MCP cancellation
     */
    private Mono<JsonNode> request(String name, Map<String, Object> arguments, Object token) {
        final var request = new McpSchema.CallToolRequest(name, arguments, Map.of("progressToken", token));
        // Preserve the original error even when the transport can no longer deliver cancellation.
        return client.callTool(request)
                .flatMap(CodexMcpClient::decode)
                .onErrorResume(error ->
                        transport.cancel(token)
                            .onErrorComplete()
                            .then(Mono.error(error)))
                .doOnCancel(() -> transport.cancel(token).subscribe());
    }

    /**
     * Decodes the SDK's string-valued message while preserving its correlation metadata.
     * @param notification non-null wire notification with a JSON Codex event message
     * @return client-facing notification with a non-null event
     * @throws IllegalArgumentException if the message is missing, malformed or unsupported
     */
    static Mono<ProgressNotification> decodeProgress(McpSchema.ProgressNotification notification) {
        // Reject absent and JSON-null messages rather than delivering an ambiguous event.
        final var message = notification.message();
        if (message == null)
            return Mono.error( new IllegalArgumentException("Missing Codex progress message") );

        try {
            final var event = EVENT_JSON.readValue(message, CodexEvent.class);
            return (event != null ) ?
                    Mono.just(new ProgressNotification(
                                    notification.progressToken(),
                                    notification.progress(),
                                    notification.total(),
                                    event,
                                    notification.meta())) :
                    Mono.error(new IllegalArgumentException("Missing Codex progress event"));
        } catch (JacksonException error) {
            return Mono.error(new IllegalArgumentException("Invalid or unsupported Codex progress message", error));
        }

    }

    /**
     * Decodes structured content first, falling back to JSON text for text-only MCP peers.
     * @param result non-null SDK result; error text is preserved verbatim in the exception
     * @return JSON object payload; never null
     * @throws ToolExecutionException for isError results
     * @throws IllegalArgumentException for missing, malformed or non-object JSON payloads
     */
    static Mono<JsonNode> decode(McpSchema.CallToolResult result) {
        // Keep text diagnostics available even when structured content accompanies an error.
        final var text = result.content().stream()
                .filter(McpSchema.TextContent.class::isInstance)
                .map(McpSchema.TextContent.class::cast)
                .map(McpSchema.TextContent::text)
                .reduce("%s%n%s"::formatted)
                .orElse("");
        if (Boolean.TRUE.equals(result.isError())) {
            return Mono.error(new ToolExecutionException(text)); // Tool failures must never look like successful JSON.
        }
        // Structured content avoids a lossy string round trip when both representations exist.
        try {
            final var value = result.structuredContent() != null ?
                    JSON.valueToTree(result.structuredContent()) :
                    JSON.readTree(text);
            if (value == null || !value.isObject()) {
                return Mono.error(new IllegalArgumentException("Expected an object tool payload")); // Reject empty/scalar payloads.
            }
            return Mono.just(value);
        } catch (JsonProcessingException error) {
            return Mono.error(new IllegalArgumentException("Invalid JSON tool payload", error));
        }
    }

    /**
     * Closes the SDK session and its child process; call after active subscriptions terminate.
     * This blocking method must not run on a Reactor event thread. SDK close failures propagate.
     */
    @Override
    public void close() {
        client.closeGracefully().block(); // Wait for process cleanup before leaving try-with-resources.
    }
}
