/* Client-facing progress values, separate from the SDK's string-valued wire notification.
 * Instances carry decoded event snapshots and own no transport or process resources. */
package io.github.bsorrentino.codexmcp;

import java.util.Map;

/**
 * Correlated MCP progress with a decoded Codex event in place of the wire JSON string.
 * Values are delivered serially on SDK or requesting threads and outlive their subscription.
 *
 * @param progressToken request correlation token, unique among active subscriptions
 * @param progress server-reported event count
 * @param total optional total work, normally null for Codex streams
 * @param message decoded event, never null for notifications produced by the client
 * @param meta optional SDK metadata; owned by the SDK and not defensively copied
 */
public record ProgressNotification(Object progressToken, Double progress, Double total,
                                   CodexEvent message, Map<String, Object> meta) { }
