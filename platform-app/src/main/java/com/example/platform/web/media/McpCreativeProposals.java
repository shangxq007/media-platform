package com.example.platform.web.media;

import com.example.platform.artifact.contract.CameraMotion;
import com.example.platform.web.render.CameraLibrary;
import com.example.platform.web.render.CreativeProposalDraft;
import com.example.platform.web.render.CreativeProposalService;
import com.example.platform.web.render.StoryboardDraft;
import com.example.platform.web.render.StoryboardLibrary;
import com.fasterxml.jackson.databind.*;
import java.util.*;
import org.springframework.stereotype.Component;

/** Shared project proposal tools for the existing stateless MCP transport. */
@Component
public class McpCreativeProposals {
    private final CreativeProposalService proposals;
    private final StoryboardLibrary boards;
    private final com.example.platform.web.render.StoryboardUses uses;
    private final CameraLibrary cameras;
    private final com.example.platform.web.render.SourceInterest interest;
    private final com.example.platform.web.render.SemanticSourceSearch semantic;
    private final com.example.platform.web.render.CreativeWorkflowCatalog workflows;
    private final com.example.platform.web.render.CreativeProcess process;

    public McpCreativeProposals(CreativeProposalService proposals, StoryboardLibrary boards,
            com.example.platform.web.render.StoryboardUses uses, CameraLibrary cameras,
            com.example.platform.web.render.SourceInterest interest, com.example.platform.web.render.SemanticSourceSearch semantic,
            com.example.platform.web.render.CreativeWorkflowCatalog workflows,
            com.example.platform.web.render.CreativeProcess process) {
        this.semantic = semantic;
        this.interest = interest;
        this.cameras = cameras;
        this.proposals = proposals;
        this.boards = boards;
        this.uses = uses;
        this.workflows = workflows;
        this.process = process;
    }

