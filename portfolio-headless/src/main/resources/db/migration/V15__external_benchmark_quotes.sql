CREATE TABLE external_benchmark_listings (
    symbol TEXT PRIMARY KEY,
    name TEXT NOT NULL,
    exchange TEXT,
    currency TEXT NOT NULL,
    provider TEXT NOT NULL,
    checked_from DATE NOT NULL,
    checked_to DATE NOT NULL,
    checked_at TIMESTAMP WITH TIME ZONE NOT NULL,
    revision BIGINT NOT NULL DEFAULT 1,
    CHECK (checked_from <= checked_to)
);

CREATE TABLE external_benchmark_prices (
    symbol TEXT NOT NULL REFERENCES external_benchmark_listings(symbol) ON DELETE CASCADE,
    price_date DATE NOT NULL,
    price_scaled BIGINT NOT NULL CHECK (price_scaled > 0),
    PRIMARY KEY (symbol, price_date)
);
