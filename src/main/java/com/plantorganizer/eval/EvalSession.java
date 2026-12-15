package com.plantorganizer.eval;

import java.io.BufferedReader;
import java.io.FileDescriptor;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.stream.Collectors;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.Banner;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.WebApplicationType;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Profile;
import org.springframework.orm.jpa.EntityManagerHolder;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import com.plantorganizer.PlantOrganizerApplication;
import com.plantorganizer.agent.ChatAction;
import com.plantorganizer.agent.ChatAgent;
import com.plantorganizer.agent.ChatReply;
import com.plantorganizer.common.CurrentUser;
import com.plantorganizer.common.ExternalServiceException;
import com.plantorganizer.common.ForbiddenException;
import com.plantorganizer.common.InvalidInputException;
import com.plantorganizer.common.NotFoundException;
import com.plantorganizer.schedule.availability.ScheduleParseException;

import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.StatusCode;
import io.opentelemetry.context.Scope;
import jakarta.persistence.EntityManagerFactory;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * KUMA evaluation entry point (Stage 3), adapted from the course's
 * EvalMain.java: {@code java -jar plant-organizer.jar --eval-session}.
 *
 * KUMA's Python runner starts one JVM per Case and writes one JSON line per
 * input to stdin: {"id", "input", "otlp"}. For each line this class sends the
 * input to the same {@link ChatAgent} the GUI chat box uses, as the same user
 * (id 1, "Me"), and writes exactly one JSON line to stdout:
 * {"id": same id, "output": the agent's reply, "telemetry_export_ok": bool}.
 *
 * <ul>
 *   <li><b>One session per Case.</b> The Spring context, its in-memory
 *       database, the chat memory, the proposals waiting for a button
 *       (PendingChanges) and the undo history live for the whole JVM, so a
 *       follow-up input sees everything earlier inputs did. The next Case
 *       gets a new JVM and starts again from {@link EvalSeedData}.</li>
 *   <li><b>No web server.</b> The agent is an ordinary Spring bean; HTTP is only
 *       how the GUI reaches it. Here it is called directly, with no port.</li>
 *   <li><b>stdout is JSON only.</b> Before Spring starts, System.out is pointed
 *       at stderr, so the banner, logs and any stray print go to stderr.</li>
 *   <li><b>Buttons as text.</b> KUMA can only type, so a reply's buttons are
 *       listed at its end: [Buttons: "Yes, mark it watered" | "No, leave it"].
 *       Typing a button's label exactly (case, quotes and a final full stop
 *       don't matter) presses that button, as a click in the GUI would; only
 *       the latest reply's buttons can be pressed, and buttons that open an
 *       app page can't. Anything else, a bare "yes" included, is an ordinary
 *       chat message, so a change still happens only when its Yes button is
 *       pressed (Stage 3 decision D1, revised 2026-12-15).</li>
 *   <li><b>Errors.</b> The app's user-facing errors (unknown plant, service
 *       down, ...) become the reply text, as the GUI shows them. A malformed
 *       input line or an unexpected crash exits with code 1, as the course
 *       runner requires; EOF exits with 0.</li>
 * </ul>
 */
@Component
@Profile("eval")
public class EvalSession {

    public static final String FLAG = "--eval-session";

    private static final Logger log = LoggerFactory.getLogger(EvalSession.class);
    private static final String AGENT_NAME = "PlantOrganizer";

    private final ChatAgent chatAgent;
    private final EvalSeedData seedData;
    private final EvalTelemetry telemetry;
    private final JsonMapper jsonMapper;
    private final EntityManagerFactory entityManagerFactory;
    /** The buttons under the agent's latest reply: the ones a typed label can press. */
    private List<ChatAction> lastButtons = List.of();

    public EvalSession(ChatAgent chatAgent, EvalSeedData seedData, EvalTelemetry telemetry, JsonMapper jsonMapper,
                       EntityManagerFactory entityManagerFactory) {
        this.chatAgent = chatAgent;
        this.seedData = seedData;
        this.telemetry = telemetry;
        this.jsonMapper = jsonMapper;
        this.entityManagerFactory = entityManagerFactory;
    }

