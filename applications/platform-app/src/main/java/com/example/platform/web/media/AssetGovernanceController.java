package com.example.platform.web.media;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/asset-governance")
@Tag(name = "Asset Governance", description = "Tenant administrator integrity scans")
public class AssetGovernanceController {

    private final GlobalAssetIntegrityService globalIntegrityService;
    public AssetGovernanceController(GlobalAssetIntegrityService globalIntegrityService) {
        this.globalIntegrityService = globalIntegrityService;
    }

    @PostMapping("/integrity/scan-global")
    @Operation(summary = "当前租户项目完整性扫描", description = "限管理员，对每个项目核对读取权限，记录问题时另核对写权限")
    public GlobalAssetIntegrityService.GlobalScanReport scanGlobal(
            @RequestParam(defaultValue = "true") boolean recordProblematicData) {
        return globalIntegrityService.scanAll(recordProblematicData);
    }
}
