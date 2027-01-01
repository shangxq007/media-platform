package com.example.platform.render.app.timeline;

import com.example.platform.shared.web.ConfigurableErrorCode;
import com.example.platform.shared.web.PlatformException;
import java.util.Map;

/** Asset error information owned by render timeline services. */
final class RenderAssetErrors {
    static final String ASSET_NOT_FOUND = "ASSET-404-001";
    static final String ASSET_TOMBSTONED = "ASSET-410-001";
    private static final ConfigurableErrorCode ASSET_NOT_FOUND_CODE = code(ASSET_NOT_FOUND, 404301, 404, "Timeline asset not found in registry", "时间线资产未在注册表中找到");
    private static final ConfigurableErrorCode ASSET_TOMBSTONED_CODE = code(ASSET_TOMBSTONED, 410301, 410, "Timeline asset has been tombstoned", "时间线资产已标记删除（tombstone）");

    private RenderAssetErrors() {}

    static PlatformException assetNotFound(String assetId) { return exception(ASSET_NOT_FOUND_CODE, "assetId", assetId); }
    static PlatformException assetTombstoned(String assetId) { return exception(ASSET_TOMBSTONED_CODE, "assetId", assetId); }

    private static PlatformException exception(ConfigurableErrorCode code, String detailKey, String detailValue) {
        return new PlatformException(code, detailValue, Map.of(detailKey, detailValue), "en");
    }

    private static ConfigurableErrorCode code(String value, int numericCode, int status, String en, String zh) {
        return new ConfigurableErrorCode(value, numericCode, Map.of("en", en, "zh", zh), "render", status);
    }
}
