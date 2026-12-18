package com.plantorganizer.schedule;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Objects;

import com.plantorganizer.schedule.availability.Availability;

/**
 * F03: how re-planning every plant's waterings around an availability would
 * change the calendar, worked out without saving anything. The chat agent
 * shows it in its proposal, and approving the proposal applies exactly these
 * waterings ({@link ScheduleManager#applyPreview}).
 *
 * @param asOf             when it was worked out: planned waterings after this time are replaced
 * @param replacedEntryIds the planned waterings it replaces. If they are not the same when it is
 *                         approved (a plant was watered, added or removed, or the schedule changed
 *                         another way), the preview is out of date and nothing is applied.
 * @param plants           one plan per owned plant, shortest watering interval first
 */
public record ReplanPreview(long userId, Availability availability, LocalDateTime asOf, List<Long> replacedEntryIds,
                            List<PlantPlan> plants) {

    /**
     * @param before  its planned waterings after {@code asOf}: these are replaced
     * @param after   the waterings that replace them
     * @param missed  planned waterings at or before {@code asOf} that were not done: re-planning
     *                leaves them alone, so the plant still needs water now
     * @param warning set when the availability leaves the plant without water for too long
     */
    public record PlantPlan(long plantId, String plantName, int intervalDays, boolean grouped,
                            List<LocalDateTime> before, List<LocalDateTime> after, List<LocalDateTime> missed,
                            String warning) {

        public PlantPlan {
            before = List.copyOf(before);
            after = List.copyOf(after);
            missed = List.copyOf(missed);
        }
    }

    public ReplanPreview {
        replacedEntryIds = List.copyOf(replacedEntryIds);
        plants = List.copyOf(plants);
    }

    /** One line per plant the availability can't fully look after. */
    public List<String> warnings() {
        return plants.stream().map(PlantPlan::warning).filter(Objects::nonNull).toList();
    }

    public int entriesBefore() {
        return replacedEntryIds.size();
    }

    public int entriesAfter() {
        return plants.stream().mapToInt(p -> p.after().size()).sum();
    }
}
