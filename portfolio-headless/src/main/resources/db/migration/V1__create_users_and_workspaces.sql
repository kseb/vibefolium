CREATE TABLE users (
    id UUID PRIMARY KEY,
    oidc_issuer VARCHAR(500) NOT NULL,
    oidc_subject VARCHAR(500) NOT NULL,
    email VARCHAR(320),
    display_name VARCHAR(200) NOT NULL,
    enabled BOOLEAN NOT NULL DEFAULT TRUE,
    last_login_at TIMESTAMP WITH TIME ZONE NOT NULL,
    version BIGINT NOT NULL DEFAULT 0,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL,
    updated_at TIMESTAMP WITH TIME ZONE NOT NULL,
    CONSTRAINT uq_users_oidc_identity UNIQUE (oidc_issuer, oidc_subject)
);

CREATE TABLE workspaces (
    id UUID PRIMARY KEY,
    owner_user_id UUID NOT NULL,
    name VARCHAR(200) NOT NULL,
    base_currency VARCHAR(3),
    storage_mode VARCHAR(20) NOT NULL,
    legacy_document_id VARCHAR(64),
    data_version BIGINT NOT NULL DEFAULT 0,
    version BIGINT NOT NULL DEFAULT 0,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL,
    updated_at TIMESTAMP WITH TIME ZONE NOT NULL,
    CONSTRAINT fk_workspaces_owner FOREIGN KEY (owner_user_id) REFERENCES users(id) ON DELETE CASCADE,
    CONSTRAINT uq_workspaces_owner_name UNIQUE (owner_user_id, name),
    CONSTRAINT uq_workspaces_legacy_document UNIQUE (legacy_document_id),
    CONSTRAINT ck_workspaces_storage_mode CHECK (storage_mode IN ('XML_LEGACY', 'DATABASE')),
    CONSTRAINT ck_workspaces_legacy_reference CHECK (
        (storage_mode = 'XML_LEGACY' AND legacy_document_id IS NOT NULL)
        OR (storage_mode = 'DATABASE' AND legacy_document_id IS NULL)
    ),
    CONSTRAINT ck_workspaces_base_currency CHECK (
        (storage_mode = 'XML_LEGACY' AND (base_currency IS NULL OR base_currency ~ '^[A-Z]{3}$'))
        OR (storage_mode = 'DATABASE' AND base_currency ~ '^[A-Z]{3}$')
    ),
    CONSTRAINT ck_workspaces_versions CHECK (data_version >= 0 AND version >= 0)
);

CREATE INDEX ix_workspaces_owner_updated ON workspaces (owner_user_id, updated_at DESC);
