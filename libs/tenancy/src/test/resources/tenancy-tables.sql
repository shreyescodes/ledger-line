-- One table, protected the way every service's migrations do it.
CREATE FUNCTION current_tenant() RETURNS uuid
    LANGUAGE sql STABLE PARALLEL SAFE
    RETURN current_setting('app.tenant_id')::uuid;

CREATE TABLE note (
    id        integer GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id uuid    NOT NULL DEFAULT current_tenant(),
    body      text    NOT NULL
);

ALTER TABLE note ENABLE ROW LEVEL SECURITY;
CREATE POLICY own_tenant ON note TO app_user
    USING (tenant_id = current_tenant()) WITH CHECK (tenant_id = current_tenant());
CREATE POLICY every_tenant ON note TO jobs_user USING (true);
GRANT SELECT, INSERT, UPDATE, DELETE ON note TO app_user;
GRANT SELECT ON note TO jobs_user;
