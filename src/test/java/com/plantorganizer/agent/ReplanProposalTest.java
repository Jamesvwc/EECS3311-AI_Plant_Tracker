package com.plantorganizer.agent;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDateTime;
import java.util.List;

import org.junit.jupiter.api.Test;

import com.plantorganizer.schedule.ReplanPreview;
import com.plantorganizer.schedule.ReplanPreview.PlantPlan;
import com.plantorganizer.schedule.availability.Availability;

/** The text of a re-plan proposal: it must say exactly what would change (KUMA Cases 01, 04 and 10). */
class ReplanProposalTest {

    private static final LocalDateTime AS_OF = LocalDateTime.of(2026, 12, 16, 10, 0); // a Wednesday
    private static final Availability FREE = new Availability(List.of(), List.of(), 0,
            "Free Tuesday and Saturday mornings.", "TEXT");

    private static LocalDateTime dec(int day, int hour) {
        return LocalDateTime.of(2026, 12, day, hour, 0);
    }

    @Test
    void theProposalListsEachPlantsWateringsBeforeAndAfter() {
        ReplanPreview preview = new ReplanPreview(1, FREE, AS_OF, List.of(1L, 2L, 3L, 4L, 5L), List.of(
                new PlantPlan(1, "Snake plant", 17, false, List.of(dec(17, 9)), List.of(dec(19, 9)), List.of(), null),
                new PlantPlan(2, "Monstera", 8, true, List.of(dec(17, 9), dec(25, 9)), List.of(dec(22, 9), dec(29, 9)),
                        List.of(dec(14, 5)), "Monstera needs water every 8 days, but your availability leaves gaps of up to 13 days."),
                new PlantPlan(3, "Cactus", 30, false, List.of(dec(18, 9)), List.of(LocalDateTime.of(2027, 1, 9, 9, 0)),
                        List.of(), null),
                new PlantPlan(4, "Fern", 7, false, List.of(dec(19, 9)), List.of(dec(19, 9)), List.of(), null)));

        String text = ChatAgent.describeReplan(preview, false);

        assertThat(text).startsWith("Here's how I'd re-plan your waterings to fit your availability. "
                        + "I understood: Free Tuesday and Saturday mornings.")
                .contains("**What would change in the next 14 days:**",
                        "- Snake plant: Thu Dec 17, 09:00 → Sat Dec 19, 09:00",
                        "- Monstera: Thu Dec 17, 09:00, Fri Dec 25, 09:00 → Tue Dec 22, 09:00, Tue Dec 29, 09:00",
                        "- Cactus: Fri Dec 18, 09:00 → nothing planned (next Sat Jan 9, 09:00)",
                        "- Fern: no change (Sat Dec 19, 09:00)",
                        "Not moved: these missed waterings stay as they are, so the plants still need water now: "
                                + "Monstera (Mon Dec 14, 05:00).",
                        "Heads up:\n- Monstera needs water every 8 days",
                        "In all, the 5 planned waterings over the next 8 weeks would be replaced by 5")
                .endsWith("Nothing has changed yet. Press \"Yes, update my schedule\" to make exactly this change "
                        + "(you can undo it afterwards), or \"No, leave it\" to keep your schedule as it is.");
    }

    @Test
    void withNoPlantsNothingWouldMove() {
        String text = ChatAgent.describeReplan(new ReplanPreview(1, FREE, AS_OF, List.of(), List.of()), true);
        assertThat(text).startsWith("Here's how I'd re-plan your waterings to fit the timetable in your photo.")
                .contains("You have no plants yet, so no waterings would move.")
                .doesNotContain("What would change", "Not moved", "Heads up")
                .contains("Nothing has changed yet.");
    }
}
