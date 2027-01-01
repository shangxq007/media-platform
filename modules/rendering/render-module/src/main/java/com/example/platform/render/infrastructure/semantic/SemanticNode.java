package com.example.platform.render.infrastructure.semantic;

/** Internal evidence only. No payload, location or free-form decision reason. */
public record SemanticNode(String type, String status) {
    boolean denied(String decisionType) {
        return decisionType.equals(type) && "DENIED".equals(status);
    }
}
