# F003 - add java message representation of MCP JSON response

## Instructions

I want that you add a Java message representation (`record` class) of the MCP JSON response within the `java-client` project.

an example of json messages returned by MCP is in file `.agent/specs/messages.json`

You must use the Jackson library 3 features to map the JSON messages to the Java `record` class.

Evaluate if it is better to use `Mixin` approach or the more common direct mapping using annotations

refactor code in order to make `ProgressNotification.message` not a String but a `CodexEvent`