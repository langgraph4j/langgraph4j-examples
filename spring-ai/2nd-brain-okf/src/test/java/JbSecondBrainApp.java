//REPOS mavenlocal,mavencentral
//DEPS org.bsc.langgraph4j:langgraph4j-bom:2.0-SNAPSHOT@pom
//DEPS org.bsc.langgraph4j:2nd-brain-okf:1.0.0-SNAPSHOT
//DEPS tools.jackson.core:jackson-databind:3.1.8

//SOURCES org/bsc/langgraph4j/second_brain/AgentTest.java


import io.javelit.core.Jt;
import org.bsc.javelit.JtCacheValue;
import org.bsc.langgraph4j.GraphInput;
import org.bsc.langgraph4j.RunnableConfig;
import org.bsc.langgraph4j.second_brain.Agent;
import org.bsc.langgraph4j.second_brain.AgentTest;
import org.bsc.langgraph4j.spring.ai.agentexecutor.AgentExecutorEx;
import org.springframework.ai.chat.messages.UserMessage;

import java.util.Map;

public class JbSecondBrainApp {

    public static void main(String[] args) throws Exception{

        var app = new JbSecondBrainApp();

        app.start();
    }

    void start() throws Exception {

        final var agentGraph = Agent.agentOKFAuthoring();


        final var command = """
                Add article from link "https://docs.oracle.com/en/database/oracle/oracle-database/26/aintg/langgraph-oracledb-integration-guide/langgraph-java.html" to the knowledge  bundle "knowledge-bundle-001"
                
                * the type is 'article' 
                * add link as 'source' 
                * use `agent-reviewer` to get article summary and at least 3 labels representing the content of the article  
                
                """;


        final var agent = new AgentTest(agentGraph);

        final var runnableConfig = RunnableConfig.builder()
                .threadId("agent-okf-001")
                .build();

        final var input = GraphInput.args(Map.of(
                "messages", UserMessage.builder()
                        .text(command)
                        .build()));

        final var result = agent.runAsync(input, runnableConfig).join();

        final var msg = result.<AgentExecutorEx.State>asState()
                .lastMessage()
                .orElse(null);

        System.out.println(msg);
    }
}

