-- New reservations alone can prove pre-send refusal. Existing contacts stay fenced.
ALTER TABLE workflow.shot_generation_attempt
    ADD COLUMN contact_owner_digest varchar(64),
    ADD COLUMN non_start_reason varchar(16),
    ADD CONSTRAINT generation_contact_owner CHECK (
        contact_owner_digest IS NULL OR
        (contact_reserved_at IS NOT NULL AND contact_owner_digest ~ '^[0-9a-f]{64}$')),
    ADD CONSTRAINT generation_non_start CHECK (
        non_start_reason IS NULL OR
        (contact_owner_digest IS NOT NULL AND state IN ('FAILED','CANCELLED')
         AND non_start_reason IN ('BUDGET','AUTHORIZATION','INPUT','CANCELLED')));
