package com.example.platform.creative;

import com.example.platform.security.TimelineProjectAuthorizationService;
import com.example.platform.artifact.contract.CameraMotion;
import com.example.platform.artifact.contract.CameraMotion.*;
import com.example.platform.operation.application.CreativeRecipeDefinition;
import com.example.platform.typedschema.jooq.generated.timeline.tables.records.CreativeAssetVersionRecord;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.*;
import org.jooq.Condition;
import org.jooq.DSLContext;
import org.jooq.JSONB;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import static com.example.platform.typedschema.jooq.generated.timeline.tables.CreativeAssetVersion.CREATIVE_ASSET_VERSION;

@Service
@Transactional
public class CameraLibrary {
    public enum Kind { CAMERA_SETUP, SHOT_MOTION }
    @io.swagger.v3.oas.annotations.media.Schema(name="CameraDefinition")
    public record Definition(String title, Setup cameraSetup, Motion shotMotion) {
        public Definition {
            if(title==null || title.isBlank() || title.length()>120) throw new IllegalArgumentException("title must have 1–120 characters");
            title=title.strip();
            if((cameraSetup==null)==(shotMotion==null)) throw new IllegalArgumentException("Specify one cameraSetup or shotMotion");
        }
        public Kind kind() { return cameraSetup==null?Kind.SHOT_MOTION:Kind.CAMERA_SETUP; }
    }
    @io.swagger.v3.oas.annotations.media.Schema(name="CameraAsset")
    public record Asset(CameraPin pin,Kind kind,boolean archived,String author,Definition definition) {}
    @io.swagger.v3.oas.annotations.media.Schema(name="CameraSummary")
    public record Summary(CameraPin pin,Kind kind,String title,boolean archived) {}
    @io.swagger.v3.oas.annotations.media.Schema(name="CameraManifest")
    public record Manifest(String evaluator,String convention,String projection,String clock,CameraPin motionVersion,CameraPin setupVersion,
                           Motion motion,Setup setup,Map<String,String> fidelity,String manifestDigest) {}
    @io.swagger.v3.oas.annotations.media.Schema(name="CameraEvaluation")
    public record Evaluation(String manifestDigest,CameraSample sample) {}
    @io.swagger.v3.oas.annotations.media.Schema(name="CameraDependency")
    public record Dependency(UUID boardId,int boardVersion,String boardDigest,String shotId,String intentVersion,CameraPin motion) {}
    @io.swagger.v3.oas.annotations.media.Schema(name="CameraImpact")
    public record Impact(CameraPin inspected,List<CameraPin> dependentMotions,List<Dependency> plannedUses) {}

    private final DSLContext db;
    private final ObjectMapper json;
    private final TimelineProjectAuthorizationService access;
    private static final String PROJECTION="perspective.centered-active-gate.square-pixels.exact-aspect.v1";
    private static final String CLOCK="rational-shot-seconds.from-zero.half-open-media.inclusive-author-end.v1";
    private static final Map<String,String> FIDELITY=Map.of("pose","EXACT","focalLength","EXACT","calibration","UNKNOWN",
            "distortion","UNSUPPORTED","apertureExposure","UNSUPPORTED","focusBlur","UNSUPPORTED");

