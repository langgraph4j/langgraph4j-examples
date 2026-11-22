package dev.langchain4j.adaptiverag;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.model.openai.OpenAiChatModel;
import dev.langchain4j.service.AiServices;
import dev.langchain4j.service.TokenStream;
import dev.langchain4j.service.UserMessage;
import dev.langchain4j.service.V;
import org.bsc.langgraph4j.LG4JLoggable;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.function.BiFunction;

import static java.util.Objects.requireNonNull;

/**
 * This class provides a service for generating answers to questions using natural language processing.
 * It implements the {@link BiFunction} interface to process question and context inputs and produce an answer.
 */
public record Generation(AdaptiveRag.Model model)  implements BiFunction<String, List<String>, CompletableFuture<String>>, LG4JLoggable {

    public Generation {
        requireNonNull(model, "model must not be null");
    }
    /**
     * Interface for service implementation that provides capabilities to answer questions based on given context.
     */
    public interface Service {

        /**
         * Retrieves and answers a question based on the provided context.
         * <p>
         * The method accepts a question and a list of context strings. It processes these inputs 
         * to formulate an answer. If the answer cannot be determined with certainty, the response 
         * will state that an answer is not known. The provided answer is kept concise and limited 
         * to three sentences.
         *
         * @param question The user's question for which an answer is required.
         * @param context A list of string values representing contextual information useful in answering the question.
         * @return A string containing the answer to the question based on the available context.
         */
        @UserMessage("You are an assistant for question-answering tasks. Use the following pieces of retrieved context to answer the question. If you don't know the answer, just say that you don't know. Use three sentences maximum and keep the answer concise." +
                "Question: {{question}} \n" +
                "Context: {{context}} \n" +
                "Answer:")
        TokenStream invoke(@V("question") String question, @V("context") List<String> context );
    }

    /**
     * Apply a text-based query to an AI model and retrieve the model's response.
     *
     * @param question The text query to be processed by the AI model.
     * @param context A list of strings providing additional context to the query.
     * @return The response from the AI model as a string.
     */
    public CompletableFuture<String> apply( String question, List<String> context) {

        final var service = AiServices.create(Service.class, model.streamingChatModel());
        final var tokenStream = service.invoke( question, context );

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