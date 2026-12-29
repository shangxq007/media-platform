package com.example.platform.creative;

import com.example.platform.security.TimelineProjectAuthorizationService;
import com.example.platform.timeline.api.revision.TimelineRevisionCommands;

import com.fasterxml.jackson.annotation.JsonInclude;
import io.swagger.v3.oas.annotations.media.Schema;
import com.example.platform.operation.application.*;
import com.example.platform.operation.application.TimelineBatchCommand.Binding;
import com.example.platform.operation.batch.*;
import com.example.platform.timeline.api.revision.TimelineRevisionQueries;
import com.example.platform.timeline.canonical.TrackType;
import com.example.platform.typedschema.jooq.generated.timeline.tables.records.*;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.*;
import org.jooq.*;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import static com.example.platform.typedschema.jooq.generated.timeline.tables.CreativeProposal.CREATIVE_PROPOSAL;
import static com.example.platform.typedschema.jooq.generated.timeline.tables.CreativeProposalReview.CREATIVE_PROPOSAL_REVIEW;
import static com.example.platform.typedschema.jooq.generated.timeline.tables.CreativeProposalVersion.CREATIVE_PROPOSAL_VERSION;

/** One project-scoped proposal ledger. The proposal lock encloses grant resolution and the existing batch transaction. */
@Service
@Transactional
public class CreativeProposalService {
    @JsonInclude(JsonInclude.Include.NON_NULL)
    @Schema(name="CreativeProposalVersion", requiredProperties={"proposalId","version","authorId","origin","contentDigest","draft"})
    public record Version(UUID proposalId,int version,Integer predecessor,String authorId,CreativeProposalDraft.Origin origin,
                          String contentDigest,CreativeProposalDraft draft) {}
    @JsonInclude(JsonInclude.Include.NON_NULL)
    @Schema(name="CreativeProposalSummary", requiredProperties={"proposalId","currentVersion","title","closed"})
    public record Summary(UUID proposalId,int currentVersion,String title,boolean closed,Integer acceptedVersion) {}
    @JsonInclude(JsonInclude.Include.NON_NULL)
    @Schema(name="CreativeProposalOutcome", requiredProperties={"proposalId","currentVersion","closed"})
    public record Outcome(UUID proposalId,int currentVersion,boolean closed,Integer acceptedVersion,String acceptedBy,BatchCommitResult receipt,
                          String workflowPlanDigest) {}
    @JsonInclude(JsonInclude.Include.NON_NULL)
    @Schema(name="CreativeProposalTarget", requiredProperties={"placement","start","end"})
    public record Target(Binding placement,String start,String end) {}
    @JsonInclude(JsonInclude.Include.NON_NULL)
    @Schema(name="CreativeProposalDiscovery", requiredProperties={"projectId","revisionId","contentHash","targets"})
    public record Discovery(String projectId,String revisionId,String contentHash,List<Target> targets) {}
    @JsonInclude(JsonInclude.Include.NON_NULL)
    @Schema(name="CreativeProposalReview", requiredProperties={"version","approvingActor","reviewDigest","baseTimelineJson","defaults","effective","preview"})
    public record Review(Version version,String approvingActor,String reviewDigest,String baseTimelineJson,List<TimelineOperationStep> defaults,
                         CreativeProposalDraft.Resolved effective,BatchPreview preview) {}
    private record Plan(String grantBasis,OperationBatchRequest batch,List<TimelineOperationStep> defaults,CreativeProposalDraft.Resolved effective) {}

    private final StoryboardLibrary boards;
    private final WorkflowEvidence workflowEvidence;
    private final DSLContext db;
    private final ObjectMapper json;
    private final TimelineProjectAuthorizationService auth;
    private final TimelineRevisionCommands documents;
    private final TimelineRevisionQueries revisions;
    private final TimelineBatchCommandMapper mapper;
    private final BatchInvocationPort batches;

