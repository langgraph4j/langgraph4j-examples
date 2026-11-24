# F005 - Packaging JavaScript MCP to java client

## Instructions

I want that the JavaScript MCP must be packaged in the java client dist (i.e. JAR file) and the user can use the java client to install it like:  
`java -jar <java-client-name>.jar -install-codex-mcp`  

This means that the Java client should be able to include the JavaScript MCP as part of its distribution package and will be able to install in folder `<user dir>/.codex-mcp`

## Requirements

- The JavaScript MCP should be bundled in a way that it can be included in the Java client's JAR file.
-  The JavaScript MCP should be built in a way that include only necessary dependencies, avoiding the inclusion of the entire `node_modules` folder.
- The Java client must be able  to install (copy) the MCP distribution in  folder `<user dir>/.codex-mcp`and invoke the JavaScript MCP's functionalities according with installation information.
* Only installation will be required, no additional configuration should be required for the Java client to use the JavaScript MCP.


## Considerations

- Test the integration thoroughly to confirm that all functionality of the JavaScript MCP is accessible from the Java client.
- Consider using a build tool or script to automate the packaging process and manage dependencies effectively.
- Document the packaging and integration steps clearly for future maintenance and updates.  
- Document a getting started for java-client end user (getting started)


