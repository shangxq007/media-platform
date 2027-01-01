-- Each immutable draft is the dependency closure of its script, cards, intents and source pins.
CREATE TABLE timeline.storyboard (
    tenant_id varchar(64) NOT NULL,
    project_id varchar(64) NOT NULL,
    board_id uuid NOT NULL,
    current_version integer NOT NULL CHECK (current_version > 0),
    archived boolean NOT NULL DEFAULT false,
    PRIMARY KEY (tenant_id, project_id, board_id),
    FOREIGN KEY (tenant_id, project_id) REFERENCES identity.project(tenant_id, id)
);

CREATE TABLE timeline.storyboard_version (
    tenant_id varchar(64) NOT NULL,
    project_id varchar(64) NOT NULL,
    board_id uuid NOT NULL,
    version integer NOT NULL CHECK (version > 0),
    author_id varchar(128) NOT NULL,
    content_digest char(64) NOT NULL,
    draft jsonb NOT NULL CHECK (jsonb_typeof(draft) = 'object'),
    created_at timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (tenant_id, project_id, board_id, version),
    FOREIGN KEY (tenant_id, project_id, board_id) REFERENCES timeline.storyboard
);

ALTER TABLE timeline.storyboard ADD FOREIGN KEY (tenant_id, project_id, board_id, current_version)
    REFERENCES timeline.storyboard_version DEFERRABLE INITIALLY DEFERRED;
