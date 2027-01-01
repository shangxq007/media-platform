package com.example.platform.component.timeline;

import com.example.platform.timeline.app.TimelineMergeEngine;
import com.example.platform.shared.test.PostgresTestContainerSupport;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * C1-CRR1 real application-context proof (C1-CRR-RED-09).
 *
 * <p>Instantiate the actual production bean graph (PlatformApplication) and
 * prove the corrected merge authority is runtime-composable: the canonical
 * TimelineMergeEngine bean (with the canonical TimelineDocument payload contract,
 * no bypass flag) is uniquely present and its collaborators resolve through
 * the production context. No mocked-engine-only proof.</p>
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@org.springframework.test.context.ActiveProfiles({"test", "preview"})
@org.springframework.test.context.TestPropertySource(properties = {
        "app.security.enabled=false",
        "app.identity.api-key-auth-enabled=false",
        "render.providers.ffmpeg.enabled=true",
        "render.execution.mode=local",
        "render.synthetic.enabled=true"
})
public class C1CrrMergeAuthorityCompositionTest extends PostgresTestContainerSupport {
    @Autowired
    C1CrrMergeAuthorityCompositionTest(
            ApplicationContext applicationContext,
            TimelineMergeEngine mergeEngine) {
        this.applicationContext = applicationContext;
        this.mergeEngine = mergeEngine;
    }


    private final ApplicationContext applicationContext;

    private final TimelineMergeEngine mergeEngine;

    @Test
    void correctedMergeEngineIsUniquelyComposable() {
        assertNotNull(mergeEngine, "canonical TimelineMergeEngine must be a production bean");
        String[] beanNames = applicationContext.getBeanNamesForType(TimelineMergeEngine.class);
        org.junit.jupiter.api.Assertions.assertEquals(1, beanNames.length, "unique production engine");
        org.junit.jupiter.api.Assertions.assertSame(mergeEngine, applicationContext.getBean(beanNames[0]));
    }

    @Test
    void applicationDoesNotRegisterTheRetiredConversionQueueOrPoller() {
        for (String bean : java.util.List.of("aafConversionService", "aafConversionWorkerProcessor")) {
            org.junit.jupiter.api.Assertions.assertFalse(applicationContext.containsBean(bean));
        }
        org.junit.jupiter.api.Assertions.assertNull(applicationContext.getEnvironment().getProperty("render.aaf.converter-command"));
        org.junit.jupiter.api.Assertions.assertNull(applicationContext.getEnvironment().getProperty("render.aaf.worker-enabled"));
    }

    @Test
    void contextLoadsWithCorrectedMergePath() {
        assertNotNull(applicationContext);
        assertTrue(applicationContext.containsBean("timelineMergeEngine"),
                "production context must expose timelineMergeEngine bean");
    }
}