    public CreativeProposalService(DSLContext db,ObjectMapper json,TimelineProjectAuthorizationService auth,
            TimelineRevisionCommands documents,TimelineRevisionQueries revisions,TimelineBatchCommandMapper mapper,BatchInvocationPort batches,
            StoryboardLibrary boards, WorkflowEvidence workflowEvidence) {
        this.workflowEvidence=workflowEvidence;
        this.boards=boards;
        this.db=db; this.json=json; this.auth=auth; this.revisions=revisions; this.documents=documents; this.mapper=mapper; this.batches=batches;
    }

    @Transactional(readOnly=true)
    public Discovery discover(String tenant,String project) {
        auth.requireRead(tenant,project);
        var head = head(tenant,project);
        var doc = StoryboardLibrary.document(documents,tenant,project,head.id(),head.contentHash());
        var targets = doc.getTracks().stream().filter(track -> track.type() == TrackType.VIDEO).flatMap(track -> track.clips().stream())
                .filter(c -> "MEDIA_STREAM".equals(c.getSourceKind())).map(c -> new Target(new Binding("",c.getClipId().value(),
                        c.getArtifactId(),c.getContentDigest(),c.getMediaStreamId()),c.getStartTime().toString(),c.getEndTime().toString())).toList();
        return new Discovery(project,head.id(),head.contentHash(),targets);
    }

    @Transactional(readOnly=true)
    public List<Summary> list(String tenant,String project) {
        auth.requireRead(tenant,project);
        var p=CREATIVE_PROPOSAL; var v=CREATIVE_PROPOSAL_VERSION;
        return db.select(p.PROPOSAL_ID,p.CURRENT_VERSION,v.DRAFT,p.CLOSED,p.ACCEPTED_VERSION).from(p)
                .join(v).on(v.PROPOSAL_ID.eq(p.PROPOSAL_ID).and(v.PROJECT_ID.eq(p.PROJECT_ID)).and(v.TENANT_ID.eq(p.TENANT_ID))
                        .and(v.VERSION.eq(p.CURRENT_VERSION))).where(p.TENANT_ID.eq(tenant).and(p.PROJECT_ID.eq(project)))
                .and(org.jooq.impl.DSL.condition("not jsonb_exists({0}, 'recipe')", v.DRAFT))
                .orderBy(v.CREATED_AT.desc(),p.PROPOSAL_ID).fetch(x -> new Summary(x.value1(),x.value2(),
                        decode(x.value3(),CreativeProposalDraft.class).title(),x.value4(),x.value5()));
    }
    @Transactional(readOnly=true)
    public List<Version> history(String tenant,String project,UUID id) {
        auth.requireRead(tenant,project);
        var v=CREATIVE_PROPOSAL_VERSION;
        var rows=db.selectFrom(v).where(versionKey(tenant,project,id))
                .and(org.jooq.impl.DSL.condition("not jsonb_exists({0}, 'recipe')", v.DRAFT)).orderBy(v.VERSION.desc()).fetch(this::version);
        if (rows.isEmpty()) throw unavailable();
        return rows;
    }

    void checkDraft(String tenant, String project, CreativeProposalDraft draft, UUID intent) {
        var actor = auth.requireRead(tenant, project);
        requireHead(tenant,project,draft);
        plan(tenant,project,new Version(intent,1,null,actor.actorId(),CreativeProposalDraft.Origin.MANUAL,
                ProjectCreativeVersions.digest(draft),draft),false);
    }

    public Version create(String tenant,String project,UUID requestId,CreativeProposalDraft.Origin origin,CreativeProposalDraft draft) {
        if (requestId!=null && origin!=CreativeProposalDraft.Origin.MANUAL && origin!=CreativeProposalDraft.Origin.PAGE_AI)
            throw new IllegalArgumentException("Only manual and page AI creations support requestId");
        return persist(tenant,project,null,0,origin,draft,requestId);
    }

    public Version save(String tenant,String project,UUID id,int expected,CreativeProposalDraft.Origin origin,CreativeProposalDraft draft) {
        return persist(tenant,project,id,expected,origin,draft,null);
    }

