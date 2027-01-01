@org.springframework.modulith.ApplicationModule(
        displayName = "Execution",
        allowedDependencies = {
            // Encode exact clip ratios and playback direction.
            "timeline :: clip", "timeline :: temporal",
            "audio :: mix"
        ,
            "artifact :: app",
            "colorimage",
            "extension :: domain",
            "render :: renderplan",
            "timeline :: effect",
            "shared :: digest",
            "shared :: identity",
            "contract :: media",
            "shared :: time"
,
            "graph :: api",
            "graph :: result"
        }
)
package com.example.platform.execution;
