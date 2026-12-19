CREATE TABLE accounts (
    id UUID PRIMARY KEY,
    workspace_id UUID NOT NULL,
    pp_external_id TEXT NOT NULL,
    name VARCHAR(200) NOT NULL,
    currency_code VARCHAR(3) NOT NULL,
    note TEXT,
    retired BOOLEAN NOT NULL DEFAULT FALSE,
    pp_updated_at TIMESTAMP WITH TIME ZONE,
    rank INTEGER NOT NULL,
    version BIGINT NOT NULL DEFAULT 0,
    CONSTRAINT fk_accounts_workspace FOREIGN KEY (workspace_id) REFERENCES workspaces(id) ON DELETE CASCADE,
    CONSTRAINT uq_accounts_workspace_external UNIQUE (workspace_id, pp_external_id),
    CONSTRAINT uq_accounts_id_workspace UNIQUE (id, workspace_id),
    CONSTRAINT uq_accounts_workspace_rank UNIQUE (workspace_id, rank),
    CONSTRAINT ck_accounts_currency CHECK (currency_code ~ '^[A-Z]{3}$'),
    CONSTRAINT ck_accounts_rank_version CHECK (rank >= 0 AND version >= 0)
);

CREATE INDEX ix_accounts_workspace_name ON accounts (workspace_id, name);

CREATE TABLE investment_portfolios (
    id UUID PRIMARY KEY,
    workspace_id UUID NOT NULL,
    pp_external_id TEXT NOT NULL,
    name VARCHAR(200) NOT NULL,
    note TEXT,
    retired BOOLEAN NOT NULL DEFAULT FALSE,
    reference_account_id UUID,
    pp_updated_at TIMESTAMP WITH TIME ZONE,
    rank INTEGER NOT NULL,
    version BIGINT NOT NULL DEFAULT 0,
    CONSTRAINT fk_portfolios_workspace FOREIGN KEY (workspace_id) REFERENCES workspaces(id) ON DELETE CASCADE,
    CONSTRAINT fk_portfolios_reference_account FOREIGN KEY (reference_account_id, workspace_id)
        REFERENCES accounts(id, workspace_id),
    CONSTRAINT uq_portfolios_workspace_external UNIQUE (workspace_id, pp_external_id),
    CONSTRAINT uq_portfolios_workspace_rank UNIQUE (workspace_id, rank),
    CONSTRAINT ck_portfolios_rank_version CHECK (rank >= 0 AND version >= 0)
);

CREATE INDEX ix_portfolios_workspace_name ON investment_portfolios (workspace_id, name);
CREATE INDEX ix_portfolios_reference_account ON investment_portfolios (reference_account_id);

CREATE TABLE securities (
    id UUID PRIMARY KEY,
    workspace_id UUID NOT NULL,
    pp_external_id TEXT NOT NULL,
    online_id TEXT,
    name VARCHAR(500) NOT NULL,
    currency_code VARCHAR(3) NOT NULL,
    target_currency_code VARCHAR(3),
    note TEXT,
    isin VARCHAR(32),
    wkn VARCHAR(32),
    ticker_symbol VARCHAR(100),
    calendar VARCHAR(100),
    retired BOOLEAN NOT NULL DEFAULT FALSE,
    historical_feed_id TEXT,
    historical_feed_url TEXT,
    latest_feed_id TEXT,
    latest_feed_url TEXT,
    pp_updated_at TIMESTAMP WITH TIME ZONE,
    rank INTEGER NOT NULL,
    version BIGINT NOT NULL DEFAULT 0,
    CONSTRAINT fk_securities_workspace FOREIGN KEY (workspace_id) REFERENCES workspaces(id) ON DELETE CASCADE,
    CONSTRAINT uq_securities_workspace_external UNIQUE (workspace_id, pp_external_id),
    CONSTRAINT uq_securities_workspace_rank UNIQUE (workspace_id, rank),
    CONSTRAINT ck_securities_currency CHECK (currency_code ~ '^[A-Z]{3}$'),
    CONSTRAINT ck_securities_target_currency CHECK (
        target_currency_code IS NULL OR target_currency_code ~ '^[A-Z]{3}$'
    ),
    CONSTRAINT ck_securities_rank_version CHECK (rank >= 0 AND version >= 0)
);

CREATE INDEX ix_securities_workspace_name ON securities (workspace_id, name);
CREATE INDEX ix_securities_workspace_isin ON securities (workspace_id, isin);
CREATE INDEX ix_securities_workspace_ticker ON securities (workspace_id, ticker_symbol);

CREATE TABLE security_properties (
    id UUID PRIMARY KEY,
    security_id UUID NOT NULL,
    property_type VARCHAR(30) NOT NULL,
    property_name TEXT NOT NULL,
    property_value TEXT NOT NULL,
    rank INTEGER NOT NULL,
    CONSTRAINT fk_security_properties_security FOREIGN KEY (security_id) REFERENCES securities(id) ON DELETE CASCADE,
    CONSTRAINT uq_security_properties_identity UNIQUE (security_id, property_type, property_name),
    CONSTRAINT uq_security_properties_rank UNIQUE (security_id, rank),
    CONSTRAINT ck_security_properties_rank CHECK (rank >= 0)
);

CREATE INDEX ix_security_properties_security ON security_properties (security_id);

CREATE TABLE security_prices (
    id UUID PRIMARY KEY,
    security_id UUID NOT NULL,
    price_date DATE NOT NULL,
    price_kind VARCHAR(20) NOT NULL,
    price_scaled BIGINT NOT NULL,
    high_scaled BIGINT,
    low_scaled BIGINT,
    volume BIGINT,
    provider_id TEXT,
    provider_observation_key TEXT,
    observed_at TIMESTAMP WITH TIME ZONE,
    version BIGINT NOT NULL DEFAULT 0,
    CONSTRAINT fk_security_prices_security FOREIGN KEY (security_id) REFERENCES securities(id) ON DELETE CASCADE,
    CONSTRAINT uq_security_prices_date_kind UNIQUE (security_id, price_date, price_kind),
    CONSTRAINT ck_security_prices_kind CHECK (price_kind IN ('HISTORICAL', 'LATEST')),
    CONSTRAINT ck_security_prices_latest_fields CHECK (
        price_kind = 'LATEST' OR (high_scaled IS NULL AND low_scaled IS NULL AND volume IS NULL)
    ),
    CONSTRAINT ck_security_prices_version CHECK (version >= 0)
);

CREATE INDEX ix_security_prices_security_date ON security_prices (security_id, price_date DESC);
CREATE INDEX ix_security_prices_provider_observation ON security_prices (provider_observation_key)
    WHERE provider_observation_key IS NOT NULL;
