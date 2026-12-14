package org.bsc.langgraph4j.second_brain;

import org.bsc.langgraph4j.CompileConfig;
import org.bsc.langgraph4j.CompiledGraph;
import org.bsc.langgraph4j.agent.skill.SkillPath;
import org.bsc.langgraph4j.checkpoint.FileSystemSaver;
import org.bsc.langgraph4j.second_brain.tool.ArticleTool;
import org.bsc.langgraph4j.spring.ai.agent.SkilledReactSubAgent;
import org.bsc.langgraph4j.spring.ai.agentexecutor.AgentExecutorEx;
import org.bsc.langgraph4j.spring.ai.serializer.jackson.SpringAIJacksonStateSerializer;
import org.springaicommunity.agent.tools.FileSystemTools;
import org.springaicommunity.agent.tools.ShellTools;
import org.springaicommunity.agent.tools.SkillsTool;

import java.nio.file.Path;
import java.nio.file.Paths;

public interface Agent {


    static CompiledGraph<AgentExecutorEx.State> agentOKFAuthoring() throws Exception {

        final var stateSerializer = new SpringAIJacksonStateSerializer<>(AgentExecutorEx.State::new);

        final var saver = new FileSystemSaver(
                Paths.get("target", "checkpoint"),
                stateSerializer);

        final var compileConfig = CompileConfig.builder()
                .recursionLimit(100)
                .checkpointSaver(saver)
                .build();

        final var skilledReactSubAgent = SkilledReactSubAgent.builder()
                                            .stateSerializer( stateSerializer )
                                            .chatModel( AIModel.OLLAMA.chatModel("qwen3.5") )
                                            .toolsFromObject( new ArticleTool() )
                                            .build( SkillPath.of(Path.of(".agent/skills/article-reviewer" )), compileConfig);
        return AgentExecutorEx.builder()
                .stateSerializer( stateSerializer )
                .chatModel( AIModel.OLLAMA.chatModel("qwen3.5") )
                .streaming(true)
                .tool( SkillsTool.builder()
                        .addSkillsDirectory(".agent/skills/okf-authoring")
                        .build())
                .tool( skilledReactSubAgent )
                // Required for skills to load reference files
                .toolsFromObject(FileSystemTools.builder().build())
                // Required for skills to execute scripts
                .toolsFromObject(ShellTools.builder().build())
                .build()
                .compile( compileConfig );
    }
}
