/**
 * Dependencies of the worker integration test alone. The production Runtime module
 * must not acquire the timeline, account or audio inputs used to assemble a test job.
 */
@org.springframework.modulith.ApplicationModule(
        id = "worker-render-tests",
        displayName = "Worker Render Tests",
        allowedDependencies = {
            "runtime",
            "artifact :: domain", "audio :: mix", "config", "config :: interoperability",
            "execution :: binding", "execution :: compatibility", "execution :: domain",
            "execution :: composition", "extension :: domain",
            "execution :: provider", "execution :: planning", "execution :: taskgraph",
            "identity :: authorization", "providerplugin",
            "render :: API", "render :: app", "render :: renderplan",
            "shared :: authorization", "shared :: digest", "shared :: identity",
            "shared :: postgres", "shared :: time", "shared :: web",
            "storage :: contract", "timeline :: app", "timeline :: canonical",
            "timeline :: effect", "timeline :: revision", "timeline :: temporal",
            "timeline :: version", "workerfabric :: domain", "workflow :: mediatask"
        })
package com.example.platform.runtime.render;
