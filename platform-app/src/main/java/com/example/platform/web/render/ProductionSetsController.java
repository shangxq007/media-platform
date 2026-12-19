package com.example.platform.web.render;

import com.example.platform.artifact.contract.CreativeAsset.Pin;
import com.example.platform.creative.ProductionSets;
import com.example.platform.creative.ProductionSets.*;
import com.example.platform.creative.ProductionOutputs;
import java.util.UUID;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/tenants/{tenant}/projects/{project}/production-sets")
public class ProductionSetsController {
    private final ProductionSets sets;

    private final ProductionOutputs outputs;

    @PostMapping("/output")
    public ProductionOutputs.ProductionOutput productionOutput(@PathVariable String tenant, @PathVariable String project,
                                                               @RequestBody ProductionOutputs.OutputRequest request) {
        return outputs.resolve(tenant,project,request);
    }

    public ProductionSetsController(ProductionSets sets, ProductionOutputs outputs) {
        this.outputs = outputs;
        this.sets = sets;
    }

    @GetMapping
    public ProductionCatalog productionCatalog(@PathVariable String tenant, @PathVariable String project) {
        return sets.catalog(tenant,project);
    }

    @PostMapping("/preview")
    public ProductionReview previewProduction(@PathVariable String tenant, @PathVariable String project,
                                              @RequestBody ProductionCommand command) {
        return sets.preview(tenant,project,command);
    }

    @PostMapping("/confirm")
    public Pin confirmProduction(@PathVariable String tenant, @PathVariable String project,
                                 @RequestBody ProductionConfirmation confirmation) {
        return sets.confirm(tenant,project,confirmation);
    }

    @GetMapping("/receipts/{operation}")
    public Pin productionReceipt(@PathVariable String tenant, @PathVariable String project,
                                 @PathVariable UUID operation) {
        return sets.receipt(tenant,project,operation);
    }

    @PostMapping("/receipts/{operation}/close")
    public boolean closeProduction(@PathVariable String tenant, @PathVariable String project,
                                   @PathVariable UUID operation) {
        return sets.close(tenant,project,operation);
    }
}