    private record Tool(String action,String description,List<String> fields) {}
    private static Tool tool(String name,String description,String... fields) {
        var all=new ArrayList<>(List.of("projectId")); all.addAll(List.of(fields));
        return new Tool("proposal."+name,description,List.copyOf(all));
    }
    private static final List<Tool> TOOLS=List.of(
        new Tool("workflow.list","Discover project workflow definitions.",List.of("projectId")),
        new Tool("workflow.read","Inspect an exact workflow and executable digest.",List.of("projectId","definitionId","expectedVersion")),
        new Tool("workflow.handoff","Read pinned creative results and decisions pending human review.",List.of("projectId","runId")),
        new Tool("workflow.prepare","Return a human continuation only. Does not start, approve or adopt.",List.of("projectId","runId")),
        new Tool("source.semanticSearch","Browse authorized sampled frames by prompt. Each interval carries relative evidence. Uncalibrated rankings cannot confirm event presence or absence.",List.of("projectId","query")),
        new Tool("source.searchMarks","Browse project marks and exclusions by keyword on exact source intervals.",List.of("projectId","query")),
        new Tool("source.saveMark","Create or exactly replay a source mark without a Timeline write.",List.of("projectId","markId","mark")),
        new Tool("camera.list","List camera setup and motion heads in this project.",List.of("projectId")),
        new Tool("camera.create","Save a new camera setup or shot motion.",List.of("projectId","definition")),
        new Tool("camera.revise","Append a revision to the expected camera asset version.",List.of("projectId","assetId","expectedVersion","definition")),
        new Tool("camera.read","Read an immutable camera asset revision.",List.of("projectId","assetId","expectedVersion")),
        new Tool("camera.manifest","Resolve a pinned motion and its optical setup.",List.of("projectId","assetId","expectedVersion","digest")),
        new Tool("camera.sample","Evaluate a pinned motion at exact shot-local seconds.",List.of("projectId","assetId","expectedVersion","digest","time")),
        new Tool("camera.impact","Find exact dependent motions and current storyboard plans.",List.of("projectId","assetId","expectedVersion","digest")),
        new Tool("storyboard.trace","Trace actual pictures, source pins, exact adoption and planning impact in one authorized revision.",List.of("projectId","revisionId")),
        new Tool("storyboard.list","Discover project boards, archive state and current version.",List.of("projectId")),
        new Tool("storyboard.read","Read an exact script and ordered board snapshot.",List.of("projectId","boardId","expectedVersion")),
        new Tool("storyboard.shot","Read the resolved intent, creative and camera identities, candidates and source dependencies.",List.of("projectId","boardId","expectedVersion","shotId")),
        new Tool("storyboard.create","Create a planning draft before or after acquiring media.",List.of("projectId","boardDraft")),
        new Tool("storyboard.revise","Save a successor to an exact expected board version.",List.of("projectId","boardId","expectedVersion","boardDraft")),
        tool("context","Discover permitted recipes with immutable versions and destination placements with source, stream and timeline pins."),
        tool("list","Find project proposals, their current version, status and title."),
        tool("history","Read all immutable versions, authors, origins and editable drafts.","proposalId"),
        tool("create","Save a storyboard selection, recipe use or picture split. Does not edit the timeline.","draft"),
        tool("revise","Save a successor on the expected version. Retain your draft on conflict.","proposalId","expectedVersion","draft"),
        tool("preview","Review a complete version, candidate picture and actor-bound approval digest.","proposalId","expectedVersion"),
        tool("confirm","Explicitly approve the exact reviewed edit for the current principal. Requires project write.","proposalId","expectedVersion","digest"),
        tool("close","Close the current proposal version.","proposalId","expectedVersion"),
        tool("outcome","Find the original canonical edit receipt and approving actor.","proposalId"),
        tool("undo_preview","Review restoration of the complete pre-adoption revision.","proposalId"),
        tool("undo_confirm","Explicitly confirm the reviewed Undo using the canonical planner.","proposalId","digest"));
    static boolean supports(String name) { return TOOLS.stream().anyMatch(t -> t.action().equals(name)); }
    static List<Map<String,Object>> catalog() {
        var text=Map.of("type","string","minLength",1);
        var binding=object(Map.of("slot",Map.of("type","string"),"clipId",text,"artifactId",text,"contentDigest",text,"streamId",text),
                "slot","clipId","artifactId","contentDigest","streamId");
        var recipe=object(Map.of("recipeId",text,"version",Map.of("type","integer","minimum",1),"contentDigest",text,"bindings",array(binding)),
                "recipeId","version","contentDigest","bindings");
        var split=object(Map.of("placement",binding,"timelineTime",text),"placement","timelineTime");
        var edit=object(Map.of("clipId",text,"field",Map.of("enum",List.of("POSITION_X_MICROS","MASK_FEATHER_KEY_MICROS")),
                "keyTime",Map.of("type",List.of("string","null")),"value",Map.of("type","integer")),"clipId","field","value");
        var uuid=Map.of("type","string","format","uuid");
        var hash=Map.of("type","string","pattern","^[0-9a-f]{64}$");
        var stringValue=Map.of("type","string");
        var pos=object(Map.of("x",Map.of("type","integer"),"y",Map.of("type","integer"),"z",Map.of("type","integer")),"x","y","z");
        var camera=object(Map.of("format",Map.of("const","camera-shot.v1"),"shotId",text,"startMm",pos,"endMm",pos,
                "horizontalFovMillidegrees",Map.of("type","integer"),"duration",text),"format","shotId","startMm","endMm","horizontalFovMillidegrees","duration");
        var source=object(Map.of("artifactId",text,"contentDigest",hash,"streamId",text),"artifactId","contentDigest","streamId");
        var window=object(Map.of("start",text,"end",text),"start","end");
        var constraint=object(Map.of("key",text,"priority",Map.of("enum",List.of("REQUIRED","PREFERRED")),"value",text),"key","priority","value");
        var pinFields=object(Map.of("assetId",uuid,"version",Map.of("type","integer","minimum",1),"contentDigest",hash),"assetId","version","contentDigest");
        var intentFields=new LinkedHashMap<String,Object>(Map.of("shotId",text,"subject",stringValue,"action",stringValue,"framing",stringValue,"motion",stringValue,"duration",nullable(text),
                "references",array(source),"keywords",array(stringValue),"constraints",array(constraint),"camera",nullable(camera)));
        intentFields.put("motionVersion",nullable(pinFields));
        var intent=object(intentFields,"shotId");
        var panel=object(Map.of("id",uuid,"notes",stringValue,"reference",nullable(source),"localTime",nullable(text)),"id");
        var environment=object(Map.of("id",uuid,"name",stringValue,"description",stringValue),"id");
        var card=object(Map.of("id",uuid,"sceneId",nullable(uuid),"shotId",nullable(text),"notes",stringValue,"plannedDuration",nullable(text),"reference",nullable(source),"environmentId",nullable(uuid),"panels",array(panel)),"id");
        var scene=object(Map.of("id",uuid,"title",stringValue,"text",stringValue),"id");
        var observed=object(Map.of("revisionId",text,"revisionDigest",text,"clipId",text),"revisionId","revisionDigest","clipId");
        var production=object(Map.of("deliveryRunId",nullable(text),"renditionPass",nullable(text),"cameraVersion",nullable(hash)));
        var candidate=object(Map.of("id",uuid,"shotId",text,"intentVersion",hash,"source",source,"usable",window,"label",stringValue,"production",nullable(production),"observedPlacement",nullable(observed)),"id","shotId","intentVersion","source","usable");
        var boardDraft=object(Map.of("title",stringValue,"script",stringValue,"scenes",array(scene),"shots",array(intent),"environments",array(environment),"cards",array(card),"candidates",array(candidate)));
        var version=Map.of("type","integer","minimum",1);
        var pin=object(Map.of("boardId",uuid,"version",version,"contentDigest",hash,"mode",Map.of("enum",List.of("CURRENT","PINNED_HISTORY"))),"boardId","version","contentDigest","mode");
        var choice=object(Map.of("occurrenceId",uuid,"candidateId",uuid,"candidateVersion",hash,"trim",window,"audioStreamId",nullable(text),"replace",nullable(binding)),
                "occurrenceId","candidateId","candidateVersion","trim");
        var adoption=object(Map.of("board",pin,"trackId",text,"timelineStart",text,"audioTrackId",nullable(text),"selections",array(choice),"omitted",array(uuid)),
                "board","trackId","timelineStart","selections","omitted");
        var draft=object(Map.of("title",text,"refId",Map.of("const","main"),"baseRevisionId",text,"baseContentHash",text,
                "recipe",nullable(recipe),"split",nullable(split),"adjustments",array(edit),"storyboard",nullable(adoption)),"title","refId","baseRevisionId","baseContentHash");
        var types=new LinkedHashMap<String,Object>(Map.of("revisionId",text,"projectId",text,"proposalId",Map.of("type","string","format","uuid"),"expectedVersion",Map.of("type","integer","minimum",1),
                "draft",draft,"boardDraft",boardDraft,"boardId",uuid,"shotId",text,"digest",Map.of("type","string","pattern","^[0-9a-f]{64}$")));
        types.put("runId",uuid); types.put("definitionId",text);
        types.put("query",Map.of("type","string","maxLength",300));
        types.put("markId",uuid);
        types.put("mark",object(Map.of("source",source,"start",text,"end",text,
                "decision",Map.of("enum",List.of("INTEREST","EXCLUDE")),"label",text,"notes",stringValue),
                "source","start","end","decision","label","notes"));
        types.put("assetId",uuid);
        var optical=Map.of("type","number","minimum",0.001,"maximum",10000);
        var coord=Map.of("type","number");
        var vector=object(Map.of("x",coord,"y",coord,"z",coord),"x","y","z");
        var quat=object(Map.of("x",coord,"y",coord,"z",coord,"w",coord),"x","y","z","w");
        var time=Map.of("type","string","pattern","^(0|[0-9]{1,18}/[1-9][0-9]{0,17})$");
        types.put("time",time);
        var setup=object(Map.of("frameId",text,"scale",Map.of("enum",List.of("AUTHORED_METRIC","UNKNOWN_PHYSICAL_SCALE")),
                "positionM",vector,"orientation",quat,"gateWidthMm",optical,"gateHeightMm",optical,"focalMm",optical),
                "frameId","scale","positionM","orientation","gateWidthMm","gateHeightMm","focalMm");
        var motion=object(Map.of("shotId",text,"duration",time,"setup",pinFields,
                "translation",array(object(Map.of("time",time,"value",vector),"time","value")),
                "orientation",array(object(Map.of("time",time,"value",quat),"time","value")),
                "focal",array(object(Map.of("time",time,"value",optical),"time","value"))),
                "shotId","duration","setup","translation","orientation","focal");
        var nil=Map.of("type","null");
        types.put("definition",Map.of("oneOf",List.of(object(Map.of("title",text,"cameraSetup",setup,"shotMotion",nil),"title","cameraSetup"),
                object(Map.of("title",text,"cameraSetup",nil,"shotMotion",motion),"title","shotMotion"))));
        return TOOLS.stream().map(t -> {
            var properties=new LinkedHashMap<String,Object>(); t.fields().forEach(f -> properties.put(f,types.get(f)));
            return Map.<String,Object>of("name",t.action(),"description",t.description(),"inputSchema",object(properties,t.fields().toArray(String[]::new)));
        }).toList();
    }
    private static Map<String,Object> nullable(Object schema) { return Map.of("anyOf",List.of(schema,Map.of("type","null"))); }
    private static Map<String,Object> array(Object schema) { return Map.of("type","array","items",schema); }
    private static Map<String,Object> object(Map<String,?> fields,String... required) {
        return Map.of("type","object","properties",fields,"required",List.of(required),"additionalProperties",false);
    }
    Object call(String tenant,String name,JsonNode args) {
        var tool=TOOLS.stream().filter(t -> name.equals(t.action())).findFirst().orElseThrow();
        if (!args.isObject() || args.size()!=tool.fields().size() || !tool.fields().stream().allMatch(args::hasNonNull))
            throw new IllegalArgumentException("Unexpected or missing proposal arguments");
        var project=args.path("projectId").textValue();
        if (project==null || project.isBlank()) throw new IllegalArgumentException("Project required");
        for (String field : List.of("query", "definitionId", "runId", "markId", "proposalId",
                "assetId", "digest", "revisionId", "boardId", "shotId")) {
            if (args.has(field) && !args.path(field).isTextual())
                throw new IllegalArgumentException("Expected text for " + field);
        }
        var id=args.has("proposalId")?UUID.fromString(args.path("proposalId").asText()):null;
        var version=args.path("expectedVersion");
        if (args.has("expectedVersion") && (!version.isIntegralNumber() || !version.canConvertToInt() || version.intValue()<1))
            throw new IllegalArgumentException("Positive proposal version required");
        var digest=args.path("digest").asText();
        if (args.has("digest") && !digest.matches("[0-9a-f]{64}")) throw new IllegalArgumentException("Review digest required");
        UUID cameraId=args.has("assetId")?UUID.fromString(args.path("assetId").asText()):null;
        var cameraPin=cameraId!=null && args.has("digest")?new CameraMotion.CameraPin(cameraId,version.intValue(),digest):null;
        return switch(name) {
            case "workflow.list" -> Map.of("items", workflows.list(tenant,project));
            case "workflow.read" -> workflows.read(tenant, project, args.required("definitionId").textValue(), version.intValue());
            case "workflow.handoff" -> process.status(tenant,project,args.required("runId").textValue());
            case "workflow.prepare" -> Map.of("status","HUMAN_HANDOFF_REQUIRED",
                    "handoff", process.status(tenant,project,args.required("runId").textValue()));
            case "source.semanticSearch" -> semantic.search(tenant,project,args.required("query").textValue());
            case "source.searchMarks" -> Map.of("items",interest.search(tenant,project,args.required("query").textValue()));
            case "source.saveMark" -> interest.save(tenant,project,UUID.fromString(args.required("markId").textValue()),null,
                    CreativeProposalDraft.decode(args.required("mark").toString(),com.example.platform.web.render.SourceInterest.Mark.class));
            case "camera.list" -> Map.of("items",cameras.list(tenant,project));
            case "camera.read" -> cameras.read(tenant,project,cameraId,version.intValue());
            case "camera.create","camera.revise" -> cameras.save(tenant,project,cameraId,version.asInt(),CreativeProposalDraft.decodeCamera(args.required("definition").toString()));
            case "camera.manifest" -> cameras.manifest(tenant,project,cameraPin);
            case "camera.sample" -> cameras.sample(tenant,project,cameraPin,args.path("time").textValue());
            case "camera.impact" -> boards.cameraImpact(tenant,project,cameraPin);
            case "storyboard.trace" -> uses.trace(tenant,project,args.path("revisionId").asText());
            case "storyboard.list" -> Map.of("items",boards.list(tenant,project));
            case "storyboard.read" -> boards.read(tenant,project,UUID.fromString(args.path("boardId").asText()),version.intValue());
            case "storyboard.shot" -> boards.describe(tenant,project,UUID.fromString(args.path("boardId").asText()),version.intValue(),args.path("shotId").asText());
            case "storyboard.create","storyboard.revise" -> boards.save(tenant,project,
                    args.has("boardId")?UUID.fromString(args.path("boardId").asText()):null,version.asInt(),
                    CreativeProposalDraft.decode(args.get("boardDraft").toString(),StoryboardDraft.class));
            case "proposal.context" -> proposals.discover(tenant,project);
            case "proposal.list" -> Map.of("items",proposals.list(tenant,project));
            case "proposal.history" -> Map.of("items",proposals.history(tenant,project,id));
            case "proposal.create","proposal.revise" -> {
                var draft=CreativeProposalDraft.decode(args.get("draft").toString(),CreativeProposalDraft.class);
                yield proposals.save(tenant,project,id,version.asInt(),CreativeProposalDraft.Origin.MCP,draft);
            }
            case "proposal.preview" -> proposals.preview(tenant,project,id,version.intValue());
            case "proposal.confirm" -> {
                var authorizedRead=proposals.outcome(tenant,project,id);
                if (proposals.needsPersonalReview(tenant,project,id))
                    yield Map.of("status","HUMAN_HANDOFF_REQUIRED","proposalId",id,"version",version.intValue());
                try { yield proposals.confirm(tenant,project,id,version.intValue(),digest); }
                catch (com.example.platform.identity.api.authorization.AuthorizationDeniedException denied) {
                    yield Map.of("status","AWAITING_AUTHORIZED_APPROVAL","proposalId",authorizedRead.proposalId(),"version",version.intValue());
                }
            }
            case "proposal.outcome" -> proposals.outcome(tenant,project,id);
            case "proposal.close" -> proposals.close(tenant,project,id,version.intValue());
            case "proposal.undo_preview" -> proposals.undoReview(tenant,project,id);
            case "proposal.undo_confirm" -> proposals.needsPersonalReview(tenant,project,id)
                    ? Map.of("status","HUMAN_HANDOFF_REQUIRED","proposalId",id) : proposals.undo(tenant,project,id,digest);
            default -> throw new IllegalArgumentException("Unknown proposal tool");
        };
    }
}
