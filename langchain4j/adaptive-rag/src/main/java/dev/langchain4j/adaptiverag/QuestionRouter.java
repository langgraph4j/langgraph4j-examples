package dev.langchain4j.adaptiverag;
import dev.langchain4j.model.decision.request.ChoiceQuestion;
import dev.langchain4j.model.decision.request.DecisionRequest;
import dev.langchain4j.model.input.structured.StructuredPrompt;
import dev.langchain4j.model.input.structured.StructuredPromptProcessor;

import java.util.concurrent.CompletableFuture;
import java.util.function.Function;

import static java.util.Objects.requireNonNull;

/**
 * Router for user queries to the most relevant datasource.
 */
public record QuestionRouter(AdaptiveRag.Model model) implements Function<String, CompletableFuture<QuestionRouter.Type>> {

    public QuestionRouter {
        requireNonNull(model, "model must not be null");
    }

    public enum Type {
        vectorstore,
        web_search
    }


    @StructuredPrompt("""
    You are an expert at routing a user question to a the right datasource.
    
    <question>
    {{question}}
    </question>
    
    """)
    public record Arguments(String question) {}
    /**
     * Applies a given question to an AI model and extracts the data source from the response.
     * @param question The question to be applied to the AI model.
     * @return The extracted data source from the model's response.
     */
    @Override
    public CompletableFuture<Type> apply(String question) {

        final var prompt = StructuredPromptProcessor.toPrompt(new Arguments(question));

        DecisionRequest request = DecisionRequest.builder()
                .input(prompt.text())
                .question("datasource", ChoiceQuestion.builder()
                        .text("which datasource is most relevant to the user question?")
                        .option("vectorstore","""
                                      When question concerns:
                                      * agent memory
                                      * prompt engineering
                                      * adversarial attacks
                                      """)
                        .option("web_search","""
                                When question doesn't concern:
                                * agent memory
                                * prompt engineering
                                * adversarial attacks
                                """)
                        .build())
                .build();

        return model.decisionModel().decideAsync(request)
                .thenApply( response -> response.choice("datasource").value() )
                .thenApply( Type::valueOf );


    }

}