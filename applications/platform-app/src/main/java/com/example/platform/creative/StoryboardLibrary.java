package com.example.platform.creative;

import com.example.platform.security.TimelineProjectAuthorizationService;
import com.example.platform.timeline.api.revision.TimelineRevisionCommands;
import com.example.platform.timeline.canonical.TimelineDocument;
import com.example.platform.artifact.contract.SurfaceScene;
import com.example.platform.artifact.contract.CreativeAsset;
import com.example.platform.artifact.contract.ShotRendition;
import com.example.platform.artifact.app.ArtifactProjectAuthorizationPort;
import com.example.platform.artifact.app.ArtifactSourceFactsQuery;
import com.example.platform.artifact.contract.ArtifactSourceFacts;
import com.example.platform.shared.digest.ContentDigest;
import com.example.platform.shared.identity.ArtifactId;
import com.example.platform.shared.time.MediaTime;
import com.example.platform.creative.StoryboardDraft.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.annotation.JsonInclude;
import java.util.*;
import org.jooq.Condition;
import org.jooq.DSLContext;
import org.jooq.JSONB;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import static com.example.platform.typedschema.jooq.generated.timeline.tables.Storyboard.STORYBOARD;
import static com.example.platform.typedschema.jooq.generated.timeline.tables.StoryboardVersion.STORYBOARD_VERSION;

@Service
@Transactional
public class StoryboardLibrary {
    public enum SelectionMode { CURRENT, PINNED_HISTORY }
    @io.swagger.v3.oas.annotations.media.Schema(name="StoryboardSummary")
    public record Summary(UUID boardId,int currentVersion,String title,boolean archived) {}
    @io.swagger.v3.oas.annotations.media.Schema(name="StoryboardVersion")
    public record Version(UUID boardId,int version,String contentDigest,String author,StoryboardDraft draft) {}
    @io.swagger.v3.oas.annotations.media.Schema(name="StoryboardPin")
    public record Pin(UUID boardId,int version,String contentDigest,SelectionMode mode) {
        public Pin {
            if (boardId==null || version<1 || contentDigest==null || !contentDigest.matches("[0-9a-f]{64}") || mode==null)
                throw new IllegalArgumentException("Select one immutable planning version and its review mode");
        }
    }
    @io.swagger.v3.oas.annotations.media.Schema(name="StoryboardCandidateEvidence")
    public record CandidateEvidence(UUID id,String version,Source source,Window usable,String renditionPass,
                                    String cameraVersion,List<String> workflowRuns,ObservedPlacement observedPlacement,
                                    @JsonInclude(JsonInclude.Include.NON_NULL) CreativeAsset.Pin sourceMark,
                                    @JsonInclude(JsonInclude.Include.NON_NULL) UUID occurrenceId,
                                    @JsonInclude(JsonInclude.Include.NON_NULL) com.example.platform.workflow.Generation.PublicProduction generation) {}
    @io.swagger.v3.oas.annotations.media.Schema(name="StoryboardRequirement")
    public record Requirement(String key,String value,Priority priority,Fidelity fidelity) {}
    @io.swagger.v3.oas.annotations.media.Schema(name="StoryboardResolvedShot",requiredProperties={"format","boardId","boardVersion","boardDigest","shotId","intentVersion","intent","requirements","candidates","occurrences","environments","narrativeScenes","manifestDigest"})
    public record ResolvedShot(@io.swagger.v3.oas.annotations.media.Schema(allowableValues={"resolved-shot.v1"}) String format,UUID boardId,int boardVersion,String boardDigest,String shotId,
                               String intentVersion,String cameraVersion,Intent intent,List<Requirement> requirements,
                               List<CandidateEvidence> candidates,List<Card> occurrences,List<Environment> environments,List<Scene> narrativeScenes) {
        @com.fasterxml.jackson.annotation.JsonProperty(access=com.fasterxml.jackson.annotation.JsonProperty.Access.READ_ONLY)
        public String manifestDigest() {
            return ProjectCreativeVersions.digest(Arrays.asList(format,boardId,boardVersion,boardDigest,shotId,intentVersion,
                    cameraVersion,intent,requirements,candidates,occurrences,environments,narrativeScenes));
        }
    }
    private final TimelineRevisionCommands documents;
    private final DSLContext db;
    private final TimelineProjectAuthorizationService access;
    private final ArtifactProjectAuthorizationPort assetAccess;
    private final ArtifactSourceFactsQuery facts;
    private final CameraLibrary cameras;
    private final ShotDeliveries deliveries;
    private final SourceInterest sourceInterest;
    private final ProjectCreativeVersions creativeVersions;
    private final ObjectMapper json;
    public StoryboardLibrary(DSLContext db,TimelineProjectAuthorizationService access,ArtifactProjectAuthorizationPort assetAccess,
                             ArtifactSourceFactsQuery facts,ShotDeliveries deliveries,ObjectMapper json,TimelineRevisionCommands documents,
                             CameraLibrary cameras,SourceInterest sourceInterest,ProjectCreativeVersions creativeVersions) {
        this.cameras=cameras;this.documents=documents;this.db=db; this.access=access; this.assetAccess=assetAccess; this.facts=facts;
        this.deliveries=deliveries;this.json=json;this.sourceInterest=sourceInterest;this.creativeVersions=creativeVersions;
    }

