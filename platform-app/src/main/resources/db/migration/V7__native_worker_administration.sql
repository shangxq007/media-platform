-- A directly managed Worker authenticates using its own infrastructure login. Only the
-- installation owner assigns that login to a physical host and a tenant/workspace.
ALTER TABLE worker_fabric.wf_host_readiness DROP CONSTRAINT wf_host_readiness_pkey;
ALTER TABLE worker_fabric.wf_host_readiness ADD PRIMARY KEY
    (physical_host_id, physical_host_incarnation_id, worker_runtime_id);

CREATE TABLE worker_fabric.wf_native_host (
    host_id varchar(128) PRIMARY KEY,
    concurrent_jobs integer NOT NULL CHECK (concurrent_jobs > 0)
);
CREATE TABLE worker_fabric.wf_native_enrollment (
    node_id varchar(128) PRIMARY KEY,
    login_name name NOT NULL UNIQUE,
    host_id varchar(128) NOT NULL REFERENCES worker_fabric.wf_native_host,
    tenant_id varchar(64) NOT NULL,
    workspace_id varchar(64) NOT NULL REFERENCES identity.workspace(id),
    label varchar(120) NOT NULL,
    preset_version varchar(64),
    policy_version bigint NOT NULL DEFAULT 0 CHECK (policy_version >= 0),
    desired jsonb NOT NULL DEFAULT '{"enabled":[],"devices":[],"slots":1,"drain":false}',
    CHECK (jsonb_typeof(desired) = 'object')
);
CREATE TABLE worker_fabric.wf_native_observation (
    node_id varchar(128) PRIMARY KEY REFERENCES worker_fabric.wf_native_enrollment,
    incarnation varchar(128) NOT NULL,
    generation bigint NOT NULL CHECK (generation > 0),
    acknowledged bigint NOT NULL CHECK (acknowledged >= 0),
    observed_at timestamptz NOT NULL,
    valid_until timestamptz NOT NULL CHECK (valid_until > observed_at),
    inventory jsonb NOT NULL
);
CREATE TABLE worker_fabric.wf_native_policy_audit (
    node_id varchar(128) NOT NULL REFERENCES worker_fabric.wf_native_enrollment,
    request_id uuid NOT NULL,
    tenant_id varchar(64) NOT NULL,
    workspace_id varchar(64) NOT NULL,
    actor_id varchar(128) NOT NULL,
    prior_version bigint NOT NULL,
    version bigint NOT NULL,
    changed_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    previous_policy jsonb NOT NULL,
    desired_policy jsonb NOT NULL,
    PRIMARY KEY (node_id, request_id),
    UNIQUE (node_id, version)
);
-- A Temporal activity's execution slot. Native attempts, byte/resource reservations and
-- artifact fencing remain owned by the existing assignment grant.
CREATE TABLE worker_fabric.wf_native_activity_slot (
    tenant_id varchar(64) NOT NULL,
    work_id varchar(160) NOT NULL,
    node_id varchar(128) NOT NULL REFERENCES worker_fabric.wf_native_enrollment,
    incarnation varchar(128) NOT NULL,
    policy_version bigint NOT NULL,
    activity_run varchar(200) NOT NULL,
    cpu_millicores bigint NOT NULL CHECK (cpu_millicores >= 0),
    memory_bytes bigint NOT NULL CHECK (memory_bytes >= 0),
    scratch_bytes bigint NOT NULL CHECK (scratch_bytes >= 0),
    acquired_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    released_at timestamptz,
    PRIMARY KEY (tenant_id, work_id, activity_run)
);
CREATE UNIQUE INDEX wf_native_one_live_activity ON worker_fabric.wf_native_activity_slot(tenant_id,work_id) WHERE released_at IS NULL;
CREATE INDEX wf_native_node_active_slots ON worker_fabric.wf_native_activity_slot(node_id) WHERE released_at IS NULL;

INSERT INTO identity.permission (id,permission_key,name,resource_type,created_at) VALUES
    ('perm_native_worker_read','worker.nodes.read','Inspect enrolled Workers','workspace',now()),
    ('perm_native_worker_manage','worker.nodes.manage','Manage enrolled Worker policy','workspace',now());

-- Routing reads observations across a scope. Only the bound login can publish that node's facts.
ALTER TABLE worker_fabric.wf_native_observation ENABLE ROW LEVEL SECURITY;
CREATE POLICY native_observation_read ON worker_fabric.wf_native_observation FOR SELECT USING (true);
CREATE POLICY native_observation_insert ON worker_fabric.wf_native_observation FOR INSERT WITH CHECK
    (EXISTS (SELECT 1 FROM worker_fabric.wf_native_enrollment n
              WHERE n.node_id = wf_native_observation.node_id AND n.login_name = session_user));
CREATE POLICY native_observation_update ON worker_fabric.wf_native_observation FOR UPDATE USING
    (EXISTS (SELECT 1 FROM worker_fabric.wf_native_enrollment n
              WHERE n.node_id = wf_native_observation.node_id AND n.login_name = session_user));
ALTER TABLE worker_fabric.wf_native_activity_slot ENABLE ROW LEVEL SECURITY;
CREATE POLICY native_slot_read ON worker_fabric.wf_native_activity_slot FOR SELECT USING (true);
CREATE POLICY native_slot_insert ON worker_fabric.wf_native_activity_slot FOR INSERT WITH CHECK
    (EXISTS (SELECT 1 FROM worker_fabric.wf_native_enrollment n
              WHERE n.node_id = wf_native_activity_slot.node_id AND n.login_name = session_user));
CREATE POLICY native_slot_release ON worker_fabric.wf_native_activity_slot FOR UPDATE USING
    (EXISTS (SELECT 1 FROM worker_fabric.wf_native_enrollment n
              WHERE n.node_id = wf_native_activity_slot.node_id AND n.login_name = session_user));
