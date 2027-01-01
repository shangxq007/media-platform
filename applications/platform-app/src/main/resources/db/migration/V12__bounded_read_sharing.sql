-- A share identifies an occurrence, not a business key. Legacy grants have
-- no confirmation, so installing this migration cannot legitimize them.
ALTER TABLE identity.project ADD COLUMN share_owner_id varchar(64);
ALTER TABLE identity.project ADD COLUMN share_instance uuid NOT NULL DEFAULT gen_random_uuid();
ALTER TABLE render.render_job ADD COLUMN share_instance uuid NOT NULL DEFAULT gen_random_uuid();
ALTER TABLE render.client_export_session ADD COLUMN share_instance uuid NOT NULL DEFAULT gen_random_uuid();

-- Reissue the identity on every ordinary insertion, even if a caller copies
-- all the old values. Only a verified, complete restore retains original bytes.
CREATE FUNCTION public.rotate_share_instance() RETURNS trigger
LANGUAGE plpgsql SET search_path = pg_catalog AS $$
DECLARE col text;
BEGIN
    IF TG_OP = 'INSERT' THEN
        NEW.share_instance := gen_random_uuid();
        RETURN NEW;
    END IF;
    NEW.share_instance := OLD.share_instance;
    FOREACH col IN ARRAY TG_ARGV LOOP
        IF to_jsonb(NEW)->col IS DISTINCT FROM to_jsonb(OLD)->col THEN
            NEW.share_instance := gen_random_uuid();
            IF TG_TABLE_SCHEMA = 'identity' THEN
                NEW.share_owner_id := NULL;
            END IF;
            EXIT;
        END IF;
    END LOOP;
    RETURN NEW;
END
$$;
REVOKE ALL ON FUNCTION public.rotate_share_instance() FROM PUBLIC;
CREATE TRIGGER share_project_instance BEFORE INSERT OR UPDATE OF id, tenant_id, workspace_id, share_instance ON identity.project
    FOR EACH ROW EXECUTE FUNCTION public.rotate_share_instance('id','tenant_id','workspace_id');
CREATE TRIGGER share_session_instance BEFORE INSERT OR UPDATE OF id, tenant_id, workspace_id, project_id, share_instance ON render.client_export_session
    FOR EACH ROW EXECUTE FUNCTION public.rotate_share_instance('id','tenant_id','workspace_id','project_id');
CREATE TRIGGER share_job_instance BEFORE INSERT OR UPDATE OF id, tenant_id, project_id, share_instance ON render.render_job
    FOR EACH ROW EXECUTE FUNCTION public.rotate_share_instance('id','tenant_id','project_id');

-- Epochs change only when the exact authorizing facts change. A restored
-- assignment or re-enabled identity cannot revive an earlier confirmation.
CREATE FUNCTION public.rotate_share_epoch() RETURNS trigger
LANGUAGE plpgsql SET search_path = pg_catalog AS $$
DECLARE col text;
BEGIN
    IF TG_OP = 'INSERT' THEN
        NEW.share_epoch := gen_random_uuid();
        RETURN NEW;
    END IF;
    NEW.share_epoch := OLD.share_epoch;
    FOREACH col IN ARRAY TG_ARGV LOOP
        IF to_jsonb(NEW)->col IS DISTINCT FROM to_jsonb(OLD)->col THEN
            NEW.share_epoch := gen_random_uuid();
            EXIT;
        END IF;
    END LOOP;
    RETURN NEW;
END
$$;
REVOKE ALL ON FUNCTION public.rotate_share_epoch() FROM PUBLIC;
ALTER TABLE identity.project ADD COLUMN share_epoch uuid NOT NULL DEFAULT gen_random_uuid();
CREATE TRIGGER share_epoch_change BEFORE INSERT OR UPDATE OF id, tenant_id, workspace_id, status, share_owner_id, share_epoch ON identity.project
    FOR EACH ROW EXECUTE FUNCTION public.rotate_share_epoch('id','tenant_id','workspace_id','status','share_owner_id');
ALTER TABLE identity.workspace ADD COLUMN share_epoch uuid NOT NULL DEFAULT gen_random_uuid();
CREATE TRIGGER share_epoch_change BEFORE INSERT OR UPDATE OF id, tenant_id, status, share_epoch ON identity.workspace
    FOR EACH ROW EXECUTE FUNCTION public.rotate_share_epoch('id','tenant_id','status');
ALTER TABLE identity.tenant ADD COLUMN share_epoch uuid NOT NULL DEFAULT gen_random_uuid();
CREATE TRIGGER share_epoch_change BEFORE INSERT OR UPDATE OF id, status, share_epoch ON identity.tenant
    FOR EACH ROW EXECUTE FUNCTION public.rotate_share_epoch('id','status');
