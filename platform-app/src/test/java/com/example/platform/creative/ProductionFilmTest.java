package com.example.platform.creative;

import com.example.platform.artifact.contract.CreativeAsset.Pin;
import com.example.platform.creative.ProductionOutputs.FilmOutput;
import com.example.platform.creative.ProductionOutputs.Intent;
import com.example.platform.creative.ProductionOutputs.OutputAction;
import com.example.platform.creative.ProductionOutputs.OutputRequest;
import com.example.platform.creative.ProductionOutputs.Slot;
import com.example.platform.creative.ProductionSets.ArticleSelection;
import com.example.platform.creative.ProductionSets.BriefSelection;
import com.example.platform.creative.ProductionSets.FilmChoice;
import com.example.platform.creative.ProductionSets.ProductionDraft;
import com.example.platform.security.TimelineProjectAuthorizationService;
import com.example.platform.shared.authorization.CanonicalActor;
import com.example.platform.timeline.api.revision.TimelineRevisionQueries;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.HttpStatus;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;
import org.springframework.web.server.ResponseStatusException;

import static com.example.platform.creative.ProductionOutputs.OutputAction.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class ProductionFilmTest {
    private final ProjectCreativeVersions versions = mock(ProjectCreativeVersions.class);
    private final TimelineProjectAuthorizationService access = mock(TimelineProjectAuthorizationService.class);
    private final ProductionFilm films = mock(ProductionFilm.class);
    private final Pin approval = new Pin(UUID.randomUUID(), 1, "a".repeat(64));
    private final CanonicalActor actor = mock(CanonicalActor.class);
    private ProductionOutputs outputs;
    private Intent saved;

    @BeforeEach
    void setup() {
        var manager = mock(PlatformTransactionManager.class);
        when(manager.getTransaction(any())).thenReturn(new SimpleTransactionStatus());
        var revisions = mock(TimelineRevisionQueries.class);
        var revision = mock(TimelineRevisionQueries.RevisionInfo.class);
        when(revision.contentHash()).thenReturn("content");
        when(revisions.findById("p", "t", "rev")).thenReturn(Optional.of(revision));
        when(actor.actorId()).thenReturn("creator");
        when(access.requireWrite("t", "p")).thenReturn(actor);
        var draft = new ProductionDraft("test", "approved", 6500,
                new BriefSelection(UUID.randomUUID(), 1, "b".repeat(64)),
                List.of(new ArticleSelection(UUID.randomUUID(), 1, "c".repeat(64))),
                List.of(), List.of(new FilmChoice("rev", "content")));
        when(versions.read("t", "p", ProductionSets.SETS, approval)).thenReturn(draft);
        var family = new ProjectCreativeVersions.Family<>("PRODUCTION_OUTPUT", Intent.class, true);
        var pin = new Pin(UUID.randomUUID(), 1, "d".repeat(64));
        when(versions.entries(eq("t"), eq("p"), eq(family), any())).thenAnswer(i ->
                saved == null ? List.of() : List.of(new ProjectCreativeVersions.Entry(pin, "output")));
        when(versions.read("t", "p", family, pin)).thenAnswer(i -> saved);
        when(versions.save(eq("t"), eq("p"), eq(family), any(), anyInt(), anyString(), any(Intent.class)))
                .thenAnswer(i -> { saved = i.getArgument(6); return pin; });
        when(films.submit(eq(actor), eq("rev"), eq(6500), anyString())).thenReturn("job", "retry");
        outputs = new ProductionOutputs(manager, versions, access, revisions, mock(IllustratedArticles.class), films);
    }

    private FilmOutput resolve(OutputAction action, String observed) {
        return (FilmOutput) outputs.resolve("t", "p", new OutputRequest(approval, Slot.MP4, action, observed));
    }

    @ParameterizedTest
    @ValueSource(strings = {"FAILED", "REJECTED", "CANCELLED"})
    void retryOnlyObservedFailure(String status) {
        when(films.job("t", "p", "job")).thenReturn(new ProductionFilm.Job("job", status));
        when(films.job("t", "p", "retry")).thenReturn(new ProductionFilm.Job("retry", "EXECUTING"));
        var first = resolve(PREPARE, "");
        var original = saved;
        assertThrows(ResponseStatusException.class, () -> resolve(RETRY, "stale"));
        assertSame(original, saved);
        var second = resolve(RETRY, first.operation());
        assertNotEquals(first.operation(), second.operation());
        assertNotEquals(original.reservation(), saved.reservation());
        assertEquals("retry", second.job());
        assertThrows(ResponseStatusException.class, () -> resolve(RETRY, second.operation()));
        assertThrows(ResponseStatusException.class, () -> resolve(RETRY, first.operation()));
        verify(films).submit(actor, "rev", 6500, "production-" + original.reservation());
        verify(films).submit(actor, "rev", 6500, "production-" + saved.reservation());
    }

    @ParameterizedTest
    @ValueSource(strings = {"job", "project", "revision", "status"})
    void rejectUnrelatedSelectionBeforeMeasurement(String mismatch) {
        when(films.job("t", "p", "job")).thenReturn(new ProductionFilm.Job("job", "COMPLETED"));
        when(films.createDelivery(eq("p"), eq("job"), anyString())).thenReturn(new ProductionFilm.Delivery(
                mismatch.equals("project") ? "other" : "p", mismatch.equals("job") ? "other" : "job",
                mismatch.equals("revision") ? "other" : "rev", mismatch.equals("status") ? "PENDING" : "READY",
                "artifact", "delivery"));
        var failure = assertThrows(ResponseStatusException.class, () -> resolve(PREPARE, ""));
        assertEquals(HttpStatus.CONFLICT, failure.getStatusCode());
        verify(films, never()).measure(any(), any(), any(), any());
    }

    @Test
    void revokeBeforeReturningMeasuredContent() {
        when(films.job("t", "p", "job")).thenReturn(new ProductionFilm.Job("job", "COMPLETED"));
        when(films.createDelivery(eq("p"), eq("job"), anyString())).thenReturn(
                new ProductionFilm.Delivery("p", "job", "rev", "READY", "artifact", "delivery"));
        when(films.measure("t", "p", "job", "artifact")).thenAnswer(i -> {
            when(access.requireWrite("t", "p")).thenThrow(new ResponseStatusException(HttpStatus.FORBIDDEN));
            return new ProductionFilm.Measurement(123, "e".repeat(64));
        });
        var error = assertThrows(ResponseStatusException.class, () -> resolve(PREPARE, ""));
        assertEquals(HttpStatus.FORBIDDEN, error.getStatusCode());
        verify(access, times(2)).requireWrite("t", "p");
    }
}
