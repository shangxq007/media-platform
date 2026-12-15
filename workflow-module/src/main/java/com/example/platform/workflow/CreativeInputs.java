package com.example.platform.workflow;

import com.example.platform.workflow.run.RunJson;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/** Prepare data for the existing PlanWalk protocol. Intent and reuse accompany the
 * request but do not enter the digest of the effective inputs. */
public record CreativeInputs(String boundDigest, String payload) {
    public static CreativeInputs bind(String planDigest, Map<String, Object> inputs,
                                      Object intent, Map<String, Object> reuse) {
        var canonical = RunJson.inputs(RunJson.write(inputs));
        var bound = RunJson.digest(RunJson.write(List.of(planDigest, canonical)));
        var data = new TreeMap<>(inputs);
        data.put("intent", intent);
        data.put("reuse", reuse);
        return new CreativeInputs(bound, RunJson.write(data));
    }

    public static String intentKey(Object intent) {
        return RunJson.inputs(RunJson.write(Map.of("intent",intent))).get("intent");
    }

    public static JsonNode value(Object data) {
        return RunJson.read(RunJson.write(data),JsonNode.class);
    }

    public static <T> T decode(JsonNode field, Class<T> type) {
        return RunJson.read(field.toString(),type);
    }

    public static Map<String,Object> fields(JsonNode value) {
        return RunJson.MAPPER.convertValue(value,new com.fasterxml.jackson.core.type.TypeReference<>() {});
    }

    /** The title has its own input and may have an explicitly declared default. */
    public static ObjectNode proposalBody(Object proposal) {
        var body = (ObjectNode) RunJson.read(RunJson.write(proposal), JsonNode.class);
        body.remove("title");
        return body;
    }
}
