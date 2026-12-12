package com.example.platform.web.render;

import com.example.platform.operation.application.TimelineBatchCommand;
import com.example.platform.operation.application.TimelineOperationStep;
import com.example.platform.operation.application.CreativeRecipeDefinition.Binding;
import com.example.platform.shared.time.MediaTime;
import com.example.platform.timeline.canonical.TimelineDocument;
import com.example.platform.timeline.canonical.TrackType;
import com.example.platform.web.render.StoryboardDraft.*;
import java.util.*;

/** An explicit selection against a saved board. The result is ordinary canonical Operations. */
public record StoryboardAdoption(StoryboardLibrary.Pin board,String trackId,String timelineStart,
                                 String audioTrackId,List<Choice> selections,List<UUID> omitted) {
    @io.swagger.v3.oas.annotations.media.Schema(name="StoryboardChoice")
    public record Choice(UUID occurrenceId,UUID candidateId,String candidateVersion,Window trim,
                         String audioStreamId,Binding replace) {
        public Choice {
            if (occurrenceId==null || candidateId==null || candidateVersion==null || !candidateVersion.matches("[0-9a-f]{64}") || trim==null)
                throw new IllegalArgumentException("Select an occurrence, exact candidate and source window");
        }
    }
    public StoryboardAdoption {
        if (board==null || trackId==null || trackId.isBlank() || trackId.length()>64 || selections==null || selections.isEmpty()
                || selections.stream().anyMatch(Objects::isNull) || omitted==null || omitted.stream().anyMatch(Objects::isNull))
            throw new IllegalArgumentException("Choose a destination, ordered occurrences and explicit omissions");
        timelineStart=StoryboardDraft.seconds(timelineStart).toString(); selections=List.copyOf(selections); omitted=List.copyOf(omitted);
        boolean replacing=selections.getFirst().replace()!=null;
        if (replacing) {
            var ids=new HashSet<String>();
            for (var c:selections) if (c.replace()==null || c.replace().clipId()==null || !ids.add(c.replace().clipId()) || c.audioStreamId()!=null)
                throw new IllegalArgumentException("Choose each existing picture placement once and preserve independent sound");
        } else {
            StoryboardDraft.index(selections,Choice::occurrenceId);
            if (selections.stream().anyMatch(c -> c.replace()!=null)) throw new IllegalArgumentException("Review assembly and replacement separately");
        }
        if (new HashSet<>(omitted).size()!=omitted.size()) throw new IllegalArgumentException("Duplicate omitted occurrence");
        if (replacing && audioTrackId!=null)
            throw new IllegalArgumentException("Replace one picture and preserve independent sound");
    }
    @io.swagger.v3.oas.annotations.media.Schema(name="StoryboardPlacement")
    public record Placement(UUID occurrenceId,String shotId,String intentVersion,UUID candidateId,String candidateVersion,
                            String clipId,String trackId,Window source,Window placement,String audioClipId) {}
    @io.swagger.v3.oas.annotations.media.Schema(name="StoryboardAssembly")
    public record Assembly(List<TimelineOperationStep> steps,List<Placement> placements) {}
    public static String clipId(UUID proposal,UUID occurrence,boolean audio) {
        return (audio?"audio-":"shot-")+UUID.nameUUIDFromBytes((proposal+"/"+occurrence).getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }
    Assembly resolve(String tenant,String project,StoryboardLibrary library,StoryboardDraft draft,TimelineDocument timeline,UUID proposal) {
        return resolve(tenant,project,library,draft,timeline,proposal,false);
    }
    Assembly resolve(String tenant,String project,StoryboardLibrary library,StoryboardDraft draft,TimelineDocument timeline,UUID proposal,boolean completed) {
        var cards=StoryboardDraft.index(draft.cards(),Card::id);
        var shots=StoryboardDraft.index(draft.shots(),Intent::shotId);
        var options=StoryboardDraft.index(draft.candidates(),Candidate::id);
        var selected=selections.stream().map(Choice::occurrenceId).collect(java.util.stream.Collectors.toSet());
        var excluded=draft.cards().stream().map(Card::id).filter(id -> !selected.contains(id)).toList();
        if (!excluded.equals(omitted)) throw new IllegalArgumentException("Review the exact omitted cards in board order");
        var track=timeline.getTracks().stream().filter(t -> t.trackId().equals(trackId) && t.type()==TrackType.VIDEO)
                .findFirst().orElseThrow(() -> new IllegalArgumentException("Select an existing picture track"));
        if (selections.getFirst().replace()==null && !track.clips().isEmpty())
            throw new IllegalArgumentException("Assembly requires an empty destination picture track");
        boolean withAudio=selections.stream().anyMatch(c -> c.audioStreamId()!=null);
        if (withAudio != (audioTrackId!=null) || withAudio && timeline.getTracks().stream().noneMatch(t ->
                t.trackId().equals(audioTrackId) && t.type()==TrackType.AUDIO && t.clips().isEmpty()))
            throw new IllegalArgumentException("Select an empty independent audio track for the requested audio streams");
        var steps=new ArrayList<TimelineOperationStep>(); var uses=new ArrayList<Placement>();
        var clock=MediaTime.parse(timelineStart);
        for (var choice:selections) {
            var id=choice.occurrenceId(); var card=cards.get(id); var candidate=options.get(choice.candidateId());
            if (card==null || card.shotId()==null || card.plannedDuration()==null || candidate==null)
                throw new IllegalArgumentException("Unresolved occurrence "+id+": select a shot, candidate and duration");
            var intent=shots.get(card.shotId());
            if (!candidate.shotId().equals(intent.shotId()) || !candidate.intentVersion().equals(intent.version())
                    || !candidate.version().equals(choice.candidateVersion())) throw new IllegalArgumentException("Candidate version differs on "+id);
            if(candidate.occurrenceId()!=null&&!candidate.occurrenceId().equals(id))
                throw new IllegalArgumentException("Candidate is pinned to another storyboard occurrence: "+id);
            if(!completed&&candidate.sourceMark()!=null)library.validateCurrentSourceMark(tenant,project,candidate);
            if (!choice.trim().duration().equals(card.plannedDuration()) ||
                    MediaTime.parse(choice.trim().start()).isLessThan(MediaTime.parse(candidate.usable().start())) ||
                    MediaTime.parse(choice.trim().end()).isGreaterThan(MediaTime.parse(candidate.usable().end())))
                throw new IllegalArgumentException("Review planned duration and verified source coverage on "+id);
            if (card.reference()!=null) library.validateReference(tenant,project,card.reference());
            card.panels().stream().map(StoryboardDraft.Panel::reference).filter(Objects::nonNull).forEach(s -> library.validateReference(tenant,project,s));
            intent.references().forEach(source -> library.validateReference(tenant,project,source));
            var pin=candidate.source();
            library.verifyPicture(tenant,project,pin,choice.trim());
            String clip=clipId(proposal,id,false),audio=null;
            String destination=trackId;
            var end=clock.add(MediaTime.parse(card.plannedDuration()));
            if (choice.replace()==null) {
                steps.add(add(trackId,clip,pin,choice.trim(),clock,end));
                if (choice.audioStreamId()!=null) {
                    audio=clipId(proposal,id,true);
                    steps.add(add(audioTrackId,audio,new Source(pin.artifactId(),pin.contentDigest(),choice.audioStreamId()),choice.trim(),clock,end));
                }
            } else {
                var old=choice.replace();
                var destinationTrack=timeline.getTracks().stream().filter(t -> t.type()==TrackType.VIDEO && t.clips().stream().anyMatch(c -> c.getClipId().value().equals(old.clipId()))).findFirst()
                        .orElseThrow(() -> new IllegalArgumentException("Placement unavailable on occurrence "+id));
                destination=destinationTrack.trackId();
                var existing=destinationTrack.clips().stream().filter(c -> c.getClipId().value().equals(old.clipId())).findFirst()
                        .orElseThrow(() -> new IllegalArgumentException("Selected placement unavailable"));
                if (steps.isEmpty() && (!destination.equals(trackId) || !existing.getStartTime().equals(clock)))
                    throw new IllegalArgumentException("Refresh the first selected destination");
                clock=existing.getStartTime(); end=clock.add(MediaTime.parse(card.plannedDuration()));
                if (!existing.getEndTime().equals(end))
                    throw new IllegalArgumentException("Replacement must preserve the selected placement interval");
                clip=old.clipId();
                steps.add(new TimelineOperationStep("timeline.clip.picture-source.replace","1.0",new TimelineBatchCommand.Target(clip,null,null,null,null),
                        Map.of("fromArtifactId",old.artifactId(),"fromContentDigest",old.contentDigest(),"fromStreamId",old.streamId(),
                                "artifactId",pin.artifactId(),"contentDigest",pin.contentDigest(),"mediaStreamId",pin.streamId(),"sourceStart",choice.trim().start()),null));
            }
            uses.add(new Placement(id,intent.shotId(),intent.version(),candidate.id(),candidate.version(),clip,destination,choice.trim(),
                    new Window(clock.toString(),end.toString()),audio));
            clock=end;
        }
        return new Assembly(List.copyOf(steps),List.copyOf(uses));
    }
    private static TimelineOperationStep add(String track,String clip,Source pin,Window source,MediaTime start,MediaTime end) {
        var params=new LinkedHashMap<String,Object>();
        params.put("trackId",track); params.put("clipId",clip); params.put("mediaAssetId",pin.artifactId());
        params.put("artifactId",pin.artifactId()); params.put("contentDigest",pin.contentDigest()); params.put("mediaStreamId",pin.streamId());
        params.put("sourceStart",source.start()); params.put("sourceEnd",source.end()); params.put("timelineStart",start.toString());
        params.put("timelineEnd",end.toString()); params.put("rateNumerator",1); params.put("rateDenominator",1);
        return new TimelineOperationStep("timeline.media-clip.add","1.0",null,Map.copyOf(params),null);
    }
}
