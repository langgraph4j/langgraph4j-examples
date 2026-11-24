/* Cross-language contract tests: official Java SDK over stdio to the production Node adapter.
 * Only Codex execution is faked. Each JUnit instance owns and closes a separate child process. */
package io.github.bsorrentino.codexmcp;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.modelcontextprotocol.client.transport.ServerParameters;
import io.modelcontextprotocol.spec.McpSchema;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CompletableFuture;
import org.reactivestreams.Subscriber;
import org.reactivestreams.Subscription;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import static org.junit.jupiter.api.Assertions.*;

/**
 * Verifies server behavior through the real Java client without credentials or model spending.
 * Tests require a built sibling server and Node on PATH; missing prerequisites fail explicitly.
 */
@Timeout(20) // Seconds per test, preventing a broken subprocess from hanging the suite.
class StdioContractTest {
    /** Normal request budget in seconds, independent of test readiness deadlines. */
    private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(5);
    /** Process-owning client, replaced only by the dedicated short-timeout test. */
    private CodexMcpClient client;

    /** Initializes a real SDK connection for every test; launch failures fail setup. */
    @BeforeEach
    void open() {
        client = connect(REQUEST_TIMEOUT);
    }

    /** Closes the subprocess even after a test assertion or protocol failure. */
    @AfterEach
    void close() {
        if (client != null) client.close(); // Setup failures may leave no client to close.
    }

    /**
     * Resolves fixture paths independently of the shell working directory.
     * @param timeout positive request budget, including initialization
     * @return initialized process-owning client; missing server build fails before launch
     */
    private static CodexMcpClient connect(Duration timeout) {
        Path base = Path.of(System.getProperty("project.basedir")).toAbsolutePath();
        assertTrue(Files.isRegularFile(base.resolve("../server/dist/server.js")),
                "Build server first: npm --prefix server install && npm --prefix server run build");
        var parameters = ServerParameters.builder("node")
                .args(base.resolve("src/test/resources/server-fixture.mjs").toString()).build();
        return CodexMcpClient.connect(parameters, timeout);
    }

    /** Initialization negotiates a session with all three expected tools and their schemas. */
    @Test
    void discoversTools() {
        // Query the negotiated server rather than assuming a fixed client-side tool registry.
        var tools = client.listTools().block().tools();
        // Both names and schemas are needed by applications performing tool discovery.
        assertEquals(List.of("thread.start", "thread.resume", "thread.run"),
                tools.stream().map(McpSchema.Tool::name).toList());
        assertTrue(tools.stream().allMatch(tool -> tool.inputSchema() != null));
    }

    /** Lazy identity, Unicode, all setting groups, items, usage and JSON schema survive stdio. */
    @Test
    void forwardsSettingsAndStructuredOutput() throws Exception {
        // Supply every supported setting so omissions are visible in the SDK echo payload.
        final var  settings = CodexMcpClient.ClientSettings.builder()
                .env(Map.of("PATH", "/bin", "EXAMPLE", "local"))
                .config(Map.of("show_raw_agent_reasoning", false))
                .configOverrides("model=\"example\"")
                .codexPathOverride( Path.of("/example","codex") )
                .baseUrl("https://example.invalid")
                .apiKey("fake-key")
                .build();

       final var options = CodexMcpClient.ThreadOptions.builder()
                        .model("example")
                        .sandboxMode( CodexMcpClient.ThreadOptions.SandboxMode.READ_ONLY)
                        .approvalPolicy( CodexMcpClient.ThreadOptions.ApprovalPolicy.NEVER)
                        .workingDirectory(Path.of("/tmp"))
                        .skipGitRepoCheck(true)
                        .additionalDirectories( Path.of("/tmp", "shared") )
                        .networkAccessEnabled(false)
                        .build();


        var started = client.start(settings, options).block();

        assertTrue(started.path("threadId").isNull());
        String handle = started.path("handle").asText();
        Map<String, Object> schema = Map.of("type", "object");

        // The fake echoes only what arrived at the SDK boundary, exposing any forwarding loss.
        var turn = client.run(handle, "caffè ☕", schema).block();
        var json = new ObjectMapper();
        assertEquals(json.valueToTree(settings.map()), turn.path("output").path("client"));
        assertEquals(json.valueToTree(options.map()), turn.path("output").path("options"));
        assertEquals(json.valueToTree(schema), turn.path("output").path("schema"));
        assertEquals("caffè ☕", turn.path("output").path("input").asText());
        assertEquals("saved-thread", turn.path("threadId").asText());
        assertEquals(handle, turn.path("handle").asText());
        assertEquals("agent_message", turn.path("items").get(0).path("type").asText());
        assertEquals(7, turn.path("usage").path("input_tokens").asInt()); // Fixture input-token count.
        assertEquals(2, turn.path("usage").path("cached_input_tokens").asInt()); // Fixture cached-token count.
        assertEquals(3, turn.path("usage").path("output_tokens").asInt()); // Fixture output-token count.
        assertEquals(turn.path("output"), json.readTree(turn.path("finalResponse").asText()));
    }

