package com.example.platform.identity.app;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.util.Locale;
import java.util.Set;

/**
 * Scrubs sensitive URLs from imported metadata JSON.
 *
 * <p>Removes:
 * <ul>
 *   <li>downloadUrl</li>
 *   <li>storageUri / storage_uri</li>
 *   <li>storageRef / storage_ref</li>
 *   <li>bucket</li>
 *   <li>key</li>
 *   <li>signedUrl / signed_url</li>
 *   <li>url</li>
 * </ul>
 *
 * <p>Preserves:
 * <ul>
 *   <li>sourceAssetId</li>
 *   <li>targetAssetId (null for needs_upload)</li>
 *   <li>status = "needs_upload"</li>
 *   <li>effectKey</li>
 *   <li>spatial coordinates</li>
 *   <li>timeline structure</li>
 * </ul>
 */
@Component
public class MetadataScrubber {

    private static final Logger log = LoggerFactory.getLogger(MetadataScrubber.class);
    private static final ObjectMapper MAPPER = new ObjectMapper();

    private static final Set<String> SENSITIVE_KEYS = Set.of(
            "downloadurl", "storageuri", "storageref", "bucket", "key",
            "signedurl", "url"
    );

    /**
     * Scrubs a JSON string, removing sensitive URLs.
     *
     * @param json the JSON string to scrub
     * @return the scrubbed JSON string, or null if input is null
     */
    public String scrub(String json) {
        JsonNode root = scrubAsNode(json);
        return root == null ? null : root.toString();
    }

    /**
     * Scrubs a JSON string and returns it as a JsonNode.
     *
     * @param json the JSON string to scrub
     * @return the scrubbed JsonNode, or null if input is null
     */
    public JsonNode scrubAsNode(String json) {
        if (json == null || json.isBlank()) {
            return null;
        }

        try {
            JsonNode root = MAPPER.readTree(json);
            scrubFields(root);
            return root;
        } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
            log.warn("Invalid import metadata JSON");
            return null;
        }
    }

    private void scrubFields(JsonNode node) {
        if (node.isArray()) {
            node.forEach(this::scrubFields);
        } else if (node.isObject()) {
            var fields = node.fields();
            while (fields.hasNext()) {
                var field = fields.next();
                String key = field.getKey().replace("_", "").toLowerCase(Locale.ROOT);
                if (SENSITIVE_KEYS.contains(key)) {
                    fields.remove();
                } else {
                    scrubFields(field.getValue());
                }
            }
        }
    }
}
