package com.example.platform.render.infrastructure.font;

import java.util.Set;

final class HarfBuzzShapingValidator implements FontCoverageChecker {
    @Override public String checkerName() { return "HarfBuzzShapingValidator"; }
    @Override public boolean enabled() { return false; }

    @Override
    public CoverageResult checkCoverage(Set<Integer> requiredCodePoints, Set<String> requiredScripts) {
        return new CoverageResult(Set.of(), requiredCodePoints, Set.of(), requiredScripts);
    }
}
