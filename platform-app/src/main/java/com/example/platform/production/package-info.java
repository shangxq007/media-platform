@org.springframework.modulith.ApplicationModule(
        allowedDependencies = {
            "shared",
            "security",
            "app",
            "billing :: infrastructure",
            "policy :: feature-flags"
        })
package com.example.platform.production;
