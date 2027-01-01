@org.springframework.modulith.ApplicationModule(
        allowedDependencies = {
            "shared",
            "security",
            "app",
            "policy :: feature-flags"
        })
package com.example.platform.production;
