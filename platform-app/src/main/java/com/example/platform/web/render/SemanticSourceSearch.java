package com.example.platform.web.render;

import com.example.platform.artifact.app.ArtifactProjectAuthorizationPort;
import com.example.platform.artifact.app.ArtifactSourceFactsQuery;
import com.example.platform.artifact.contract.CameraMotion;
import com.example.platform.shared.digest.ContentDigest;
import com.example.platform.shared.identity.ArtifactId;
import java.util.ArrayList;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

/** Read authorized, cached prompt results from a versioned local frame index. */
@RestController
@RequestMapping("/api/tenants/{tenant}/projects/{project}/source-search")
public class SemanticSourceSearch {
    static final String POLICY = "distinct-mmr.v2";

    @io.swagger.v3.oas.annotations.media.Schema(name="SemanticSourceFrame", requiredProperties={"source","start","end","nativePts","timeBase","commonOrigin","ordinal","rgbSha256","cosine","confidenceZ","evidence"})
    public record Frame(SourceInterest.Source source, String start, String end, String nativePts, String timeBase,
                        String commonOrigin, int ordinal, String rgbSha256, double cosine, double confidenceZ) {
        /** confidenceZ is within-index contrast, never a probability. */
        @com.fasterxml.jackson.annotation.JsonProperty("evidence")
        public String evidence() {
            return confidenceZ >= 2 ? "RELATIVE_PEAK" : "WEAK";
        }
    }
    public record Ranking(String query, List<Frame> frames) {}
    public record Index(String tenant, String project, String method, List<Ranking> rankings) {}
    @io.swagger.v3.oas.annotations.media.Schema(name="SemanticSourceMatches", requiredProperties={"availability","indexDigest","textModelRevision","matches","eventPresence"})
    public record Result(String availability, String method, String indexVersion, String decisionPolicy,
                         String queryDigest, String indexDigest, String textModelRevision, boolean cached,
                         List<Frame> matches) {
        @com.fasterxml.jackson.annotation.JsonProperty("eventPresence")
        public String eventPresence() {
            return POLICY.equals(decisionPolicy) && List.of("RELATIVE_PEAKS","LOW_CONFIDENCE","NO_MATCH").contains(availability)
                    ? "UNCALIBRATED" : "NOT_EVALUATED";
        }
    }
    public record DynamicResult(String availability,String method,String indexVersion,String decisionPolicy,
                                String queryDigest,String indexDigest,String textModelRevision,boolean cached,String error,
                                List<Frame> matches) {
        public static DynamicResult unavailable() {
            return new DynamicResult("UNANALYSED",null,null,null,null,null,null,false,null,List.of());
        }
        public static DynamicResult failed(String code) {
            return new DynamicResult("ANALYSIS_FAILED",null,null,null,null,null,null,false,code,List.of());
        }
    }

    private final ArtifactProjectAuthorizationPort assets;
    private final ArtifactSourceFactsQuery facts;
    private final LocalSemanticQueryRunner runner;

    public SemanticSourceSearch(ArtifactProjectAuthorizationPort assets,ArtifactSourceFactsQuery facts,
                                LocalSemanticQueryRunner runner) {
        this.assets=assets;this.facts=facts;this.runner=runner;
    }

    @GetMapping
    public Result search(@PathVariable String tenant,@PathVariable String project,@RequestParam String query) {
        assets.requireRead(tenant,project);
        if (query.isBlank()||query.length()>300)
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Enter a query of 1 to 300 characters");
        query=query.strip();
        var computed=runner.cachedQuery(tenant,project,query);
        assets.requireRead(tenant,project);
        if (List.of("UNAUTHORIZED_QUERY","UNANALYSED","EMPTY","ANALYSIS_FAILED","ANALYSIS_UNCERTAIN").contains(computed.availability()))
            return new Result(computed.availability(),computed.method(),computed.indexVersion(),
                    computed.decisionPolicy(),computed.queryDigest(),computed.indexDigest(),computed.textModelRevision(),
                    computed.cached(),List.of());
        if (!List.of("RELATIVE_PEAKS","LOW_CONFIDENCE","NO_MATCH").contains(computed.availability())
                || !"multilingual-clip-cosine.v1".equals(computed.method())
                || !"multilingual-clip.frames.v2".equals(computed.indexVersion())
                || !POLICY.equals(computed.decisionPolicy())
                || computed.textModelRevision()==null||!computed.textModelRevision().matches("[0-9a-f]{40,64}")
                || computed.indexDigest()==null||!computed.indexDigest().matches("[0-9a-f]{64}")
                || computed.queryDigest()==null||!computed.queryDigest().equals(com.example.platform.workflow.run.RunJson.digest(query)))
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY,"Local semantic analysis returned an invalid result");
        if("NO_MATCH".equals(computed.availability())) {
            if(computed.matches()==null||!computed.matches().isEmpty())
                throw new ResponseStatusException(HttpStatus.BAD_GATEWAY,"A no-match query returned frame evidence");
            return new Result(computed.availability(),computed.method(),computed.indexVersion(),computed.decisionPolicy(),
                    computed.queryDigest(),computed.indexDigest(),computed.textModelRevision(),computed.cached(),List.of());
        }
        if(computed.matches()==null||computed.matches().isEmpty()||computed.matches().size()>10)
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY,"Local semantic analysis returned an invalid result");
        var visible=new ArrayList<Frame>();
        var originals=new java.util.HashMap<SourceInterest.Source,java.util.Optional<com.example.platform.artifact.contract.ArtifactSourceFacts>>();
        for(var frame:computed.matches()) {
            var source=frame.source();
            var original=originals.computeIfAbsent(source,s->facts.findForRepresentation(tenant,project,
                    new ArtifactId(s.artifactId()),ContentDigest.sha256(s.contentDigest())));
            if(original.isEmpty()||!Double.isFinite(frame.cosine())||!Double.isFinite(frame.confidenceZ())
                    || Math.abs(frame.cosine())>1 || Math.abs(frame.confidenceZ())>8)continue;
            if(original.get().videoIssue(source.streamId(),CameraMotion.clock(frame.start(),"start"),
                    CameraMotion.clock(frame.end(),"end"),false).isEmpty())visible.add(frame);
            if(visible.size()==10)break;
        }
        if(visible.isEmpty()) return new Result("SOURCE_UNAVAILABLE",null,null,null,null,null,null,computed.cached(),List.of());
        String availability = visible.stream().anyMatch(f -> "RELATIVE_PEAK".equals(f.evidence()))
                ? "RELATIVE_PEAKS" : "LOW_CONFIDENCE";
        return new Result(availability,computed.method(),computed.indexVersion(),computed.decisionPolicy(),
                computed.queryDigest(),computed.indexDigest(),computed.textModelRevision(),computed.cached(),List.copyOf(visible));
    }
}
