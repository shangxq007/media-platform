-- Unknown historical attribution stays NULL. Only the server supplies scope.
CREATE FUNCTION policy.reject_event_reassignment() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    RAISE EXCEPTION 'event ownership is immutable';
END $$;

ALTER TABLE policy.audit_records
    ADD COLUMN event_tenant varchar(128),
    ADD COLUMN event_scope varchar(8),
    ADD CHECK (CASE WHEN event_scope IS NULL OR event_scope = 'SYSTEM' THEN event_tenant IS NULL
                    ELSE event_scope = 'TENANT' AND event_tenant IS NOT NULL AND btrim(event_tenant) <> '' END);
CREATE TRIGGER immutable_scope BEFORE UPDATE OF event_tenant, event_scope, id ON policy.audit_records
    FOR EACH ROW EXECUTE FUNCTION policy.reject_event_reassignment();
CREATE INDEX ON policy.audit_records (event_tenant, created_at DESC);

ALTER TABLE notification.notification_event
    ADD COLUMN event_tenant varchar(128),
    ADD COLUMN event_scope varchar(8),
    ADD CHECK (CASE WHEN event_scope IS NULL OR event_scope = 'SYSTEM' THEN event_tenant IS NULL
                    ELSE event_scope = 'TENANT' AND event_tenant IS NOT NULL AND btrim(event_tenant) <> '' END);
CREATE TRIGGER immutable_scope BEFORE UPDATE OF event_tenant, event_scope, id ON notification.notification_event
    FOR EACH ROW EXECUTE FUNCTION policy.reject_event_reassignment();
CREATE INDEX ON notification.notification_event (event_tenant, created_at DESC);

ALTER TABLE notification.notification_delivery
    ADD COLUMN event_tenant varchar(128),
    ADD COLUMN event_scope varchar(8),
    ADD CHECK (CASE WHEN event_scope IS NULL OR event_scope = 'SYSTEM' THEN event_tenant IS NULL
                    ELSE event_scope = 'TENANT' AND event_tenant IS NOT NULL AND btrim(event_tenant) <> '' END);
CREATE TRIGGER immutable_scope BEFORE UPDATE OF event_tenant, event_scope, id ON notification.notification_delivery
    FOR EACH ROW EXECUTE FUNCTION policy.reject_event_reassignment();
CREATE INDEX ON notification.notification_delivery (event_tenant, created_at DESC);

CREATE TRIGGER immutable_event BEFORE UPDATE OF event_id ON notification.notification_delivery
    FOR EACH ROW EXECUTE FUNCTION policy.reject_event_reassignment();
ALTER TABLE notification.notification_event ADD UNIQUE (id, event_tenant);
ALTER TABLE notification.notification_delivery ADD FOREIGN KEY (event_id, event_tenant)
    REFERENCES notification.notification_event (id, event_tenant);
ALTER TABLE notification.notification_delivery_record ADD COLUMN event_id varchar(64);
ALTER TABLE notification.notification_delivery_record ADD FOREIGN KEY (event_id, tenant_id)
    REFERENCES notification.notification_event (id, event_tenant);
CREATE TRIGGER immutable_event BEFORE UPDATE OF event_id, tenant_id ON notification.notification_delivery_record
    FOR EACH ROW EXECUTE FUNCTION policy.reject_event_reassignment();
