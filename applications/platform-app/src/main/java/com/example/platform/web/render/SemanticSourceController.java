package com.example.platform.web.render;

import com.example.platform.creative.SemanticSourceSearch;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/tenants/{tenant}/projects/{project}/source-search")
public class SemanticSourceController {
    private final SemanticSourceSearch search;

    public SemanticSourceController(SemanticSourceSearch search) {
        this.search = search;
    }

    @GetMapping
    public SemanticSourceSearch.Result search(@PathVariable String tenant, @PathVariable String project,
                                               @RequestParam String query) {
        return search.search(tenant, project, query);
    }
}