    /** Saved IDs create fresh local handles; settings for one thread do not leak to another. */
    @Test
    void resumesAndIsolatesThreads() throws Exception {

        final var settings = CodexMcpClient.ClientSettings.builder()
                .env(Map.of("EXAMPLE", "first"))
//                .config(Map.of("show_raw_agent_reasoning", false))
//                .configOverrides("model=\"first\"")
//                .codexPathOverride( Path.of("/first","codex") )
//                .baseUrl("https://first.invalid")
//                .apiKey("fake-key")
                .build();
        // Resume with fresh settings to expose any client configuration leaked across handles.
        String first = client.start(settings, CodexMcpClient.ThreadOptions.empty()).block().path("handle").asText();
        String saved = client.run(first, "first", null).block().path("threadId").asText();
        var resumed = client.resume(saved,
                CodexMcpClient.ClientSettings.empty(),
                CodexMcpClient.ThreadOptions.builder().model("resumed").build())
                .block();
        assertNotEquals(first, resumed.path("handle").asText());
        assertEquals(saved, resumed.path("threadId").asText());

        // No outputSchema means the server returns ordinary finalResponse without parsed output.
        var turn = client.run(resumed.path("handle").asText(), "next", null).block();
        assertFalse(turn.has("output"));
        var output = new ObjectMapper().readTree(turn.path("finalResponse").asText());
        assertEquals(new ObjectMapper().readTree("{}"), output.path("client"));
        assertEquals("resumed", output.path("options").path("model").asText());
        assertTrue(output.path("schema").isNull());
    }

    /** Stream subscriptions preserve token correlation, event order and typed item/usage values. */
    @Test
    void streamsProgressAndFinalResult() {
        // Collect through the Flux; completion must include every preceding notification.
        String handle = start();
        var publisher = client.runStreamed(handle, "stream", Map.of("type", "object"));
        var notifications = publisher.collectList().block();
        // All three fixture events belong to the same request, in their original order.
        assertEquals(List.of(1.0, 2.0, 3.0), notifications.stream().map(ProgressNotification::progress).toList());
        assertEquals(1, notifications.stream().map(ProgressNotification::progressToken).distinct().count());
        assertEquals("saved-thread", assertInstanceOf(CodexEvent.ThreadStarted.class,
                notifications.get(0).message()).threadId());
        var completed = assertInstanceOf(CodexEvent.ItemCompleted.class, notifications.get(1).message());
        assertInstanceOf(CodexEvent.AgentMessage.class, completed.item());
        assertEquals(7L, assertInstanceOf(CodexEvent.TurnCompleted.class,
                notifications.get(2).message()).usage().inputTokens()); // Fixture input-token count.
        assertNotNull(client.run(handle, "after stream", null).block());
    }

