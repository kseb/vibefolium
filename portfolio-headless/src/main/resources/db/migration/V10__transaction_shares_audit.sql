CREATE TABLE transaction_shares_audit (
    id UUID PRIMARY KEY,
    workspace_id UUID NOT NULL REFERENCES workspaces(id) ON DELETE CASCADE,
    transaction_pp_external_id TEXT NOT NULL,
    security_pp_external_id TEXT,
    old_shares_scaled BIGINT NOT NULL,
    new_shares_scaled BIGINT NOT NULL,
    user_id UUID NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    reason TEXT,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT now()
);

CREATE INDEX ix_transaction_shares_audit_workspace ON transaction_shares_audit(workspace_id, created_at);
