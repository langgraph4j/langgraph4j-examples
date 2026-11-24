/** @file In-memory protocol integration tests; no CLI, credentials, or model calls are used. */
import assert from 'node:assert/strict';
import test from 'node:test';
import { Client } from '@modelcontextprotocol/sdk/client/index.js';
import { InMemoryTransport } from '@modelcontextprotocol/sdk/inMemory.js';
import { ProgressNotificationSchema } from '@modelcontextprotocol/sdk/types.js';
import type { CodexOptions, Thread } from '@openai/codex-sdk';
import { createServer } from '../src/server.js';

/**
 * Verify lifecycle, option forwarding, both execution modes and protocol error paths.
 * @returns Resolves after all assertions and both protocol peers are closed; failures reject.
 */
test('thread tools execute through MCP with structured output and ordered progress', async () => {
  /** Client options captured by the fake SDK factory for isolation assertions. */
  const clients: CodexOptions[] = [];
  /** Persistent thread identity is lazy, matching the SDK lifecycle. */
  let id: string | null = null;
  /** SDK options captured at the subprocess boundary. */
  let lastOptions: unknown;
  /** Minimal SDK double; unsupported SDK internals are never used by the adapter. */
  const thread = {
    /** Read the lazy persistent thread ID. */
    get id() { return id; },
    /** Complete a buffered turn while recording schema and cancellation forwarding. */
    async run(_input: string, options: unknown) {
      lastOptions = options;
      id = 'persistent-id';
      return { items: [], finalResponse: '{"ok":true}', usage: null };
    },
    /** Supply the same completed turn as an event stream. */
    async runStreamed(_input: string, options: unknown) {
      lastOptions = options;
      return { events: events() };
    },
  } as unknown as Thread;
  /** Yield SDK lifecycle events in wire order, including a final agent message. */
  async function* events() {
    yield { type: 'thread.started', thread_id: 'persistent-id' };
    yield { type: 'item.completed', item: { id: 'item', type: 'agent_message', text: '{"ok":true}' } };
    yield { type: 'turn.completed', usage: { input_tokens: 1, cached_input_tokens: 0, output_tokens: 1 } };
  }
  /** Thread controls recorded independently of client-wide environment options. */
  let threadOptions: unknown;
  const server = createServer(/** Capture each thread's independently constructed client. */ (options) => {
    clients.push(options);
    return {
      /** Record working directory controls for a new thread. */
      startThread(options) { threadOptions = options; return thread; },
      /** Reuse the SDK double when resuming a persistent identity. */
      resumeThread(threadId, options) { id = threadId; threadOptions = options; return thread; },
    };
  });
  const client = new Client({ name: 'test', version: '1.0.0' });
  const [clientTransport, serverTransport] = InMemoryTransport.createLinkedPair();
  /** Observed progress counters prove ordered notification delivery. */
  const progress: number[] = [];
  client.setNotificationHandler(ProgressNotificationSchema, /** Record only validated MCP progress notifications. */ (notification) => {
    progress.push(notification.params.progress);
    assert.equal(notification.params.progressToken, 0);
    assert.equal(typeof JSON.parse(notification.params.message!).type, 'string');
  });

  // Connect real MCP peers to exercise schema validation and result serialization.
  await server.connect(serverTransport);
  await client.connect(clientTransport);
  try {
    const started = await client.callTool({ name: 'thread.start', arguments: {
      client: { env: { PATH: '/bin' }, config: { model: 'example' } },
      options: { workingDirectory: '/tmp', skipGitRepoCheck: true },
    } });
    const handle = (started.structuredContent as { handle: string }).handle;
    assert.deepEqual(clients[0]?.env, { PATH: '/bin' });
    assert.deepEqual(threadOptions, { workingDirectory: '/tmp', skipGitRepoCheck: true });
    const schema = { type: 'object', properties: { ok: { type: 'boolean' } } };
    const buffered = await client.callTool({ name: 'thread.run', arguments: { handle, input: 'hello', outputSchema: schema } });
    assert.deepEqual((buffered.structuredContent as { output: unknown }).output, { ok: true });
    assert.deepEqual((lastOptions as { outputSchema: unknown }).outputSchema, schema);

    // A numeric zero token is valid and must survive the entire progress path.
    const streamed = await client.callTool({ name: 'thread.run', arguments: { handle, input: 'hello', stream: true, outputSchema: schema }, _meta: { progressToken: 0 } });
    assert.deepEqual(progress, [1, 2, 3]);
    assert.deepEqual((streamed.structuredContent as { output: unknown }).output, { ok: true });
    assert.equal((await client.callTool({ name: 'thread.run', arguments: { handle, input: 'hello', stream: true } })).isError, true);
    assert.equal((await client.callTool({ name: 'thread.run', arguments: { handle: 'missing', input: 'hello' } })).isError, true);
    assert.equal((await client.callTool({ name: 'thread.resume', arguments: {} })).isError, true);
    const resumed = await client.callTool({ name: 'thread.resume', arguments: { threadId: 'saved-id' } });
    assert.equal((resumed.structuredContent as { threadId: string }).threadId, 'saved-id');
  } finally {
    // Close both peers even if an assertion fails to avoid leaked transports.
    await client.close();
    await server.close();
  }
});
