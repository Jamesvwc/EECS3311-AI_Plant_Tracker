package com.plantorganizer.eval;

import java.time.Duration;
import java.util.Collection;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.TimeUnit;

import io.opentelemetry.api.trace.Tracer;
import io.opentelemetry.api.trace.TracerProvider;
import io.opentelemetry.exporter.otlp.http.trace.OtlpHttpSpanExporter;
import io.opentelemetry.sdk.common.CompletableResultCode;
import io.opentelemetry.sdk.trace.SdkTracerProvider;
import io.opentelemetry.sdk.trace.data.SpanData;
import io.opentelemetry.sdk.trace.export.SimpleSpanProcessor;
import io.opentelemetry.sdk.trace.export.SpanExporter;
import tools.jackson.databind.JsonNode;

/**
 * The trace exporter for ONE input of a KUMA Case (adapted from the course's
 * EvalTrace.java). KUMA's Python runner sends fresh OTLP settings (endpoint,
 * protocol, bearer token) with every input, so each input gets its own tracer
 * provider and exporter, which is closed after the reply.
 *
 * Without OTLP settings (for example when you pipe a JSON line into the JAR
 * by hand) tracing is disabled: spans are not recorded and the reply says
 * telemetry_export_ok=false.
 */
final class EvalTrace implements AutoCloseable {

    private static final String INSTRUMENTATION = "com.plantorganizer.eval";

    private final SdkTracerProvider provider;
    private final CheckedExporter exporter;

    private EvalTrace(SdkTracerProvider provider, CheckedExporter exporter) {
        this.provider = provider;
        this.exporter = exporter;
    }

    /** Opens the exporter described by the input's "otlp" object, or a disabled trace when it is missing. */
    static EvalTrace open(JsonNode settings) {
        if (settings == null || !settings.isObject() || !settings.has("OTEL_EXPORTER_OTLP_TRACES_ENDPOINT")) {
            return disabled();
        }
        String endpoint = settings.path("OTEL_EXPORTER_OTLP_TRACES_ENDPOINT").asString();
        String protocol = settings.path("OTEL_EXPORTER_OTLP_TRACES_PROTOCOL").asString();
        String headers = settings.path("OTEL_EXPORTER_OTLP_TRACES_HEADERS").asString();
        String prefix = "Authorization=";
        if (!protocol.equals("http/protobuf") || !headers.startsWith(prefix + "Bearer ")) {
            throw new IllegalStateException("Expected the OTLP settings sent by the course runner");
        }
        SpanExporter delegate = OtlpHttpSpanExporter.builder()
                .setEndpoint(endpoint)
                .addHeader("Authorization", headers.substring(prefix.length()))
                .setTimeout(Duration.ofSeconds(3))
                .build();
        CheckedExporter exporter = new CheckedExporter(delegate);
        SdkTracerProvider provider = SdkTracerProvider.builder()
                .addSpanProcessor(SimpleSpanProcessor.create(exporter))
                .build();
        return new EvalTrace(provider, exporter);
    }

    static EvalTrace disabled() {
        return new EvalTrace(null, null);
    }

    Tracer tracer() {
        return provider != null ? provider.get(INSTRUMENTATION) : TracerProvider.noop().get(INSTRUMENTATION);
    }

    /**
     * Waits (at most a few seconds) for every span of this input to reach
     * KUMA's receiver. True only when at least one export was sent and all of
     * them succeeded, so the runner is never told "exported" without proof.
     */
    boolean delivered() {
        if (provider == null) {
            return false;
        }
        boolean flushed = provider.forceFlush().join(4, TimeUnit.SECONDS).isSuccess();
        return flushed && !exporter.exports.isEmpty()
                && CompletableResultCode.ofAll(exporter.exports).join(4, TimeUnit.SECONDS).isSuccess();
    }

    @Override
    public void close() {
        if (provider != null) {
            provider.close();
        }
    }

    /** Remembers the result of every export so {@link #delivered()} can check them. */
    private static final class CheckedExporter implements SpanExporter {
        private final SpanExporter delegate;
        private final Collection<CompletableResultCode> exports = new ConcurrentLinkedQueue<>();

        CheckedExporter(SpanExporter delegate) {
            this.delegate = delegate;
        }

        @Override
        public CompletableResultCode export(Collection<SpanData> spans) {
            CompletableResultCode result = delegate.export(spans);
            exports.add(result);
            return result;
        }

        @Override
        public CompletableResultCode flush() {
            return delegate.flush();
        }

        @Override
        public CompletableResultCode shutdown() {
            return delegate.shutdown();
        }
    }
}
