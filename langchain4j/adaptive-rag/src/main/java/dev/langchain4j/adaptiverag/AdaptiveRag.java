package dev.langchain4j.adaptiverag;

import dev.langchain4j.data.segment.TextSegment;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.StreamingChatModel;
import dev.langchain4j.model.decision.DecisionModel;
import dev.langchain4j.model.ollama.OllamaDecisionModel;
import dev.langchain4j.model.openai.OpenAiChatModel;
import dev.langchain4j.model.openai.OpenAiStreamingChatModel;
import dev.langchain4j.store.embedding.EmbeddingSearchResult;
import org.bsc.langgraph4j.*;
import org.bsc.langgraph4j.action.Command;
import org.bsc.langgraph4j.agui.sdk.AGUIHook;
import org.bsc.langgraph4j.annotation.ActionCatalog;
import org.bsc.langgraph4j.annotation.ActionCatalogRepository;
import org.bsc.langgraph4j.annotation.EdgeCondition;
import org.bsc.langgraph4j.annotation.NodeAction;
import org.bsc.langgraph4j.state.AgentState;
import org.bsc.langgraph4j.utils.EdgeMappings;

import java.io.FileInputStream;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.logging.LogManager;
import java.util.stream.Collectors;

import static java.util.Collections.emptyList;
import static org.bsc.langgraph4j.StateGraph.START;
import static org.bsc.langgraph4j.action.AsyncCommandAction.command_async;

/**
 * AdaptiveRag
 */
public class AdaptiveRag implements LG4JLoggable{

    /**
     * Represents the state of our graph.
     *     Attributes:
     *         question: question
     *         generation: LLM generation
     *         documents: list of documents
     */
    public static class State extends AgentState {

        public State(Map<String, Object> initData) {
            super(initData);
        }

        public String question() {
            Optional<String> result = value("question");
            return result.orElseThrow( () -> new IllegalStateException( "question is not set!" ) );
        }
        public Optional<String> generation() {
            return value("generation");

        }
        public List<String> documents() {
            return this.<List<String>>value("documents").orElse(emptyList());
        }

    }

    public record Model(
            ChatModel chatModel,
            StreamingChatModel streamingChatModel,
            DecisionModel decisionModel) {};


    class Actions implements  ActionCatalog {

        /**
         * Node: Retrieve documents
         * @param state The current graph state
         * @return New key added to state, documents, that contains retrieved documents
         */
        @EdgeCondition
        public Command retrieve( State state ) {
            log.info("---RETRIEVE---");

            final var question = state.question();

            EmbeddingSearchResult<TextSegment> relevant = getChroma().search( question );

            List<String> documents = relevant.matches().stream()
                    .map( m -> m.embedded().text() )
                    .toList();
            final var target = state.documents().isEmpty() ? "web_search" : "grade_documents";
            return new Command( target, Map.of( "documents", documents , "question", question ) );
        }

        /**
         * Node: Generate answer
         *
         * @param state The current graph state
         * @return New key added to state, generation, that contains LLM generation
         */
        @NodeAction
        public CompletableFuture<Map<String,Object>> generate( State state ) {
            log.info("---GENERATE---");

            final var question = state.question();
            final var documents = state.documents();

            final var generationService = new Generation(model);
            return generationService.apply(question, documents)
                    .thenApply( generation -> Map.of("generation", generation) ); // service
        }

        /**
         * Node: Determines whether the retrieved documents are relevant to the question.
         * @param state  The current graph state
         * @return Updates documents key with only filtered relevant documents
         */
        @NodeAction
        public Map<String,Object> gradeDocuments( State state ) {
            log.info("---CHECK DOCUMENT RELEVANCE TO QUESTION---");

            final var question = state.question();

            final var documents = state.documents();

            final var grader = new RetrievalGrader(model);

            final var filteredDocs =  documents.stream()
                    .filter( d -> {
                        final var score = grader.apply( new RetrievalGrader.Arguments(question, d ));
                        final var relevant = score.binaryScore.equals("yes");
                        if( relevant ) {
                            log.info("---GRADE: DOCUMENT RELEVANT---");
                        }
                        else {
                            log.info("---GRADE: DOCUMENT NOT RELEVANT---");
                        }
                        return relevant;
                    })
                    .toList();

            return Map.of( "documents", filteredDocs);
        }

