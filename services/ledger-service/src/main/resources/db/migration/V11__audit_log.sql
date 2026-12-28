-- Who changed what through the API (Stage 7, ADR-0031). A row is written in the transaction of the
-- change, so there is never one without the other.
CREATE TABLE audit_log (
    id         bigint      GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id  uuid        NOT NULL DEFAULT current_tenant(),
    at         timestamptz NOT NULL,
    -- The identity provider's id of the person or service. Names can change hands, ids can't.
    actor      text        NOT NULL,
    actor_name text        NOT NULL,
    -- The application that sent the request.
    client     text        NOT NULL,
    -- The request, such as 'POST /v1/holds/{holdId}/capture', or 'job'.
    action     text        NOT NULL,
    -- What was changed, such as 'hold 01a2bd39-...'.
    target     text        NOT NULL
);
CREATE INDEX audit_log_target_idx ON audit_log (tenant_id, target);
CREATE INDEX audit_log_actor_idx ON audit_log (tenant_id, actor, at);

-- For everybody, the owner included.
CREATE FUNCTION reject_audit_log_change() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    RAISE EXCEPTION 'audit_log can only grow: % is not allowed', TG_OP USING ERRCODE = 'restrict_violation';
END
$$;
CREATE TRIGGER audit_log_is_append_only BEFORE UPDATE OR DELETE ON audit_log
    FOR EACH ROW EXECUTE FUNCTION reject_audit_log_change();
CREATE TRIGGER audit_log_is_never_emptied BEFORE TRUNCATE ON audit_log
    FOR EACH STATEMENT EXECUTE FUNCTION reject_audit_log_change();

ALTER TABLE audit_log ENABLE ROW LEVEL SECURITY;
CREATE POLICY own_tenant ON audit_log TO ${app_role}
    USING (tenant_id = current_tenant()) WITH CHECK (tenant_id = current_tenant());
CREATE POLICY every_tenant ON audit_log TO ${jobs_role} USING (true);

-- The service never needs to read it. Whoever investigates something does that with a role of their own.
GRANT INSERT ON audit_log TO ${app_role};
