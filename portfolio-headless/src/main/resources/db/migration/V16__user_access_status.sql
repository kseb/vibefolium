ALTER TABLE users ADD COLUMN access_status VARCHAR(10);

UPDATE users SET access_status = CASE WHEN enabled THEN 'ACTIVE' ELSE 'SUSPENDED' END;

ALTER TABLE users
    ALTER COLUMN access_status SET NOT NULL,
    ALTER COLUMN access_status SET DEFAULT 'PENDING',
    ADD CONSTRAINT ck_users_access_status CHECK (access_status IN ('PENDING', 'ACTIVE', 'SUSPENDED')),
    DROP COLUMN enabled;
