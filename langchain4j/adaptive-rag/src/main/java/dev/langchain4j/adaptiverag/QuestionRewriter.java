package dev.langchain4j.adaptiverag;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.model.input.Prompt;
import dev.langchain4j.model.input.PromptTemplate;
import dev.langchain4j.service.AiServices;
import dev.langchain4j.service.SystemMessage;
import dev.langchain4j.service.TokenStream;
import org.bsc.langgraph4j.LG4JLoggable;

import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.function.Function;

import static java.util.Objects.requireNonNull;

/**
 * This class implements a {@link Function} to rewrite questions for better vectorstore retrieval.
 * It uses an AI language model to rephrase input questions based on semantic intent and meaning.
 *
 */
public record QuestionRewriter(AdaptiveRag.Model model) implements Function<String, CompletableFuture<String>>, LG4JLoggable {

    public QuestionRewriter {
        requireNonNull(model, "model must not be null");
    }

    /**
     * Interface representing a service for interfacing with a Language Model.
     * <p>This interface provides a method to invoke the language model with a given question,
     * aiming to rephrase it into an optimized format for vector store retrieval.</p>
     */
    interface Service {

        /**
         * Converts an input question to a better version optimized for vector store retrieval.
         * 
         * @param question The input question to be rewritten.
         * @return A rewritten version of the question that is more suitable for vector store retrieval.
         */
        @SystemMessage(
                "You a question re-writer that converts an input question to a better version that is optimized \n" +
                "for vectorstore retrieval. Look at the input and try to reason about the underlying semantic intent / meaning.")
        TokenStream invoke(String question);
    }

    /**
    * Applies a natural language processing pipeline to improve a given question.
    * This method uses a ChatModel with specified configuration and an LLMService to generate and invoke a new, improved question based on the provided input.
    *
    * @param question The original question to be improved.
    * @return A string representing the improved question.
    */
    @Override
    public CompletableFuture<String> apply(String question) {

        final var template = PromptTemplate.from("""
        Here is the initial question:
        
        {{question}}
        
        Formulate an improved question.
        """);

        final var prompt = template.apply( Map.of( "question", question ) );

        final var service = AiServices.create(Service.class, model.streamingChatModel());
        final var tokenStream = service.invoke( prompt.text() );

        CompletableFuture<ChatResponse> futureResponse = new CompletableFuture<>();
        tokenStream
                .onPartialResponse( r -> log.info("Partial response: {}", r) )
                .onError(futureResponse::completeExceptionally)
                .onCompleteResponse(futureResponse::complete)
                .start();

        return futureResponse
                .thenApply( r -> r.aiMessage().text() );

    }


}