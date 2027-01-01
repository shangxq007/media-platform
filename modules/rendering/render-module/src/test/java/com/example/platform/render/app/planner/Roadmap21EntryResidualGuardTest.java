package com.example.platform.render.app.planner;

import static com.example.platform.render.app.planner.PlanningSources.*;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * R21E C-01 — task handler single authority guard.
 *
 * ONE_TASK_CAPABILITY_ONE_HANDLER_AUTHORITY_V1:
 * - no production Mock ASR/PROBE handler definitions (mock execution is
 *   log-only and must never become semantic execution authority)
 * - no silent duplicate overwrite in TaskHandlerRegistry (put → must be
 *   putIfAbsent with fail-closed duplicate rejection)
 * - no order-based authority (no @Order on TaskHandler beans, no sorting)
 * - one speech port implementation, explicit unavailability when unbound, and no
 *   independent legacy ASR or probe authority in the task handler registry.
 */
class Roadmap21EntryResidualGuardTest {

    @Test
    void noProductionMockAsrOrProbeHandlerDefinitions() throws IOException {
        List<String> violations = new ArrayList<>();
        for (Path f : productionJavaFiles()) {
            String name = f.getFileName().toString();
            if (name.equals("MockAsrTaskHandler.java") || name.equals("MockProbeTaskHandler.java")) {
                violations.add(f.toString());
            }
        }
        assertEquals(List.of(), violations,
                "PRODUCTION_MOCK_ASR_HANDLER_DEFINITION_COUNT=0 and "
                        + "PRODUCTION_MOCK_PROBE_HANDLER_DEFINITION_COUNT=0 required");
    }

    @Test
    void oneSpeechPortAndNoCompetingRenderOwnedHandlers() throws IOException {
        List<Path> speech = new ArrayList<>();
        int asr = 0;
        int probe = 0;
        for (Path f : productionJavaFiles()) {
            String c = Files.readString(f);
            if (c.contains("implements SpeechToTextPort")) speech.add(f);
            if (c.contains("implements TaskHandler")) {
                if (c.contains("return TaskCapability.ASR;") || c.contains("return TaskCapability.ASR")) {
                    asr++;
                }
                if (c.contains("return TaskCapability.PROBE;") || c.contains("return TaskCapability.PROBE")) {
                    probe++;
                }
            }
        }
        assertEquals(1, speech.size(), "one authoritative SpeechToTextPort binding");
        String provider = Files.readString(speech.getFirst());
        assertTrue(provider.contains("@Component"));
        assertTrue(provider.contains("throw new AiCapabilityUnavailable("));
        String captions = Files.readString(repoRoot().resolve(
                "modules/rendering/render-module/src/main/java/com/example/platform/render/app/autocaptions/AutoCaptionsService.java"));
        assertTrue(captions.contains("speechToText.transcribe("));
        assertEquals(0, asr, "the retired fabricated ASR handler must not reappear");
        assertEquals(0, probe,
                "PROBE_ACTIVE_HANDLER_COUNT must be 0 after render-owned media probe authority removal");
    }

    @Test
    void registryIsFailClosedNoSilentOverwrite() throws IOException {
        Path registry = repoRoot().resolve(
                "modules/delivery/outbox-event-module/src/main/java/com/example/platform/outbox/coordination/TaskHandlerRegistry.java");
        assertTrue(Files.exists(registry), "TaskHandlerRegistry must exist");
        String c = Files.readString(registry);
        assertTrue(c.contains("putIfAbsent"), "registry must use putIfAbsent (TASK_HANDLER_SILENT_DUPLICATE_OVERWRITE_COUNT=0)");
        assertFalse(c.contains("handlers.put(handler.capability(), handler)"),
                "silent last-write-wins overwrite forbidden");
        assertTrue(c.contains("IllegalStateException"),
                "duplicate capability registration must fail closed");
    }

    @Test
    void noOrderBasedTaskHandlerAuthority() throws IOException {
        List<String> violations = new ArrayList<>();
        for (Path f : productionJavaFiles()) {
            String c = Files.readString(f);
            if (c.contains("implements TaskHandler")
                    && (c.contains("@Order") || c.contains("Comparator.comparing"))) {
                violations.add(f.toString());
            }
        }
        assertEquals(List.of(), violations,
                "TASK_HANDLER_ORDER_BASED_AUTHORITY_COUNT=0 required");
    }
}
