-- Project planning assets retain every revision. A primary key collision rejects a competing append.
CREATE TABLE timeline.creative_asset_version (
    tenant_id varchar(64) NOT NULL,
    project_id varchar(64) NOT NULL,
    asset_id uuid NOT NULL,
    version integer NOT NULL CHECK (version > 0),
    prior_version integer,
    kind varchar(32) NOT NULL,
    title varchar(120) NOT NULL,
    archived boolean NOT NULL DEFAULT false,
    author_id varchar(128) NOT NULL,
    content_digest char(64) NOT NULL,
    definition jsonb NOT NULL CHECK (jsonb_typeof(definition) = 'object'),
    PRIMARY KEY (tenant_id, project_id, asset_id, version),
    FOREIGN KEY (tenant_id, project_id) REFERENCES identity.project(tenant_id, id),
    FOREIGN KEY (tenant_id, project_id, asset_id, prior_version)
        REFERENCES timeline.creative_asset_version(tenant_id, project_id, asset_id, version),
    CHECK ((version = 1 AND prior_version IS NULL) OR
           (version > 1 AND prior_version IS NOT NULL AND prior_version = version - 1))
);
