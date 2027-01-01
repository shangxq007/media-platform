package com.example.platform.ai;

import com.example.platform.usage.api.*;
import org.springframework.context.ApplicationContext;
import org.springframework.test.util.AopTestUtils;
import org.springframework.test.util.ReflectionTestUtils;
import static org.junit.jupiter.api.Assertions.*;
import com.example.platform.ai.app.AiGatewayService;

public final class GatewayUsage {
    private GatewayUsage() {}
    public static void verify(ApplicationContext context, ObservedRuntimeUsageEmissionPort emission) {
        Object target = AopTestUtils.getUltimateTargetObject(context.getBean(AiGatewayService.class));
        assertSame(emission, ReflectionTestUtils.getField(target, "emissionPort"));
    }
}
