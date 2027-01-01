package com.example.platform.creative;

import com.example.platform.security.TimelineProjectAuthorizationService;
import com.example.platform.timeline.api.revision.TimelineRevisionCommands;
import com.example.platform.artifact.contract.CreativeAsset;
import com.example.platform.artifact.app.ArtifactProjectAuthorizationPort;
import com.example.platform.timeline.api.revision.TimelineRevisionQueries;
import com.example.platform.timeline.canonical.TimelineClip;
import com.example.platform.timeline.canonical.TrackType;
import com.example.platform.timeline.semantics.temporal.TemporalMapping;
import com.example.platform.timeline.semantics.temporal.ConstantRateTemporalMapping;
import com.example.platform.timeline.semantics.temporal.FreezeTemporalMapping;
import com.example.platform.timeline.semantics.temporal.PlaybackDirection;
import com.example.platform.timeline.semantics.clip.MediaClip;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.*;
import java.util.regex.Pattern;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

/** A projection over revision bytes, split/restore evidence, immutable proposal versions and accepted receipts. */
@Service
@Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
public class StoryboardUses {
    @io.swagger.v3.oas.annotations.media.Schema(name="StoryboardUse")
    public record Use(String revisionId,String trackId,String clipId,String status,UUID proposalId,int proposalVersion,
                      StoryboardLibrary.Pin board,UUID occurrenceId,String shotId,String intentVersion,UUID candidateId,
                      String candidateVersion,CreativeAsset.Pin sourceMark,SourceInterest.QueryEvidence queryEvidence,
                      com.example.platform.workflow.Generation.PublicProduction generation,
                      StoryboardDraft.Window originalSource,StoryboardDraft.Window currentSource,
                      String adoptionRevision,String batchDigest,StoryboardDraft.Source adoptedSource,String adoptedClipId) {}
    public enum OccurrenceBinding { BOUND, UNASSIGNED, REMOVED }
    public enum CandidateChange { ARRIVED, REVISED, NEWLY_RELEVANT, RETAINED }
    public record CurrentAlternative(UUID id,String version,CandidateChange change) {}
    @io.swagger.v3.oas.annotations.media.Schema(name="StoryboardImpact")
    public record Impact(int currentBoardVersion,String currentBoardDigest,OccurrenceBinding currentBinding,String currentShotId,
                         String currentIntentVersion,String latestAdoptedShotVersion,List<CurrentAlternative> availableCandidates,List<String> changes,
                         List<UUID> additionalCandidates,String currentCandidateVersion,StoryboardDraft.Source currentCandidateSource,String review,String mediaFeasibility) {}
    public record Association(UUID boardId,int boardVersion,String boardDigest,String shotId,String intentVersion,UUID candidateId,
                              String candidateVersion,UUID occurrenceId,CreativeAsset.Pin sourceMark,
                              SourceInterest.QueryEvidence queryEvidence,
                              com.example.platform.workflow.Generation.PublicProduction generation) {}
    /** Convert exact times once so the HTTP and MCP serializers receive the same scalar. */
    public sealed interface TraceMapping permits RateMapping, HoldMapping {
        static TraceMapping of(TemporalMapping mapping) {
            return switch (mapping) {
                case ConstantRateTemporalMapping rate -> new RateMapping("CONSTANT_RATE",rate.rate(),rate.direction());
                case FreezeTemporalMapping hold -> new HoldMapping("FREEZE",hold.sourcePosition().toString());
            };
        }
    }
    public record RateMapping(String kind,MediaClip.Rational rate,PlaybackDirection direction) implements TraceMapping {}
    public record HoldMapping(String kind,String sourcePosition) implements TraceMapping {}
    @io.swagger.v3.oas.annotations.media.Schema(name="StoryboardPlacementTrace")
    public record PlacementTrace(String trackId,String clipId,String membership,String lineage,String artifactId,String sourceDigest,
                                 String streamId,StoryboardDraft.Window sourceRange,StoryboardDraft.Window placement,
                                 @io.swagger.v3.oas.annotations.media.Schema(implementation=TemporalMapping.class) TraceMapping mapping,Use adoption,Impact impact,List<Association> laterAssociations) {}
    @io.swagger.v3.oas.annotations.media.Schema(name="StoryboardTrace")
    public record Trace(String projectId,String revisionId,String revisionDigest,List<PlacementTrace> pictures) {}
    private final TimelineRevisionQueries revisions;
    private final TimelineProjectAuthorizationService auth;
    private final ArtifactProjectAuthorizationPort assets;
    private final TimelineRevisionCommands documents;
    private final CreativeProposalService proposals;
    private final StoryboardLibrary boards;
    private final SourceInterest sourceInterest;
    private final ObjectMapper json;
    private static final Pattern COMMAND=Pattern.compile("p-([0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12})-([1-9][0-9]{0,8})");
    public StoryboardUses(TimelineRevisionQueries revisions,TimelineProjectAuthorizationService auth,ArtifactProjectAuthorizationPort assets,
                          TimelineRevisionCommands documents,CreativeProposalService proposals,StoryboardLibrary boards,
                          SourceInterest sourceInterest,ObjectMapper json) {
        this.revisions=revisions;this.auth=auth;this.assets=assets;this.documents=documents;this.proposals=proposals;this.boards=boards;
        this.sourceInterest=sourceInterest;this.json=json;
    }
    private record Location(String track,TimelineClip clip) {}
    public List<Use> at(String tenant,String project,String revision) {
        return trace(tenant,project,revision).pictures().stream().map(PlacementTrace::adoption).filter(Objects::nonNull).toList();
    }
    public Trace trace(String tenant,String project,String revision) {
        auth.requireRead(tenant,project);
        assets.requireRead(tenant,project);
        var requested=revisions.findById(project,tenant,revision).orElseThrow(StoryboardLibrary::missing);
        var current=locations(tenant,project,requested);
        var pending=new LinkedHashMap<String,String>();
        current.keySet().forEach(id -> pending.put(id,id));
        var proven=new HashMap<String,Use>();var uncertain=new HashSet<String>();
        var visited=new HashSet<String>();
        var row=requested;
        while (row!=null && !pending.isEmpty()) {
            if (!visited.add(row.id())) throw new IllegalStateException("Invalid revision ancestry");
            var loc=row==requested?current:locations(tenant,project,row);
            pending.entrySet().removeIf(e -> !loc.containsKey(e.getValue()));
            for (var e:pending.entrySet()) if (!sameSource(loc.get(e.getValue()).clip(),current.get(e.getKey()).clip())) uncertain.add(e.getKey());
            var change=row.changeSummaryJson()==null?json.createObjectNode():readChange(row.changeSummaryJson());
            var cmd=COMMAND.matcher(change.path("batchId").asText());
            if (cmd.matches()) {
                var id=UUID.fromString(cmd.group(1)); int number=Integer.parseInt(cmd.group(2));
                var saved=proposals.acceptedAt(tenant,project,id,number,row.id());
                if (saved.isPresent() && saved.get().draft().storyboard()!=null) {
                    var adoption=saved.get().draft().storyboard();
                    var b=boards.read(tenant,project,adoption.board().boardId(),adoption.board().version());
                    var all=StoryboardDraft.index(b.draft().candidates(),StoryboardDraft.Candidate::id);
                    var receipt=proposals.outcome(tenant,project,id).receipt();
                    for (var sel:adoption.selections()) {
                        var original=sel.replace()==null?StoryboardAdoption.clipId(id,sel.occurrenceId(),false):sel.replace().clipId();
                        var candidate=all.get(sel.candidateId());var pin=candidate.source();
                        for (var it=pending.entrySet().iterator();it.hasNext();) {
                            var e=it.next();if (!original.equals(e.getValue())) continue;
                            String clipId=e.getKey();var place=current.get(clipId);var clip=place.clip();
                            var trim=range(clip);boolean matches=pin.artifactId().equals(clip.getArtifactId()) && pin.streamId().equals(clip.getMediaStreamId())
                                    && pin.contentDigest().equals(clip.getContentDigest()) && !uncertain.contains(clipId);
                            String status=!matches?"SOURCE_CORRESPONDENCE_UNCERTAIN":!original.equals(clipId)?"SPLIT_DESCENDANT":
                                    trim.equals(sel.trim())?"PINNED_SOURCE":"EDITED_SOURCE_RANGE";
                            var sourceMark=candidate.sourceMark();
                            var queryEvidence=sourceMark==null?null:sourceInterest.read(tenant,project,sourceMark).queryEvidence();
                            proven.put(clipId,new Use(revision,place.track(),clipId,status,id,number,adoption.board(),sel.occurrenceId(),candidate.shotId(),
                                    candidate.intentVersion(),candidate.id(),candidate.version(),sourceMark,queryEvidence,
                                    candidate.production()==null?null:candidate.production().generation(),sel.trim(),trim,row.id(),receipt.batchDigest(),pin,original));
                            it.remove();
                        }
                    }
                }
            }
            // Reverse the ordered split steps, including a right descendant split again in this batch.
            var steps=change.path("steps");
            for(int i=steps.size()-1;i>=0;i--) {
                var split=steps.get(i).path("splitLineage");
                if(split.isObject()) pending.replaceAll((k,v)->v.equals(split.path("rightClipId").asText())?split.path("parentClipId").asText():v);
            }
            String previous=change.path("sourceRevisionId").asText(row.parentRevisionId());
            row=previous==null?null:revisions.findById(project,tenant,previous).orElseThrow(StoryboardLibrary::missing);
        }
        var heads=new LinkedHashMap<UUID,Integer>();
        boards.list(tenant,project).forEach(b -> heads.put(b.boardId(),b.currentVersion()));
        var versions=new HashMap<String,StoryboardLibrary.Version>();
        var associationMap=new HashMap<String,List<Association>>();
        for(var entry:heads.entrySet()) {
            var version=boards.read(tenant,project,entry.getKey(),entry.getValue());
            versions.put(version.boardId()+"/"+version.version(),version);
            for(var candidate:version.draft().candidates()) {
                var observed=candidate.observedPlacement();
                if(observed==null || !revision.equals(observed.revisionId()) || !requested.contentHash().equals(observed.revisionDigest())) continue;
                var location=current.get(observed.clipId());
                if(location!=null) associationMap.computeIfAbsent(observed.clipId(),key->new ArrayList<>()).add(new Association(
                        version.boardId(),version.version(),version.contentDigest(),candidate.shotId(),candidate.intentVersion(),candidate.id(),candidate.version(),
                        candidate.occurrenceId(),candidate.sourceMark(),candidate.sourceMark()==null?null:
                                sourceInterest.read(tenant,project,candidate.sourceMark()).queryEvidence(),
                        candidate.production()==null?null:candidate.production().generation()));
            }
        }
        var result=new ArrayList<PlacementTrace>();
        current.forEach((id,l)->{
            var use=proven.get(id);Impact impact=null;
            if(use!=null) {
                var board=use.board().boardId();
                java.util.function.IntFunction<StoryboardLibrary.Version> read=n->versions.computeIfAbsent(board+"/"+n,k->boards.read(tenant,project,board,n));
                impact=compare(use,read.apply(use.board().version()),read.apply(heads.get(board)));
            }
            var c=l.clip();
            result.add(new PlacementTrace(l.track(),id,"PRESENT",use==null?"NO_PROVEN_ADOPTION":
                    use.status().equals("SOURCE_CORRESPONDENCE_UNCERTAIN")?"HISTORICAL_ADOPTION_ONLY":"CONFIRMED",c.getArtifactId(),c.getContentDigest(),c.getMediaStreamId(),
                    range(c),new StoryboardDraft.Window(c.getStartTime().toString(),c.getEndTime().toString()),TraceMapping.of(c.getTemporalMapping()),use,impact,List.copyOf(associationMap.getOrDefault(id,List.of()))));
        });
        return new Trace(project,revision,requested.contentHash(),List.copyOf(result));
    }
    static Impact compare(Use use,StoryboardLibrary.Version before,StoryboardLibrary.Version now) {
        var a=before.draft();var b=now.draft();
        var previous=a.cards().stream().filter(c->c.id().equals(use.occurrenceId())).findFirst().orElseThrow();
        var next=b.cards().stream().filter(c->c.id().equals(use.occurrenceId())).findFirst().orElse(null);
        var currentShots=StoryboardDraft.index(b.shots(),StoryboardDraft.Intent::shotId);
        var adoptedShot=currentShots.get(use.shotId());
        var shot=next==null?null:currentShots.get(next.shotId());
        var binding=next==null?OccurrenceBinding.REMOVED:shot==null?OccurrenceBinding.UNASSIGNED:OccurrenceBinding.BOUND;
        var changes=new ArrayList<String>();
        if(adoptedShot==null) changes.add("SHOT_REMOVED");
        if(shot!=null) {
            var prior=a.shots().stream().filter(s->s.shotId().equals(shot.shotId())).findFirst();
            prior.ifPresent(intent->compareIntent(intent,shot,changes));
        }
        if(next==null)changes.add("OCCURRENCE_REMOVED");
        else {
            if(!Objects.equals(previous.shotId(),next.shotId())) changes.add("OCCURRENCE_INTENT_CHANGED");
            if(!previous.notes().equals(next.notes()))changes.add("OCCURRENCE_NOTES_CHANGED");
            if(!Objects.equals(previous.plannedDuration(),next.plannedDuration()))changes.add("PLANNED_DURATION_CHANGED");
            if(!Objects.equals(previous.reference(),next.reference()) || !previous.panels().equals(next.panels()))changes.add("PLANNING_PANELS_OR_REFERENCE_CHANGED");
            if(!Objects.equals(previous.sceneId(),next.sceneId()) || !Objects.equals(previous.environmentId(),next.environmentId())
                    || !Objects.equals(a.scenes().stream().filter(s->s.id().equals(previous.sceneId())).findFirst(),b.scenes().stream().filter(s->s.id().equals(next.sceneId())).findFirst())
                    || !Objects.equals(a.environments().stream().filter(v->v.id().equals(previous.environmentId())).findFirst(),b.environments().stream().filter(v->v.id().equals(next.environmentId())).findFirst())) changes.add("OCCURRENCE_CONTEXT_CHANGED");
            if(a.cards().indexOf(previous)!=b.cards().indexOf(next))changes.add("BOARD_POSITION_CHANGED");
        }
        var known=StoryboardDraft.index(a.candidates(),StoryboardDraft.Candidate::id);
        var alternatives=new ArrayList<CurrentAlternative>();
        if(shot!=null) for(var candidate:b.alternatives(shot)) {
            var prior=known.get(candidate.id());
            var change=prior==null?CandidateChange.ARRIVED:
                    !prior.equals(candidate)?CandidateChange.REVISED:
                    !shot.shotId().equals(use.shotId())||!shot.version().equals(use.intentVersion())?
                            CandidateChange.NEWLY_RELEVANT:CandidateChange.RETAINED;
            alternatives.add(new CurrentAlternative(candidate.id(),candidate.version(),change));
        }
        var added=alternatives.stream().filter(c->c.change()==CandidateChange.ARRIVED).map(CurrentAlternative::id).toList();
        var currentCandidate=b.candidates().stream().filter(c->c.id().equals(use.candidateId())).findFirst().orElse(null);
        if(currentCandidate==null) changes.add("CANDIDATE_REMOVED_FROM_PLAN");
        else if(!use.candidateVersion().equals(currentCandidate.version())) {
            var prior=known.get(use.candidateId());
            if(!prior.source().equals(currentCandidate.source()) || !prior.usable().equals(currentCandidate.usable())) changes.add("CANDIDATE_SOURCE_OR_WINDOW_CHANGED");
            if(!Objects.equals(prior.production(),currentCandidate.production())) changes.add("RECORDED_PRODUCTION_LINK_CHANGED");
            if(!prior.intentVersion().equals(currentCandidate.intentVersion())) changes.add("CANDIDATE_INTENT_LINK_CHANGED");
            if(!Objects.equals(prior.sourceMark(),currentCandidate.sourceMark())) changes.add("SOURCE_MARK_VERSION_CHANGED");
            if(!Objects.equals(prior.occurrenceId(),currentCandidate.occurrenceId())) changes.add("CANDIDATE_OCCURRENCE_CHANGED");
            if(!Objects.equals(prior.observedPlacement(),currentCandidate.observedPlacement())) changes.add("LATER_ASSOCIATION_CHANGED");
            if(!prior.label().equals(currentCandidate.label())) changes.add("CANDIDATE_LABEL_CHANGED");
        }
        if(changes.isEmpty() && alternatives.stream().allMatch(c->c.change()==CandidateChange.RETAINED) && !before.contentDigest().equals(now.contentDigest()))changes.add("OTHER_BOARD_CONTENT_CHANGED");
        boolean review=changes.stream().anyMatch(c->!c.equals("OTHER_BOARD_CONTENT_CHANGED")&&!c.equals("BOARD_POSITION_CHANGED")&&!c.equals("CANDIDATE_LABEL_CHANGED")&&!c.equals("OCCURRENCE_NOTES_CHANGED"));
        return new Impact(now.version(),now.contentDigest(),binding,shot==null?null:shot.shotId(),shot==null?null:shot.version(),
                adoptedShot==null?null:adoptedShot.version(),List.copyOf(alternatives),List.copyOf(changes),added,currentCandidate==null?null:currentCandidate.version(),currentCandidate==null?null:currentCandidate.source(),
                review?"REVIEW_CHANGED_PLAN":"KEEP_ADOPTED_VERSION","NOT_REMEASURED");
    }
    private static void compareIntent(StoryboardDraft.Intent before,StoryboardDraft.Intent current,List<String> changes) {
        if(before.version().equals(current.version()))return;
        int count=changes.size();
        if(!before.constraints().equals(current.constraints()))changes.add("CREATIVE_REQUIREMENTS_CHANGED");
        if(!before.references().equals(current.references()))changes.add("CREATIVE_REFERENCE_CHANGED");
        if(!Objects.equals(before.cameraVersion(),current.cameraVersion()))changes.add("CAMERA_DESCRIPTION_CHANGED");
        if(changes.size()==count)changes.add("CREATIVE_DESCRIPTION_CHANGED");
    }
    private static boolean sameSource(TimelineClip a,TimelineClip b) {
        return Objects.equals(a.getArtifactId(),b.getArtifactId()) && Objects.equals(a.getContentDigest(),b.getContentDigest()) && Objects.equals(a.getMediaStreamId(),b.getMediaStreamId());
    }
    private static StoryboardDraft.Window range(TimelineClip c) {
        return new StoryboardDraft.Window(c.getTrimStart().toString(),c.getTrimEnd().toString());
    }
    private JsonNode readChange(String value) {
        try { return json.readTree(value); }
        catch(com.fasterxml.jackson.core.JsonProcessingException e) { throw new IllegalStateException("Unreadable revision provenance",e); }
    }
    private Map<String,Location> locations(String tenant,String project,TimelineRevisionQueries.RevisionInfo revision) {
        var found=new LinkedHashMap<String,Location>();
        for (var track:StoryboardLibrary.document(documents,tenant,project,revision.id(),revision.contentHash()).getTracks())
            if (track.type()==TrackType.VIDEO) for (var clip:track.clips()) found.put(clip.getClipId().value(),new Location(track.trackId(),clip));
        return found;
    }
}
