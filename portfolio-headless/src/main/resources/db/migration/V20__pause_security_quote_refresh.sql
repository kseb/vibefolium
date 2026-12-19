ALTER TABLE securities
    ADD COLUMN quote_refresh_paused boolean NOT NULL DEFAULT false,
    ADD COLUMN quote_pause_reason varchar(500),
    ADD COLUMN quote_pause_review_on date,
    ADD CONSTRAINT ck_security_quote_pause CHECK (
        quote_refresh_paused OR (quote_pause_reason IS NULL AND quote_pause_review_on IS NULL)
    );
