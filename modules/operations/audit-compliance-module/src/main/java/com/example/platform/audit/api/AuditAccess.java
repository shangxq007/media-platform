package com.example.platform.audit.api;

import com.example.platform.shared.authorization.ActorType;
import com.example.platform.shared.authorization.CanonicalActor;
import com.example.platform.shared.web.CommonErrorCode;
import com.example.platform.shared.web.PlatformException;
import com.example.platform.shared.web.TenantContext;
import java.util.Optional;
import java.util.function.Supplier;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Component;

@Component
final class AuditAccess {
    private final Supplier<Optional<CanonicalActor>> caller;

    AuditAccess(@Qualifier("auditRequestActor") Supplier<Optional<CanonicalActor>> caller) {
        this.caller = caller;
    }

    CanonicalActor requireActor() {
        var actor = caller.get().orElseThrow(() ->
                new PlatformException(CommonErrorCode.AUTHENTICATION_REQUIRED, "Authentication required"));
        if (actor.tenantId() == null || actor.tenantId().isBlank()
                || !actor.tenantId().equals(TenantContext.get())) {
            throw new PlatformException(CommonErrorCode.INSUFFICIENT_PERMISSION, "Audit tenant mismatch");
        }
        return actor;
    }

    void requireAdministrator() {
        var actor = requireActor();
        if (actor.actorType() != ActorType.USER || actor.accountId() == null || actor.accountId().isBlank()
                || !actor.roles().contains("ADMIN")) {
            throw new PlatformException(CommonErrorCode.INSUFFICIENT_PERMISSION, "Tenant administrator required");
        }
    }
}