    private Version persist(String tenant,String project,UUID id,int expected,CreativeProposalDraft.Origin origin,
                            CreativeProposalDraft draft,UUID requestId) {
        var actor=auth.requireWrite(tenant,project);
        if (draft == null || origin == null) throw new IllegalArgumentException("Supply the proposal draft and origin");
        int next=Math.incrementExact(expected);
        var p=CREATIVE_PROPOSAL;
        if (id == null) {
            if (expected != 0) throw conflict("New proposal must start at version one");
            id=requestId==null ? UUID.randomUUID() : requestId;
            int claimed=db.insertInto(p,p.TENANT_ID,p.PROJECT_ID,p.PROPOSAL_ID,p.CURRENT_VERSION)
                    .values(tenant,project,id,1).onConflict(p.TENANT_ID,p.PROJECT_ID,p.PROPOSAL_ID).doNothing().execute();
            if (claimed==0) {
                // A separate READ COMMITTED statement sees the winner after the unique-key wait.
                auth.requireRead(tenant,project);
                var original=load(tenant,project,id,1);
                if (requestId==null || !actor.actorId().equals(original.authorId()) || origin!=original.origin()
                        || !draft.equals(original.draft())) throw conflict("Creation request does not match");
                return original;
            }
        } else {
            var lineage=lineage(tenant,project,id,true);
            editable(lineage,expected);
            db.update(p).set(p.CURRENT_VERSION,next).where(key(tenant,project,id)).execute();
        }
        requireHead(tenant,project,draft);
        var version=new Version(id,next,next==1?null:expected,actor.actorId(),origin,ProjectCreativeVersions.digest(draft),draft);
        // Validate the complete pinned use before saving, without creating any timeline command.
        batches.preview(plan(tenant,project,version,false).batch(),OperationBatchContext.preview(actor,"proposal-validation"));
        var v=CREATIVE_PROPOSAL_VERSION;
        db.insertInto(v,v.TENANT_ID,v.PROJECT_ID,v.PROPOSAL_ID,v.VERSION,v.PREDECESSOR,v.AUTHOR_ID,v.ORIGIN,v.DRAFT,v.CONTENT_DIGEST)
                .values(tenant,project,id,next,version.predecessor(),actor.actorId(),origin.name(),encode(draft),version.contentDigest()).execute();
        return version;
    }

    public CreativeProposalDraft.Resolved resolveForSuggestion(String tenant,String project,UUID id,int number) {
        auth.requireRead(tenant,project);
        editable(lineage(tenant,project,id,false),number);
        var version=load(tenant,project,id,number);
        requireHead(tenant,project,version.draft());
        var draft=version.draft();
        if (draft.placements()!=null) {
            // Discovery may show existing keys even before the first change to a channel.
            // The commit planner below still emits only the fields explicitly requested.
            var document=StoryboardLibrary.document(documents,tenant,project,draft.baseRevisionId(),draft.baseContentHash());
            return draft.resolve(draft.authoredValues(document,json,true),json);
        }
        return plan(tenant,project,version,false).effective();
    }
    public Review preview(String tenant,String project,UUID id,int number) {
        var actor=auth.requireRead(tenant,project);
        editable(lineage(tenant,project,id,true),number);
        var version=load(tenant,project,id,number);
        requireHead(tenant,project,version.draft());
        var plan=plan(tenant,project,version,false);
        var preview=batches.preview(plan.batch(),OperationBatchContext.preview(actor,"creative-proposal"));
        var digest=reviewDigest(tenant,project,version,actor.actorId(),plan.grantBasis(),preview.batchDigest());
        var r=CREATIVE_PROPOSAL_REVIEW;
        db.insertInto(r,r.TENANT_ID,r.PROJECT_ID,r.PROPOSAL_ID,r.VERSION,r.ACTOR_ID,r.REVIEW_DIGEST)
                .values(tenant,project,id,number,actor.actorId(),digest).onConflict(r.TENANT_ID,r.PROJECT_ID,r.PROPOSAL_ID,r.VERSION,r.ACTOR_ID)
                .doUpdate().set(r.REVIEW_DIGEST,digest).execute();
        var baseline=revisions.getRevisionSnapshotPayload(project,tenant,version.draft().baseRevisionId()).orElseThrow(CreativeProposalService::unavailable);
        return new Review(version,actor.actorId(),digest,baseline.canonicalTimelineJson(),plan.defaults(),plan.effective(),preview);
    }

