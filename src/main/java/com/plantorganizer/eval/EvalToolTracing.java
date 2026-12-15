package com.plantorganizer.eval;

import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

import com.plantorganizer.agent.tools.ToolManager;

/**
 * In the evaluation profile, wraps every tool ToolManager holds in a
 * {@link TracingTool} once at start-up. Outside that profile this class does
 * not exist and the tools run undecorated.
 */
@Component
@Profile("eval")
public class EvalToolTracing {

    public EvalToolTracing(ToolManager toolManager, EvalTelemetry telemetry) {
        toolManager.decorateTools(tool -> new TracingTool(tool, telemetry));
    }
}
