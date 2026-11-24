//JAVA 17+
//DEPS io.github.bsorrentino:codex-cli-mcp-client:0.1.0-SNAPSHOT

/* Command-line reference usage of the Java facade, not an automated test.
 * Runs a real Codex prompt with host credentials. Main owns the client until completion;
 * Reactor subscribers use SDK threads; stderr carries events and stdout agent-authored text. */

import com.fasterxml.jackson.annotation.JsonClassDescription;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.annotation.JsonPropertyDescription;
import com.fasterxml.jackson.core.type.TypeReference;
import io.github.bsorrentino.codexmcp.CodexMcpClient;
import io.github.bsorrentino.codexmcp.CodexEvent;
import io.github.bsorrentino.codexmcp.JsonSchema;
import io.modelcontextprotocol.client.transport.ServerParameters;
import io.modelcontextprotocol.json.jackson.JacksonMcpJsonMapper;

import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;

/** Demonstrates a single read-only streamed turn with automatic subprocess cleanup. */
public final class CodexMcpExample {

    @JsonClassDescription("Output schema for the Codex task result")
    record Output(
            @JsonProperty(required = true)
            @JsonPropertyDescription("dependency coordinate groupId:artifactId")
            String dependency,

            @JsonProperty(required = true)
            @JsonPropertyDescription("current version in project")
            String currentVersion,

            @JsonProperty(required = true)
            @JsonPropertyDescription("next stable version reported by Codex")
            String nextVersion
    ) {}

    record DependencyReport<T>(List<T> dependencies) {}
    /** Prevents instantiation of the command-line entry point. */
    private CodexMcpExample() { }

    /**
     * Starts the compiled Node server and executes one real streamed prompt.
     * @param args exactly two strings: path to server/dist/index.js and nonempty prompt text
     * @throws IllegalArgumentException if arguments are missing
     * @throws RuntimeException if initialization, Codex execution or transport I/O fails
     */
    public static void main(String[] args) throws Exception {

        var parameters = ServerParameters.builder("node")
                .args(Path.of("..","server","dist","index.js").toAbsolutePath().toString())
                .env(System.getenv())
                .build(); // Explicitly forward credentials omitted by SDK safe defaults.
        var timeout = Duration.ofMinutes(10); // Request budget for a real interactive Codex turn.

        final var schema = JsonSchema.outputSchemaMap(new TypeReference<DependencyReport<Output>>() {});

        // This example confines the CLI to read-only work with no interactive approval prompts.
        try (var client = CodexMcpClient.connect(parameters, timeout)) {

            final var settings = CodexMcpClient.ClientSettings.empty();
            final var options = CodexMcpClient.ThreadOptions.builder()
                    .model("gpt-6.1-sol")
                    .sandboxMode( CodexMcpClient.ThreadOptions.SandboxMode.READ_ONLY )
                    .approvalPolicy( CodexMcpClient.ThreadOptions.ApprovalPolicy.NEVER )
                    .workingDirectory(Path.of("."))
                    .skipGitRepoCheck(true)
                    .build();

            final var handle = client.start(settings, options)
                    .map( s -> s.path("handle").asText() )
                    .block();

            // Compose the progress stream; only main blocks until the tool completes.
            client.runStreamed(handle,
                            """
                                    return the last available stable version for each maven dependency (not plugin) in project
                                    
                                    use maven `org.codehaus.mojo:versions-maven-plugin:2.25.2:display-dependency-updates` plugin goal to generate a report of all dependencies and their latest versions
                                  """, schema)
                    // SDK threads deliver typed events; output work must remain nonblocking.
                    .doOnNext(progress -> {
                        System.err.println(progress.message());
                        // Completed agent items contain the final authored response text.
                        if (progress.message() instanceof CodexEvent.ItemCompleted completed
                                && completed.item() instanceof CodexEvent.AgentMessage message) {
                            System.out.printf("""
                        ----------------------------------------
                        FINAL RESULT
                        ----------------------------------------
                        %s
                        ----------------------------------------
                        """, message.text());
                        }
                        if (progress.message() instanceof CodexEvent.ThreadStarted thread) {
                            System.err.println("Persistent thread ID: " + thread.threadId());
                        }
                    })
                    .then()
                    .block();
        }
    }
}
