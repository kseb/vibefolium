ALTER TABLE taxonomies ADD COLUMN IF NOT EXISTS managed_key VARCHAR(40);
CREATE UNIQUE INDEX IF NOT EXISTS uq_taxonomies_workspace_managed_key ON taxonomies (workspace_id, managed_key)
    WHERE managed_key IS NOT NULL;

ALTER TABLE classification_assignments ADD COLUMN IF NOT EXISTS source_type VARCHAR(10) NOT NULL DEFAULT 'MANUAL';
ALTER TABLE classification_assignments ADD COLUMN IF NOT EXISTS provider VARCHAR(80);
ALTER TABLE classification_assignments ADD COLUMN IF NOT EXISTS provider_key VARCHAR(200);
ALTER TABLE classification_assignments ADD COLUMN IF NOT EXISTS provider_version VARCHAR(40);
ALTER TABLE classification_assignments ADD COLUMN IF NOT EXISTS as_of_date DATE;
ALTER TABLE classification_assignments ADD COLUMN IF NOT EXISTS last_refreshed_at TIMESTAMP WITH TIME ZONE;
DO $$
BEGIN
    IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'ck_classification_assignments_source') THEN
        ALTER TABLE classification_assignments ADD CONSTRAINT ck_classification_assignments_source
            CHECK (source_type IN ('AUTO', 'MANUAL'));
    END IF;
END $$;

CREATE TABLE IF NOT EXISTS security_classification_states (
    workspace_id UUID NOT NULL,
    security_id UUID NOT NULL,
    taxonomy_id UUID NOT NULL,
    management_mode VARCHAR(10) NOT NULL DEFAULT 'AUTO',
    status VARCHAR(20) NOT NULL DEFAULT 'ELIGIBLE',
    provider VARCHAR(80),
    provider_key VARCHAR(200),
    provider_version VARCHAR(40),
    identifier_fingerprint VARCHAR(300),
    as_of_date DATE,
    last_attempt_at TIMESTAMP WITH TIME ZONE,
    last_success_at TIMESTAMP WITH TIME ZONE,
    message VARCHAR(1000),
    proposal JSONB,
    PRIMARY KEY (workspace_id, security_id, taxonomy_id),
    CONSTRAINT fk_security_classification_states_security FOREIGN KEY (security_id, workspace_id)
        REFERENCES securities(id, workspace_id) ON DELETE CASCADE,
    CONSTRAINT fk_security_classification_states_taxonomy FOREIGN KEY (taxonomy_id, workspace_id)
        REFERENCES taxonomies(id, workspace_id) ON DELETE CASCADE,
    CONSTRAINT ck_security_classification_states_mode CHECK (management_mode IN ('AUTO', 'MANUAL')),
    CONSTRAINT ck_security_classification_states_status CHECK
        (status IN ('ELIGIBLE', 'PROPOSED', 'CURRENT', 'STALE', 'UNSUPPORTED', 'AMBIGUOUS', 'PARTIAL', 'FAILED'))
);

CREATE INDEX IF NOT EXISTS ix_security_classification_states_refresh
    ON security_classification_states (status, last_success_at)
    WHERE management_mode = 'AUTO';
