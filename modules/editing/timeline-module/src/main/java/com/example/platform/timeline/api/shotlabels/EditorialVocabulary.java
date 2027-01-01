package com.example.platform.timeline.api.shotlabels;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.util.HashSet;
import java.util.List;

/** An immutable, explicitly identified set of roles scoped to a label document or template. */
public record EditorialVocabulary(String id, int version, List<Role> roles) {
    public static final int MAX_ROLES = 195;
    public record Role(String id, String description) {
        public Role {
            if (!symbol(id) || description == null || description.length() > 320
                    || description.codePoints().anyMatch(Character::isISOControl)) {
                throw new IllegalArgumentException("Invalid editorial role definition");
            }
        }
    }

    public EditorialVocabulary {
        if (!symbol(id) || version < 1 || roles == null || roles.isEmpty() || roles.size() > MAX_ROLES) {
            throw new IllegalArgumentException("An identified vocabulary version and role definitions are required");
        }
        var unique = new HashSet<String>();
        for (var role : roles) {
            if (role == null || !unique.add(role.id())) throw new IllegalArgumentException("Editorial roles must be distinct");
        }
        roles = List.copyOf(roles);
    }

    public boolean contains(String role) {
        return roles.stream().anyMatch(item -> item.id().equals(role));
    }

    public static boolean symbol(String id) {
        return id != null && id.matches("[A-Za-z0-9][A-Za-z0-9._-]{0,79}");
    }

    public boolean sameReference(EditorialVocabulary other) {
        return other != null && id.equals(other.id) && version == other.version;
    }

    /** Interprets the immutable V3 label arrays and identifies the existing fixture-scoped model policy. */
    public static EditorialVocabulary historical() { return Historical.VALUE; }

    private static final class Historical {
        static final EditorialVocabulary VALUE = load();
        private static EditorialVocabulary load() {
            try (var input = EditorialVocabulary.class.getResourceAsStream("/editorial-vocabularies/garden-expo.v1.json")) {
                if (input == null) throw new IllegalStateException("Historical vocabulary resource is missing");
                return new ObjectMapper().readValue(input, EditorialVocabulary.class);
            } catch (IOException e) {
                throw new IllegalStateException("Historical vocabulary resource is invalid", e);
            }
        }
    }
}