ALTER TABLE identity.account ADD COLUMN share_epoch uuid NOT NULL DEFAULT gen_random_uuid();
CREATE TRIGGER share_epoch_change BEFORE INSERT OR UPDATE OF id, status, issuer, subject, share_epoch ON identity.account
    FOR EACH ROW EXECUTE FUNCTION public.rotate_share_epoch('id','status','issuer','subject');
ALTER TABLE identity."user" ADD COLUMN share_epoch uuid NOT NULL DEFAULT gen_random_uuid();
CREATE TRIGGER share_epoch_change BEFORE INSERT OR UPDATE OF id, tenant_id, account_id, status, share_epoch ON identity."user"
    FOR EACH ROW EXECUTE FUNCTION public.rotate_share_epoch('id','tenant_id','account_id','status');
ALTER TABLE identity.workspace_member ADD COLUMN share_epoch uuid NOT NULL DEFAULT gen_random_uuid();
CREATE TRIGGER share_epoch_change BEFORE INSERT OR UPDATE OF id, workspace_id, user_id, status, share_epoch ON identity.workspace_member
    FOR EACH ROW EXECUTE FUNCTION public.rotate_share_epoch('id','workspace_id','user_id','status');
ALTER TABLE identity.user_role_assignment ADD COLUMN share_epoch uuid NOT NULL DEFAULT gen_random_uuid();
CREATE TRIGGER share_epoch_change BEFORE INSERT OR UPDATE OF id, user_id, tenant_id, project_id, workspace_id, role_id, share_epoch ON identity.user_role_assignment
    FOR EACH ROW EXECUTE FUNCTION public.rotate_share_epoch('id','user_id','tenant_id','project_id','workspace_id','role_id');
ALTER TABLE identity.role_permission ADD COLUMN share_epoch uuid NOT NULL DEFAULT gen_random_uuid();
CREATE TRIGGER share_epoch_change BEFORE INSERT OR UPDATE OF id, role_id, permission_id, share_epoch ON identity.role_permission
    FOR EACH ROW EXECUTE FUNCTION public.rotate_share_epoch('id','role_id','permission_id');
ALTER TABLE identity.permission ADD COLUMN share_epoch uuid NOT NULL DEFAULT gen_random_uuid();
CREATE TRIGGER share_epoch_change BEFORE INSERT OR UPDATE OF id, permission_key, share_epoch ON identity.permission
    FOR EACH ROW EXECUTE FUNCTION public.rotate_share_epoch('id','permission_key');

CREATE TABLE identity.share_option (
    option_id varchar(64) PRIMARY KEY,
    tenant_id varchar(64) NOT NULL,
    workspace_id varchar(64) NOT NULL,
    project_id varchar(64) NOT NULL,
    project_instance uuid NOT NULL,
    project_epoch uuid NOT NULL,
    source_kind varchar(32) NOT NULL CHECK (source_kind IN ('PROJECT','CLIENT_SESSION','RENDER_JOB')),
    resource_id varchar(128) NOT NULL,
    source_instance uuid NOT NULL,
    issuer_id varchar(64) NOT NULL,
    delegate_id varchar(64) NOT NULL,
    recipient_id varchar(64) NOT NULL,
    issuer_proof text NOT NULL,
    delegate_proof text NOT NULL,
    recipient_proof text NOT NULL,
    issued_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    expires_at timestamptz NOT NULL,
    withdrawn_at timestamptz,
    CHECK (issuer_id <> delegate_id AND issued_at < expires_at)
);
CREATE INDEX share_option_lookup ON identity.share_option
    (tenant_id, delegate_id, project_id, source_instance, recipient_id) WHERE withdrawn_at IS NULL;

-- The most recent explicit confirmation is the only usable one. No inference
-- from an older version, a label, timestamp or a subsequently issued option.
CREATE TABLE entitlement.share_confirmation (
    revision bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    grant_id varchar(64) NOT NULL REFERENCES entitlement.shared_resource_grant(grant_id),
    tenant_id varchar(64) NOT NULL,
    workspace_id varchar(64) NOT NULL,
    project_id varchar(64) NOT NULL,
    project_instance uuid NOT NULL,
    project_epoch uuid NOT NULL,
    source_kind varchar(32) NOT NULL CHECK (source_kind IN ('PROJECT','CLIENT_SESSION','RENDER_JOB')),
    resource_id varchar(128) NOT NULL,
    source_instance uuid NOT NULL,
    grantor_id varchar(64) NOT NULL,
    recipient_id varchar(64) NOT NULL,
    grantor_proof text NOT NULL,
    recipient_proof text NOT NULL,
    option_id varchar(64) REFERENCES identity.share_option(option_id),
    confirmed_at timestamptz NOT NULL DEFAULT clock_timestamp()
);
CREATE INDEX share_confirmation_current ON entitlement.share_confirmation (grant_id, revision DESC);