    public CameraLibrary(DSLContext db,ObjectMapper json,TimelineProjectAuthorizationService access) {
        this.db=db;this.json=json;this.access=access;
    }
    private Condition scope(String tenant,String project) {
        var t=CREATIVE_ASSET_VERSION;
        return t.TENANT_ID.eq(tenant).and(t.PROJECT_ID.eq(project))
                .and(t.KIND.in(Kind.CAMERA_SETUP.name(), Kind.SHOT_MOTION.name()));
    }
    public List<Summary> list(String tenant,String project) {
        access.requireRead(tenant,project);
        var t=CREATIVE_ASSET_VERSION;
        return db.select(t.ASSET_ID,t.VERSION,t.CONTENT_DIGEST,t.KIND,t.TITLE,t.ARCHIVED).distinctOn(t.ASSET_ID)
                .from(t).where(scope(tenant,project)).orderBy(t.ASSET_ID,t.VERSION.desc())
                .fetch(r->new Summary(new CameraPin(r.get(t.ASSET_ID),r.get(t.VERSION),r.get(t.CONTENT_DIGEST)),
                        Kind.valueOf(r.get(t.KIND)),r.get(t.TITLE),r.get(t.ARCHIVED)));
    }
    public Asset read(String tenant,String project,UUID id,int version) {
        access.requireRead(tenant,project);
        var t=CREATIVE_ASSET_VERSION;
        return db.selectFrom(t).where(scope(tenant,project).and(t.ASSET_ID.eq(id)).and(t.VERSION.eq(version)))
                .fetchOptional().map(this::asset).orElseThrow(CameraLibrary::missing);
    }
    public Asset pinned(String tenant,String project,CameraPin pin,Kind kind) {
        Asset asset=read(tenant,project,pin.assetId(),pin.version());
        if(!asset.pin.equals(pin) || asset.kind!=kind) throw conflict("Camera reference differs in digest or kind");
        if(asset.archived) throw conflict("An archival revision has no active binding. Select a prior content revision.");
        return asset;
    }
    public Asset save(String tenant,String project,UUID id,int expected,Definition definition) {
        String author=access.requireWrite(tenant,project).actorId();
        if(definition==null) throw new IllegalArgumentException("definition is required");
        if(id==null) {
            if(expected!=0) throw conflict("A new camera asset starts at version 1");
            id=UUID.randomUUID();
        } else {
            Asset previous=read(tenant,project,id,expected);
            if(previous.kind!=definition.kind() || previous.archived) throw conflict("Cannot change asset kind or revise an archived asset");
        }
        if(definition.shotMotion!=null) pinned(tenant,project,definition.shotMotion.setup(),Kind.CAMERA_SETUP);
        return append(tenant,project,id,expected,author,definition,false);
    }
    public Asset archive(String tenant,String project,UUID id,int expected) {
        String author=access.requireWrite(tenant,project).actorId();
        Asset previous=read(tenant,project,id,expected);
        if(previous.archived) throw conflict("Camera asset already archived");
        return append(tenant,project,id,expected,author,previous.definition,true);
    }
    private Asset append(String tenant,String project,UUID id,int expected,String author,Definition definition,boolean archived) {
        var t=CREATIVE_ASSET_VERSION;
        int next=Math.incrementExact(expected);
        String digest=CreativeRecipeDefinition.digest(List.of("camera-asset.v1",definition,archived));
        JSONB body;
        try { body=JSONB.valueOf(json.writeValueAsString(definition)); }
        catch(JsonProcessingException invalid) { throw new IllegalStateException("Cannot encode camera asset",invalid); }
        int count=db.insertInto(t,t.TENANT_ID,t.PROJECT_ID,t.ASSET_ID,t.VERSION,t.PRIOR_VERSION,t.KIND,t.TITLE,
                        t.ARCHIVED,t.AUTHOR_ID,t.CONTENT_DIGEST,t.DEFINITION)
                .values(tenant,project,id,next,expected==0?null:Integer.valueOf(expected),definition.kind().name(),
                        definition.title,archived,author,digest,body)
                .onConflictDoNothing().execute();
        if(count!=1) throw conflict("Camera asset advanced. Keep your edits and reopen the saved version.");
        return new Asset(new CameraPin(id,next,digest),definition.kind(),archived,author,definition);
    }
    private Asset asset(CreativeAssetVersionRecord r) {
        try {
            return new Asset(new CameraPin(r.getAssetId(),r.getVersion(),r.getContentDigest()),Kind.valueOf(r.getKind()),
                    r.getArchived(),r.getAuthorId(),json.readValue(r.getDefinition().data(),Definition.class));
        } catch(JsonProcessingException invalid) { throw new IllegalStateException("Invalid saved camera definition",invalid); }
    }
    public Manifest manifest(String tenant,String project,CameraPin pin) {
        Motion motion=pinned(tenant,project,pin,Kind.SHOT_MOTION).definition.shotMotion;
        Setup setup=pinned(tenant,project,motion.setup(),Kind.CAMERA_SETUP).definition.cameraSetup;
        String digest=CreativeRecipeDefinition.digest(List.of(CameraMotion.EVALUATOR,CameraMotion.CONVENTION,PROJECTION,CLOCK,
                pin,motion.setup(),motion,setup,new TreeMap<>(FIDELITY)));
        return new Manifest(CameraMotion.EVALUATOR,CameraMotion.CONVENTION,PROJECTION,CLOCK,pin,motion.setup(),motion,setup,FIDELITY,digest);
    }
    public Evaluation sample(String tenant,String project,CameraPin pin,String time) {
        Manifest manifest=manifest(tenant,project,pin);
        return new Evaluation(manifest.manifestDigest,CameraMotion.sample(manifest.setup,manifest.motion,time));
    }
    public List<CameraPin> motionsUsing(String tenant,String project,CameraPin pin) {
        Asset subject=read(tenant,project,pin.assetId(),pin.version());
        if(!subject.pin.equals(pin)) throw conflict("Camera reference digest mismatch");
        var t=CREATIVE_ASSET_VERSION;
        return subject.kind==Kind.SHOT_MOTION?List.of(pin):
                db.selectFrom(t).where(scope(tenant,project).and(t.KIND.eq(Kind.SHOT_MOTION.name())).and(t.ARCHIVED.isFalse()))
                        .orderBy(t.ASSET_ID,t.VERSION).fetch(this::asset).stream()
                        .filter(a->a.definition.shotMotion.setup().equals(pin)).map(Asset::pin).toList();
    }
    private static ResponseStatusException conflict(String detail) { return new ResponseStatusException(HttpStatus.CONFLICT,detail); }
    private static ResponseStatusException missing() { return new ResponseStatusException(HttpStatus.NOT_FOUND,"Camera version unavailable in this project"); }
}
