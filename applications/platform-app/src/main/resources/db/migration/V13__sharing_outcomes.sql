-- Invalidate only when the unresolved flag really changes. V12 continues
-- to own all other changes and already protects the epoch from direct edits.
CREATE TRIGGER share_epoch_scope_resolution
BEFORE UPDATE OF scope_unresolved ON identity.user_role_assignment
FOR EACH ROW WHEN (OLD.scope_unresolved IS DISTINCT FROM NEW.scope_unresolved)
EXECUTE FUNCTION public.rotate_share_epoch('scope_unresolved');

-- A completed intent records its original binding, never current authority.
-- This bounded data has a shorter lifecycle than audit and confirmation.
CREATE TABLE entitlement.share_operation_result (
    tenant_id varchar(64) NOT NULL,
    actor_id varchar(64) NOT NULL,
    operation_id varchar(64) NOT NULL,
    operation_kind varchar(16) NOT NULL CHECK (operation_kind IN ('CREATE', 'WITHDRAW')),
    request_digest char(64) NOT NULL,
    grant_id varchar(64) NOT NULL,
    confirmation_revision bigint NOT NULL,
    source_instance uuid NOT NULL,
    completed_at timestamptz NOT NULL,
    PRIMARY KEY (tenant_id, actor_id, operation_id)
);
CREATE INDEX share_operation_expiry ON entitlement.share_operation_result (completed_at);
