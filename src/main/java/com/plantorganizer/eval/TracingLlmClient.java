package com.plantorganizer.eval;

import java.util.List;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Primary;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

import com.plantorganizer.identification.PlantImage;
import com.plantorganizer.llm.CohereAdapter;
import com.plantorganizer.llm.LLMClient;

import io.opentelemetry.api.trace.Span;
import tools.jackson.databind.JsonNode;

/**
 * Decorator (Decorator pattern) around {@link CohereAdapter}, active only in
 * the evaluation profile. Every Cohere call becomes a "chat" span holding the
 * exact system prompt, user prompt and reply, so KUMA's Judge can see what
 * the model was asked and what it answered.
 *
 * Why this is needed: the course template records model calls automatically
 * with the OpenAI Java SDK's instrumentation. PlantOrganizer calls Cohere's
 * HTTP API through Spring's RestClient, which that instrumentation cannot
 * see. Because it is {@code @Primary}, every class that depends on
 * {@link LLMClient} gets this decorator in eval mode without being changed.
 */
@Component
@Primary
@Profile("eval")
public class TracingLlmClient implements LLMClient {

    private static final String PROVIDER = "cohere";

    private final CohereAdapter delegate;
    private final EvalTelemetry telemetry;
    private final String model;
    private final String visionModel;

    public TracingLlmClient(CohereAdapter delegate, EvalTelemetry telemetry,
                            @Value("${plantorganizer.cohere.model:command-a-03-2025}") String model,
                            @Value("${plantorganizer.cohere.vision-model:command-a-vision-07-2025}") String visionModel) {
        this.delegate = delegate;
        this.telemetry = telemetry;
        this.model = model;
        this.visionModel = visionModel;
    }

    @Override
    public boolean isConfigured() {
        return delegate.isConfigured();
    }

    @Override
    public boolean supportsVision() {
        return delegate.supportsVision();
    }

    @Override
    public String generate(String instructions, String prompt) {
        return telemetry.inSpan("chat " + model,
                span -> start(span, model, instructions, prompt),
                () -> delegate.generate(instructions, prompt),
                (span, reply) -> span.setAttribute("gen_ai.output.messages",
                        telemetry.messages("assistant", reply)));
    }

    @Override
    public JsonNode generateStructured(String instructions, String prompt, JsonNode jsonSchema) {
        return telemetry.inSpan("chat " + model,
                span -> start(span, model, instructions, prompt),
                () -> delegate.generateStructured(instructions, prompt, jsonSchema),
                (span, reply) -> span.setAttribute("gen_ai.output.messages",
                        telemetry.messages("assistant", String.valueOf(reply))));
    }

    @Override
    public JsonNode generateStructuredWithImages(String instructions, String prompt, List<PlantImage> images,
                                                 JsonNode jsonSchema) {
        // Photos are not sent in KUMA Cases (text only); the image bytes are never recorded.
        String described = prompt + "\n\n[" + images.size() + " photo(s) attached, not recorded]";
        return telemetry.inSpan("chat " + visionModel,
                span -> start(span, visionModel, instructions, described),
                () -> delegate.generateStructuredWithImages(instructions, prompt, images, jsonSchema),
                (span, reply) -> span.setAttribute("gen_ai.output.messages",
                        telemetry.messages("assistant", String.valueOf(reply))));
    }

    private void start(Span span, String modelName, String instructions, String prompt) {
        span.setAttribute("gen_ai.operation.name", "chat");
        span.setAttribute("gen_ai.provider.name", PROVIDER);
        span.setAttribute("gen_ai.request.model", modelName);
        span.setAttribute("gen_ai.input.messages", telemetry.messages("system", instructions, "user", prompt));
    }
}
