package com.example.platform.creative;

import com.example.platform.security.TimelineProjectAuthorizationService;
import com.example.platform.timeline.api.revision.TimelineRevisionQueries;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

/** A personal rejection is about this exact snapshot, never a moving ref or another author's branch. */
@Service
public class TimelineCandidateReview {
    public record TimelineSelection(String revision, String digest) {}
    private static final ProjectCreativeVersions.Family<TimelineSelection> REJECTED =
            new ProjectCreativeVersions.Family<>("TIMELINE_REJECTION", TimelineSelection.class);
    private final ProjectCreativeVersions assets;
    private final TimelineRevisionQueries revisions;
    private final TimelineProjectAuthorizationService access;

    public TimelineCandidateReview(ProjectCreativeVersions assets, TimelineRevisionQueries revisions,
                                   TimelineProjectAuthorizationService access) {
        this.assets = assets;
        this.revisions = revisions;
        this.access = access;
    }

    @Transactional
    public boolean reject(String t, String p, TimelineSelection selection) {
        var actor = access.requireWrite(t,p);
        var id = identity(t,p,actor.actorId(),selection);
        assets.lockCreativeCommand(id);
        if (assets.entries(t,p,REJECTED,id).isEmpty())
            assets.save(t,p,REJECTED,id,0,"Rejected timeline candidate",selection);
        return true;
    }

    @Transactional(readOnly=true)
    public boolean rejected(String t, String p, TimelineSelection selection) {
        var actor = access.requireRead(t,p);
        var id = identity(t,p,actor.actorId(),selection);
        return assets.entries(t,p,REJECTED,id).stream().anyMatch(row ->
                assets.read(t,p,REJECTED,row.pin()).equals(selection));
    }

    private UUID identity(String t, String p, String actor, TimelineSelection selection) {
        if (selection.revision() == null || selection.revision().isBlank() || selection.digest() == null)
            throw new IllegalArgumentException("Select a saved revision");
        revisions.findById(p,t,selection.revision()).filter(r -> selection.digest().equals(r.contentHash()))
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
        return UUID.nameUUIDFromBytes(ReviewedContent.fingerprint(
                List.of("rejection.v1", t,p,actor,selection)).getBytes(StandardCharsets.UTF_8));
    }
}
