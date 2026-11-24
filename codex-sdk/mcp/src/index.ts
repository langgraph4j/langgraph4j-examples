#!/usr/bin/env node
/** @file Stdio entry point; protocol output owns stdout and diagnostics use stderr. */
import { StdioServerTransport } from '@modelcontextprotocol/sdk/server/stdio.js';
import { createServer } from './server.js';

// Connect once for the lifetime of this process; importing server.ts does not start I/O.
try {
  await createServer().connect(new StdioServerTransport());
} catch (error) {
  console.error('Unable to start Codex MCP server:', error);
  process.exitCode = 1; // Nonzero startup status for the parent MCP client.
}
