ALTER TABLE economic_events
    ADD COLUMN imported_at TIMESTAMP WITH TIME ZONE;

ALTER TABLE economic_events
    ALTER COLUMN imported_at SET DEFAULT now();

COMMENT ON COLUMN economic_events.imported_at IS
    'Immutable time at which the economic event first entered this database. NULL for legacy rows whose import time is unknowable.';
