/**
 * @file Local MCP adapter for Codex threads; authentication remains owned by the CLI.
 * Handles live state on one Node event loop; does not persist handles or mutate process.env.
 */
import { randomUUID } from 'node:crypto';
import { Codex, type CodexOptions, type Thread, type ThreadItem, type Usage } from '@openai/codex-sdk';
import { McpServer } from '@modelcontextprotocol/sdk/server/mcp.js';
import type { CallToolResult } from '@modelcontextprotocol/sdk/types.js';
import { z } from 'zod';

/** JSON objects accepted as CLI configuration or per-turn output schemas. */
const jsonObject = z.record(z.unknown());
/** Settings are scoped to the client created for a single thread, never shared globally. */
const clientSchema = z.object({
  env: z.record(z.string()).optional().describe('Complete child environment; omitted inherits server environment'),
  config: jsonObject.optional().describe('Codex CLI configuration overrides as JSON'),
  configOverrides: z.array(z.string().min(1)).optional().describe('Raw TOML key=value overrides applied after config'),
  codexPathOverride: z.string().min(1).optional(),
  baseUrl: z.string().url().optional(),
  apiKey: z.string().min(1).optional(),
}).strict();
/** Working directory and execution controls forwarded on start and resume. */
const threadSchema = z.object({
  workingDirectory: z.string().min(1).optional(),
  skipGitRepoCheck: z.boolean().optional(),
  additionalDirectories: z.array(z.string().min(1)).optional(),
  model: z.string().min(1).optional(),
  sandboxMode: z.enum(['read-only', 'workspace-write', 'danger-full-access']).optional(),
  approvalPolicy: z.enum(['never', 'on-request', 'on-failure', 'untrusted']).optional(),
  networkAccessEnabled: z.boolean().optional(),
}).strict();
/** Thread lifetime entry; busy prevents concurrent turns from corrupting conversation order. */
interface Entry {
  /** SDK object retained until this MCP server exits. */
  thread: Thread;
  /** True only while one run owns this conversation. */
  busy: boolean;
}

/**
 * Serialize successful tool data for both text-only and structured MCP clients.
 * @param data - JSON-compatible result; must not include credentials.
 * @returns Equivalent text and structured payloads; serialization errors propagate.
 */
function result(data: Record<string, unknown>): CallToolResult {
  return { content: [{ type: 'text', text: JSON.stringify(data) }], structuredContent: data };
}

/**
 * Construct an isolated stdio-ready MCP server without connecting a transport.
 * @param makeClient - Injectable SDK factory; defaults to creating real CLI clients.
 * @returns Server owning its own handle registry; separate instances share no handles.
 * @remarks Each thread permits one active run. SDK failures become MCP tool errors.
 */
