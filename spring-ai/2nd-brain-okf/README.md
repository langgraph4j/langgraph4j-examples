# 2nd Brain OKF

Maven module scaffold for a second brain example using Spring AI and LangGraph4j.
It includes Spring AI 2.1.0 OpenAI and Ollama model libraries, plus
`langgraph4j-springai-agentexecutor` and `langgraph4j-javelit` at `2.0-SNAPSHOT`.

Requires JDK 21 or newer and Maven. LangGraph4j snapshots resolve from the
Sonatype snapshots repository configured in the POM, or from locally installed
artifacts with those coordinates.

Build from the repository root:

```shell
mvn -pl spring-ai/2nd-brain-okf -am clean verify
```

Or build the module directly:

```shell
mvn -f spring-ai/2nd-brain-okf/pom.xml clean verify
```

The standard Maven directories are ready for implementation:

* `src/main/java`: application sources.
* `src/main/resources`: application resources.
* `src/test/java`: test sources.
* `src/test/resources`: test resources.

The scaffold has no application entry point and does not contact model services
during the build. OpenAI credentials or a running Ollama server are only needed
when application code invokes the corresponding model library.
