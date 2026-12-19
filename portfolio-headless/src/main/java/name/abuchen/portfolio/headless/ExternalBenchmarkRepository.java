package name.abuchen.portfolio.headless;

import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import name.abuchen.portfolio.headless.MarketDataProviderGateway.Listing;
import name.abuchen.portfolio.headless.MarketDataProviderGateway.ListingHistory;
import name.abuchen.portfolio.model.SecurityPrice;

@Repository
class ExternalBenchmarkRepository
{
    record Coverage(Listing listing, String provider, LocalDate from, LocalDate to, Instant checkedAt, long revision)
    {
    }

    record Quotes(Coverage coverage, List<SecurityPrice> prices, LocalDate firstQuoteDate)
    {
    }

    private final JdbcTemplate jdbc;

    ExternalBenchmarkRepository(JdbcTemplate jdbc)
    {
        this.jdbc = jdbc;
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    Quotes quotes(String symbol, LocalDate to)
    {
        var coverage = coverage(symbol);
        if (coverage == null)
            return new Quotes(null, List.of(), null);
        var prices = jdbc.query("""
                        SELECT price_date, price_scaled FROM external_benchmark_prices
                        WHERE symbol = ? AND price_date <= ? ORDER BY price_date
                        """, (row, i) -> new SecurityPrice(row.getObject("price_date", LocalDate.class),
                                        row.getLong("price_scaled")), symbol, to);
        LocalDate first = prices.isEmpty() ? jdbc.queryForObject("""
                        SELECT min(price_date) FROM external_benchmark_prices WHERE symbol = ?
                        """, LocalDate.class, symbol) : prices.getFirst().getDate();
        return new Quotes(coverage, prices, first);
    }

    Coverage coverage(String symbol)
    {
        return jdbc.query("""
                        SELECT symbol, name, exchange, currency, provider, checked_from, checked_to, checked_at, revision
                        FROM external_benchmark_listings WHERE symbol = ?
                        """, (row, i) -> new Coverage(
                                        new Listing(row.getString("symbol"), row.getString("name"),
                                                        row.getString("exchange"), row.getString("currency")),
                                        row.getString("provider"), row.getObject("checked_from", LocalDate.class),
                                        row.getObject("checked_to", LocalDate.class),
                                        row.getTimestamp("checked_at").toInstant(), row.getLong("revision")),
                        symbol).stream().findFirst().orElse(null);
    }

    @Transactional
    void save(ListingHistory history, LocalDate from, LocalDate to, Instant checkedAt)
    {
        var listing = history.listing();
        // A disjoint concurrent response cannot mark the gap as downloaded.
        // Keep the stored prices and resume coverage from the confirmed range.
        int updated = jdbc.update("""
                        INSERT INTO external_benchmark_listings
                            (symbol, name, exchange, currency, provider, checked_from, checked_to, checked_at)
                        VALUES (?, ?, ?, ?, ?, ?, ?, ?)
                        ON CONFLICT (symbol) DO UPDATE SET name = EXCLUDED.name, exchange = EXCLUDED.exchange,
                            checked_from = CASE WHEN EXCLUDED.checked_from <= external_benchmark_listings.checked_to + 1
                                AND EXCLUDED.checked_to + 1 >= external_benchmark_listings.checked_from
                                THEN LEAST(external_benchmark_listings.checked_from, EXCLUDED.checked_from)
                                ELSE EXCLUDED.checked_from END,
                            checked_to = CASE WHEN EXCLUDED.checked_from <= external_benchmark_listings.checked_to + 1
                                AND EXCLUDED.checked_to + 1 >= external_benchmark_listings.checked_from
                                THEN GREATEST(external_benchmark_listings.checked_to, EXCLUDED.checked_to)
                                ELSE EXCLUDED.checked_to END,
                            checked_at = CASE WHEN EXCLUDED.checked_to >= external_benchmark_listings.checked_to
                                OR EXCLUDED.checked_to + 1 < external_benchmark_listings.checked_from
                                THEN EXCLUDED.checked_at ELSE external_benchmark_listings.checked_at END,
                            revision = external_benchmark_listings.revision + 1
                        WHERE external_benchmark_listings.currency = EXCLUDED.currency
                            AND external_benchmark_listings.provider = EXCLUDED.provider
                        """, listing.symbol(), listing.name(), listing.exchange(), listing.currency(), history.provider(),
                        from, to, Timestamp.from(checkedAt));
        if (updated != 1)
            throw new IllegalStateException("Benchmark feed or trading currency changed");

        var rows = history.prices().stream().filter(price -> price.getValue() > 0
                        && !price.getDate().isBefore(from) && !price.getDate().isAfter(to))
                        .map(price -> new Object[] { listing.symbol(), price.getDate(), price.getValue() }).toList();
        if (!rows.isEmpty())
            jdbc.batchUpdate("""
                            INSERT INTO external_benchmark_prices (symbol, price_date, price_scaled) VALUES (?, ?, ?)
                            ON CONFLICT (symbol, price_date) DO UPDATE SET price_scaled = EXCLUDED.price_scaled
                            """, rows);
    }
}
