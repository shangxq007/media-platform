package com.example.platform.web.media;

import com.example.platform.web.render.CreativeProposalDraft;
import com.example.platform.web.render.CreativeProposalService;
import com.fasterxml.jackson.databind.*;
import java.util.*;
import org.springframework.stereotype.Component;

/** Shared project proposal tools for the existing stateless MCP transport. */
@Component
public class McpCreativeProposals {
    private final CreativeProposalService proposals;
    public McpCreativeProposals(CreativeProposalService proposals) { this.proposals=proposals; }
    private record Tool(String action,String description,List<String> fields) {}
    private static Tool tool(String name,String description,String... fields) {
        var all=new ArrayList<>(List.of("projectId")); all.addAll(List.of(fields));
        return new Tool("proposal."+name,description,List.copyOf(all));
    }
    private static final List<Tool> TOOLS=List.of(
        tool("context","Discover permitted recipes with immutable versions and destination placements with source, stream and timeline pins."),
        tool("list","Find project proposals, their current version, status and title."),
        tool("history","Read all immutable versions, authors, origins and editable drafts.","proposalId"),
        tool("create","Save a proposed recipe use or picture split. Does not edit the timeline.","draft"),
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
        var draft=object(Map.of("title",text,"refId",Map.of("const","main"),"baseRevisionId",text,"baseContentHash",text,
                "recipe",nullable(recipe),"split",nullable(split),"adjustments",array(edit)),"title","refId","baseRevisionId","baseContentHash");
        var types=Map.of("projectId",text,"proposalId",Map.of("type","string","format","uuid"),"expectedVersion",Map.of("type","integer","minimum",1),
                "draft",draft,"digest",Map.of("type","string","pattern","^[0-9a-f]{64}$"));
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
        var id=args.has("proposalId")?UUID.fromString(args.path("proposalId").asText()):null;
        var version=args.path("expectedVersion");
        if (args.has("expectedVersion") && (!version.isIntegralNumber() || !version.canConvertToInt() || version.intValue()<1))
            throw new IllegalArgumentException("Positive proposal version required");
        var digest=args.path("digest").asText();
        if (args.has("digest") && !digest.matches("[0-9a-f]{64}")) throw new IllegalArgumentException("Review digest required");
        return switch(name) {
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
                try { yield proposals.confirm(tenant,project,id,version.intValue(),digest); }
                catch (com.example.platform.identity.api.authorization.AuthorizationDeniedException denied) {
                    yield Map.of("status","AWAITING_AUTHORIZED_APPROVAL","proposalId",authorizedRead.proposalId(),"version",version.intValue());
                }
            }
            case "proposal.outcome" -> proposals.outcome(tenant,project,id);
            case "proposal.close" -> proposals.close(tenant,project,id,version.intValue());
            case "proposal.undo_preview" -> proposals.undoReview(tenant,project,id);
            case "proposal.undo_confirm" -> proposals.undo(tenant,project,id,digest);
            default -> throw new IllegalArgumentException("Unknown proposal tool");
        };
    }
}
