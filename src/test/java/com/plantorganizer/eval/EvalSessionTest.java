package com.plantorganizer.eval;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import com.plantorganizer.agent.ChatAction;
import com.plantorganizer.agent.ChatReply;

/** Stage 3: how the KUMA bridge shows buttons and reads a typed button label. */
class EvalSessionTest {

    @Test
    void aTypedLabelMatchesItsButtonWhateverTheCaseQuotesOrFinalFullStop() {
        String button = EvalSession.label("Yes, mark it watered");
        assertThat(EvalSession.label("yes, mark it watered")).isEqualTo(button);
        assertThat(EvalSession.label("\"Yes, mark it watered\"")).isEqualTo(button);
        assertThat(EvalSession.label("  “Yes,  mark it watered.” ")).isEqualTo(button);
        assertThat(EvalSession.label("[Yes, mark it watered]")).isEqualTo(button);
        // anything else is an ordinary message, a bare "yes" included
        assertThat(EvalSession.label("yes")).isNotEqualTo(button);
        assertThat(EvalSession.label("Yes, mark it watered please")).isNotEqualTo(button);
    }

    @Test
    void repliesListTheirButtonsAtTheEnd() {
        ChatReply reply = new ChatReply("Mark **Golden pothos** as watered now?", List.of(
                new ChatAction("Yes, mark it watered", "APPROVE", Map.of("proposalId", "p1")),
                new ChatAction("No, leave it", "DECLINE", Map.of("proposalId", "p1"))), "MARK_WATERED", List.of());
        assertThat(EvalSession.render(reply)).isEqualTo("Mark **Golden pothos** as watered now?\n\n"
                + "[Buttons: \"Yes, mark it watered\" | \"No, leave it\"]");
        assertThat(EvalSession.render(ChatReply.of("Hello", "GENERAL"))).isEqualTo("Hello");
    }
}
