package org.bsc.langgraph4j.second_brain;

import org.bsc.langgraph4j.*;
import org.bsc.langgraph4j.checkpoint.BaseCheckpointSaver;
import org.bsc.langgraph4j.checkpoint.FileSystemSaver;
import org.bsc.langgraph4j.spring.ai.agentexecutor.AgentExecutorEx;
import org.bsc.langgraph4j.streaming.StreamingOutput;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.UserMessage;

import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Map;
import java.util.concurrent.CompletableFuture;

public class AgentTest {


    final CompiledGraph<AgentExecutorEx.State> agent;

    public AgentTest( StateGraph<AgentExecutorEx.State> agentGraph, CompileConfig compileConfig ) throws GraphStateException {
        this.agent = agentGraph.compile(compileConfig);
    }

    public CompletableFuture<GraphResult> async( GraphInput input,RunnableConfig runnableConfig ) {
        return agent.stream(
                        input,
                        runnableConfig)
                .forEachAsync(output -> {
                    if (output instanceof StreamingOutput<AgentExecutorEx.State> streamingOutput) {
                        if (!streamingOutput.chunk().isBlank())
                            System.out.println(streamingOutput.chunk());
                    } else {
                        System.out.println(output.node());
                        output.state().lastMessage()
                                .ifPresent(System.out::println);
                    }
                })
                .thenApply(GraphResult::from);
    }

    public static void main( String[] args ) throws Exception {

        final var agentGraph = Agent.agentOKFAuthoring();

        final var saver = new FileSystemSaver(
                Paths.get("target", "checkpoint"),
                agentGraph.stateSerializer());

        final var compileConfig = CompileConfig.builder()
                .recursionLimit(100)
                .checkpointSaver(saver)
                .build();


        final var agent = new AgentTest(agentGraph, compileConfig);

        final var runnableConfig = RunnableConfig.builder()
                .threadId("agent-alm-001")
                .build();

        final var input = UserMessage.builder()
                .text("""
                        init knowledge bundle with name "knowledge-bundle-001" in folder `target`
                        """)
                .build();


        agent.async(GraphInput.args(Map.of("messages", input)), runnableConfig)
                .thenCompose( r -> {
                    final var input2 = UserMessage.builder()
                            .text("""
                                    add knowledge to bundle "knowledge-bundle-001" with content "This is a test knowledge content"
                                    """)
                            .build();

                    final AgentExecutorEx.State state = r.asState();

                    final var messages = new ArrayList<Message>();

                    state.lastMessage().ifPresent(messages::add);

                    messages.add(input2);

                    return agent.async(GraphInput.args(Map.of("messages", messages)), runnableConfig);
                }).join();

    }
}
