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

    /** Only these exact HTML documents are served outside the workspace shell. */
    @GetMapping(value = {"/capabilities", "/operations/renders"}, produces = "text/html")
    public String standaloneDocument() {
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
