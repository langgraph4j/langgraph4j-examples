/* Command-line and filesystem entry point for installing the bundled Codex MCP server.
 * Installation is side-effect-free until explicitly requested and does not require MCP configuration. */
package io.github.bsorrentino.codexmcp;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

/**
 * Installs the Node MCP bundle into the current user's Codex MCP directory.
 *
 * <p>The JAR owns the bundled JavaScript distribution and replaces the installed copy only when
 * the {@code -install-codex-mcp} command is invoked. The installed layout is stable for clients:
 * {@code ~/.codex-mcp/dist/index.js}.
 *
 * <p><b>Thread safety:</b> Installation methods may be called concurrently; repeated calls must
 * leave one valid copy at the destination.
 * <b>Lifecycle:</b> Installation writes under the current user's home directory and does not start Node.
 */
public final class CodexMcpInstaller {
    /** Classpath resource containing the complete single-file Node MCP distribution. */
    private static final String BUNDLE_RESOURCE = "/codex-mcp/dist/index.js";
    /** Installed JavaScript entry point relative to {@link #getInstallDirectory()}. */
    private static final String SERVER_RELATIVE_PATH = "dist/index.js";

    /** Prevents instantiation of this command-line utility. */
    private CodexMcpInstaller() { }

    /**
     * Installs when explicitly requested and otherwise prints executable JAR usage.
     * @param args command arguments; exactly {@code -install-codex-mcp} invokes installation
     * @throws IOException if the destination cannot be created or the bundle cannot be copied
     * @throws IllegalArgumentException if an unknown argument is supplied
     */
    public static void main(String[] args) throws IOException {
        if (args.length == 0) {
            System.out.print("""
                    Usage:
                      java -jar <java-client-name>.jar -install-codex-mcp
                    """);
            return;
        }
        if (args.length != 1 || !"-install-codex-mcp".equals(args[0])) {
            throw new IllegalArgumentException("Unknown argument. Use -install-codex-mcp.");
        }

        Path installed = install();
        System.out.println("Codex MCP installed at " + installed);
        System.out.println("Server command: node " + installed);
    }

    /**
     * Returns the stable per-user installation directory.
     * @return normalized {@code ~/.codex-mcp}; the directory is not created by this method
     */
    public static Path getInstallDirectory() {
        return Path.of(System.getProperty("user.home"), ".codex-mcp").toAbsolutePath().normalize();
    }

    /**
     * Copies the JAR-bundled MCP server below the current user's home directory.
     * @return absolute installed server entry-point path
     * @throws IOException if directories or files cannot be written
     * @throws IllegalStateException if the executable JAR has no bundled server resource
     */
    public static Path install() throws IOException {
        final var installDirectory = getInstallDirectory();
        final var serverDirectory = installDirectory.resolve("dist");
        final var server = serverDirectory.resolve("index.js");
        Files.createDirectories(serverDirectory);

        try (InputStream bundle = CodexMcpInstaller.class.getResourceAsStream(BUNDLE_RESOURCE)) {
            if (bundle == null) {
                throw new IllegalStateException("Missing bundled Codex MCP resource: " + BUNDLE_RESOURCE);
            }
            Files.copy(bundle, server, StandardCopyOption.REPLACE_EXISTING);
        }

        final var packageJson = installDirectory.resolve("package.json");
        Files.writeString(packageJson, """
                {
                  "type": "module",
                  "private": true
                }
                """, StandardCharsets.UTF_8);
        return server.toAbsolutePath().normalize();
    }
}
