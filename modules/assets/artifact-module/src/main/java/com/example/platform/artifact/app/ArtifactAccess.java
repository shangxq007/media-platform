package com.example.platform.artifact.app;

import com.example.platform.shared.identity.ArtifactId;
import java.net.URI;
import java.time.Instant;
import java.util.Objects;

/** Authenticated relative download route. No bearer credential or signed URL; no independent expiry. */
public record ArtifactAccess(ArtifactId artifactId, URI accessUrl, Instant expiresAt) {
    public ArtifactAccess {
        Objects.requireNonNull(artifactId, "artifactId");
        Objects.requireNonNull(accessUrl, "accessUrl");
        String path = accessUrl.getPath();
        if (accessUrl.isAbsolute() || accessUrl.getRawAuthority() != null
                || accessUrl.getRawQuery() != null || accessUrl.getRawFragment() != null
                || !accessUrl.getRawPath().startsWith("/api/") || !path.startsWith("/api/")
                || path.indexOf('\\') >= 0 || path.chars().anyMatch(Character::isISOControl)
                || java.util.Arrays.stream(path.split("/", -1)).anyMatch(s -> s.equals("..") || s.equals("."))) {
            throw new IllegalArgumentException("authenticated local API route required");
        }
    }
}
