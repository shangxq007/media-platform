@org.springframework.modulith.ApplicationModule(
        allowedDependencies = {
            "shared",
            "workflow :: temporal",
            "outbox :: app",
        })
package com.example.platform.lifecycle;
