-- Retain the immutable V3 arrays and admit the versioned editorial label envelope.
-- This changes neither existing row bytes nor the canonical revision or apply receipt.
ALTER TABLE timeline.revision_shot_labels DROP CONSTRAINT revision_shot_labels_shots_check;
ALTER TABLE timeline.revision_shot_labels ADD CONSTRAINT revision_shot_labels_payload_shape CHECK (
    jsonb_typeof(shots) = 'array'
    OR (
        jsonb_typeof(shots) = 'object'
        AND shots ? 'vocabulary'
        AND jsonb_typeof(shots->'vocabulary') = 'object'
        AND shots ? 'shots'
        AND jsonb_typeof(shots->'shots') = 'array'
    )
);
