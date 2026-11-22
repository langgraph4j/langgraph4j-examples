package dev.langchain4j.adaptiverag;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.decision.request.DecisionRequest;
import dev.langchain4j.model.decision.request.YesNoQuestion;
import dev.langchain4j.model.input.Prompt;
import dev.langchain4j.model.input.structured.StructuredPrompt;
import dev.langchain4j.model.input.structured.StructuredPromptProcessor;
import dev.langchain4j.model.openai.OpenAiChatModel;
import dev.langchain4j.model.output.structured.Description;
import dev.langchain4j.service.AiServices;
import dev.langchain4j.service.SystemMessage;
import java.time.Duration;
import java.util.function.Function;

import static java.util.Objects.requireNonNull;

/**
 * Class to grade answers based on whether they address a given question.
 * Implements the Function interface to take in Arguments and output a Score.
 */
public record AnswerGrader(AdaptiveRag.Model model) implements Function<AnswerGrader.Arguments,AnswerGrader.Score> {

    public AnswerGrader {

        requireNonNull(model, "model must not be null");
    }
    /**
     * Binary score to assess answer addresses question.
     */
    public record Score(

        @Description("Answer addresses the question, 'yes' or 'no'")
        String binaryScore
    ) {};

    /**
     * Represents the arguments for a structured prompt, encapsulating both a user's question and an LLM-generated response.
     */
    @StructuredPrompt("""
    You are a grader assessing whether an answer addresses and/or resolves a question.
    User question:
    
    {{question}}
    
    LLM generation:
    
    {{generation}}
    """)
    public record Arguments(
        String question,
        String generation) {}

    /**
     * Applies the given arguments to generate a score using a language model.
     *
     * @param args The input arguments for the prompt.
     * @return The generated score based on the prompt and model configuration.
     */
    @Override
    public Score apply(Arguments args) {


        final var prompt = StructuredPromptProcessor.toPrompt(args);
        DecisionRequest request = DecisionRequest.builder()
                .input(prompt.text())
                .question("is_valid_answer", YesNoQuestion.from("""
                        Does the answer resolve the question?.
                        """))
                .build();

        return model.decisionModel().decideAsync(request)
                .thenApply( response -> new Score(
                        response.yesNo("is_valid_answer").isYes(.6) ? "yes" : "no" ))
                .join();
    }

}
