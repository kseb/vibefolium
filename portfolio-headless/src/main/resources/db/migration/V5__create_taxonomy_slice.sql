CREATE TABLE taxonomies (
    id UUID PRIMARY KEY,
    workspace_id UUID NOT NULL,
    pp_external_id TEXT NOT NULL,
    name VARCHAR(500) NOT NULL,
    source TEXT,
    dimensions JSONB,
    rank INTEGER NOT NULL,
    version BIGINT NOT NULL DEFAULT 0,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL,
    updated_at TIMESTAMP WITH TIME ZONE NOT NULL,
    CONSTRAINT fk_taxonomies_workspace FOREIGN KEY (workspace_id) REFERENCES workspaces(id) ON DELETE CASCADE,
    CONSTRAINT uq_taxonomies_workspace_external UNIQUE (workspace_id, pp_external_id),
    CONSTRAINT uq_taxonomies_workspace_rank UNIQUE (workspace_id, rank),
    CONSTRAINT uq_taxonomies_id_workspace UNIQUE (id, workspace_id),
    CONSTRAINT ck_taxonomies_rank_version CHECK (rank >= 0 AND version >= 0)
);

CREATE INDEX ix_taxonomies_workspace ON taxonomies (workspace_id, rank);

CREATE TABLE classifications (
    id UUID PRIMARY KEY,
    workspace_id UUID NOT NULL,
    taxonomy_id UUID NOT NULL,
    pp_external_id TEXT NOT NULL,
    parent_classification_id UUID,
    name VARCHAR(500),
    description TEXT,
    color VARCHAR(16),
    weight_scaled INTEGER NOT NULL,
    rank INTEGER NOT NULL,
    pp_rank INTEGER NOT NULL,
    auxiliary_data JSONB,
    CONSTRAINT fk_classifications_taxonomy FOREIGN KEY (taxonomy_id, workspace_id)
        REFERENCES taxonomies(id, workspace_id) ON DELETE CASCADE,
    CONSTRAINT uq_classifications_taxonomy_external UNIQUE (taxonomy_id, pp_external_id),
    CONSTRAINT uq_classifications_id_taxonomy UNIQUE (id, taxonomy_id),
    CONSTRAINT uq_classifications_id_workspace UNIQUE (id, workspace_id),
    CONSTRAINT fk_classifications_parent FOREIGN KEY (parent_classification_id, taxonomy_id)
        REFERENCES classifications(id, taxonomy_id),
    CONSTRAINT uq_classifications_parent_rank UNIQUE (parent_classification_id, rank),
    CONSTRAINT ck_classifications_weight_rank CHECK (weight_scaled >= 0 AND rank >= 0 AND pp_rank >= 0)
);

CREATE UNIQUE INDEX uq_classifications_taxonomy_root ON classifications (taxonomy_id)
    WHERE parent_classification_id IS NULL;
CREATE INDEX ix_classifications_parent_rank ON classifications (parent_classification_id, rank);

CREATE TABLE classification_assignments (
    id UUID PRIMARY KEY,
    workspace_id UUID NOT NULL,
    classification_id UUID NOT NULL,
    target_kind VARCHAR(20) NOT NULL,
    account_id UUID,
    security_id UUID,
    weight_scaled INTEGER NOT NULL,
    rank INTEGER NOT NULL,
    pp_rank INTEGER NOT NULL,
    auxiliary_data JSONB,
    CONSTRAINT fk_classification_assignments_workspace FOREIGN KEY (workspace_id)
        REFERENCES workspaces(id) ON DELETE CASCADE,
    CONSTRAINT fk_classification_assignments_classification FOREIGN KEY (classification_id, workspace_id)
        REFERENCES classifications(id, workspace_id) ON DELETE CASCADE,
    CONSTRAINT fk_classification_assignments_account FOREIGN KEY (account_id, workspace_id)
        REFERENCES accounts(id, workspace_id),
    CONSTRAINT fk_classification_assignments_security FOREIGN KEY (security_id, workspace_id)
        REFERENCES securities(id, workspace_id),
    CONSTRAINT uq_classification_assignments_rank UNIQUE (classification_id, rank),
    CONSTRAINT ck_classification_assignments_target_kind CHECK (target_kind IN ('ACCOUNT', 'SECURITY')),
    CONSTRAINT ck_classification_assignments_target CHECK (
        (target_kind = 'ACCOUNT' AND account_id IS NOT NULL AND security_id IS NULL)
        OR (target_kind = 'SECURITY' AND account_id IS NULL AND security_id IS NOT NULL)
    ),
    CONSTRAINT ck_classification_assignments_weight_rank CHECK (weight_scaled >= 0 AND rank >= 0 AND pp_rank >= 0)
);

CREATE INDEX ix_classification_assignments_classification ON classification_assignments (classification_id, rank);
CREATE INDEX ix_classification_assignments_account ON classification_assignments (account_id)
    WHERE account_id IS NOT NULL;
CREATE INDEX ix_classification_assignments_security ON classification_assignments (security_id)
    WHERE security_id IS NOT NULL;
