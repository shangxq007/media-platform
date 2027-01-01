-- Project editorial metadata. A label save must never write the canonical timeline.
CREATE TABLE timeline.revision_shot_labels (
    tenant_id varchar(64) NOT NULL,
    project_id varchar(64) NOT NULL,
    revision_id varchar(64) NOT NULL,
    label_version integer NOT NULL CHECK (label_version > 0),
    save_id uuid NOT NULL,
    saved_by text NOT NULL,
    shots jsonb NOT NULL CHECK (jsonb_typeof(shots) = 'array'),
    saved_at timestamptz NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT pk_revision_shot_labels PRIMARY KEY (tenant_id, project_id, revision_id, label_version),
    CONSTRAINT uq_revision_shot_labels_save UNIQUE (tenant_id, project_id, revision_id, save_id),
    CONSTRAINT fk_revision_shot_labels_revision
        FOREIGN KEY (tenant_id, project_id, revision_id)
        REFERENCES timeline.timeline_revision (tenant_id, project_id, id) ON DELETE RESTRICT
);
