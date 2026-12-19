-- XML-backed rows were transitional and never contained financial database rows.
DELETE FROM workspaces WHERE storage_mode = 'XML_LEGACY';

ALTER TABLE workspaces DROP CONSTRAINT ck_workspaces_storage_mode;
ALTER TABLE workspaces ADD CONSTRAINT ck_workspaces_storage_mode CHECK (storage_mode = 'DATABASE');
ALTER TABLE workspaces DROP CONSTRAINT ck_workspaces_legacy_reference;
ALTER TABLE workspaces ADD CONSTRAINT ck_workspaces_legacy_reference CHECK (legacy_document_id IS NULL);
ALTER TABLE workspaces DROP CONSTRAINT ck_workspaces_base_currency;
ALTER TABLE workspaces ADD CONSTRAINT ck_workspaces_base_currency CHECK (base_currency ~ '^[A-Z]{3}$');
