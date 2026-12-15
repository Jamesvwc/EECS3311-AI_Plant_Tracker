package com.plantorganizer.eval;

import java.util.Map;

import com.plantorganizer.agent.tools.Tool;
import com.plantorganizer.agent.tools.ToolType;

/**
 * Decorator (Decorator pattern) around one of the agent's tools, used only in
 * the evaluation profile. Each call becomes an "execute_tool" span with the
 * tool's name, the arguments it actually received and the result it actually
 * returned: the evidence KUMA's Judge uses to check what the agent did, not
 * just what it said. {@link EvalToolTracing} installs it on every tool.
 */
final class TracingTool implements Tool {

    private final Tool delegate;
    private final EvalTelemetry telemetry;

    TracingTool(Tool delegate, EvalTelemetry telemetry) {
        this.delegate = delegate;
        this.telemetry = telemetry;
    }

    @Override
    public ToolType type() {
        return delegate.type();
    }

    @Override
    public Object execute(Map<String, Object> args) {
        String name = delegate.type().name();
        return telemetry.inSpan("execute_tool " + name,
                span -> {
                    span.setAttribute("gen_ai.operation.name", "execute_tool");
                    span.setAttribute("gen_ai.tool.name", name);
                    span.setAttribute("gen_ai.tool.call.arguments", telemetry.json(args));
                },
                () -> delegate.execute(args),
                (span, result) -> span.setAttribute("gen_ai.tool.call.result", telemetry.json(result)));
    }
}