        /**
         * Node: Transform the query to produce a better question.
         * @param state  The current graph state
         * @return Updates question key with a re-phrased question
         */
        @NodeAction
        public CompletableFuture<Map<String,Object>> rewriteQuestion(State state ) {
            log.info("---TRANSFORM QUERY---");

            String question = state.question();

            final var questionRewriter = new QuestionRewriter(model);
            return questionRewriter.apply( question )
                    .thenApply( betterQuestion -> Map.of( "question", betterQuestion ) );
        }

        /**
         * Node: Web search based on the re-phrased question.
         * @param state  The current graph state
         * @return Updates documents key with appended web results
         */
        @NodeAction
        public Map<String,Object> webSearch( State state ) {
            log.info("---WEB SEARCH---");

            final var question = state.question();

            final var tool = new WebSearchTool(tavilyApiKey);
            final var result = tool.apply(question);

            final var webResult = result.stream()
                    .map( content -> content.textSegment().text() )
                    .collect(Collectors.joining("\n"));

            return Map.of( "documents", List.of( webResult ) );
        }

        /**
         * Edge: Route question to web search or RAG.
         * @param state The current graph state
         * @return Next node to call
         */
        @EdgeCondition
        public CompletableFuture<String> routeQuestion( State state  ) {
            log.info("---ROUTE QUESTION---");

            final var questionRouter = new QuestionRouter(model);

            return questionRouter.apply( state.question() )
                    .thenApply( source -> {
                        if( source == QuestionRouter.Type.web_search ) {
                            log.info("---ROUTE QUESTION TO WEB SEARCH---");
                        }
                        else {
                            log.info("---ROUTE QUESTION TO RAG---");
                        }
                        return source.name();
                    });
        }

        /**
         * Edge: Determines whether to generate an answer, or re-generate a question.
         * @param state The current graph state
         * @return Binary decision for next node to call
         */
        @EdgeCondition
        public String decideToGenerate( State state  ) {
            log.info("---ASSESS GRADED DOCUMENTS---");
            List<String> documents = state.documents();

            if(documents.isEmpty()) {
                log.info("---DECISION: ALL DOCUMENTS ARE NOT RELEVANT TO QUESTION, TRANSFORM QUERY---");
                return "transform_query";
            }
            log.info( "---DECISION: GENERATE---" );
            return "generate";
        }

        /**
         * Edge: Determines whether the generation is grounded in the document and answers question.
         * @param state The current graph state
         * @return Decision for next node to call
         */
        @EdgeCondition( name="gradeGeneration_v_documentsAndQuestion" )
        public String gradeGenerationDocumentsAndQuestion( State state ) {
            log.info("---CHECK HALLUCINATIONS---");

            String question = state.question();
            List<String> documents = state.documents();
            String generation = state.generation()
                    .orElseThrow( () -> new IllegalStateException( "generation is not set!" ) );

            final var hallucinationGrader = new HallucinationGrader(model);
            HallucinationGrader.Score score = hallucinationGrader
                    .apply( new HallucinationGrader.Arguments(documents, generation));

            if(Objects.equals(score.binaryScore(), "yes")) {
                log.info( """
                ---DECISION: GENERATION IS GROUNDED IN DOCUMENTS---
                ---GRADE GENERATION vs QUESTION---
                """);

                final var answerGrader = new AnswerGrader(model);
                AnswerGrader.Score score2 = answerGrader
                        .apply( new AnswerGrader.Arguments(question, generation) );
                if( Objects.equals( score2.binaryScore(), "yes") ) {
                    log.info( "---DECISION: GENERATION ADDRESSES QUESTION---" );
                    return "useful";
                }

                log.info( "---DECISION: GENERATION DOES NOT ADDRESS QUESTION---" );
                return "not useful";
            }

            log.info( "---DECISION: GENERATION IS NOT GROUNDED IN DOCUMENTS, RE-TRY---" );
            return "not supported";
        }


    };

    private final Model model;
    private final String tavilyApiKey;
    private ChromaStore chroma;

