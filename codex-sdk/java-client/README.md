# Codex CLI MCP Java client

Maven reference implementation using the [official MCP Java SDK](https://github.com/modelcontextprotocol/java-sdk), pinned to **0.18.5**. Requires Java 17+, Maven 3.9+, and Node.js 22+ for the local server. The library uses the SDK's asynchronous Reactor API and stdio transport; it has no Spring dependency.

## Getting started

Build the executable JAR:

```sh
mvn -f java-client/pom.xml package
```

Install the bundled Node MCP server:

```sh
java -jar java-client/target/codex-cli-mcp-client-0.1.0-SNAPSHOT.jar -install-codex-mcp
```

The installer copies the complete Node distribution to `~/.codex-mcp/dist/index.js`.
No separate server build or MCP configuration is required. Java applications can install
and connect in one call:

```java
try (var client = CodexMcpClient.connectInstalled(Duration.ofMinutes(10))) {
    client.listTools().block();
}
```

Maven bundles the TypeScript server and its runtime dependencies into one JavaScript
entry point during `generate-resources`; Maven does not copy `server/node_modules`.

From the repository root:

```sh
npm --prefix server install
npm --prefix server run check
mvn -f java-client/pom.xml verify
```

The artifact is `io.github.bsorrentino:codex-cli-mcp-client:0.1.0-SNAPSHOT`. Run `mvn -f java-client/pom.xml install` to make it available to other local Maven projects. Node installation/build is explicit; Maven never installs npm packages or runs Codex as a build step. The contract tests fail with a setup message if the server is not built.

## Runnable example

[CodexMcpExample.java](src/test/java/CodexMcpExample.java) is a [JBang](https://www.jbang.dev/) application demonstrating process setup, initialization, start, streaming, persistent ID retrieval and try-with-resources cleanup. Unlike tests, this example executes a real Codex turn and requires `codex login` or API credentials in the environment.

Install JBang and, from the repository root, build the server and install the client artifact into your local Maven repository:

```sh
npm --prefix server install
npm --prefix server run build
mvn -f java-client/pom.xml install
jbang java-client/src/test/java/CodexMcpExample.java \
  server/dist/index.js "Describe this project's main components"
```

The JBang dependency directive uses the local `0.1.0-SNAPSHOT` client artifact and its transitive dependencies. Reinstall the artifact after changing the client; if JBang uses a cached version, run it with `jbang --fresh` before the script path.

The example uses read-only sandboxing and `approvalPolicy=never`. It explicitly forwards the host environment to the server. The SDK otherwise inherits only a safe subset of environment variables, which may exclude API keys. Progress goes to stderr and completed agent message text to stdout.

## API and lifecycle

`CodexMcpClient.connect(ServerParameters, Duration)` launches and initializes a server synchronously. Use an absolute script path and a timeout large enough for a Codex turn. The returned instance owns that process and implements `AutoCloseable`; close it after active calls finish and outside SDK/Reactor threads. Failed initialization closes the transport.

| Method | Result and behavior |
| --- | --- |
| `listTools()` | SDK tool names, descriptions and input schemas |
| `start(clientSettings, options)` | JSON with a local `handle` and initially null `threadId` |
| `resume(threadId, clientSettings, options)` | Fresh local handle for a persisted thread; saved-session validation happens on run |
| `run(handle, input, outputSchema)` | Buffered JSON result; null schema means plain text |
| `runStreamed(handle, input, outputSchema)` | `Flux<ProgressNotification>` with correlated typed events |
| `callTool(name, arguments)` | Generic decoded tool call for additional server functionality |

`runStreamed` returns a cold Reactor `Flux<ProgressNotification>`; the other call methods return cold Reactor `Mono` publishers. Every subscription starts another call, so avoid subscribing twice to a mutating operation. `.block()` is convenient on ordinary application threads; `.subscribe()` or `.toFuture()` supports asynchronous use. Compose streamed events with Reactor operators such as `.doOnNext(...)`, `.filter(...)` and `.collectList()`; use `.then()` when only completion is needed. Do not block inside subscribers. Argument maps must be non-null and must not be mutated while the publisher is in use; empty settings maps request defaults. The server validates argument contents.

Start and resume accept every server-supported `client` and `options` field; see [server settings](../server/README.md#tools). Those maps are forwarded without flattening or renaming. Keep credentials out of logs and source code.

Successful results are Jackson `JsonNode` objects, preserving `handle`, nullable `threadId`, `finalResponse`, `items`, nullable `usage`, and optional parsed `output`. Structured MCP content takes precedence; JSON text is supported as a fallback. Supplying an output schema asks the server to parse the final response and include `output`. The client does not independently validate generated JSON against that schema.

Save a non-null persistent `threadId` from a completed turn to resume after process restart. A local `handle` belongs only to its server process. Each handle permits one active run; independent handles can run concurrently. Avoid concurrent handles for the same persisted conversation.

Streaming subscribers receive client `ProgressNotification` values: `progressToken` is unique per subscription, `progress` is an event count, and `message()` returns a decoded `CodexEvent`. The SDK still receives JSON strings on the wire. Completion is signalled only after a successful final tool response; the final buffered JSON is validated but is not emitted. Use `run` when that JSON is needed, or read completed agent items, usage and persistent identity from streamed events.

Notifications are delivered serially and buffered until requested. MCP notifications have no wire-level backpressure, so pending events consume memory if a subscriber is slow. Missing, malformed or unsupported messages signal `onError` and trigger best-effort cancellation. Tool, protocol and timeout errors also terminate the stream. Disposing the subscription sends remote cancellation and removes the listener. Each subscription starts a fresh run with a new token; subscribers must remain nonblocking.

### Typed progress messages

[`CodexEvent`](src/main/java/io/github/bsorrentino/codexmcp/CodexEvent.java) represents the Codex SDK's thread, turn, item and error events. Its item records cover agent messages, reasoning, command executions, file changes, MCP tool calls, web searches, todo lists and errors. `Usage` retains all five token counters. These are event payloads carried by progress notifications, rather than MCP JSON-RPC envelopes or the buffered `thread.run` result.

For example, within a subscriber’s `onNext`:

```java
if (notification.message() instanceof CodexEvent.ItemCompleted completed
        && completed.item() instanceof CodexEvent.AgentMessage message) {
    // The completed item contains agent-authored text, preserved verbatim.
    System.out.println(message.text());
}
```

For serialization, use a Jackson 3 mapper's `writerFor(CodexEvent.class)` (or `CodexEvent[].class` for arrays) to preserve the `type` discriminators. Snake-case JSON fields have camel-case record accessors, such as `threadId()`, `aggregatedOutput()` and `inputTokens()`. A running command's `exitCode()` remains null, and optional token counters are boxed `Long` values so missing counts remain distinct from zero. Records are passive snapshots and do not validate other payload values. Lists and arbitrary JSON payloads are not defensively copied; coordinate any mutation across threads. Additional fields on known types are ignored; unknown or missing event/item discriminators fail decoding, making unsupported event kinds explicit.

Direct annotations are used because these wire models are owned by this library and have one JSON representation. Mixins would be useful for third-party classes or multiple mappings of the same domain model; here they would duplicate metadata and require every mapper to register it. Direct `@JsonTypeInfo`, `@JsonSubTypes` and `@JsonProperty` annotations work with an ordinary Jackson 3 mapper without custom modules. Jackson 3 retains the `com.fasterxml.jackson.annotation` package, while its databind classes use `tools.jackson.databind`; see the [Jackson 3 migration notes](https://github.com/FasterXML/jackson/wiki/Jackson-Release-3.0). The MCP SDK's existing Jackson 2 `JsonNode` API continues to use its own codec; the new Jackson 3 dependency is dedicated to these typed models.

Server `isError` results throw `ToolExecutionException` with the server diagnostic. Malformed success payloads throw `IllegalArgumentException`. Protocol, initialization and request-timeout failures remain SDK/Reactor errors. Neither the client nor the example automatically retries turns.

Disposing a subscription or cancelling its future sends `notifications/cancelled` with the original JSON-RPC request ID. SDK request timeouts do the same. This small stdio extension is needed for the pinned SDK, which does not emit that notification on subscription cancellation itself. Delivery is best effort if the channel is already closed; the server may take a short time to release the handle. Closing the client terminates its process rather than waiting for active turns to complete.

## Test coverage

`mvn test` runs unit tests plus cross-language contract tests using the official Java SDK over actual stdio. The fixture imports the production TypeScript server and replaces only its Codex factory. Tests use no credentials, CLI execution, network services or paid model calls.

Coverage includes failed initialization; tool discovery; lazy and persisted identities; start/resume; every supported setting; settings isolation; Unicode prompts; buffered and streamed results; ordered correlated progress; item/usage preservation; structured output; text fallback; malformed payloads; invalid tool arguments; missing handles; overlapping runs; independent threads; CLI and stream errors; invalid structured JSON; incomplete streams; retry after failures; handle expiry and resume across process restarts; cancellation and timeout propagation through AbortSignal; and reuse after cancellation.

The tests verify the client/server contract with deterministic Codex responses. Actual CLI authentication, model output quality and live Codex services require a separate manual smoke test using the example.

Jackson 3 model tests also decode and round-trip every event in `.agent/specs/messages.json`, and check nested polymorphism, Unicode, null versus zero exit codes, 64-bit and missing token counts, additive fields, and unsupported discriminators.
