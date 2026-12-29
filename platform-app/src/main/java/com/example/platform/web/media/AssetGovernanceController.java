package com.example.platform.web.media;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/asset-governance")
@Tag(name = "Asset Governance", description = "Global integrity scans")
public class AssetGovernanceController {

    private final GlobalAssetIntegrityService globalIntegrityService;
    public AssetGovernanceController(GlobalAssetIntegrityService globalIntegrityService) {
        this.globalIntegrityService = globalIntegrityService;
    }

    @PostMapping("/integrity/scan-global")
    @Operation(summary = "跨项目全局完整性扫描", description = "聚合 AST 规则计数并更新 asset.integrity.* 指标")
    public GlobalAssetIntegrityService.GlobalScanReport scanGlobal(
            @RequestParam(defaultValue = "true") boolean recordProblematicData) {
        return globalIntegrityService.scanAll(recordProblematicData);
    }
}
