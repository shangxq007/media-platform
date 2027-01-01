-- Platform-owned admission and reconciliation identity for external shot generation.
-- The row is committed before a Worker is allowed to contact its provider.
CREATE TABLE workflow.shot_generation_attempt (
    tenant_id varchar(64) NOT NULL,
    project_id varchar(64) NOT NULL,
    result_id uuid NOT NULL,
    run_id varchar(64) NOT NULL UNIQUE,
    request_digest char(64) NOT NULL,
    profile_digest char(64) NOT NULL,
    dispatch_domain_digest char(64) NOT NULL,
    provider_job_id uuid NOT NULL,
    modality varchar(8) NOT NULL CHECK (modality IN ('IMAGE','VIDEO')),
    state varchar(24) NOT NULL CHECK (state IN (
        'ADMITTED','DISPATCHING','CONTACTING','ACCEPTED','SUCCEEDED','FAILED',
        'CANCEL_REQUESTED','CANCELLED','OUTCOME_UNKNOWN','PUBLISHING','PUBLISHED')),
    cancellation_requested boolean NOT NULL DEFAULT false,
    contact_reserved_at timestamptz,
    maximum_output_bytes bigint NOT NULL CHECK (maximum_output_bytes > 0),
    delivery_digest char(64),
    delivery_bytes bigint,
    delivery_artifact_id varchar(256),
    delivery_stream_id varchar(256),
    created_at timestamptz NOT NULL DEFAULT now(),
    updated_at timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (tenant_id, project_id, result_id),
    UNIQUE (provider_job_id),
    FOREIGN KEY (tenant_id, project_id) REFERENCES identity.project(tenant_id, id),
    FOREIGN KEY (run_id) REFERENCES workflow.workflow_run(id) ON DELETE RESTRICT,
    CHECK ((state IN ('PUBLISHING','PUBLISHED') AND delivery_digest IS NOT NULL) OR
           (state NOT IN ('PUBLISHING','PUBLISHED') AND delivery_digest IS NULL)),
    CHECK ((state IN ('PUBLISHING','PUBLISHED') AND delivery_bytes IS NOT NULL
              AND delivery_bytes > 0 AND delivery_bytes <= maximum_output_bytes) OR
           (state NOT IN ('PUBLISHING','PUBLISHED') AND delivery_bytes IS NULL)),
    CHECK ((state='PUBLISHED' AND delivery_artifact_id IS NOT NULL AND delivery_stream_id IS NOT NULL) OR
           (state<>'PUBLISHED' AND delivery_artifact_id IS NULL AND delivery_stream_id IS NULL))
);

CREATE INDEX shot_generation_attempt_run ON workflow.shot_generation_attempt(tenant_id, run_id);
CREATE INDEX shot_generation_attempt_recovery
    ON workflow.shot_generation_attempt(tenant_id, project_id, state, updated_at);

-- A local execution domain admits one provider contact at a time, even if multiple
-- Temporal Workers with the same profile are eligible on the shared task queue.
CREATE TABLE workflow.shot_generation_domain_lease (
    dispatch_domain_digest char(64) PRIMARY KEY,
    tenant_id varchar(64) NOT NULL,
    project_id varchar(64) NOT NULL,
    result_id uuid NOT NULL,
    acquired_at timestamptz NOT NULL DEFAULT now(),
    UNIQUE (tenant_id, project_id, result_id),
    FOREIGN KEY (tenant_id, project_id, result_id)
        REFERENCES workflow.shot_generation_attempt(tenant_id, project_id, result_id) ON DELETE RESTRICT
);

CREATE TABLE workflow.shot_generation_budget (
    tenant_id varchar(64) NOT NULL,
    project_id varchar(64) NOT NULL,
    budget_digest char(64) NOT NULL,
    modality varchar(8) NOT NULL CHECK (modality IN ('IMAGE','VIDEO')),
    maximum_attempts integer NOT NULL CHECK (maximum_attempts > 0),
    reserved_attempts integer NOT NULL DEFAULT 0 CHECK (reserved_attempts >= 0),
    maximum_output_bytes bigint NOT NULL CHECK (maximum_output_bytes > 0),
    reserved_output_bytes bigint NOT NULL DEFAULT 0 CHECK (reserved_output_bytes >= 0),
    PRIMARY KEY (tenant_id, project_id, budget_digest, modality),
    FOREIGN KEY (tenant_id, project_id) REFERENCES identity.project(tenant_id, id),
    CHECK (reserved_attempts <= maximum_attempts),
    CHECK (reserved_output_bytes <= maximum_output_bytes)
);

-- Only the authenticated application writes the registry. Workers use the scoped application
-- contract so an unavailable database or registry always fails closed before provider contact.
GRANT SELECT, INSERT, UPDATE ON workflow.shot_generation_attempt TO mp_api;
GRANT SELECT, INSERT, UPDATE ON workflow.shot_generation_budget TO mp_api;
GRANT SELECT, INSERT, DELETE ON workflow.shot_generation_domain_lease TO mp_api;
