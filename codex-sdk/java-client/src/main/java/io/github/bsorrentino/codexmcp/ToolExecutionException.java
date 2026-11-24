/* Application-level MCP tool failure; transport and protocol failures remain SDK exceptions.
 * Immutable diagnostic messages may originate from the CLI and should be treated as private. */
package io.github.bsorrentino.codexmcp;

/** Tool-level failure reported by the server; instances hold no process or thread resources. */
public final class ToolExecutionException extends RuntimeException {
    /**
     * Preserves the server diagnostic without adding client configuration or credentials.
     * @param message server text; may be empty when the server provided no diagnostic
     */
    public ToolExecutionException(String message) {
        super(message);
    }
}
