# F001 - Setup Instructions for Codex-CLI MCP

## Instructions
create a new typescript project to implement an MCP that allow to access to codex-cli through [codex-cli-sdk](https://github.com/openai/codex/tree/main/sdk/typescript)

I want that you enable `thread.run` command with support both of synchronous and asynchronous(streaming) execution. 
The asyncronous(streaming) implementation must relies on progress notification mcp feature.

I want that you enable also structured output support for the `thread.run` command.
I want that you enable command for start & resume thread. On thread start I want to be able to pass arguments for working directory control.
I want also Controlling the Codex CLI environment through the MCP, allowing to set environment variables and configuration options as needed.




