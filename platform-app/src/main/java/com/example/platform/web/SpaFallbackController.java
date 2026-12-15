package com.example.platform.web;

import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;

/**
 * SPA fallback controller: forwards frontend document routes to index.html.
 * Handles the legacy /app/** shell and canonical workspace document routes.
 *
 * Excluded namespaces:
 * - /api/** — backend REST API
 * - /dev/** — dev diagnostic routes
 * - /admin/** — admin routes
 * - /actuator/** — management endpoints
 */
@Controller
public class SpaFallbackController {

    /** The retained availability page explains why access cannot be inferred. */
    @GetMapping(value = "/capabilities", produces = "text/html")
    public String capabilityDocument() {
        return "forward:/index.html";
    }

    /** Authentication completes in the SPA on this exact return path. */
    @RequestMapping("/oauth/callback")
    public String oauthCallback() {
        return forwardToFrontend();
    }

    @RequestMapping(value = {"/app/**", "/w/**", "/admin/workers"})
    public String forwardToFrontend() {
        return "forward:/index.html";
    }
}
