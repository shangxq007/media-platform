package com.example.platform.render.app.dto;

/** One project-scoped snapshot shared by result and lifecycle reads. */
public record RenderJobResult(String renderJobId, String projectId, String timelineRevisionId,
                              String status, String attemptId, Long generation,
                              String finalArtifactId, String failureCode) {}
