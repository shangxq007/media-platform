package com.example.platform.config.api.dto;

import jakarta.validation.constraints.NotBlank;

import com.fasterxml.jackson.annotation.JsonAnySetter;
import jakarta.validation.constraints.Size;

public record UpsertConfigRequest(
        @NotBlank @Size(min = 1, max = 128) String namespaceKey,
        @NotBlank @Size(min = 1, max = 128) String configKey,
        @NotBlank String valueJson) {

    @JsonAnySetter
    public void rejectUnknown(String name, Object ignored) {
        throw new IllegalArgumentException("Unsupported configuration field");
    }
}
