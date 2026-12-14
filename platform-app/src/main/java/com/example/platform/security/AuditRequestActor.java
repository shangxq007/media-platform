package com.example.platform.security;

import com.example.platform.identity.api.authorization.CanonicalActorResolver;
import com.example.platform.shared.authorization.CanonicalActor;
import java.util.Optional;
import java.util.function.Supplier;
import org.springframework.stereotype.Component;

/** Wire the existing request resolver without a dependency from audit to identity. */
@Component
final class AuditRequestActor implements Supplier<Optional<CanonicalActor>> {
    private final CanonicalActorResolver actors;

    AuditRequestActor(CanonicalActorResolver actors) {
        this.actors = actors;
    }

    @Override
    public Optional<CanonicalActor> get() {
        return actors.resolveCurrentActor();
    }
}
