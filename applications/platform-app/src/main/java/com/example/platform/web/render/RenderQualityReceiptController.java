package com.example.platform.web.render;

import com.example.platform.security.TimelineProjectAuthorizationService;
import com.example.platform.config.render.RenderQualityReceipts;
import org.springframework.web.bind.annotation.*;

@RestController
public class RenderQualityReceiptController {
    private final TimelineProjectAuthorizationService access;
    private final RenderQualityReceipts receipts;

    public RenderQualityReceiptController(TimelineProjectAuthorizationService access, RenderQualityReceipts receipts) {
        this.access = access;
        this.receipts = receipts;
    }

    @GetMapping("/api/tenants/{tenantId}/projects/{projectId}/render-jobs/{jobId}/quality-receipt")
    public RenderQualityReceipts.Receipt read(@PathVariable String tenantId,@PathVariable String projectId,@PathVariable String jobId) {
        access.requireRead(tenantId,projectId);
        return receipts.read(tenantId, projectId, jobId);
    }
}
