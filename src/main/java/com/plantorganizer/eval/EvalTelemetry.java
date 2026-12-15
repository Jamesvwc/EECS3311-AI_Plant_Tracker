package com.plantorganizer.eval;

import java.util.function.Consumer;
import java.util.function.Supplier;

import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.StatusCode;
import io.opentelemetry.api.trace.Tracer;
import io.opentelemetry.context.Scope;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;

/**
 * Shared by the tracing decorators: which tracer the input being answered
 * right now uses, and how a span is opened, filled and closed.
 *
 * Span attributes follow the OpenTelemetry GenAI conventions that KUMA's
 * trace receiver reads (kuma/evidence/trace_*.py in kuma-defuzex 0.3.10):
 * <ul>
 *   <li>model call: gen_ai.operation.name = "chat", gen_ai.input.messages,
 *       gen_ai.output.messages, gen_ai.provider.name, gen_ai.request.model;</li>
 *   <li>tool call: gen_ai.operation.name = "execute_tool", gen_ai.tool.name,
 *       gen_ai.tool.call.arguments, gen_ai.tool.call.result;</li>
 *   <li>whole answer: gen_ai.operation.name = "invoke_agent", gen_ai.output.messages.</li>
 * </ul>
 * Other attribute names are dropped by the receiver ("not allowlisted"), so
 * none are added.
 */
@Component
@Profile("eval")
public class EvalTelemetry {

    /** Bodies larger than this are replaced by a note instead of being cut into misleading fragments. */
    static final int MAX_BODY_CHARS = 200_000;

    private final JsonMapper jsonMapper;
    private volatile Tracer tracer;

    public EvalTelemetry(JsonMapper jsonMapper) {
        this.jsonMapper = jsonMapper;
    }

    void attach(Tracer tracer) {
        this.tracer = tracer;
    }

    void detach() {
        this.tracer = null;
    }

    /**
     * Runs {@code work} inside a span named {@code name}. {@code before} sets
     * the attributes known up front; {@code after} records the result. When
     * no input is being traced the work simply runs.
     */
    <T> T inSpan(String name, Consumer<Span> before, Supplier<T> work, ResultRecorder<T> after) {
        Tracer current = tracer;
        if (current == null) {
            return work.get();
        }
        Span span = current.spanBuilder(name).startSpan();
        try (Scope ignored = span.makeCurrent()) {
            before.accept(span);
            T result = work.get();
            after.record(span, result);
            span.setStatus(StatusCode.OK);
            return result;
        } catch (RuntimeException e) {
            span.setStatus(StatusCode.ERROR, e.getClass().getSimpleName() + ": " + e.getMessage());
            throw e;
        } finally {
            span.end();
        }
    }

    @FunctionalInterface
    interface ResultRecorder<T> {
        void record(Span span, T result);
    }

    /** A gen_ai message list: [{"role": role, "content": content}, ...] given as role/content pairs. */
    String messages(String... roleContentPairs) {
        ArrayNode list = jsonMapper.createArrayNode();
        for (int i = 0; i + 1 < roleContentPairs.length; i += 2) {
            list.addObject().put("role", roleContentPairs[i]).put("content", bounded(roleContentPairs[i + 1]));
        }
        return list.toString();
    }

    /**
     * Any tool argument or result as JSON. Objects Jackson cannot write (for
     * example database entities with lazy relations) are described by their
     * type instead, so recording evidence never breaks the agent's answer.
     */
    String json(Object value) {
        String text;
        try {
            text = jsonMapper.writeValueAsString(value);
        } catch (RuntimeException e) {
            text = jsonMapper.createObjectNode()
                    .put("unserializable", value == null ? "null" : value.getClass().getSimpleName())
                    .toString();
        }
        if (text.length() > MAX_BODY_CHARS) {
            return jsonMapper.createObjectNode()
                    .put("omitted", "too large to record (" + text.length() + " characters)").toString();
        }
        return text;
    }

    private static String bounded(String content) {
        if (content == null) {
            return "";
        }
        return content.length() > MAX_BODY_CHARS
                ? "[omitted: too large to record (" + content.length() + " characters)]" : content;
    }
}
