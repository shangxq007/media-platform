package com.example.platform.web;

import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.example.platform.ingest.preflight.policy.diagnostics.IngestPreflightPolicyDiagnosticsService;
import com.example.platform.storage.delivery.diagnostics.StorageDeliveryProfileDiagnosticsService;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class DevDiagnosticsAccessTest {
    @Test
    void everyGlobalDiagnosticRequiresPlatformAdministrationBeforeReadingTheCatalog() throws Exception {
        var storage = mock(StorageDeliveryProfileDiagnosticsService.class);
        var ingest = mock(IngestPreflightPolicyDiagnosticsService.class);
        var mvc = MockMvcBuilders.standaloneSetup(new DevStorageDeliveryProfileDiagnosticsController(storage),
                        new DevIngestPreflightPolicyDiagnosticsController(ingest))
                .setControllerAdvice(new GlobalExceptionHandler(Optional.empty())).build();
        String profiles = "/dev/storage-delivery-profiles";
        String policy = "/dev/ingest/preflight-policy";
        var routes = List.of(profiles, profiles + "/preview-r2-signed-url", profiles + "/validation",
                policy, policy + "/config", policy + "/decision-semantics");
        for (String route : routes) {
            mvc.perform(get(route).header("identity.platformAdministrator", "true"))
                    .andExpect(status().isForbidden());
            mvc.perform(get(route).requestAttr("identity.platformAdministrator", false)
                    .requestAttr("jwt.roles", List.of("ADMIN"))).andExpect(status().isForbidden());
        }
        verifyNoInteractions(storage, ingest);
        for (String route : routes) {
            mvc.perform(get(route).requestAttr("identity.platformAdministrator", true))
                    .andExpect(route.endsWith("/preview-r2-signed-url") ? status().isNotFound() : status().isOk());
        }
        verify(storage).getDiagnostics();
        verify(storage).getProfileDiagnostics(any());
        verify(storage).getValidationDiagnostics();
        verify(ingest).getDiagnostics();
        verify(ingest).getConfigDiagnostics();
        verify(ingest).getDecisionSemantics();
    }
}
