package com.example.platform.web.render;

import com.example.platform.artifact.app.ArtifactProjectAuthorizationPort;
import com.example.platform.artifact.app.ArtifactSourceFactsQuery;
import com.example.platform.artifact.contract.CameraMotion;
import com.example.platform.shared.digest.ContentDigest;
import com.example.platform.shared.identity.ArtifactId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import static com.example.platform.web.render.ProjectCreativeVersions.Kind.SOURCE_MARK;

@Service
@Transactional
public class SourceInterest {
    public enum Decision { INTEREST, EXCLUDE }
    @io.swagger.v3.oas.annotations.media.Schema(name="SourceInterestSource", requiredProperties={"artifactId","contentDigest","streamId"})
    public record Source(String artifactId, String contentDigest, String streamId) {
        public Source {
            if (artifactId == null || artifactId.isBlank() || artifactId.length() > 160 ||
                    contentDigest == null || !contentDigest.matches("[0-9a-f]{64}") ||
                    streamId == null || streamId.isBlank() || streamId.length() > 240)
                throw new IllegalArgumentException("Pin a project source, digest and video stream");
        }
    }
    @io.swagger.v3.oas.annotations.media.Schema(name="SourceInterestMark", requiredProperties={"source","start","end","decision","label","notes"})
    public record Mark(Source source, String start, String end, Decision decision, String label, String notes) {
        public Mark {
            if (source == null || decision == null || label == null || label.isBlank() || label.length() > 120 ||
                    notes == null || notes.length() > 2000)
                throw new IllegalArgumentException("A source, decision and bounded description are required");
            var from = CameraMotion.clock(start,"start");
            var until = CameraMotion.clock(end,"end");
            if (!from.isLessThan(until)) throw new IllegalArgumentException("Select a nonempty half-open interval");
            start = from.toString();
            end = until.toString();
        }
    }
    @io.swagger.v3.oas.annotations.media.Schema(name="SourceInterestMatch", requiredProperties={"pin","mark","mechanism","matchedTerms"})
    public record Match(ProjectCreativeVersions.Pin pin, Mark mark, String mechanism, List<String> matchedTerms) {}
    private final ProjectCreativeVersions versions;
    private final ArtifactProjectAuthorizationPort assets;
    private final ArtifactSourceFactsQuery facts;
    private final TimelineProjectAuthorizationService access;
    public SourceInterest(ProjectCreativeVersions versions, ArtifactProjectAuthorizationPort assets,
                          ArtifactSourceFactsQuery facts, TimelineProjectAuthorizationService access) {
        this.versions = versions;
        this.assets = assets;
        this.facts = facts;
        this.access = access;
    }

    public ProjectCreativeVersions.Pin save(String tenant, String project, UUID id, ProjectCreativeVersions.Pin prior, Mark mark) {
        access.requireWrite(tenant, project);
        assets.requireRead(tenant, project);
        if (prior != null && (!prior.assetId().equals(id) || !read(tenant,project,prior).source().equals(mark.source())))
            throw new ResponseStatusException(HttpStatus.CONFLICT,"A revised mark must keep the same source version and stream");
        if (!covered(tenant,project,mark))
            throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY,"Original picture coverage unavailable for this interval");
        return versions.save(tenant,project,SOURCE_MARK,id,prior == null ? 0 : prior.version(),mark.label(),mark);
    }

    private boolean covered(String tenant, String project, Mark mark) {
        var source = mark.source();
        var factsForPin = facts.findForVideoPlayback(tenant, project, new ArtifactId(source.artifactId()),
                ContentDigest.sha256(source.contentDigest()));
        return factsForPin.isPresent() && factsForPin.get().videoIssue(source.streamId(),
                CameraMotion.clock(mark.start(),"start"),CameraMotion.clock(mark.end(),"end"),false).isEmpty();
    }

    public Mark read(String tenant, String project, ProjectCreativeVersions.Pin pin) {
        assets.requireRead(tenant,project);
        var mark = versions.read(tenant,project,SOURCE_MARK,pin,Mark.class);
        if (!covered(tenant,project,mark)) throw new ResponseStatusException(HttpStatus.NOT_FOUND,"Source interval unavailable");
        return mark;
    }

    public List<Match> search(String tenant,String project,String query) {
        access.requireRead(tenant,project);
        assets.requireRead(tenant,project);
        if (query == null || query.length() > 300) throw new IllegalArgumentException("Query exceeds 300 characters");
        List<String> terms = query.isBlank() ? List.of() : java.util.Arrays.stream(query.strip()
                .toLowerCase(Locale.ROOT).split("\\s+")).distinct().toList();
        var matches = new ArrayList<Match>();
        for (var head : versions.heads(tenant,project,SOURCE_MARK)) {
            var mark = versions.read(tenant,project,SOURCE_MARK,head.pin(),Mark.class);
            String text = (mark.label() + " " + mark.notes()).toLowerCase(Locale.ROOT);
            var hits = terms.stream().filter(text::contains).toList();
            if ((!terms.isEmpty() && hits.isEmpty()) || !covered(tenant,project,mark)) continue;
            matches.add(new Match(head.pin(),mark,terms.isEmpty() ? "MANUAL_BROWSE" : "LEXICAL_SUBSTRING",hits));
        }
        matches.sort(Comparator.comparingInt((Match match) -> match.matchedTerms().size()).reversed()
                .thenComparing(match -> match.pin().assetId()));
        return List.copyOf(matches);
    }
}