export function createServer(makeClient: (options: CodexOptions) => Pick<Codex, 'startThread' | 'resumeThread'> =
  /** Create an SDK client without modifying the host environment. */
  (options) => new Codex(options)): McpServer {
  /** In-memory handles remain stable before the SDK has a persistent thread ID. */
  const threads = new Map<string, Entry>();
  /** Server identity exposed during MCP initialization. */
  const server = new McpServer({ name: 'codex-cli-mcp-server', version: '0.1.0' });

  // Register lifecycle operations together so start and resume use identical controls.
  for (const operation of ['start', 'resume'] as const) {
    server.registerTool(`thread.${operation}`, {
      title: `${operation} Codex thread`,
      description: 'Create a local handle. Resume requires a persistent Codex thread ID. CLI work begins on thread.run.',
      inputSchema: {
        threadId: z.string().min(1).optional(),
        client: clientSchema.optional(),
        options: threadSchema.optional(),
      },
      annotations: { readOnlyHint: false, destructiveHint: false, idempotentHint: false, openWorldHint: true },
    }, /**
       * Allocate a thread handle with independently scoped CLI options.
       * @param args - Validated lifecycle arguments; resume requires threadId.
       * @returns Handle and nullable persistent ID, or an MCP tool error.
       */
    async (args) => {
      try {
        // Reject ambiguous lifecycle input before allocating SDK state.
        if (operation === 'resume' && !args.threadId) {
          throw new Error('thread.resume requires threadId from a previous run.');
        }
        if (operation === 'start' && args.threadId) {
          throw new Error('Use thread.resume to supply an existing threadId.');
        }
        // Configuration types are checked by the SDK at the subprocess boundary.
        const client = makeClient((args.client ?? {}) as CodexOptions);
        const thread = operation === 'start'
          ? client.startThread(args.options)
          : client.resumeThread(args.threadId!, args.options);
        const handle = randomUUID();
        threads.set(handle, { thread, busy: false }); // Publish only successfully constructed threads.
        return result({ handle, threadId: thread.id });
      } catch (error) {
        return toolError(error); // Lifecycle errors must not terminate the transport.
      }
    });
  }

  server.registerTool('thread.run', {
    title: 'Run a Codex turn',
    description: 'Run on a handle from start/resume. Streaming requires _meta.progressToken and sends each SDK event as JSON in progress.message. Returns the final turn in either mode.',
    inputSchema: {
      handle: z.string().min(1),
      input: z.string().min(1),
      stream: z.boolean().default(false),
      outputSchema: jsonObject.optional().describe('JSON Schema for the final model response'),
    },
    annotations: { readOnlyHint: false, destructiveHint: true, idempotentHint: false, openWorldHint: true },
  }, /**
     * Execute one turn, forwarding cancellation and optionally ordered progress events.
     * @param args - Handle, prompt, streaming flag, and optional JSON Schema.
     * @param extra - MCP request metadata, cancellation signal, and notification sender.
     * @returns Final text, items, usage, persistent ID and optional parsed JSON; errors use isError.
     * @remarks The request remains active until completion; no detached background job is created.
     */
  async (args, extra) => {
    const entry = threads.get(args.handle);
    try {
      // Check ownership and streaming metadata before starting a billable subprocess.
      if (!entry) throw new Error('Unknown handle. Use thread.start or thread.resume first.');
      if (entry.busy) throw new Error('This thread already has an active run; wait for it to finish.');
      const token = extra._meta?.progressToken;
      if (args.stream && token === undefined) {
        throw new Error('Streaming requires params._meta.progressToken (string or integer).');
      }
      entry.busy = true; // Lock synchronously before the first await on this event loop.
      try {
        const options = { outputSchema: args.outputSchema, signal: extra.signal };
        let turn;
        if (!args.stream) {
          turn = await entry.thread.run(args.input, options); // SDK buffers a complete turn.
        } else {
          // Reduce completed events using the same final-response semantics as SDK run().
          const items: ThreadItem[] = [];
          let finalResponse = '';
          let usage: Usage | null = null;
          let completed = false;
          let progress = 0; // Event count, not a percentage; total is unknown.
          const { events } = await entry.thread.runStreamed(args.input, options);
          for await (const event of events) {
            await extra.sendNotification({ // Await delivery to preserve event ordering and backpressure.
              method: 'notifications/progress',
              params: { progressToken: token!, progress: ++progress, message: JSON.stringify(event) },
            });
            if (event.type === 'item.completed') {
              items.push(event.item);
              if (event.item.type === 'agent_message') finalResponse = event.item.text;
            }
            if (event.type === 'turn.completed') { usage = event.usage; completed = true; }
            if (event.type === 'turn.failed') throw new Error(event.error.message);
            if (event.type === 'error') throw new Error(event.message);
          }
          if (!completed) throw new Error('Codex stream ended without turn.completed.');
          turn = { items, finalResponse, usage };
        }
        // Parse only when a schema was explicitly requested; ordinary text is preserved verbatim.
        return result({
          handle: args.handle, threadId: entry.thread.id, ...turn,
          ...(args.outputSchema ? { output: JSON.parse(turn.finalResponse) as unknown } : {}),
        });
      } finally {
        entry.busy = false; // Cancellation, notification failures, and CLI errors all release ownership.
      }
    } catch (error) {
      return toolError(error); // Report execution failure without crashing the MCP session.
    }
  });
  return server;
}

/**
 * Convert failures to MCP tool errors without exposing SDK configuration or environment.
 * @param error - Arbitrary thrown value; Error messages are preserved for diagnosis.
 * @returns Text-only isError result; callers may retry after correcting the input.
 */
function toolError(error: unknown): CallToolResult {
  return { isError: true, content: [{ type: 'text', text: error instanceof Error ? error.message : String(error) }] };
}