    public BatchCommitResult confirm(String tenant,String project,UUID id,int number,String digest) {
        var actor=auth.requireWrite(tenant,project);
        var lineage=lineage(tenant,project,id,true);
        var done=Objects.equals(lineage.getAcceptedVersion(),number);
        if (!done) editable(lineage,number);
        else if (!actor.actorId().equals(lineage.getAcceptedBy())) throw conflict("Another actor adopted this version; read the outcome");
        var version=load(tenant,project,id,number);
        var r=CREATIVE_PROPOSAL_REVIEW;
        if (!db.fetchExists(r,r.TENANT_ID.eq(tenant).and(r.PROJECT_ID.eq(project)).and(r.PROPOSAL_ID.eq(id)).and(r.VERSION.eq(number))
                .and(r.ACTOR_ID.eq(actor.actorId())).and(r.REVIEW_DIGEST.eq(digest)))) throw conflict("Review this exact version as the approving actor");
        if (!done) {
            requireHead(tenant,project,version.draft());
            workflowEvidence.requireCurrent(tenant,project,id,version.draft());
        }
        var plan=plan(tenant,project,version,done);
        var current=batches.preview(plan.batch(),OperationBatchContext.preview(actor,"proposal-confirmation"));
        if (!done && !reviewDigest(tenant,project,version,actor.actorId(),plan.grantBasis(),current.batchDigest()).equals(digest))
            throw conflict("Reviewed plan changed; preview again");
        var ctx=OperationBatchContext.apply(plan.batch().batchId(),actor,null,"creative-proposal",current.batchDigest());
        if (done) {
            var recorded=decode(lineage.getReceipt(),BatchCommitResult.class);
            if (!recorded.batchDigest().equals(current.batchDigest())) throw conflict("Completed plan differs from the original receipt");
            if (BatchCommitResult.NO_OP.equals(recorded.status()))
                return BatchCommitResult.noOp(recorded.batchId(),recorded.batchDigest(),recorded.baseRevisionId(),
                        recorded.newContentHash(),recorded.targetRefId(),recorded.outcomes(),true);
            return batches.replayCompleted(plan.batch(),ctx);
        }
        var receipt=batches.commit(plan.batch(),ctx);
        var p=CREATIVE_PROPOSAL;
        db.update(p).set(p.ACCEPTED_VERSION,number).set(p.ACCEPTED_BY,actor.actorId()).set(p.RECEIPT,encode(receipt))
                .where(key(tenant,project,id)).execute();
        return receipt;
    }

    Optional<Version> acceptedAt(String tenant,String project,UUID id,int number,String revision) {
        auth.requireRead(tenant,project);
        var p=CREATIVE_PROPOSAL;
        var receipt=db.select(p.RECEIPT).from(p).where(key(tenant,project,id).and(p.ACCEPTED_VERSION.eq(number))).fetchOne(p.RECEIPT);
        if (receipt==null || !revision.equals(decode(receipt,BatchCommitResult.class).newRevisionId())) return Optional.empty();
        return Optional.of(load(tenant,project,id,number));
    }

    public Outcome close(String tenant,String project,UUID id,int expected) {
        auth.requireWrite(tenant,project);
        var row=lineage(tenant,project,id,true);
        if (row.getCurrentVersion()!=expected) throw conflict("Refresh current proposal before closing");
        db.update(CREATIVE_PROPOSAL).set(CREATIVE_PROPOSAL.CLOSED,true).where(key(tenant,project,id)).execute();
        return outcome(tenant,project,id);
    }
    @Transactional(readOnly=true)
    public boolean needsPersonalReview(String tenant,String project,UUID id) {
        auth.requireRead(tenant,project);
        return workflowEvidence.linked(tenant,project,id);
    }

