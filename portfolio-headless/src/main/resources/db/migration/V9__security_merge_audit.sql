CREATE TABLE security_merge_audit (
    id UUID PRIMARY KEY,
    workspace_id UUID NOT NULL REFERENCES workspaces(id) ON DELETE CASCADE,
    surviving_security_id UUID NOT NULL,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT now(),
    snapshot JSONB NOT NULL
);
CREATE INDEX ix_security_merge_audit_workspace ON security_merge_audit(workspace_id, created_at);
