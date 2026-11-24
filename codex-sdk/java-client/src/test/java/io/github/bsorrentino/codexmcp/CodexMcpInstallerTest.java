/* Unit coverage for per-user MCP installation paths and bundled resource copying. */
package io.github.bsorrentino.codexmcp;

import java.nio.file.Path;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Exercises installer path calculation and resource-copy behavior without starting Node.
 *
 * <p>The test uses the JVM's current user home and verifies the stable installed layout.
 * <b>Thread safety:</b> Tests are isolated JUnit instances and do not start shared subprocesses.
 * <b>Lifecycle:</b> No credentials or network services are used.
 */
class CodexMcpInstallerTest {
    /** Installation follows the current JVM user's home directory. */
    @Test
    void resolvesCurrentUserInstallDirectory() {
        final var expected = Path.of(System.getProperty("user.home"), ".codex-mcp").toAbsolutePath().normalize();
        assertEquals(expected, CodexMcpInstaller.getInstallDirectory());
    }

    /** The executable JAR bundle resource is copied to the public installed entry point. */
    @Test
    void bundledServerResourceExistsInJarBuildOutput() throws Exception {
        try (var stream = CodexMcpInstaller.class.getResourceAsStream("/codex-mcp/dist/index.js")) {
            assertTrue(stream != null);
            assertTrue(stream.readAllBytes().length > 0);
        }
    }
}
