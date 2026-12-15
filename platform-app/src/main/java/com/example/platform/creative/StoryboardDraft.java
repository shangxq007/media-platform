package com.example.platform.creative;

import com.example.platform.artifact.contract.CreativeAsset;
import com.example.platform.artifact.contract.ShotRendition;
import com.example.platform.operation.application.CreativeRecipeDefinition;
import com.example.platform.shared.time.MediaTime;
import com.fasterxml.jackson.annotation.JsonInclude;
import java.util.*;
import java.util.function.Function;

/** Ordered project planning snapshot. Content identities exclude unrelated project text and card order. */
public record StoryboardDraft(String title, String script, List<Scene> scenes, List<Intent> shots,
                              List<Candidate> candidates, List<Card> cards, List<Environment> environments) {
    @io.swagger.v3.oas.annotations.media.Schema(name="StoryboardScene")
    public record Scene(UUID id, String title, String text) {
        public Scene { require(id,"scene identity"); title=text(title,180); text=text(text,64000); }
        private static String text(String input,int limit) { return StoryboardDraft.text(input,limit); }
    }
    /** Named spatial setting in this immutable planning snapshot. One setting may serve many narrative scenes. */
    @io.swagger.v3.oas.annotations.media.Schema(name="StoryboardEnvironment")
    public record Environment(UUID id,String name,String description,
                              @JsonInclude(JsonInclude.Include.NON_NULL) CreativeAsset.Pin surfaceScene) {
        public Environment(UUID id,String name,String description){this(id,name,description,null);}
        public Environment { require(id,"environment identity"); name=text(name,180); description=text(description,8000); }
    }
    @io.swagger.v3.oas.annotations.media.Schema(name="StoryboardSource")
    public record Source(String artifactId,String contentDigest,String streamId) {
        public Source {
            if (artifactId==null || artifactId.isBlank() || artifactId.length()>256 || streamId==null || streamId.isBlank()
                    || streamId.length()>256 || contentDigest==null || !contentDigest.matches("[0-9a-f]{64}"))
                throw invalid("Supply the exact artifact, SHA-256 and stream identity");
        }
    }
    public enum Priority { REQUIRED, PREFERRED }
    public enum Fidelity { EXACT, APPROXIMATE, UNSUPPORTED, UNKNOWN }
    @io.swagger.v3.oas.annotations.media.Schema(name="StoryboardConstraint")
    public record Constraint(String key,Priority priority,String value) {
        public Constraint {
            key=text(key,96); value=text(value,1000); require(priority,"constraint priority");
            if (key.isBlank() || value.isBlank()) throw invalid("Provide a constraint name and value");
        }
    }
    @io.swagger.v3.oas.annotations.media.Schema(name="StoryboardIntent")
    public record Intent(String shotId,String subject,String action,String framing,String motion,String duration,
                         List<String> keywords,List<Source> references,List<Constraint> constraints,ShotRendition.Intent camera,
                         @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
                         com.example.platform.artifact.contract.CameraMotion.CameraPin motionVersion) {
        public Intent(String shotId,String subject,String action,String framing,String motion,String duration,
                      List<String> keywords,List<Source> references,List<Constraint> constraints,ShotRendition.Intent camera) {
            this(shotId,subject,action,framing,motion,duration,keywords,references,constraints,camera,null);
        }
        public Intent {
            if (shotId==null || !shotId.matches("[a-zA-Z0-9][a-zA-Z0-9._-]{0,79}")) throw invalid("Invalid shot identity");
            subject=text(subject,4000); action=text(action,4000); framing=text(framing,4000); motion=text(motion,4000);
            duration=duration==null?null:positive(duration); keywords=list(keywords,128); keywords.forEach(k -> text(k,100));
            references=list(references,128); constraints=list(constraints,128); index(constraints,Constraint::key);
            if (camera!=null && motionVersion!=null) throw invalid("Select one authored camera version");
            if (camera!=null && !shotId.equals(camera.shotId())) throw invalid("Camera and creative shot identities differ");
        }
        public String version() { return CreativeRecipeDefinition.digest(List.of("creative-shot-intent.v1",this)); }
        public String cameraVersion() { return camera==null?null:new ShotRendition(camera, ShotRendition.Pass.PREVIS).shotVersion(); }
    }
    @io.swagger.v3.oas.annotations.media.Schema(name="StoryboardWindow")
    public record Window(String start,String end) {
        public Window {
            start=seconds(start).toString(); end=seconds(end).toString();
            if (MediaTime.parse(start).isLessThan(MediaTime.ZERO)) throw invalid("Negative source start");
            if (!MediaTime.parse(end).isGreaterThan(MediaTime.parse(start))) throw invalid("Source window must be nonempty");
        }
        public String duration() { return MediaTime.parse(end).subtract(MediaTime.parse(start)).toString(); }
    }
    /** Evidence captured from the scoped rendition and delivery authorities when a binding is authored. */
    public record ObservedPlacement(String revisionId,String revisionDigest,String clipId) {
        public ObservedPlacement {
            for (var value:new String[]{revisionId,revisionDigest,clipId})
                if (value==null || value.isBlank() || value.length()>256) throw invalid("Pin an exact observed revision and clip");
        }
    }
    @io.swagger.v3.oas.annotations.media.Schema(name="StoryboardProduction")
    public record Production(String deliveryRunId,String renditionPass,String cameraVersion,
                             @JsonInclude(JsonInclude.Include.NON_NULL) com.example.platform.workflow.Generation.PublicProduction generation) {
        public Production(String deliveryRunId,String renditionPass,String cameraVersion) {
            this(deliveryRunId,renditionPass,cameraVersion,null);
        }
    }
    @io.swagger.v3.oas.annotations.media.Schema(name="StoryboardCandidate")
    public record Candidate(UUID id,String shotId,String intentVersion,Source source,Window usable,String label,Production production,
                            ObservedPlacement observedPlacement,
                            @JsonInclude(JsonInclude.Include.NON_NULL) CreativeAsset.Pin sourceMark,
                            @JsonInclude(JsonInclude.Include.NON_NULL) UUID occurrenceId) {
        public Candidate(UUID id,String shotId,String intentVersion,Source source,Window usable,String label,
                         Production production,ObservedPlacement observedPlacement) {
            this(id,shotId,intentVersion,source,usable,label,production,observedPlacement,null,null);
        }
        public Candidate {
            require(id,"candidate identity"); require(shotId,"shot identity");require(source,"source");require(usable,"usable source interval");
            if (intentVersion==null || !intentVersion.matches("[0-9a-f]{64}")) throw invalid("Pin the creative intent version");
            label=text(label,180);
            if(sourceMark!=null&&occurrenceId==null)throw invalid("A marked source candidate must pin its intended occurrence");
        }
        public String version() { return CreativeRecipeDefinition.digest(List.of("shot-candidate.v1",this)); }
    }
    @io.swagger.v3.oas.annotations.media.Schema(name="StoryboardPanel")
    public record Panel(UUID id,String notes,Source reference,String localTime) {
        public Panel {
            require(id,"panel identity"); notes=text(notes,8000);
            if (localTime!=null) localTime=seconds(localTime).toString();
        }
    }
    @io.swagger.v3.oas.annotations.media.Schema(name="StoryboardCard")
    public record Card(UUID id,UUID sceneId,String shotId,String notes,String plannedDuration,Source reference,
                       UUID environmentId,List<Panel> panels,
                       @JsonInclude(JsonInclude.Include.NON_NULL) Production referenceProduction) {
        public Card(UUID id,UUID sceneId,String shotId,String notes,String plannedDuration,Source reference,
                    UUID environmentId,List<Panel> panels) {
            this(id,sceneId,shotId,notes,plannedDuration,reference,environmentId,panels,null);
        }
        public Card {
            require(id,"occurrence identity"); notes=text(notes,8000);
            plannedDuration=plannedDuration==null?null:positive(plannedDuration);
            panels=list(panels,256); index(panels,Panel::id);
            if(referenceProduction!=null&&reference==null)throw invalid("Generated reference provenance requires its exact pinned image");
            MediaTime previous=MediaTime.ZERO;
            for (Panel panel:panels) {
                if (panel.localTime()==null) continue;
                var t=MediaTime.parse(panel.localTime());
                if (previous.isGreaterThan(t) || plannedDuration!=null && t.isGreaterThan(MediaTime.parse(plannedDuration)))
                    throw invalid("Panel "+panel.id()+" must be in order within occurrence "+id);
                previous=t;
            }
        }
    }
    public StoryboardDraft {
        title=text(title,180); script=text(script,256000);
        scenes=list(scenes,512); shots=list(shots,1024); candidates=list(candidates,2048); cards=list(cards,2048);
        environments=list(environments,512); var environmentIds=index(environments,Environment::id);
        var sceneIds=index(scenes,Scene::id); var shotIds=index(shots,Intent::shotId);
        index(candidates,Candidate::id); var occurrences=index(cards,Card::id);
        for (var card:cards) {
            if (card.environmentId()!=null && !environmentIds.containsKey(card.environmentId())) throw invalid("Unknown spatial environment on occurrence "+card.id());
            if (card.sceneId()!=null && !sceneIds.containsKey(card.sceneId()) || card.shotId()!=null && !shotIds.containsKey(card.shotId()))
                throw invalid("Unknown scene or shot on occurrence "+card.id());
        }
        for (var c:candidates) {
            if (!shotIds.containsKey(c.shotId())) throw invalid("Unknown candidate shot");
            if(c.occurrenceId()!=null) {
                var occurrence=occurrences.get(c.occurrenceId());
                if(occurrence==null||!c.shotId().equals(occurrence.shotId()))
                    throw invalid("Candidate occurrence must belong to its selected shot");
            }
        }
    }
    public List<Candidate> alternatives(Intent intent) {
        return candidates.stream().filter(c -> c.shotId().equals(intent.shotId()) && c.intentVersion().equals(intent.version())).toList();
    }
    static MediaTime seconds(String value) {
        if (value!=null && value.matches("[0-9]{1,18}")) return MediaTime.ofRational(Long.parseLong(value),1);
        return MediaTime.parse(value);
    }
    static String positive(String s) {
        var time=seconds(s); if (!time.isGreaterThan(MediaTime.ZERO)) throw invalid("Duration must be positive");
        return time.toString();
    }
    private static String text(String s,int limit) {
        if (s==null) return "";
        if (s.length()>limit || s.indexOf(0)>=0) throw invalid("Text exceeds the supported length or contains a null character");
        return s;
    }
    private static <T> List<T> list(List<T> items,int limit) {
        if (items==null) return List.of();
        if (items.size()>limit || items.stream().anyMatch(Objects::isNull)) throw invalid("Invalid list size or empty entry");
        return List.copyOf(items);
    }
    static <T,K> Map<K,T> index(List<T> items,Function<T,K> key) {
        var result=new LinkedHashMap<K,T>();
        for (T item:items) if (result.putIfAbsent(key.apply(item),item)!=null) throw invalid("Duplicate identity "+key.apply(item));
        return result;
    }
    static void require(Object o,String name) { if (o==null) throw invalid("Missing "+name); }
    static IllegalArgumentException invalid(String message) { return new IllegalArgumentException(message); }
}
