CREATE TABLE reconciliation_audit (
    id UUID PRIMARY KEY,
    workspace_id UUID NOT NULL REFERENCES workspaces(id) ON DELETE CASCADE,
    user_id UUID NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    data_version BIGINT NOT NULL,
    change_count INTEGER NOT NULL CHECK (change_count > 0),
    changes_json TEXT NOT NULL,
    consents_json TEXT NOT NULL,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT now()
);
CREATE INDEX ix_reconciliation_audit_workspace ON reconciliation_audit(workspace_id, created_at);
