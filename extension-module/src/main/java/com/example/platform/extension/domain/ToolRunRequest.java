package com.example.platform.extension.domain;

import java.util.List;

/** Internal recipe call. The registered key and configured executable must agree at launch. */
public record ToolRunRequest(String toolKey, String executable, List<String> args, long timeoutMillis) {
    public ToolRunRequest { args = args == null ? List.of() : List.copyOf(args); }
}
