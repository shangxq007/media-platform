-- Definitions contain portable settings. No library record owns a timeline placement or a media asset.
CREATE TABLE timeline.creative_recipe (
    tenant_id varchar(64) NOT NULL,
    recipe_id varchar(64) NOT NULL,
    owner_project_id varchar(64) NOT NULL,
    current_version integer NOT NULL CHECK (current_version > 0),
    archived boolean NOT NULL DEFAULT false,
    PRIMARY KEY (tenant_id, recipe_id),
    FOREIGN KEY (tenant_id, owner_project_id) REFERENCES identity.project(tenant_id, id)
);
CREATE INDEX creative_recipe_owner ON timeline.creative_recipe(tenant_id, owner_project_id);

CREATE TABLE timeline.creative_recipe_version (
    tenant_id varchar(64) NOT NULL,
    recipe_id varchar(64) NOT NULL,
    version integer NOT NULL CHECK (version > 0),
    name varchar(120) NOT NULL,
    content_digest char(64) NOT NULL,
    definition jsonb NOT NULL CHECK (jsonb_typeof(definition) = 'object'),
    author_id varchar(128) NOT NULL,
    source_revision_id varchar(64) NOT NULL,
    PRIMARY KEY (tenant_id, recipe_id, version),
    FOREIGN KEY (tenant_id, recipe_id) REFERENCES timeline.creative_recipe
);

CREATE TABLE timeline.creative_recipe_grant (
    tenant_id varchar(64) NOT NULL,
    recipe_id varchar(64) NOT NULL,
    destination_project_id varchar(64) NOT NULL,
    PRIMARY KEY (tenant_id, recipe_id, destination_project_id),
    FOREIGN KEY (tenant_id, recipe_id) REFERENCES timeline.creative_recipe,
    FOREIGN KEY (tenant_id, destination_project_id) REFERENCES identity.project(tenant_id, id)
);
CREATE INDEX creative_recipe_discovery ON timeline.creative_recipe_grant(tenant_id, destination_project_id);