    /**
     * Reactor demand retains early events and each subscription receives fresh correlation.
     * @throws Exception if a requested event or terminal signal misses the request deadline
     */
    @Test
    void respectsFluxDemandAndCreatesFreshSubscriptions() throws Exception {
        String handle = start();
        var publisher = client.runStreamed(handle, "stream", null);
        assertNotNull(client.run(handle, "before subscription", null).block()); // Construction alone must not start a run.
        var probe = new ProgressProbe();
        publisher.subscribe(probe);
        // A successor turn proves the first wire request finished even with no downstream demand.
        assertNotNull(awaitAvailable(handle));
        assertTrue(probe.events.isEmpty());
        assertFalse(probe.done.isDone());

        // Demand one element, then the remaining two fixture events; completion follows the drain.
        probe.subscription.request(1);
        var first = probe.events.poll(REQUEST_TIMEOUT.toMillis(), TimeUnit.MILLISECONDS);
        assertNotNull(first);
        assertEquals(1.0, first.progress()); // First fixture event is thread.started.
        assertTrue(probe.events.isEmpty());
        probe.subscription.request(2); // Two fixture events remain after thread.started.
        probe.done.get(REQUEST_TIMEOUT.toMillis(), TimeUnit.MILLISECONDS);
        assertEquals(List.of(2.0, 3.0), probe.events.stream().map(ProgressNotification::progress).toList());

        // Reusing a cold publisher performs a new call with an independent progress token.
        var repeated = publisher.collectList().block();
        assertEquals(3, repeated.size()); // Each fixture run emits three events.
        assertNotEquals(first.progressToken(), repeated.get(0).progressToken());
    }

    /**
     * Cancelling the Reactor subscription aborts a pending turn and releases its handle.
     * @throws Exception if progress or cancellation acknowledgement misses the request deadline
     */
    @Test
    void fluxCancellationReleasesHandle() throws Exception {
        String handle = start();
        var probe = new ProgressProbe();
        client.runStreamed(handle, "__wait", null).subscribe(probe);
        // Wait for ownership before cancelling through the public Reactor contract.
        probe.subscription.request(1);
        assertNotNull(probe.events.poll(REQUEST_TIMEOUT.toMillis(), TimeUnit.MILLISECONDS));
        probe.subscription.cancel();
        assertNotNull(awaitAvailable(handle));
    }

    /**
     * Reactor subscriber retaining only demanded values for one test subscription.
     * SDK callbacks write to thread-safe holders; the test thread alone controls demand/cancellation.
     */
    private static final class ProgressProbe implements Subscriber<ProgressNotification> {
        /** Subscription installed synchronously before subscribe returns; test thread controls it. */
        private Subscription subscription;
        /** Delivered values in subscriber order; polling uses the test's request timeout. */
        private final LinkedBlockingQueue<ProgressNotification> events = new LinkedBlockingQueue<>();
        /** Terminal completion, exceptional for onError; cancellation does not complete it. */
        private final CompletableFuture<Void> done = new CompletableFuture<>();

        /**
         * Retains the subscription without requesting any values automatically.
         * @param subscription non-null single subscription supplied by the publisher
         */
        @Override
        public void onSubscribe(Subscription subscription) {
            this.subscription = subscription;
        }

        /**
         * Records one demanded notification without blocking the SDK thread.
         * @param notification non-null decoded progress belonging to this subscription
         */
        @Override
        public void onNext(ProgressNotification notification) {
            events.add(notification);
        }

        /**
         * Makes terminal errors observable to the waiting test thread.
         * @param error non-null tool, decoding or transport failure
         */
        @Override
        public void onError(Throwable error) {
            done.completeExceptionally(error);
        }

        /** Completes the test signal after every demanded notification has been delivered. */
        @Override
        public void onComplete() {
            done.complete(null);
        }
    }

    /**
     * Unsupported progress fails the streaming publisher and cancels the still-running server turn.
     * @throws Exception if cancellation does not release the handle before the request deadline
     */
    @Test
    void unsupportedProgressFailsAndCancelsTurn() throws Exception {
        // Start the production adapter with an SDK double that waits for cancellation after an unknown event.
        String script = """
                const { createServer } = await import(process.argv[1]);
                const { StdioServerTransport } = await import(process.argv[2]);
                const makeClient = () => ({
                  startThread: () => ({
                    id: 'saved-thread',
                    run: async () => ({ finalResponse: 'ok', items: [], usage: null }),
                    runStreamed: async (_, options) => ({
                      events: (async function* () {
                        yield { type: 'future.event' };
                        await new Promise((resolve, reject) => {
                          if (options.signal.aborted) reject(new Error('cancelled'));
                          else options.signal.addEventListener('abort', () => reject(new Error('cancelled')), { once: true });
                        });
                      })()
                    })
                  })
                });
                await createServer(makeClient).connect(new StdioServerTransport());
                """;
        Path base = Path.of(System.getProperty("project.basedir")).toAbsolutePath();
        var parameters = ServerParameters.builder("node").args("--input-type=module", "--eval", script,
                base.resolve("../server/dist/server.js").toUri().toString(),
                base.resolve("../server/node_modules/@modelcontextprotocol/sdk/dist/esm/server/stdio.js").toUri().toString())
                .build();
        client.close(); // Replace the default fixture while retaining normal cleanup in @AfterEach.
        client = CodexMcpClient.connect(parameters, REQUEST_TIMEOUT);

        // A decoding failure must reach the subscriber and release the server's busy handle.
        String handle = start();
        var error = assertThrows(IllegalArgumentException.class,
                () -> client.runStreamed(handle, "unknown", null).collectList().block());
        assertTrue(error.getMessage().contains("unsupported Codex progress"));
        assertEquals("ok", awaitAvailable(handle).path("finalResponse").asText());
    }

