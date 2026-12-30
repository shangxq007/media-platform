package com.example.platform.ai.api.dto;

import jakarta.validation.constraints.NotBlank;

public record GenerateScriptRequestDto(
        @NotBlank String prompt,
        String profile) {}