    public ChromaStore getChroma() {
        if( chroma == null ) {
            chroma = openChroma();
        }
        return chroma;
    }

    public AdaptiveRag( String tavilyApiKey) {
        this.tavilyApiKey   = Objects.requireNonNull(tavilyApiKey, "no TAVILY APIKEY provided!");
        this.model = new Model(

                //OllamaChatModel.builder()
                //.baseUrl("http://localhost:11434")
                //.modelName( "gpt-oss:20b" )
                //.temperature(0.0)
                OpenAiChatModel.builder()
                    .apiKey(System.getenv("OPENAI_API_KEY"))
                    .modelName("gpt-6.1-sol")
                    .timeout(Duration.ofMinutes(2))
                    .logRequests(true)
                    .logResponses(true)
                    .maxRetries(2)
                    .build(),
                //OllamaStreamingChatModel.builder()
                //.baseUrl("http://localhost:11434")
                //.modelName( "gpt-oss:20b" )
                //.temperature(0.0)
                OpenAiStreamingChatModel.builder()
                    .apiKey(System.getenv("OPENAI_API_KEY"))
                    .modelName("gpt-6.1-sol")
                    .timeout(Duration.ofMinutes(2))
                    .logRequests(true)
                    .logResponses(true)
                    .build(),
                OllamaDecisionModel.builder()
                        .baseUrl("http://localhost:11434")
                        .modelName("nimble")
                        .maxRetries(2)
                        .timeout(Duration.ofMinutes(2))
                    .build()
    );
        // The ChromaStore instance is lazily initialized when accessed via the getChroma() method.
    }


    private ChromaStore openChroma() {
        return new ChromaStore();
    }


    public StateGraph<State> buildGraph() throws Exception {

        final var repo = ActionCatalogRepository.of(new Actions());

        return new StateGraph<>(State::new)
            .addWrapCallNodeHook(AGUIHook.stepEvents())
            // Define the nodes
            .add( repo.node("web_search", "webSearch") )  // web search
            .add( repo.node("grade_documents",  "gradeDocuments") )  // grade documents
            .add( repo.node("generate", "generate") )  // generatae
            .add( repo.node("transform_query", "rewriteQuestion") )  // transform_query
            // Build graph
            .add( repo.edge(START,
                    "routeQuestion",
                    EdgeMappings.builder()
                    .to("web_search")
                    .to("retrieve", "vectorstore")
                    .build()))
            .addEdge("web_search", "generate")
            .addNode("retrieve",
                    repo.edgeAction("retrieve"), // add a node that behaves like a conditional edge.
                    EdgeMappings.builder()
                    .to("web_search" )
                    .to("grade_documents" )
                    .build())
            .add( repo.edge(
                    "grade_documents",
                    "decideToGenerate",
                    EdgeMappings.builder()
                        .to("transform_query")
                        .to("generate")
                        .build()
                    ))
            .addEdge("transform_query", "retrieve")
            .add( repo.edge(
                    "generate",
                    "gradeGeneration_v_documentsAndQuestion",
                    EdgeMappings.builder()
                            .to("generate", "not supported")
                            .toEND("useful")
                            .to("transform_query", "not useful" )
                            .build()
                    ))
             ;
    }

    public static void main( String[] args ) throws Exception {
        try(FileInputStream configFile = new FileInputStream("logging.properties")) {
            LogManager.getLogManager().readConfiguration(configFile);
        };

        AdaptiveRag adaptiveRagTest = new AdaptiveRag( System.getenv("TAVILY_API_KEY"));

        CompiledGraph<State> graph = adaptiveRagTest.buildGraph().compile();

       graph.stream(
                GraphInput.args(Map.of( "question", "What player at the Bears expected to draft first in the 2024 NFL draft?" ) ),
                RunnableConfig.empty())
                .forEachAsync( r -> {
                    System.out.printf( "Node: '%s':\n", r.node() );
                })
                .thenApply( GraphResult::from )
                .thenAccept( result -> {
                    System.out.println( result.<State>asState().generation().orElse("no generation") );
                });




        // generate plantuml script
        // var plantUml = graph.getGraph( GraphRepresentation.Type.PLANTUML );
        // System.out.println( plantUml );

    }

}