    /**
     * Exercises CLI, invalid JSON, failed-turn, error-event and incomplete-stream failures.
     * @param input fixture failure prompt
     */
    @ParameterizedTest
    @ValueSource(strings = {"__error", "__invalid-json", "__stream-fail", "__stream-error", "__stream-incomplete"})
    void reportsFailuresAndReleasesHandle(String input) {
        // Fail one turn and require a successful successor on the same handle.
        String handle = start();
        assertThrows(ToolExecutionException.class, () -> client.runStreamed(handle, input,
                Map.of("type", "object")).collectList().block());
        assertEquals("saved-thread", client.run(handle, "retry", null).block().path("threadId").asText());
    }

    /**
     * Failure events remain observable as typed progress before the tool error is reported.
     * @param input fixture prompt selecting a turn failure or fatal stream error
     */
    @ParameterizedTest
    @ValueSource(strings = {"__stream-fail", "__stream-error"})
    void deliversTypedFailureEvents(String input) {
        // Observe failure progress before onError terminates the same subscription.
        var notifications = new CopyOnWriteArrayList<ProgressNotification>();
        assertThrows(ToolExecutionException.class, () ->
                client.runStreamed(start(), input, null).doOnNext(notifications::add).collectList().block());
        var failures = notifications.stream().filter(progress ->
                // Either event variant represents an explicit Codex failure.
                progress.message() instanceof CodexEvent.TurnFailed
                        || progress.message() instanceof CodexEvent.StreamError).toList();
        assertEquals(1, failures.size());
        if (input.equals("__stream-fail")) {
            var failure = assertInstanceOf(CodexEvent.TurnFailed.class, failures.get(0).message());
            assertEquals("Fake turn failure", failure.error().message());
        } else {
            var failure = assertInstanceOf(CodexEvent.StreamError.class, failures.get(0).message());
            assertEquals("Fake stream error", failure.message());
        }
    }

    /** Buffered exceptions and structured parsing failures also release per-thread ownership. */
    @Test
    void bufferedFailureRecovery() {
        // Exercise both SDK rejection and post-run JSON parsing before checking handle reuse.
        String handle = start();
        assertThrows(ToolExecutionException.class, () -> client.run(handle, "__error", null).block());
        assertThrows(ToolExecutionException.class,
                () -> client.run(handle, "__invalid-json", Map.of("type", "object")).block());
        assertNotNull(client.run(handle, "retry", null).block());
    }

    /**
     * Supplies lifecycle, schema and ownership validation failures without using Codex.
     * @return independent tool names and malformed arguments; every row must return isError
     */
    static Stream<Arguments> invalidCalls() {
        return Stream.of(
                Arguments.of("unknown.tool", Map.of()),
                Arguments.of("thread.start", Map.of("threadId", "saved")),
                Arguments.of("thread.resume", Map.of()),
                Arguments.of("thread.resume", Map.of("threadId", "")),
                Arguments.of("thread.run", Map.of("handle", "missing", "input", "hello")),
                Arguments.of("thread.run", Map.of("handle", "missing", "input", "")),
                Arguments.of("thread.start", Map.of("client", Map.of("unexpected", true))),
                Arguments.of("thread.start", Map.of("options", Map.of("sandboxMode", "invalid"))),
                Arguments.of("thread.start", Map.of("options", Map.of("approvalPolicy", "invalid"))));
    }

