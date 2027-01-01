package com.example.platform.storage.infrastructure;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;
import software.amazon.awssdk.services.s3.model.S3Exception;

class S3BlobStorageProviderIsObjectNotFoundTest {
    private static S3Exception s3Exception(int statusCode, String errorCode) {
        return (S3Exception) S3Exception.builder()
                .statusCode(statusCode)
                .message("error")
                .awsErrorDetails(
                        software.amazon.awssdk.awscore.exception.AwsErrorDetails.builder()
                                .errorCode(errorCode)
                                .errorMessage("error detail")
                                .build())
                .build();
    }

    private static S3Exception s3Exception(int statusCode) {
        return (S3Exception) S3Exception.builder()
                .statusCode(statusCode)
                .message("error")
                .build();
    }

    // === 404 NoSuchKey / NotFound → true ===

    @Test
    void returnsTrueFor404NoSuchKey() {
        assertTrue(S3BlobStorageProvider.isObjectNotFound(s3Exception(404, "NoSuchKey")),
                "404 NoSuchKey should be treated as object not found");
    }

    @Test
    void returnsTrueFor404NotFound() {
        assertTrue(S3BlobStorageProvider.isObjectNotFound(s3Exception(404, "NotFound")),
                "404 NotFound should be treated as object not found");
    }

    // === Non-404 status codes → false ===

    @Test
    void returnsFalseFor403AccessDenied() {
        assertFalse(S3BlobStorageProvider.isObjectNotFound(s3Exception(403, "AccessDenied")),
                "403 should NOT be treated as object not found");
    }

    @Test
    void returnsFalseFor500InternalError() {
        assertFalse(S3BlobStorageProvider.isObjectNotFound(s3Exception(500, "InternalError")),
                "500 should NOT be treated as object not found");
    }

    @Test
    void returnsFalseFor400BadRequest() {
        assertFalse(S3BlobStorageProvider.isObjectNotFound(s3Exception(400, "InvalidRequest")),
                "400 should NOT be treated as object not found");
    }

    // === 404 with null errorCode → false ===

    @Test
    void returnsFalseFor404WithNullErrorCode() {
        assertFalse(S3BlobStorageProvider.isObjectNotFound(s3Exception(404)),
                "404 with null errorCode should NOT be treated as object not found");
    }

    @Test
    void returnsFalseFor404WithUnrecognizedErrorCode() {
        assertFalse(S3BlobStorageProvider.isObjectNotFound(s3Exception(404, "SomeUnknownError")),
                "404 with unknown errorCode should NOT be treated as object not found");
    }
}
