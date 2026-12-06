package org.bsc.langgraph4j.second_brain;

import org.bsc.langgraph4j.GraphStateException;
import org.bsc.langgraph4j.StateGraph;
import org.bsc.langgraph4j.spring.ai.agentexecutor.AgentExecutorEx;
import org.bsc.langgraph4j.spring.ai.serializer.jackson.SpringAIJacksonStateSerializer;
import org.springaicommunity.agent.tools.FileSystemTools;
import org.springaicommunity.agent.tools.ShellTools;
import org.springaicommunity.agent.tools.SkillsTool;

public interface Agent {


    static StateGraph<AgentExecutorEx.State> agentOKFAuthoring() throws GraphStateException {
        final var stateSerializer = new SpringAIJacksonStateSerializer<>(AgentExecutorEx.State::new);

        return AgentExecutorEx.builder()
                .stateSerializer(stateSerializer)
                .chatModel( AIModel.OLLAMA.chatModel("qwen3.5") )
                .streaming(true)
                .tool( SkillsTool.builder()
                        .addSkillsDirectory(".agent/skills/okf-authoring")
                        .build())
                // Required for skills to load reference files
                .toolsFromObject(FileSystemTools.builder().build())
                // Required for skills to execute scripts
                .toolsFromObject(ShellTools.builder().build())
                .build();
    }
}