    /**
     * Server validation errors arrive as Java tool exceptions instead of successful payloads.
     * @param tool advertised tool name
     * @param arguments malformed JSON arguments for that tool
     */
    @ParameterizedTest
    @MethodSource("invalidCalls")
    void rejectsInvalidCalls(String tool, Map<String, Object> arguments) {
        assertThrows(ToolExecutionException.class, () -> client.callTool(tool, arguments).block());
    }

    /** Busy handles reject overlapping turns; another handle remains usable; disposal aborts remotely. */
    @Test
    void rejectsOverlapAndForwardsCancellation() throws Exception {
        // Wait for the first stream event to establish ownership before testing overlap.
        String handle = start();
        var ready = new CountDownLatch(1);
        var running = client.runStreamed(handle, "__wait", null)
                .doOnNext(ignored -> ready.countDown()).collectList().toFuture();
        try {
            assertTrue(ready.await(REQUEST_TIMEOUT.toMillis(), TimeUnit.MILLISECONDS));
            assertTrue(assertThrows(ToolExecutionException.class,
                    () -> client.run(handle, "overlap", null).block()).getMessage().contains("active run"));
            assertNotNull(client.run(start(), "independent", null).block());
        } finally {
            running.cancel(true); // Future cancellation disposes the Flux and sends MCP cancellation.
        }
        assertNotNull(awaitAvailable(handle)); // Success proves cancellation reached the fake AbortSignal.
    }

    /** SDK request timeout sends remote cancellation and releases the handle for a subsequent turn. */
    @Test
    void timeoutAbortsServerRun() throws Exception {
        client.close(); // Replace the normal-budget process with one using a shorter SDK request timer.
        client = connect(Duration.ofSeconds(1)); // One second keeps timeout coverage fast without model calls.
        String handle = start();
        assertThrows(RuntimeException.class, () -> client.run(handle, "__wait", null).block());
        assertNotNull(awaitAvailable(handle));
    }

    /** Persisted identity survives a new server session while local handles expire on close. */
    @Test
    void resumesAfterServerRestart() {
        // Save the persistent ID before terminating the process which owns the original handle.
        String oldHandle = start();
        String saved = client.run(oldHandle, "persist", null).block().path("threadId").asText();
        client.close(); // Closing the SDK peer terminates the old handle registry with its child process.
        client = connect(REQUEST_TIMEOUT);

        // A new process rejects local handles but can construct a new handle for the persisted ID.
        assertThrows(ToolExecutionException.class, () -> client.run(oldHandle, "stale", null).block());
        String fresh = client.resume(saved,
                        CodexMcpClient.ClientSettings.empty(),
                        CodexMcpClient.ThreadOptions.empty())
                .block()
                .path("handle")
                .asText();
        assertNotEquals(oldHandle, fresh);
        assertEquals(saved, client.run(fresh, "resumed", null).block().path("threadId").asText());
    }

    /** Failed initialization propagates an error and closes the child transport automatically. */
    @Test
    void rejectsFailedHandshake() {
        var parameters = ServerParameters.builder("node").args("--eval", "process.exit(0)").build();
        assertThrows(RuntimeException.class, () -> CodexMcpClient.connect(parameters,
                Duration.ofMillis(250))); // Millisecond budget for a child deliberately exiting before handshake.
    }

    /**
     * Waits only for asynchronous cancellation acknowledgement, retrying solely busy errors.
     * @param handle handle whose previous run was just cancelled
     * @return successful next turn, proving ownership release
     * @throws Exception if cancellation fails to arrive within the normal request budget
     */
    private JsonNode awaitAvailable(String handle) throws Exception {
        long deadline = System.nanoTime() + REQUEST_TIMEOUT.toNanos();
        while (true) {
            try {
                return client.run(handle, "after cancellation", null).block();
            } catch (ToolExecutionException error) {
                // Only busy is transient; every other failure and deadline expiry must fail the test.
                if (!error.getMessage().contains("active run") || System.nanoTime() >= deadline) throw error;
                Thread.sleep(10); // Milliseconds between bounded ownership checks; no fixed completion assumption.
            }
        }
    }

    /** Starts a default thread and returns its process-local handle for one test. */
    private String start() {
        return client.start(CodexMcpClient.ClientSettings.empty(), CodexMcpClient.ThreadOptions.empty())
                .block()
                .path("handle")
                .asText();
    }
}
