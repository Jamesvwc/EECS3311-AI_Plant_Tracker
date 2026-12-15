package com.plantorganizer.eval;

import java.time.Clock;
import java.time.LocalDateTime;
import java.util.List;

import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import com.plantorganizer.memory.AgentMemory;
import com.plantorganizer.memory.UserPreference;
import com.plantorganizer.plantinfo.PlantCareProfile;
import com.plantorganizer.plants.CareNotes;
import com.plantorganizer.plants.DesiredPlant;
import com.plantorganizer.plants.OwnedPlant;
import com.plantorganizer.plants.PlantRepository;
import com.plantorganizer.schedule.CalendarEntry.EntrySpec;
import com.plantorganizer.schedule.CalendarEvent;
import com.plantorganizer.schedule.ScheduleManager;
import com.plantorganizer.schedule.command.CommandHistory;
import com.plantorganizer.spaces.LightLevel;
import com.plantorganizer.spaces.SpaceManager;
import com.plantorganizer.spaces.SpaceView;

/**
 * The starting data of every KUMA Case (Stage 3 decision D2). Each Case runs
 * in a new JVM with a new in-memory database, so every Case starts from
 * exactly this state, which requirement.md describes to KUMA:
 * <ul>
 *   <li>rooms "Living room" (bright indirect light) with the spot "Window shelf",
 *       and "Bedroom" (low light);</li>
 *   <li>owned plants Monstera (in Living room), Golden pothos (in Bedroom) and
 *       Snake plant (not placed), each with a generated watering schedule;
 *       the Monstera has a missed watering and the pothos one due now;</li>
 *   <li>a wishlist Fiddle-leaf fig meant for the Living room;</li>
 *   <li>two things the agent remembers about the user, which steer its
 *       recommendations: they have a cat that chews on leaves, and they love
 *       trailing plants.</li>
 * </ul>
 * The care notes are written here by hand, not looked up, so that starting a
 * Case needs no network calls. A care question still runs the normal live
 * lookup. The undo history is cleared at the end, so "undo my last schedule
 * change" cannot undo the seeding.
 */
@Component
@Profile("eval")
public class EvalSeedData {

    private final SpaceManager spaceManager;
    private final PlantRepository plantRepository;
    private final ScheduleManager scheduleManager;
    private final CommandHistory commandHistory;
    private final AgentMemory memory;
    private final Clock clock;

    public EvalSeedData(SpaceManager spaceManager, PlantRepository plantRepository, ScheduleManager scheduleManager,
                        CommandHistory commandHistory, AgentMemory memory, Clock clock) {
        this.spaceManager = spaceManager;
        this.plantRepository = plantRepository;
        this.scheduleManager = scheduleManager;
        this.commandHistory = commandHistory;
        this.memory = memory;
        this.clock = clock;
    }

    @Transactional
    public void seed(long userId) {
        LocalDateTime now = LocalDateTime.now(clock);

        SpaceView livingRoom = spaceManager.createSpace(userId, "Living room", LightLevel.BRIGHT_INDIRECT, null, false);
        spaceManager.createSpace(userId, "Window shelf", null, livingRoom.id(), true);
        SpaceView bedroom = spaceManager.createSpace(userId, "Bedroom", LightLevel.LOW, null, false);

        OwnedPlant monstera = own(userId, "Monstera deliciosa", "Monstera", now.minusDays(30), new PlantCareProfile(
                "Monstera deliciosa", "Monstera", "Araceae",
                "Tropical climbing plant with large split leaves. Water when the top few centimetres of soil are dry.",
                "Average", "every 7-10 days", List.of("bright indirect light", "part shade"), "Medium", "High",
                true, true, true, "10-12", null, null, null));
        OwnedPlant pothos = own(userId, "Epipremnum aureum", "Golden pothos", now.minusDays(20), new PlantCareProfile(
                "Epipremnum aureum", "Golden pothos", "Araceae",
                "Trailing vine that tolerates low light. Let the top half of the soil dry out between waterings.",
                "Average", "every 7-10 days", List.of("part shade", "low light"), "Easy", "High",
                true, true, true, "10-12", null, null, null));
        OwnedPlant snakePlant = own(userId, "Dracaena trifasciata", "Snake plant", now.minusDays(10),
                new PlantCareProfile("Dracaena trifasciata", "Snake plant", "Asparagaceae",
                        "Upright succulent leaves; very drought tolerant. Overwatering causes root rot.",
                        "Minimum", "every 14-21 days", List.of("low light", "bright indirect light"), "Easy", "Low",
                        true, true, true, "9-11", null, null, null));

        spaceManager.assignPlant(userId, monstera.getId(), livingRoom.id());
        spaceManager.assignPlant(userId, pothos.getId(), bedroom.id());

        plantRepository.saveDesired(new DesiredPlant(userId, "Ficus lyrata", "Fiddle-leaf fig", livingRoom.id(),
                null, null, now.minusDays(5)));

        for (OwnedPlant plant : List.of(monstera, pothos, snakePlant)) {
            scheduleManager.generate(userId, plant.getId());
        }
        // One missed watering (past the 24-hour overdue threshold) and one due right now.
        scheduleManager.replaceEntries(userId, List.of(), List.of(
                new EntrySpec(userId, monstera.getId(), now.minusDays(2), false),
                new EntrySpec(userId, pothos.getId(), now.minusHours(1), false)), CalendarEvent.Type.ENTRIES_ADDED);

        memory.savePreference(userId, UserPreference.Kind.NOTE, "has a cat that chews on leaves");
        memory.savePreference(userId, UserPreference.Kind.NOTE, "loves trailing plants");

        commandHistory.clear(userId);
    }

    private OwnedPlant own(long userId, String scientificName, String commonName, LocalDateTime addedAt,
                           PlantCareProfile care) {
        return plantRepository.save(new OwnedPlant(userId, scientificName, commonName, null, CareNotes.from(care),
                addedAt));
    }
}
