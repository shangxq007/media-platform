package com.example.platform.artifact.api;

import com.example.platform.artifact.app.ArtifactApplicationService;
import com.example.platform.artifact.app.ArtifactContentRead;
import org.springframework.http.*;

/** Response construction stays downstream of both authorization checks. */
final class ArtifactContentResponse {
    private ArtifactContentResponse() {}

    static ResponseEntity<byte[]> attachment(ArtifactContentRead.Content content, boolean includeDigest) {
        byte[] bytes = content.bytes();
        var response = ResponseEntity.ok().contentType(MediaType.parseMediaType(content.contentType()))
                .contentLength(bytes.length)
                .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment().filename(content.fileName()).build().toString())
                .header(HttpHeaders.CACHE_CONTROL, "private, no-store")
                .header("X-Content-Type-Options", "nosniff");
        if (includeDigest) response.eTag('"' + content.digest().canonicalValue() + '"');
        return response.body(bytes);
    }

    static ResponseEntity<?> unavailable(ArtifactApplicationService.ArtifactAccessException failure) {
        return ResponseEntity.status(failure.failure() == ArtifactApplicationService.ArtifactAccessFailure.NOT_FOUND ? 404 : 503)
                .header(HttpHeaders.CACHE_CONTROL, "no-store")
                .body(new ArtifactApplicationController.ArtifactAccessError(failure.failure().name(), failure.getMessage()));
    }
}