    public List<Summary> list(String tenant,String project) {
        access.requireRead(tenant,project);
        var b=STORYBOARD; var v=STORYBOARD_VERSION;
        return db.select(b.BOARD_ID,b.CURRENT_VERSION,b.ARCHIVED,v.DRAFT).from(b).join(v)
                .on(v.TENANT_ID.eq(b.TENANT_ID).and(v.PROJECT_ID.eq(b.PROJECT_ID)).and(v.BOARD_ID.eq(b.BOARD_ID)).and(v.VERSION.eq(b.CURRENT_VERSION)))
                .where(b.TENANT_ID.eq(tenant).and(b.PROJECT_ID.eq(project))).orderBy(v.CREATED_AT.desc(),b.BOARD_ID)
                .fetch(r -> new Summary(r.value1(),r.value2(),decode(r.value4()).title(),r.value3()));
    }
    public Version read(String tenant,String project,UUID id,int number) {
        access.requireRead(tenant,project);
        var v=STORYBOARD_VERSION;
        var row=db.selectFrom(v).where(v.TENANT_ID.eq(tenant).and(v.PROJECT_ID.eq(project)).and(v.BOARD_ID.eq(id)).and(v.VERSION.eq(number)))
                .fetchOptional().orElseThrow(StoryboardLibrary::missing);
        var draft=decode(row.getDraft());
        if (hasMedia(draft)) assetAccess.requireRead(tenant,project);
        return new Version(id,number,row.getContentDigest(),row.getAuthorId(),draft);
    }
    public List<Version> versions(String tenant,String project,UUID id) {
        access.requireRead(tenant,project);
        return db.select(STORYBOARD_VERSION.VERSION).from(STORYBOARD_VERSION)
                .where(STORYBOARD_VERSION.TENANT_ID.eq(tenant).and(STORYBOARD_VERSION.PROJECT_ID.eq(project))
                        .and(STORYBOARD_VERSION.BOARD_ID.eq(id)))
                .orderBy(STORYBOARD_VERSION.VERSION).fetch(r->read(tenant,project,id,r.value1()));
    }
    void lockHead(String tenant, String project, UUID id) {
        access.requireWrite(tenant, project);
        if (db.select(STORYBOARD.CURRENT_VERSION).from(STORYBOARD)
                .where(key(tenant, project, id).and(STORYBOARD.ARCHIVED.isFalse()))
                .forUpdate().fetchOne() == null) throw missing();
    }