    @Transactional(readOnly=true)
    public Outcome outcome(String tenant,String project,UUID id) {
        auth.requireRead(tenant,project);
        var row=lineage(tenant,project,id,false);
        return new Outcome(id,row.getCurrentVersion(),row.getClosed(),row.getAcceptedVersion(),row.getAcceptedBy(),
                row.getReceipt()==null?null:decode(row.getReceipt(),BatchCommitResult.class),
                workflowEvidence.planDigest(tenant, project, id));
    }

    public BatchPreview undoReview(String tenant,String project,UUID id) {
        var actor=auth.requireRead(tenant,project);
        return batches.preview(undoBatch(tenant,project,id),OperationBatchContext.preview(actor,"creative-proposal"));
    }
    public BatchCommitResult undo(String tenant,String project,UUID id,String digest) {
        var actor=auth.requireWrite(tenant,project);
        var request=undoBatch(tenant,project,id);
        return batches.commit(request,OperationBatchContext.apply(request.batchId(),actor,null,"creative-proposal-undo",digest));
    }
    private OperationBatchRequest undoBatch(String tenant,String project,UUID id) {
        var result=outcome(tenant,project,id).receipt();
        if (result == null || result.newRevisionId() == null) throw conflict("No effective adoption to undo");
        var step=new TimelineOperationStep("timeline.revision.restore","1.0",null,Map.of("sourceRevisionId",result.baseRevisionId()),null);
        return mapper.toBatchRequest(tenant,project,new TimelineBatchCommand("undo-"+id,result.newRevisionId(),result.newContentHash(),
                "Undo proposal "+id,List.of(step),"main"));
    }

