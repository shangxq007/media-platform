package com.example.platform.identity.api;

import com.example.platform.identity.api.authorization.CanonicalActorResolver;
import com.example.platform.identity.app.*;
import com.example.platform.shared.authorization.CanonicalActor;
import com.example.platform.shared.web.TenantContext;
import java.time.Instant;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class IdentityValidationTest {
    @Test void optionalKeyUsesOneScopedObservation() {
        var keys = mock(ApiKeyRepository.class);
        var service = new IdentityAccessService(new IdentityProperties(), keys);
        CanonicalActorResolver actors = () -> Optional.of(CanonicalActor.user("a", "t", Set.of(), "local"));
        var controller = new IdentityController(service, actors, mock(TenantProjectService.class));
        TenantContext.set("t");
        try {
            for (String input : new String[]{null, "", "  "}) {
                var result = controller.validate(input);
                assertEquals(false, result.get("valid"));
                assertTrue(result.containsKey("principal"));
                assertNull(result.get("principal"));
            }
            var own = key("t", "a");
            when(keys.findByHashedKey(anyString())).thenReturn(Optional.of(own))
                    .thenReturn(Optional.of(own.withRevokedAt(Instant.now())))
                    .thenReturn(Optional.of(key("t", "b")))
                    .thenReturn(Optional.of(key("other", "a")))
                    .thenReturn(Optional.empty());
            assertEquals("a", controller.validate("fixture").get("principal"));
            for (int i = 0; i < 4; i++) {
                var result = controller.validate("fixture");
                assertEquals(false, result.get("valid"));
                assertNull(result.get("principal"));
            }
            verify(keys, times(5)).findByHashedKey(anyString());
        } finally {
            TenantContext.clear();
        }
    }

    private ApiKeyRecord key(String tenant, String user) {
        return new ApiKeyRecord("id", tenant, "fixture", "hash", user, Instant.EPOCH, null, null);
    }
}
