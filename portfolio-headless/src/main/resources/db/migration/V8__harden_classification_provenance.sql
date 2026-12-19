ALTER TABLE classification_assignments ADD COLUMN IF NOT EXISTS provider_quality VARCHAR(40);
ALTER TABLE classification_assignments ADD COLUMN IF NOT EXISTS exposure_basis VARCHAR(40);
ALTER TABLE classification_assignments ADD COLUMN IF NOT EXISTS normalization_version INTEGER;

ALTER TABLE security_classification_states ADD COLUMN IF NOT EXISTS provider_quality VARCHAR(40);
ALTER TABLE security_classification_states ADD COLUMN IF NOT EXISTS exposure_basis VARCHAR(40);
ALTER TABLE security_classification_states ADD COLUMN IF NOT EXISTS normalization_version INTEGER;
