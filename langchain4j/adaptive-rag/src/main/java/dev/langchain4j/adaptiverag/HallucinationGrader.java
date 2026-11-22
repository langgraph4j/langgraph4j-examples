package dev.langchain4j.adaptiverag;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.model.decision.request.ChoiceQuestion;
import dev.langchain4j.model.decision.request.DecisionRequest;
import dev.langchain4j.model.decision.request.YesNoQuestion;
import dev.langchain4j.model.decision.response.DecisionResponse;
import dev.langchain4j.model.input.Prompt;
import dev.langchain4j.model.input.structured.StructuredPrompt;
import dev.langchain4j.model.input.structured.StructuredPromptProcessor;
import dev.langchain4j.model.openai.OpenAiChatModel;
import dev.langchain4j.model.output.structured.Description;
import dev.langchain4j.service.AiServices;
import dev.langchain4j.service.SystemMessage;
import dev.langchain4j.service.TokenStream;
import dev.langchain4j.service.UserMessage;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.function.Function;

import static java.util.Objects.requireNonNull;

/**
 * Provides functionality to grade the groundedness of an LLM generation with respect to a set of facts. 
 * The class implements the {@link Function} interface, which accepts parameters of type {@link Arguments}
 * and returns a score indicating whether the generation is grounded or not.
 */
public record HallucinationGrader(AdaptiveRag.Model model) implements Function<HallucinationGrader.Arguments,HallucinationGrader.Score> {

    public HallucinationGrader {
        requireNonNull(model, "model must not be null");
    }
    /**
     * Binary score for hallucination present in generation answer.
     */
    public record Score(
        @Description("Answer is grounded in the facts, 'yes' or 'no'")
        String binaryScore) {};


    /**
     * Represents a set of facts and an associated LLM generation.
     * 
     * <p>
     * This class is intended to encapsulate the necessary parameters for processing structured prompts,
     * including a list of documents and a generated language model response (LLM).
     * </p>
     */
    @StructuredPrompt("""
    You are a grader assessing whether an LLM generation is grounded in / supported by a set of retrieved facts. 
    Set of facts:
    
    {{documents}}
    
    LLM generation: 
    
    {{generation}}
    
    """)
    public record Arguments(
        List<String> documents,
        String generation ) {}


    /** Applies the provided arguments to a chat language model and returns the score. Uses OpenAI's GPT-3.5-Turbo model with specified settings. Logs requests and responses, retries twice, and has a max token limit of 2000. 
     * @param args The arguments to be applied.
     * @return A Score object from the AI grader's invocation. */
    @Override
    public Score apply(Arguments args) {

        final var prompt = StructuredPromptProcessor.toPrompt(args);
        DecisionRequest request = DecisionRequest.builder()
                .input(prompt.text())
                .question("is_valid_answer", YesNoQuestion.from("""
                        Is the answer is grounded in / supported by the set of facts.
                        """))
                .build();

        return model.decisionModel().decideAsync(request)
                .thenApply( response -> new Score(
                        response.yesNo("is_valid_answer").isYes(.6) ? "yes" : "no" ))
                        .join();
    }

}