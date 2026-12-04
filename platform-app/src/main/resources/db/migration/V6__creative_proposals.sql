-- The proposal ledger references an immutable editing basis. Only the canonical batch writer advances HEAD.
CREATE TABLE timeline.creative_proposal (
    tenant_id varchar(64) NOT NULL,
    project_id varchar(64) NOT NULL,
    proposal_id uuid NOT NULL,
    current_version integer NOT NULL CHECK (current_version > 0),
    closed boolean NOT NULL DEFAULT false,
    accepted_version integer,
    accepted_by varchar(128),
    receipt jsonb,
    PRIMARY KEY (tenant_id, project_id, proposal_id),
    FOREIGN KEY (tenant_id, project_id) REFERENCES identity.project(tenant_id, id),
    CHECK ((accepted_version IS NULL AND accepted_by IS NULL AND receipt IS NULL)
        OR (accepted_version IS NOT NULL AND accepted_version = current_version AND accepted_by IS NOT NULL AND receipt IS NOT NULL))
);

CREATE TABLE timeline.creative_proposal_version (
    tenant_id varchar(64) NOT NULL,
    project_id varchar(64) NOT NULL,
    proposal_id uuid NOT NULL,
    version integer NOT NULL CHECK (version > 0),
    predecessor integer,
    author_id varchar(128) NOT NULL,
    origin varchar(24) NOT NULL,
    draft jsonb NOT NULL CHECK (jsonb_typeof(draft) = 'object'),
    content_digest char(64) NOT NULL,
    created_at timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (tenant_id, project_id, proposal_id, version),
    FOREIGN KEY (tenant_id, project_id, proposal_id) REFERENCES timeline.creative_proposal,
    FOREIGN KEY (tenant_id, project_id, proposal_id, predecessor) REFERENCES timeline.creative_proposal_version,
    CHECK ((version = 1 AND predecessor IS NULL) OR (version > 1 AND predecessor IS NOT NULL AND predecessor = version - 1))
);

ALTER TABLE timeline.creative_proposal ADD FOREIGN KEY (tenant_id, project_id, proposal_id, accepted_version)
    REFERENCES timeline.creative_proposal_version;

CREATE TABLE timeline.creative_proposal_review (
    tenant_id varchar(64) NOT NULL,
    project_id varchar(64) NOT NULL,
    proposal_id uuid NOT NULL,
    version integer NOT NULL,
    actor_id varchar(128) NOT NULL,
    review_digest char(64) NOT NULL,
    PRIMARY KEY (tenant_id, project_id, proposal_id, version, actor_id),
    FOREIGN KEY (tenant_id, project_id, proposal_id, version) REFERENCES timeline.creative_proposal_version
);


-- Regrant creates a new review basis. Already completed commands remain recoverable under current rights.
ALTER TABLE timeline.creative_recipe_grant ADD COLUMN grant_instance uuid NOT NULL DEFAULT gen_random_uuid();
