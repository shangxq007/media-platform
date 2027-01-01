package com.example.platform.creative;

import com.example.platform.security.TimelineProjectAuthorizationService;
import com.example.platform.artifact.contract.CreativeAsset;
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
import static com.example.platform.creative.ProjectCreativeVersions.Kind.SOURCE_MARK;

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
    @io.swagger.v3.oas.annotations.media.Schema(name="SourceInterestQueryEvidence",
            requiredProperties={"query","queryDigest","indexDigest","method","indexVersion","decisionPolicy","textModelRevision",
                    "ordinal","nativePts","frameStart","frameEnd","rgbSha256","cosine","confidenceZ"})
    public record QueryEvidence(String query,String queryDigest,String indexDigest,String method,String indexVersion,String decisionPolicy,
                                String textModelRevision,
                                int ordinal,String nativePts,String frameStart,String frameEnd,String rgbSha256,
                                double cosine,double confidenceZ) {
        public QueryEvidence {
            if(query!=null)query=query.strip();
            if (query==null||query.isBlank()||query.length()>300||queryDigest==null||!queryDigest.matches("[0-9a-f]{64}")
                    ||!queryDigest.equals(com.example.platform.creative.ReviewedContent.digest(query))
                    ||indexDigest==null||!indexDigest.matches("[0-9a-f]{64}")
                    ||!"multilingual-clip-cosine.v1".equals(method)||!"multilingual-clip.frames.v2".equals(indexVersion)
                    ||!("robust-z.v1".equals(decisionPolicy)||SemanticSourceSearch.POLICY.equals(decisionPolicy))||textModelRevision==null||!textModelRevision.matches("[0-9a-f]{40,64}")
                    ||ordinal<0||nativePts==null||!nativePts.matches("-?[0-9]{1,18}")
                    ||rgbSha256==null||!rgbSha256.matches("[0-9a-f]{64}")||!Double.isFinite(cosine)||cosine < -1||cosine > 1
                    ||!Double.isFinite(confidenceZ)||Math.abs(confidenceZ)>8)
                throw new IllegalArgumentException("Pin the exact bounded semantic query and observed frame evidence");
            var from=CameraMotion.clock(frameStart,"frameStart");
            var until=CameraMotion.clock(frameEnd,"frameEnd");
            if(!from.isLessThan(until))throw new IllegalArgumentException("Query evidence must pin one nonempty frame interval");
            frameStart=from.toString();frameEnd=until.toString();
        }
    }
    @io.swagger.v3.oas.annotations.media.Schema(name="SourceInterestMark", requiredProperties={"source","start","end","decision","label","notes"})
    public record Mark(Source source, String start, String end, Decision decision, String label, String notes,QueryEvidence queryEvidence) {
        public Mark(Source source,String start,String end,Decision decision,String label,String notes) {
            this(source,start,end,decision,label,notes,null);
        }
        public Mark {
            if (source == null || decision == null || label == null || label.isBlank() || label.length() > 120 ||
                    notes == null || notes.length() > 2000)
                throw new IllegalArgumentException("A source, decision and bounded description are required");
            var from = CameraMotion.clock(start,"start");
            var until = CameraMotion.clock(end,"end");
            if (!from.isLessThan(until)) throw new IllegalArgumentException("Select a nonempty half-open interval");
            start = from.toString();
            end = until.toString();
            if(queryEvidence!=null&&(
                    CameraMotion.clock(queryEvidence.frameStart(),"frameStart").isLessThan(from)
                    ||CameraMotion.clock(queryEvidence.frameEnd(),"frameEnd").isGreaterThan(until)))
                throw new IllegalArgumentException("A semantic mark must contain its exact observed frame interval");
        }
    }
    @io.swagger.v3.oas.annotations.media.Schema(name="SourceInterestMatch", requiredProperties={"pin","mark","mechanism","matchedTerms"})
    public record Match(CreativeAsset.Pin pin, Mark mark, String mechanism, List<String> matchedTerms) {}
    private final ProjectCreativeVersions versions;
    private final ArtifactProjectAuthorizationPort assets;
    private final ArtifactSourceFactsQuery facts;
    private final TimelineProjectAuthorizationService access;
    private final LocalSemanticQueryRunner semanticQueries;
    public SourceInterest(ProjectCreativeVersions versions, ArtifactProjectAuthorizationPort assets,
                          ArtifactSourceFactsQuery facts, TimelineProjectAuthorizationService access,
                          LocalSemanticQueryRunner semanticQueries) {
        this.versions = versions;
        this.assets = assets;
        this.facts = facts;
        this.access = access;
        this.semanticQueries=semanticQueries;
    }

    public CreativeAsset.Pin save(String tenant, String project, UUID id, CreativeAsset.Pin prior, Mark mark) {
        access.requireWrite(tenant, project);
        assets.requireRead(tenant, project);
        if(mark.queryEvidence()!=null&&!verifiedQueryEvidence(tenant,project,mark))
            throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY,
                    "Semantic evidence must match a completed authorized query and immutable index");
        if (prior != null && (!prior.assetId().equals(id) || !read(tenant,project,prior).source().equals(mark.source())))
            throw new ResponseStatusException(HttpStatus.CONFLICT,"A revised mark must keep the same source version and stream");
        if (!covered(tenant,project,mark))
            throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY,"Original picture coverage unavailable for this interval");
        return versions.save(tenant,project,SOURCE_MARK,id,prior == null ? 0 : prior.version(),mark.label(),mark);
    }

    boolean verifiedQueryEvidence(String tenant,String project,Mark mark) {
        var evidence=mark.queryEvidence();
        var result=semanticQueries.cachedQuery(tenant,project,evidence.query());
        if(!result.cached()||!List.of("MATCHES","RELATIVE_PEAKS","LOW_CONFIDENCE").contains(result.availability())
                ||!evidence.queryDigest().equals(result.queryDigest())||!evidence.indexDigest().equals(result.indexDigest())
                ||!evidence.method().equals(result.method())||!evidence.indexVersion().equals(result.indexVersion())
                ||!evidence.decisionPolicy().equals(result.decisionPolicy())
                ||!evidence.textModelRevision().equals(result.textModelRevision()))return false;
        return result.matches().stream().anyMatch(frame->frame.source().equals(mark.source())
                &&frame.ordinal()==evidence.ordinal()&&frame.nativePts().equals(evidence.nativePts())
                &&frame.rgbSha256().equals(evidence.rgbSha256())
                &&CameraMotion.clock(frame.start(),"frameStart").toString().equals(evidence.frameStart())
                &&CameraMotion.clock(frame.end(),"frameEnd").toString().equals(evidence.frameEnd())
                &&Double.compare(frame.cosine(),evidence.cosine())==0
                &&Double.compare(frame.confidenceZ(),evidence.confidenceZ())==0);
    }

    private boolean covered(String tenant, String project, Mark mark) {
        var source = mark.source();
        var factsForPin = facts.findForVideoPlayback(tenant, project, new ArtifactId(source.artifactId()),
                ContentDigest.sha256(source.contentDigest()));
        return factsForPin.isPresent() && factsForPin.get().videoIssue(source.streamId(),
                CameraMotion.clock(mark.start(),"start"),CameraMotion.clock(mark.end(),"end"),false).isEmpty();
    }

    void lockForReview(String tenant, String project) {
        versions.lockSourceMarks(tenant, project);
    }

    Mark current(String tenant, String project, CreativeAsset.Pin pin) {
        var mark = read(tenant, project, pin);
        if (versions.heads(tenant,project,SOURCE_MARK).stream().noneMatch(e -> e.pin().equals(pin))
                || mark.queryEvidence()!=null && !verifiedQueryEvidence(tenant,project,mark))
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Refresh source mark or verify stored query proof");
        return mark;
    }

    public Mark read(String tenant, String project, CreativeAsset.Pin pin) {
        assets.requireRead(tenant,project);
        var mark = versions.read(tenant,project,SOURCE_MARK,pin,Mark.class);
        if (!covered(tenant,project,mark)) throw new ResponseStatusException(HttpStatus.NOT_FOUND,"Source interval unavailable");
        return mark;
    }

    public CreativeAsset.Pin remove(String tenant, String project, CreativeAsset.Pin prior) {
        access.requireWrite(tenant, project);
        assets.requireRead(tenant, project);
        var mark = versions.read(tenant, project, SOURCE_MARK, prior, Mark.class);
        return versions.archive(tenant, project, SOURCE_MARK, prior, mark.label(), mark);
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