    public Version save(String tenant,String project,UUID id,int expected,StoryboardDraft draft) {
        var actor=access.requireWrite(tenant,project);
        if (draft==null) throw new IllegalArgumentException("Provide a storyboard draft");
        int next=Math.incrementExact(expected);
        var b=STORYBOARD; var v=STORYBOARD_VERSION;
        if (id==null) {
            if (expected!=0) throw conflict("New board must start at version one");
            id=UUID.randomUUID();
            db.insertInto(b,b.TENANT_ID,b.PROJECT_ID,b.BOARD_ID,b.CURRENT_VERSION).values(tenant,project,id,1).execute();
        } else {
            if (db.update(b).set(b.CURRENT_VERSION,next).where(key(tenant,project,id).and(b.CURRENT_VERSION.eq(expected)).and(b.ARCHIVED.isFalse())).execute()!=1)
                throw conflict("Board advanced or archived. Keep your edits and review the current version.");
        }
        for(var shot:draft.shots()) {
            if(shot.motionVersion()==null) continue;
            var manifest=cameras.manifest(tenant,project,shot.motionVersion());
            if(!manifest.motion().shotId().equals(shot.shotId()) ||
                    (shot.duration()!=null && !shot.duration().equals(manifest.motion().duration())))
                throw new IllegalArgumentException("motionVersion must match the shot identity and known duration");
        }
        for(var environment:draft.environments()) if(environment.surfaceScene()!=null)
            creativeVersions.read(tenant,project,ProjectCreativeVersions.Kind.SURFACE_SCENE,environment.surfaceScene(),SurfaceScene.class);
        draft=validateMedia(tenant,project,draft,expected==0?null:read(tenant,project,id,expected).draft());
        var hash=ProjectCreativeVersions.digest(List.of("storyboard.v1",draft));
        db.insertInto(v,v.TENANT_ID,v.PROJECT_ID,v.BOARD_ID,v.VERSION,v.CONTENT_DIGEST,v.AUTHOR_ID,v.DRAFT)
                .values(tenant,project,id,next,hash,actor.actorId(),encode(draft)).execute();
        return new Version(id,next,hash,actor.actorId(),draft);
    }
    public Summary archive(String tenant,String project,UUID id,int expected) {
        access.requireWrite(tenant,project);
        if (db.update(STORYBOARD).set(STORYBOARD.ARCHIVED,true).where(key(tenant,project,id).and(STORYBOARD.CURRENT_VERSION.eq(expected))).execute()!=1)
            throw conflict("Refresh the board before archiving");
        return new Summary(id,expected,read(tenant,project,id,expected).draft().title(),true);
    }
    Version forAdoption(String tenant,String project,Pin pin,boolean completed) {
        access.requireRead(tenant,project);
        var board=db.selectFrom(STORYBOARD).where(key(tenant,project,pin.boardId())).forShare().fetchOptional().orElseThrow(StoryboardLibrary::missing);
        if (!completed && (board.getArchived() || pin.mode()==SelectionMode.CURRENT && board.getCurrentVersion()!=pin.version()))
            throw conflict("Planning version changed or archived. Reload and review the intended version.");
        var version=read(tenant,project,pin.boardId(),pin.version());
        if (!pin.contentDigest().equals(version.contentDigest())) throw conflict("Mismatched board digest");
        return version;
    }
    void validateCurrentSourceMark(String tenant,String project,Candidate candidate) {
        if(candidate.sourceMark()==null)return;
        var mark=sourceInterest.read(tenant,project,candidate.sourceMark());
        var current=creativeVersions.heads(tenant,project,ProjectCreativeVersions.Kind.SOURCE_MARK).stream()
                .filter(entry->entry.pin().assetId().equals(candidate.sourceMark().assetId())).findFirst()
                .orElseThrow(()->conflict("Reviewed source mark is no longer current"));
        var exactSource=new Source(mark.source().artifactId(),mark.source().contentDigest(),mark.source().streamId());
        if(!current.pin().equals(candidate.sourceMark())||mark.decision()!=SourceInterest.Decision.INTEREST
                ||!candidate.source().equals(exactSource)||!candidate.usable().start().equals(mark.start())
                ||!candidate.usable().end().equals(mark.end()))
            throw conflict("Reviewed source mark changed. Rebind the candidate to the current mark before adoption.");
    }
    public ResolvedShot describe(String tenant,String project,UUID board,int number,String shotId) {
        var v=read(tenant,project,board,number);
        var intent=v.draft().shots().stream().filter(s -> s.shotId().equals(shotId)).findFirst().orElseThrow(StoryboardLibrary::missing);
        var candidates=v.draft().alternatives(intent);
        var evidence=candidates.stream().map(c -> {
            var p=c.production();
            return new CandidateEvidence(c.id(),c.version(),c.source(),c.usable(),p==null?null:p.renditionPass(),p==null?null:p.cameraVersion(),
                    p==null || p.deliveryRunId()==null?List.of():List.of(p.deliveryRunId()),c.observedPlacement(),c.sourceMark(),c.occurrenceId(),
                    p==null?null:p.generation());
        }).toList();
        var occurrences=v.draft().cards().stream().filter(c -> shotId.equals(c.shotId())).toList();
        String cameraVersion=intent.motionVersion()==null?intent.cameraVersion():cameras.manifest(tenant,project,intent.motionVersion()).manifestDigest();
        return new ResolvedShot("resolved-shot.v1",board,number,v.contentDigest(),shotId,intent.version(),cameraVersion,intent,
                intent.constraints().stream().map(c -> new Requirement(c.key(),c.value(),c.priority(),Fidelity.UNKNOWN)).toList(),evidence,occurrences,
                v.draft().environments().stream().filter(e -> occurrences.stream().anyMatch(c -> e.id().equals(c.environmentId()))).toList(),
                v.draft().scenes().stream().filter(scene->occurrences.stream().anyMatch(c->scene.id().equals(c.sceneId()))).toList());
    }
    @Transactional(readOnly=true,isolation=org.springframework.transaction.annotation.Isolation.REPEATABLE_READ)
    public CameraLibrary.Impact cameraImpact(String tenant,String project,com.example.platform.artifact.contract.CameraMotion.CameraPin pin) {
        var motions=cameras.motionsUsing(tenant,project,pin);
        var dependencies=new ArrayList<CameraLibrary.Dependency>();
        for(var row:list(tenant,project)) {
            if(row.archived()) continue;
            var board=read(tenant,project,row.boardId(),row.currentVersion());
            for(var shot:board.draft().shots()) if(shot.motionVersion()!=null && motions.contains(shot.motionVersion())) {
                dependencies.add(new CameraLibrary.Dependency(board.boardId(),board.version(),board.contentDigest(),shot.shotId(),shot.version(),shot.motionVersion()));
            }
        }
        return new CameraLibrary.Impact(pin,motions,dependencies);
    }
    void validateReference(String tenant,String project,Source source) {
        var info=source(tenant,project,source);
        if (info.streams().stream().noneMatch(s -> s.streamId().equals(source.streamId()) && s.stillImage()))
            throw new IllegalArgumentException("Choose a verified still image for the visual reference");
    }
    void verifyPicture(String tenant,String project,Source pin,Window range) {
        var info=source(tenant,project,pin);
        if (info.streams().stream().noneMatch(s -> s.streamId().equals(pin.streamId()) && s.kind()==ArtifactSourceFacts.Kind.VIDEO && !s.stillImage()))
            throw new IllegalArgumentException("Choose a timed picture stream for this candidate");
        info.videoIssue(pin.streamId(),MediaTime.parse(range.start()),MediaTime.parse(range.end()),false)
                .ifPresent(issue -> { throw new IllegalArgumentException(issue.message()); });
    }
    private ArtifactSourceFacts source(String tenant,String project,Source pin) {
        assetAccess.requireRead(tenant,project);
        return facts.findForVideoPlayback(tenant,project,new ArtifactId(pin.artifactId()),ContentDigest.sha256(pin.contentDigest()))
                .orElseThrow(StoryboardLibrary::missing);
    }
    private static boolean hasMedia(StoryboardDraft draft) {
        return !draft.candidates().isEmpty() || draft.cards().stream().anyMatch(c -> c.reference()!=null || c.panels().stream().anyMatch(p -> p.reference()!=null))
                || draft.shots().stream().anyMatch(s -> !s.references().isEmpty());
    }
    private StoryboardDraft validateMedia(String tenant,String project,StoryboardDraft draft,StoryboardDraft previous) {
        var refs=new HashSet<Source>();
        draft.cards().forEach(c -> { if(c.reference()!=null) refs.add(c.reference());
            c.panels().stream().map(Panel::reference).filter(Objects::nonNull).forEach(refs::add); });
        draft.shots().forEach(s -> refs.addAll(s.references()));
        refs.forEach(s -> validateReference(tenant,project,s));
        for(var card:draft.cards()) if(card.referenceProduction()!=null) {
            var production=card.referenceProduction();var source=card.reference();
            if(production.deliveryRunId()==null||production.generation()==null)
                throw new IllegalArgumentException("Generated still references must retain the admitted run and request");
            var exact=new com.example.platform.workflow.ShotProduction.Pin(source.artifactId(),source.contentDigest(),source.streamId());
            var delivery=deliveries.list(tenant,project,production.deliveryRunId()).stream()
                    .filter(d->production.deliveryRunId().equals(d.runId())&&exact.equals(d.proposed())).findFirst()
                    .orElseThrow(()->new IllegalArgumentException("Generated still provenance does not deliver this exact pinned image"));
            if(!production.generation().equals(delivery.request().generation()))
                throw new IllegalArgumentException("Generated still request differs from its admitted run");
        }
        var shots=StoryboardDraft.index(draft.shots(),Intent::shotId);
        var old=previous==null?Map.<UUID,Candidate>of():StoryboardDraft.index(previous.candidates(),Candidate::id);
        var pinned=new ArrayList<Candidate>();
        for (var c:draft.candidates()) {
            verifyPicture(tenant,project,c.source(),c.usable());
            if (c.equals(old.get(c.id()))) { pinned.add(c); continue; }
            if (!shots.get(c.shotId()).version().equals(c.intentVersion())) throw new IllegalArgumentException("Pin a changed candidate to the current creative intent");
            var source=c.source();
            var observedClip=c.observedPlacement();
            if(observedClip!=null) {
                var doc=StoryboardLibrary.document(documents,tenant,project,observedClip.revisionId(),observedClip.revisionDigest());
                boolean found=doc.getTracks().stream().filter(t->t.type()==com.example.platform.timeline.canonical.TrackType.VIDEO)
                        .flatMap(t->t.clips().stream()).anyMatch(clip->clip.getClipId().value().equals(observedClip.clipId())
                        && source.artifactId().equals(clip.getArtifactId()) && source.contentDigest().equals(clip.getContentDigest())
                        && source.streamId().equals(clip.getMediaStreamId()));
                if(!found) throw new IllegalArgumentException("Observed placement does not use this exact source in the selected revision");
            }
            var rendition=facts.shotRendition(tenant,project,new ArtifactId(source.artifactId()),ContentDigest.sha256(source.contentDigest()));
            var motion=shots.get(c.shotId()).motionVersion();
            var cameraSource=rendition.map(ShotRendition::cameraSource);
            if(motion!=null && cameraSource.isPresent() && !motion.equals(cameraSource.get().motionVersion()))
                throw new IllegalArgumentException("Produced camera revision differs from the saved shot motion");
            var supplied=c.production();
            String runId=supplied==null?null:supplied.deliveryRunId();
            ShotDeliveries.Delivery delivered=null;
            if (runId!=null) {
                var pin=new com.example.platform.workflow.ShotProduction.Pin(source.artifactId(),source.contentDigest(),source.streamId());
                delivered=deliveries.list(tenant,project,runId).stream()
                        .filter(d -> runId.equals(d.runId()) && pin.equals(d.proposed())).findFirst()
                        .orElseThrow(()->new IllegalArgumentException("Delivery does not identify this exact source version and stream"));
            }
            var generation=delivered==null?null:delivered.request().generation();
            if(supplied!=null&&supplied.generation()!=null&&!Objects.equals(supplied.generation(),generation))
                throw new IllegalArgumentException("Generation evidence differs from the pinned delivered run");
            if(supplied!=null&&supplied.generation()!=null&&runId==null)
                throw new IllegalArgumentException("Generated candidates must retain their delivered run identity");
            var observed=new Production(runId,rendition.map(r->r.pass().name()).orElse(null),
                    rendition.map(r->r.shotVersion()).orElse(null),generation);
            if(supplied!=null && (supplied.cameraVersion()!=null && !Objects.equals(supplied.cameraVersion(),observed.cameraVersion())
                    || supplied.renditionPass()!=null && !Objects.equals(supplied.renditionPass(),observed.renditionPass())))
                throw new IllegalArgumentException("Rendition metadata differs from the source authority");
            if(c.sourceMark()!=null) {
                var mark=sourceInterest.read(tenant,project,c.sourceMark());
                var exactSource=new Source(mark.source().artifactId(),mark.source().contentDigest(),mark.source().streamId());
                if(mark.decision()!=SourceInterest.Decision.INTEREST||!source.equals(exactSource)
                        ||!c.usable().start().equals(mark.start())||!c.usable().end().equals(mark.end()))
                    throw new IllegalArgumentException("Candidate must preserve the selected interest mark, exact source and interval");
            }
            pinned.add(new Candidate(c.id(),c.shotId(),c.intentVersion(),source,c.usable(),c.label(),
                    runId==null && rendition.isEmpty()?null:observed,observedClip,c.sourceMark(),c.occurrenceId()));
        }
        return new StoryboardDraft(draft.title(),draft.script(),draft.scenes(),draft.shots(),pinned,draft.cards(),draft.environments());
    }
    private static Condition key(String tenant,String project,UUID id) {
        var b=STORYBOARD;
        return b.TENANT_ID.eq(tenant).and(b.PROJECT_ID.eq(project)).and(b.BOARD_ID.eq(id));
    }
    private StoryboardDraft decode(JSONB data) {
        try { return json.readValue(data.data(),StoryboardDraft.class); }
        catch (JsonProcessingException e) { throw new IllegalStateException("Unreadable storyboard version",e); }
    }
    private JSONB encode(StoryboardDraft value) {
        try { return JSONB.valueOf(json.writeValueAsString(value)); }
        catch (JsonProcessingException e) { throw new IllegalStateException("Cannot encode storyboard",e); }
    }
    static TimelineDocument document(TimelineRevisionCommands revisions,String tenant,String project,String revisionId,String hash) {
        var revision = revisions.findById(tenant,revisionId);
        if (revision == null || !revisionId.equals(revision.revisionId()) || !project.equals(revision.productId())) throw missing();
        if (!revision.semanticContext().timelineContentDigest().equals(hash)) throw conflict("Revision content pin changed");
        return revisions.findPayloadDocument(tenant,revisionId).orElseThrow(StoryboardLibrary::missing);
    }

    static ResponseStatusException missing() { return new ResponseStatusException(HttpStatus.NOT_FOUND,"Project board, version or pinned source unavailable"); }
    static ResponseStatusException conflict(String message) { return new ResponseStatusException(HttpStatus.CONFLICT,message); }
}
