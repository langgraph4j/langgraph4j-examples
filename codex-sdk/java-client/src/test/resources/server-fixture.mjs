/**
 * @file Stdio contract fixture using the production MCP adapter with an in-process fake Codex.
 * No credentials, CLI or model calls are used. All fake state belongs to one Node event loop;
 * stdout is reserved for the real SDK's UTF-8 JSON-RPC transport.
 */
import { createServer } from '../../../../server/dist/server.js';
import { StdioServerTransport } from '../../../../server/node_modules/@modelcontextprotocol/sdk/dist/esm/server/stdio.js';

/** Fixed usage counts for asserting preservation of server response fields. */
const usage = { input_tokens: 7, cached_input_tokens: 2, output_tokens: 3 };

/**
 * Constructs an isolated SDK double which exposes forwarded settings in its response.
 * @param {object} client - Per-thread Codex configuration, retained only in this process.
 * @returns {object} SDK lifecycle methods consumed by the production adapter.
 */
function makeClient(client) {
  return {
    /** Start with no persistent identity; the first run assigns one. */
    startThread(options) { return makeThread(null, client, options); },
    /** Resume uses the supplied persistent identity immediately. */
    resumeThread(threadId, options) { return makeThread(threadId, client, options); },
  };
}

/**
 * Creates a fake thread whose prompts select deterministic success and failure modes.
 * @param {string|null} id - Saved identity or null for an unrun thread.
 * @param {object} client - Settings to echo for isolation assertions.
 * @param {object} options - Thread settings to echo without normalization.
 * @returns {object} Minimal Codex thread implementation; state is local to this closure.
 */
function makeThread(id, client, options) {
  /**
   * Produces a buffered response or fails as a real SDK run can fail.
   * @param {string} input - Prompt; reserved double-underscore names select failure modes.
   * @param {object} runOptions - Schema and AbortSignal from the production adapter.
   * @returns {Promise<object>} Completed turn with deterministic item/usage fields.
   */
  async function run(input, runOptions) {
    // Assign persistence only after execution starts, matching the real SDK lifecycle.
    id ??= 'saved-thread';
    if (input === '__error') throw new Error('Fake CLI failure'); // Exercise tool-level failure translation.
    if (input === '__wait') await untilAborted(runOptions.signal); // Pending until MCP cancellation arrives.
    const finalResponse = input === '__invalid-json' ? 'invalid JSON' : JSON.stringify({
      input, client, options, schema: runOptions.outputSchema ?? null,
    });
    return { finalResponse, items: [{ id: 'message', type: 'agent_message', text: finalResponse }], usage };
  }

  /**
   * Emits lifecycle events, including explicit stream failures and cancellation readiness.
   * @param {string} input - Prompt selecting the stream outcome.
   * @param {object} runOptions - Server-forwarded schema and cancellation signal.
   * @yields {object} Codex events in deterministic protocol order.
   */
  async function* events(input, runOptions) {
    id ??= 'saved-thread';
    yield { type: 'thread.started', thread_id: id };
    if (input === '__wait') await untilAborted(runOptions.signal); // First event lets tests cancel without sleeps.
    if (input === '__stream-fail') {
      yield { type: 'turn.failed', error: { message: 'Fake turn failure' } };
      return; // Failed turns have no completion event.
    }
    if (input === '__stream-error') {
      yield { type: 'error', message: 'Fake stream error' };
      return; // Transport-independent SDK errors also terminate the turn.
    }
    if (input === '__stream-incomplete') return; // Simulate EOF without turn.completed.
    const turn = await run(input, runOptions);
    yield { type: 'item.completed', item: turn.items[0] };
    yield { type: 'turn.completed', usage };
  }

  return {
    /** Read the identity lazily assigned by the most recent turn. */
    get id() { return id; },
    run,
    /** Supply events without buffering so cancellation and progress use the real adapter. */
    async runStreamed(input, runOptions) { return { events: events(input, runOptions) }; },
  };
}

/**
 * Waits for the server's forwarded AbortSignal, rejecting even if already cancelled.
 * @param {AbortSignal} signal - Signal owned by one MCP request.
 * @returns {Promise<never>} Rejects on cancellation; allocates no timers or external resources.
 */
function untilAborted(signal) {
  return new Promise((_, reject) => {
    if (signal.aborted) { reject(new Error('Fake run cancelled')); return; } // Handle cancellation before attachment.
    signal.addEventListener('abort', () => reject(new Error('Fake run cancelled')), { once: true });
  });
}

// Use the real server and stdio implementation; replace only the billable SDK boundary.
await createServer(makeClient).connect(new StdioServerTransport());
