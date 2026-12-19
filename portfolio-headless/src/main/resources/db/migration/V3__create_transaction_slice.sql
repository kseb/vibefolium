ALTER TABLE investment_portfolios
    ADD CONSTRAINT uq_investment_portfolios_id_workspace UNIQUE (id, workspace_id);

ALTER TABLE securities
    ADD CONSTRAINT uq_securities_id_workspace UNIQUE (id, workspace_id);

CREATE TABLE economic_events (
    id UUID PRIMARY KEY,
    workspace_id UUID NOT NULL,
    event_type VARCHAR(40) NOT NULL,
    event_time TIMESTAMP WITHOUT TIME ZONE NOT NULL,
    rank INTEGER NOT NULL,
    version BIGINT NOT NULL DEFAULT 0,
    CONSTRAINT fk_economic_events_workspace FOREIGN KEY (workspace_id) REFERENCES workspaces(id) ON DELETE CASCADE,
    CONSTRAINT uq_economic_events_id_workspace UNIQUE (id, workspace_id),
    CONSTRAINT uq_economic_events_workspace_rank UNIQUE (workspace_id, rank),
    CONSTRAINT ck_economic_events_type CHECK (event_type IN (
        'BUY', 'SELL', 'DIVIDEND', 'DEPOSIT', 'WITHDRAWAL', 'INTEREST', 'INTEREST_CHARGE',
        'FEES', 'FEES_REFUND', 'TAXES', 'TAX_REFUND', 'DELIVERY_INBOUND', 'DELIVERY_OUTBOUND',
        'ACCOUNT_TRANSFER', 'PORTFOLIO_TRANSFER'
    )),
    CONSTRAINT ck_economic_events_rank_version CHECK (rank >= 0 AND version >= 0)
);

CREATE INDEX ix_economic_events_workspace_time ON economic_events (workspace_id, event_time DESC, id);
CREATE INDEX ix_economic_events_workspace_type ON economic_events (workspace_id, event_type);

CREATE TABLE transaction_legs (
    id UUID PRIMARY KEY,
    workspace_id UUID NOT NULL,
    event_id UUID NOT NULL,
    pp_external_id TEXT NOT NULL,
    leg_kind VARCHAR(20) NOT NULL,
    leg_role VARCHAR(20) NOT NULL,
    pp_transaction_type VARCHAR(40) NOT NULL,
    account_id UUID,
    investment_portfolio_id UUID,
    transaction_time TIMESTAMP WITHOUT TIME ZONE NOT NULL,
    ex_date_time TIMESTAMP WITHOUT TIME ZONE,
    currency_code VARCHAR(3) NOT NULL,
    amount_minor BIGINT NOT NULL,
    security_id UUID,
    shares_scaled BIGINT NOT NULL,
    note TEXT,
    source TEXT,
    pp_updated_at TIMESTAMP WITH TIME ZONE,
    rank INTEGER NOT NULL,
    version BIGINT NOT NULL DEFAULT 0,
    CONSTRAINT fk_transaction_legs_event FOREIGN KEY (event_id, workspace_id)
        REFERENCES economic_events(id, workspace_id) ON DELETE CASCADE,
    CONSTRAINT fk_transaction_legs_account FOREIGN KEY (account_id, workspace_id)
        REFERENCES accounts(id, workspace_id),
    CONSTRAINT fk_transaction_legs_portfolio FOREIGN KEY (investment_portfolio_id, workspace_id)
        REFERENCES investment_portfolios(id, workspace_id),
    CONSTRAINT fk_transaction_legs_security FOREIGN KEY (security_id, workspace_id)
        REFERENCES securities(id, workspace_id),
    CONSTRAINT uq_transaction_legs_workspace_external UNIQUE (workspace_id, pp_external_id),
    CONSTRAINT uq_transaction_legs_event_rank UNIQUE (event_id, rank),
    CONSTRAINT ck_transaction_legs_kind CHECK (leg_kind IN ('ACCOUNT', 'PORTFOLIO')),
    CONSTRAINT ck_transaction_legs_role CHECK (leg_role IN ('STANDALONE', 'CASH', 'SECURITY', 'SOURCE', 'DESTINATION')),
    CONSTRAINT ck_transaction_legs_owner CHECK (
        (leg_kind = 'ACCOUNT' AND account_id IS NOT NULL AND investment_portfolio_id IS NULL)
        OR (leg_kind = 'PORTFOLIO' AND account_id IS NULL AND investment_portfolio_id IS NOT NULL)
    ),
    CONSTRAINT ck_transaction_legs_currency CHECK (currency_code ~ '^[A-Z]{3}$'),
    CONSTRAINT ck_transaction_legs_rank_version CHECK (rank >= 0 AND version >= 0)
);

CREATE INDEX ix_transaction_legs_workspace_time ON transaction_legs (workspace_id, transaction_time DESC);
CREATE INDEX ix_transaction_legs_event ON transaction_legs (event_id, rank);
CREATE INDEX ix_transaction_legs_account ON transaction_legs (account_id, transaction_time DESC);
CREATE INDEX ix_transaction_legs_portfolio ON transaction_legs (investment_portfolio_id, transaction_time DESC);
CREATE INDEX ix_transaction_legs_security ON transaction_legs (security_id, transaction_time DESC);

CREATE TABLE transaction_units (
    id UUID PRIMARY KEY,
    transaction_leg_id UUID NOT NULL,
    unit_type VARCHAR(20) NOT NULL,
    rank INTEGER NOT NULL,
    amount_currency_code VARCHAR(3) NOT NULL,
    amount_minor BIGINT NOT NULL,
    forex_currency_code VARCHAR(3),
    forex_amount_minor BIGINT,
    exchange_rate NUMERIC(38, 18),
    CONSTRAINT fk_transaction_units_leg FOREIGN KEY (transaction_leg_id) REFERENCES transaction_legs(id) ON DELETE CASCADE,
    CONSTRAINT uq_transaction_units_leg_rank UNIQUE (transaction_leg_id, rank),
    CONSTRAINT ck_transaction_units_type CHECK (unit_type IN ('GROSS_VALUE', 'FEE', 'TAX')),
    CONSTRAINT ck_transaction_units_amount_currency CHECK (amount_currency_code ~ '^[A-Z]{3}$'),
    CONSTRAINT ck_transaction_units_forex CHECK (
        (forex_currency_code IS NULL AND forex_amount_minor IS NULL AND exchange_rate IS NULL)
        OR (forex_currency_code ~ '^[A-Z]{3}$' AND forex_amount_minor IS NOT NULL AND exchange_rate IS NOT NULL AND exchange_rate > 0)
    ),
    CONSTRAINT ck_transaction_units_rank CHECK (rank >= 0)
);

CREATE INDEX ix_transaction_units_leg ON transaction_units (transaction_leg_id, rank);