    private Plan plan(String tenant,String project,Version version,boolean completed) {
        var draft=version.draft();
        String command="p-"+version.proposalId()+"-"+version.version();
        List<TimelineOperationStep> defaults;
        String grantBasis="project";
        if (draft.placements()!=null) {
            var doc=StoryboardLibrary.document(documents,tenant,project,draft.baseRevisionId(),draft.baseContentHash());
            defaults=draft.authoredValues(doc,json,false);
        } else if (draft.storyboard()!=null) {
            var adoption=draft.storyboard();
            var board=boards.forAdoption(tenant,project,adoption.board(),completed);
            var timeline=StoryboardLibrary.document(documents,tenant,project,draft.baseRevisionId(),draft.baseContentHash());
            defaults=adoption.resolve(tenant,project,boards,board.draft(),timeline,version.proposalId(),completed).steps();
            grantBasis=board.contentDigest();
        } else {
            var split=draft.split();
            var binding=split.placement();
            var doc=StoryboardLibrary.document(documents,tenant,project,draft.baseRevisionId(),draft.baseContentHash());
            doc.getTracks().stream().filter(t -> t.type()==TrackType.VIDEO).flatMap(t -> t.clips().stream()).filter(c ->
                    "MEDIA_STREAM".equals(c.getSourceKind()) && c.getClipId().value().equals(binding.clipId())
                    && Objects.equals(c.getArtifactId(),binding.artifactId()) && Objects.equals(c.getContentDigest(),binding.contentDigest())
                    && Objects.equals(c.getMediaStreamId(),binding.streamId())).findFirst()
                    .orElseThrow(() -> conflict("Refresh the explicit placement and source pins"));
            defaults=List.of(new TimelineOperationStep("timeline.clip.split","1.0",new TimelineBatchCommand.Target(binding.clipId(),null,null,null,null),
                    Map.of("splitTimelineTime",split.timelineTime(),"rightClipId","split-"+version.proposalId()),null));
        }
        var effective=draft.resolve(defaults,json);
        var batch=mapper.toBatchRequest(tenant,project,new TimelineBatchCommand(command,draft.baseRevisionId(),draft.baseContentHash(),
                "Proposal "+version.proposalId()+" v"+version.version()+" "+version.contentDigest(),effective.operations(),draft.refId()));
        return new Plan(grantBasis,batch,defaults,effective);
    }
    private String reviewDigest(String tenant,String project,Version version,String actor,String grantBasis,String batchDigest) {
        return ProjectCreativeVersions.digest(List.of("creative-proposal-review-v1",tenant,project,version.proposalId(),version.version(),
                version.contentDigest(),actor,grantBasis,batchDigest));
    }
    private TimelineRevisionQueries.RevisionInfo head(String tenant,String project) {
        return revisions.findHead(project,tenant).orElseThrow(CreativeProposalService::unavailable);
    }
    private void requireHead(String tenant,String project,CreativeProposalDraft draft) {
        var head=head(tenant,project);
        if (!head.id().equals(draft.baseRevisionId()) || !head.contentHash().equals(draft.baseContentHash()))
            throw conflict("Timeline advanced; inspect the draft and explicitly rebind to the current head");
    }
    private void editable(CreativeProposalRecord row,int number) {
        if (row.getClosed() || row.getAcceptedVersion()!=null || row.getCurrentVersion()!=number)
            throw conflict("Proposal closed, adopted, or superseded; inspect history and retain your unsaved changes");
    }
    private CreativeProposalRecord lineage(String tenant,String project,UUID id,boolean lock) {
        var select=db.selectFrom(CREATIVE_PROPOSAL).where(key(tenant,project,id));
        return (lock?select.forUpdate().fetchOptional():select.fetchOptional()).orElseThrow(CreativeProposalService::unavailable);
    }
    private Condition key(String tenant,String project,UUID id) {
        var p=CREATIVE_PROPOSAL;
        return p.TENANT_ID.eq(tenant).and(p.PROJECT_ID.eq(project)).and(p.PROPOSAL_ID.eq(id));
    }
    private Condition versionKey(String tenant,String project,UUID id) {
        var v=CREATIVE_PROPOSAL_VERSION;
        return v.TENANT_ID.eq(tenant).and(v.PROJECT_ID.eq(project)).and(v.PROPOSAL_ID.eq(id));
    }
    private Version load(String tenant,String project,UUID id,int number) {
        return db.selectFrom(CREATIVE_PROPOSAL_VERSION).where(versionKey(tenant,project,id).and(CREATIVE_PROPOSAL_VERSION.VERSION.eq(number)))
                .fetchOptional(this::version).orElseThrow(CreativeProposalService::unavailable);
    }
    private Version version(CreativeProposalVersionRecord r) {
        return new Version(r.getProposalId(),r.getVersion(),r.getPredecessor(),r.getAuthorId(),CreativeProposalDraft.Origin.valueOf(r.getOrigin()),
                r.getContentDigest(),decode(r.getDraft(),CreativeProposalDraft.class));
    }
    private JSONB encode(Object value) {
        try { return JSONB.valueOf(json.writeValueAsString(value)); }
        catch (JsonProcessingException e) { throw new IllegalStateException("Cannot encode proposal",e); }
    }
    private <T>T decode(JSONB value,Class<T> type) {
        if (type == CreativeProposalDraft.class) {
            try { return CreativeProposalDraft.decode(value.data(),type); }
            catch (IllegalArgumentException obsolete) { throw conflict("Stored proposal uses unsupported fields"); }
        }
        try { return json.readValue(value.data(),type); }
        catch (JsonProcessingException e) { throw new IllegalStateException("Unreadable proposal",e); }
    }
    private static ResponseStatusException unavailable() { return new ResponseStatusException(HttpStatus.NOT_FOUND,"Project proposal or timeline unavailable"); }
    private static ResponseStatusException conflict(String message) { return new ResponseStatusException(HttpStatus.CONFLICT,message); }
}