    /** Called by {@link PlantOrganizerApplication#main} when the JAR is started with {@link #FLAG}. */
    public static void launch() {
        PrintStream json = new PrintStream(new FileOutputStream(FileDescriptor.out), true, StandardCharsets.UTF_8);
        System.setOut(System.err);
        int exitCode;
        try {
            SpringApplication app = new SpringApplication(PlantOrganizerApplication.class);
            app.setAdditionalProfiles("eval");
            app.setWebApplicationType(WebApplicationType.NONE);
            app.setBannerMode(Banner.Mode.OFF);
            try (ConfigurableApplicationContext context = app.run()) {
                BufferedReader in = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8));
                exitCode = context.getBean(EvalSession.class).run(in, json);
            }
        } catch (Exception e) {
            System.err.println("Evaluation failed: " + e);
            e.printStackTrace(System.err);
            exitCode = 1;
        }
        System.exit(exitCode);
    }

    /** Answers every input line until EOF. Returns the exit code (0). Throws on a protocol or agent failure. */
    int run(BufferedReader in, PrintStream out) throws IOException {
        long userId = Long.parseLong(CurrentUser.DEFAULT_ID);
        seedData.seed(userId);
        log.info("Eval session ready for user {}", userId);
        String line;
        while ((line = in.readLine()) != null) {
            if (line.isBlank()) {
                continue;
            }
            JsonNode request = jsonMapper.readTree(line);
            JsonNode id = request.path("id");
            JsonNode input = request.path("input");
            if (!id.isString() || !input.isString()) {
                throw new IllegalArgumentException("Each input line needs a string \"id\" and a string \"input\"");
            }
            String output;
            boolean exported;
            try (EvalTrace trace = EvalTrace.open(request.get("otlp"))) {
                output = answer(userId, input.asString(), trace);
                exported = trace.delivered();
            }
            if (!exported) {
                log.warn("Trace export for input {} was not confirmed; returning the actual answer", id.asString());
            }
            ObjectNode response = jsonMapper.createObjectNode()
                    .put("id", id.asString())
                    .put("output", output)
                    .put("telemetry_export_ok", exported);
            out.println(jsonMapper.writeValueAsString(response));
            if (out.checkError()) {
                throw new IllegalStateException("The response pipe was closed");
            }
        }
        log.info("Input closed; ending the eval session");
        return 0;
    }

    /**
     * One input, inside an "invoke_agent" span that holds the final reply. The
     * Cohere and tool spans of this input become its children.
     */
    private String answer(long userId, String input, EvalTrace trace) {
        Span span = trace.tracer().spanBuilder("invoke_agent " + AGENT_NAME).startSpan();
        span.setAttribute("gen_ai.operation.name", "invoke_agent");
        telemetry.attach(trace.tracer());
        boolean boundHere = bindEntityManager();
        try (Scope ignored = span.makeCurrent()) {
            String text;
            try {
                Optional<ChatAction> button = pressed(input);
                lastButtons = List.of();
                ChatReply reply = button.isPresent() ? press(userId, button.get()) : chatAgent.chat(userId, input, null);
                lastButtons = reply.actions();
                log.info("Intent {}, tools {}", reply.intent(), reply.toolsUsed());
                text = render(reply);
            } catch (InvalidInputException | NotFoundException | ForbiddenException | ExternalServiceException
                     | ScheduleParseException e) {
                log.info("Answered with the error the GUI would show: {}", e.getMessage());
                text = e.getMessage();
            }
            span.setAttribute("gen_ai.output.messages", telemetry.messages("assistant", text));
            span.setStatus(StatusCode.OK);
            return text;
        } catch (RuntimeException e) {
            span.setStatus(StatusCode.ERROR, e.getClass().getSimpleName() + ": " + e.getMessage());
            throw e;
        } finally {
            span.end();
            telemetry.detach();
            if (boundHere) {
                unbindEntityManager();
            }
        }
    }

    /** The latest reply's button whose label the input is, if any. Buttons that open an app page don't count. */
    Optional<ChatAction> pressed(String input) {
        String typed = label(input);
        return lastButtons.stream()
                .filter(b -> !"OPEN".equals(b.type()))
                .filter(b -> label(b.label()).equals(typed))
                .findFirst();
    }

    /** Presses a button, as a click in the GUI chat box would: SEND sends its text, the others go to ChatAgent.act. */
    private ChatReply press(long userId, ChatAction button) {
        log.info("Typed button label: pressing \"{}\" ({})", button.label(), button.type());
        return "SEND".equals(button.type())
                ? chatAgent.chat(userId, String.valueOf(button.payload().get("text")), null)
                : chatAgent.act(userId, button.type(), button.payload());
    }

    /** A label as typed: case, surrounding quotes or brackets, extra spaces and a final full stop are ignored. */
    static String label(String text) {
        return text.trim()
                .replaceAll("^[\\s\"'\u201C\u2018\\[]+", "")
                .replaceAll("[\\s\"'\u201D\u2019.!\\]]+$", "")
                .replaceAll("\\s+", " ")
                .toLowerCase(Locale.ROOT);
    }

    /** The reply as the GUI shows it: text, then its buttons, which KUMA presses by typing a label. */
    static String render(ChatReply reply) {
        if (reply.actions().isEmpty()) {
            return reply.text();
        }
        return reply.text() + "\n\n[Buttons: " + reply.actions().stream()
                .map(a -> "\"" + a.label() + "\"").collect(Collectors.joining(" | ")) + "]";
    }

    /*
     * The GUI handles each chat message in one HTTP request, and Spring keeps
     * one database session open for that request ("open session in view"), so
     * the agent may read lazily loaded data. Without a web server nothing does
     * that, so each input gets the same treatment here: one session, opened
     * before the agent runs and closed after it answers.
     */
    private boolean bindEntityManager() {
        if (TransactionSynchronizationManager.hasResource(entityManagerFactory)) {
            return false;
        }
        TransactionSynchronizationManager.bindResource(entityManagerFactory,
                new EntityManagerHolder(entityManagerFactory.createEntityManager()));
        return true;
    }

    private void unbindEntityManager() {
        EntityManagerHolder holder = (EntityManagerHolder) TransactionSynchronizationManager
                .unbindResource(entityManagerFactory);
        holder.getEntityManager().close();
    }
}
