package dev.langchain4j.studio;

import dev.langchain4j.DotEnvConfig;
import dev.langchain4j.adaptiverag.AdaptiveRag;
import org.bsc.langgraph4j.CompileConfig;
import org.bsc.langgraph4j.GraphRepresentation;
import org.bsc.langgraph4j.StateGraph;
import org.bsc.langgraph4j.checkpoint.MemorySaver;
import org.bsc.langgraph4j.studio.LangGraphStudioServer;
import org.bsc.langgraph4j.studio.agui.AGUILangGraphStudioAgent;
import org.bsc.langgraph4j.studio.jetty.LangGraphStudioServer4Jetty;
import org.bsc.langgraph4j.studio.jetty.agui.AGUILangGraphStudioServer4Jetty;

import java.util.concurrent.CompletableFuture;

public class AdaptiveRAGStudioServer {


    private CompletableFuture<Void> startLegacy(StateGraph<AdaptiveRag.State> app) throws Exception {
        final var adaptiveRAG = LangGraphStudioServer.Instance.builder()
                .title("ADAPTIVE RAG EXECUTOR")
                .addInputStringArg("question")
                .graph(app)
                .compileConfig(CompileConfig.builder()
                        .checkpointSaver(new MemorySaver())
                        .build())
                .build();


        return LangGraphStudioServer4Jetty.builder()
                .port(8081)
                .instance( "adaptive_rag", adaptiveRAG )
                .cors("http://localhost:1234")
                .build()
                .start();


    }

    private CompletableFuture<Void> start(StateGraph<AdaptiveRag.State> app) throws Exception {
        final var agent = AGUILangGraphStudioAgent.builder()
                .id("adaptive_rag")
                .title("ADAPTIVE RAG EXECUTOR")
                .addInputStringArg("question")
                .stateGraph(app)
                .compileConfig(CompileConfig.builder()
                        .checkpointSaver(new MemorySaver())
                        .build())
                .build();

        return AGUILangGraphStudioServer4Jetty.builder()
                .port(8081)
                .agent(agent)
                .cors("http://localhost:1234")
                .build()
                .start();


    }

    public static void main(String[] args) throws Exception {

        DotEnvConfig.load();

        var tavilyApiKey = DotEnvConfig.valueOf("TAVILY_API_KEY")
                .orElseThrow( () -> new IllegalArgumentException("no TAVILY API KEY provided!"));

        var adaptiveRagTest = new AdaptiveRag( tavilyApiKey);

        var app = adaptiveRagTest.buildGraph();

        // [Serializing with Jackson (JSON) - getting "No serializer found"?](https://stackoverflow.com/a/8395924/521197)
        // ObjectMapper objectMapper = new ObjectMapper();
        // objectMapper.setVisibility(PropertyAccessor.FIELD, JsonAutoDetect.Visibility.ANY);

        System.out.println (
                app.getGraph(GraphRepresentation.Type.MERMAID, "ADAPTIVE RAG EXECUTOR", false)
                        .content()
        );

        final var studio = new AdaptiveRAGStudioServer();

        studio.start(app).join();

    }

}
