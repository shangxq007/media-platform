package com.example.platform.audit.api;

import com.example.platform.audit.api.dto.CreateAuditRecordRequest;
import com.example.platform.audit.app.AuditCategory;
import com.example.platform.audit.app.AuditService;
import com.example.platform.shared.authorization.CanonicalActor;
import com.example.platform.shared.web.PlatformException;
import com.example.platform.shared.web.TenantContext;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class AuditRecordInputTest {
    private final AuditService service = mock(AuditService.class);
    private final AuditController controller = new AuditController(service,
            () -> Optional.of(CanonicalActor.user("a", "t", Set.of(), "test")));

    @Test void invalidCategoryIsRejectedBeforeRecording() throws Exception {
        MockMvcBuilders.standaloneSetup(controller).build()
                .perform(post("/api/audit/compliance/records").contentType("application/json")
                        .content("{\"category\":\"UNRECOGNIZED\"}"))
                .andExpect(status().isBadRequest());
        verifyNoInteractions(service);
    }

    @Test void onlyTheAuthenticatedActorCanAttributeARecord() {
        TenantContext.set("t");
        try {
            var ok = request("a");
            assertThrows(PlatformException.class, () -> controller.create(request("b")));
            verifyNoInteractions(service);
            when(service.record("USER", "a", "read", "fixture", "id", Map.of(), AuditCategory.SANDBOX))
                    .thenReturn("event");
            assertEquals(Map.of("id", "event"), controller.create(ok));
        } finally {
            TenantContext.clear();
        }
    }

    private CreateAuditRecordRequest request(String actor) {
        return new CreateAuditRecordRequest("USER", actor, "read", "fixture", "id", Map.of(), AuditCategory.SANDBOX);
    }
}
