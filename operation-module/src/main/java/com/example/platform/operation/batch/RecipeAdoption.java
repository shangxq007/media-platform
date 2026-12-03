package com.example.platform.operation.batch;

/** Resolved only by the authorized project library, never accepted from a raw batch client. */
public record RecipeAdoption(String recipeId, int version, String contentDigest, String bindingDigest, java.util.List<Slot> slots) {
    public record Slot(String name, String placementId, String artifactId, String contentDigest, String streamId,
                       String start, String duration) {}

    public RecipeAdoption {
        slots = java.util.List.copyOf(slots);
        if (slots.isEmpty() || slots.size() > 8 || recipeId == null || !recipeId.matches("[a-zA-Z0-9-]{1,64}") || version < 1
                || contentDigest == null || !contentDigest.matches("[0-9a-f]{64}")
                || bindingDigest == null || !bindingDigest.matches("[0-9a-f]{64}")) {
            throw new IllegalArgumentException("Invalid creative recipe identity");
        }
    }
}
