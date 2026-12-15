//REPOS mavenlocal,mavencentral
//DEPS org.bsc.langgraph4j:langgraph4j-bom:2.0-SNAPSHOT@pom
//DEPS org.bsc.langgraph4j:langgraph4j-javelit
//DEPS org.bsc.langgraph4j:2nd-brain-okf:1.0.0-SNAPSHOT
//DEPS tools.jackson.core:jackson-databind:3.1.8
//SOURCES org/bsc/langgraph4j/second_brain/AgentTest.java

import io.javelit.core.Jt;
import org.bsc.javelit.JtCacheValue;
import org.bsc.langgraph4j.CompileConfig;
import org.bsc.langgraph4j.GraphInput;
import org.bsc.langgraph4j.GraphStateException;
import org.bsc.langgraph4j.RunnableConfig;
import org.bsc.langgraph4j.checkpoint.BaseCheckpointSaver;
import org.bsc.langgraph4j.checkpoint.FileSystemSaver;
import org.bsc.langgraph4j.second_brain.Agent;
import org.bsc.langgraph4j.second_brain.AgentTest;
import org.bsc.langgraph4j.spring.ai.agentexecutor.AgentExecutorEx;
import org.springframework.ai.chat.messages.UserMessage;

import java.nio.file.Paths;
import java.util.Map;

public class JtSecondBrainApp {

    public static void main(String[] args) {

        var app = new JtSecondBrainApp();

        app.start();
    }

    final JtCacheValue<AgentTest> agent$ = new JtCacheValue<>("agent");

    void start() {
        // prepare a Javelit server

        var server = io.javelit.core.Server.builder(this::render, 8888).build();

        // start the server - this is non-blocking, user thread
        server.start();
    }

    void init() throws Exception {

        if( agent$.value().isEmpty()) {

            final var agentGraph = Agent.agentOKFAuthoring();

            agent$.setValue(new AgentTest(agentGraph));
        }
    }

    void render() throws Exception {

        init();

        Jt.title("LangGraph4J Second Brain").use();

        final var articleLink = Jt.textInput("articleLink")
                .value("https://docs.oracle.com/en/database/oracle/oracle-database/26/aintg/langgraph-oracledb-integration-guide/langgraph-java.htm")
                .use();

        if( articleLink!=null && !articleLink.isEmpty()) {
            final var knowledgeBundlePath = Paths.get(System.getProperty("user.home"), "knowledge-bundle-001");
            final var instructions = """
                        Add article from link "%s" to the knowledge bundle "%s"
                        
                        * the type is 'article' 
                        * add link as 'source' 
                        * use `agent-reviewer` to get article summary and at least 3 tags representing the content of the article  
                        """.formatted(articleLink, knowledgeBundlePath);
                    ;

            final var agent = agent$.value().get();

            final var runnableConfig = RunnableConfig.builder()
                    .threadId("agent-okf-001")
                    .build();

            final var input = GraphInput.args(Map.of(
                    "messages", UserMessage.builder()
                                        .text(instructions)
                                        .build()));

            final var result = agent.runAsync(input, runnableConfig).join();

            final var msg = result.<AgentExecutorEx.State>asState()
                    .lastMessage()
                    .orElse(null);

            Jt.markdown("**Agent Output:**\n" + msg).use();
        }
    }


}

