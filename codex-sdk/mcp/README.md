# Codex CLI MCP

TypeScript stdio MCP server backed by the official `@openai/codex-sdk`.
Requires Node.js 22+ and a working Codex login (`codex login`) or an API key
provided to the SDK. The SDK launches Codex locally with the permissions of
its host. Connect this server only to trusted local clients.

Run the commands below from `server/`. For the Java reference client and the
overall layout, see the [repository guide](../README.md).

## Install and run

```sh
npm install
npm run check
npm start
```

MCP client configuration (replace the absolute path):

```json
{
  "mcpServers": {
    "codex-cli": {
      "command": "node",
      "args": ["/absolute/path/to/codex-cli-mcp/server/dist/index.js"]
    }
  }
}
```

## Tools

- `thread.start`: accepts optional `client` and `options`; returns `handle`
  and `threadId` (initially null). Does not run a prompt.
- `thread.resume`: requires a persisted `threadId`, accepts the same settings,
  and returns a fresh local handle. The SDK checks the saved session on run.
- `thread.run`: requires `handle` and nonempty `input`. Optional `stream`
  defaults to false. Optional `outputSchema` is a JSON Schema passed to Codex.

Use the returned handle for subsequent runs in this server process. The result
includes the persistent `threadId`, `finalResponse`, completed `items`, and
`usage`. With `outputSchema`, it also includes parsed JSON as `output`.
Save the persistent ID to resume after a server restart; local handles expire
on exit. One run at a time is permitted on each handle. Do not resume the same
persistent thread into multiple concurrently running handles.

Start arguments:

```json
{
  "options": {
    "workingDirectory": "/absolute/path/to/project",
    "skipGitRepoCheck": true,
    "sandboxMode": "read-only",
    "approvalPolicy": "never",
    "additionalDirectories": ["/absolute/path/to/shared"]
  },
  "client": {
    "env": { "PATH": "/usr/local/bin:/usr/bin:/bin" },
    "config": { "show_raw_agent_reasoning": false }
  }
}
```

`options` also supports `model` and `networkAccessEnabled`. `client` supports
`codexPathOverride`, `baseUrl`, `apiKey`, and raw TOML `configOverrides`. Omit `env` to inherit the server's
environment; an explicit `env` replaces it, so include needed variables such as
PATH, HOME, and authentication settings. The SDK may inject required variables.
Settings apply to that thread's SDK client and never change the server environment.
Secrets should normally be supplied through the server's launch environment.

## Streaming and structured output

Send this MCP `tools/call` request after creating a handle:

```json
{
  "jsonrpc": "2.0",
  "id": 2,
  "method": "tools/call",
  "params": {
    "name": "thread.run",
    "arguments": {
      "handle": "HANDLE_FROM_START",
      "input": "Summarize the project",
      "stream": true,
      "outputSchema": {
        "type": "object",
        "properties": { "summary": { "type": "string" } },
        "required": ["summary"],
        "additionalProperties": false
      }
    },
    "_meta": { "progressToken": "run-2" }
  }
}
```

Every SDK event becomes `notifications/progress` with the same token, an
increasing event count in `progress`, and the JSON event encoded in `message`.
No total is claimed. The request stays open until the final result is available;
streaming is asynchronous event delivery, not a detached background job.
Clients must listen for progress, parse `message`, and allow a suitable timeout
for long Codex turns. Omitting the token in streaming mode returns a tool error.
Set `stream: false` for a buffered result with the same output shape.

MCP cancellation is forwarded to the SDK's AbortSignal. CLI failures, failed
turns, invalid structured JSON, and unknown handles return `isError: true`.
A failed run releases its handle for another attempt. Progress ends with the
request. Errors may contain CLI diagnostics; treat the MCP channel as private.

## Development

`npm run build` compiles strict TypeScript. `npm test` uses in-memory MCP peers
and a fake SDK, without authentication, model spending, or filesystem changes
by Codex. `npm run dev` runs the source through tsx.

References: [Codex SDK](https://github.com/openai/codex/tree/main/sdk/typescript),
[MCP progress](https://modelcontextprotocol.io/specification/2025-06-18/basic/utilities/progress).
