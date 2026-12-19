package name.abuchen.portfolio.headless;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

import jakarta.annotation.PreDestroy;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import name.abuchen.portfolio.headless.ExternalBenchmarkRepository.Coverage;
import name.abuchen.portfolio.headless.MarketDataProviderGateway.Listing;
import name.abuchen.portfolio.model.ClientReconstruction;
import name.abuchen.portfolio.model.Security;

@Service
class ExternalBenchmarkService
{
    enum Status { REFRESHING, READY, NO_HISTORY, UNAVAILABLE }

    record SearchResult(List<Listing> listings, boolean unavailable)
    {
    }

    record MarketData(String symbol, String exchange, String currency, String provider, Status status,
                    LocalDate firstQuoteDate)
    {
    }

    record Snapshot(Security security, long revision, MarketData marketData)
    {
        boolean refreshing()
        {
            return marketData.status() == Status.REFRESHING;
        }
    }

    private record Range(LocalDate from, LocalDate to) {}

    private static final Logger LOG = LoggerFactory.getLogger(ExternalBenchmarkService.class);
    private static final Pattern SYMBOL = Pattern.compile("[A-Za-z0-9^][A-Za-z0-9.^=_-]{0,39}");
    private final ExternalBenchmarkRepository repository;
    private final MarketDataProviderGateway provider;
    private final Duration freshness;
    private final Clock clock;
    private final Executor executor;
    private final ConcurrentHashMap.KeySetView<String, Boolean> active = ConcurrentHashMap.newKeySet();
    private final LinkedHashMap<String, Instant> retryAfter = new LinkedHashMap<>();
    private final PerformanceResultCache<String, List<Listing>> searchResults = new PerformanceResultCache<>(
                    128, Duration.ofMinutes(5), System::nanoTime);

    @Autowired
    ExternalBenchmarkService(ExternalBenchmarkRepository repository, MarketDataProviderGateway provider,
                    MarketDataProperties properties)
    {
        this(repository, provider, properties.currentPriceFreshness(), Clock.systemDefaultZone(),
                        new ThreadPoolExecutor(1, 1, 0, TimeUnit.SECONDS, new ArrayBlockingQueue<>(128)));
    }

    ExternalBenchmarkService(ExternalBenchmarkRepository repository, MarketDataProviderGateway provider,
                    Duration freshness, Clock clock, Executor executor)
    {
        this.repository = repository;
        this.provider = provider;
        this.freshness = freshness;
        this.clock = clock;
        this.executor = executor;
    }

    SearchResult search(String rawQuery)
    {
        String query = rawQuery == null ? "" : rawQuery.strip();
        if (query.length() < 2 || query.length() > 80)
            return new SearchResult(List.of(), false);
        try
        {
            return new SearchResult(searchResults.get(query.toLowerCase(Locale.ROOT), () -> {
                try
                {
                    return provider.searchListings(query);
                }
                catch (Exception e)
                {
                    throw new IllegalStateException("Benchmark search failed", e);
                }
            }), false);
        }
        catch (RuntimeException e)
        {
            LOG.debug("External benchmark search failed", e);
            return new SearchResult(List.of(), true);
        }
    }

    Snapshot request(String symbol, LocalDate from, LocalDate to)
    {
        var cached = repository.quotes(symbol, to);
        var coverage = cached.coverage();
        var listing = coverage == null ? new Listing(symbol, symbol, null, null) : coverage.listing();
        var benchmark = ClientReconstruction.security("yahoo:" + symbol);
        benchmark.setName(listing.name());
        benchmark.setCurrencyCode(listing.currency());
        benchmark.setTickerSymbol(symbol);
        benchmark.addAllPrices(cached.prices());

        Status status = cached.prices().isEmpty() ? Status.NO_HISTORY : Status.READY;
        if (missingRange(coverage, from, to) != null)
        {
            if (active.contains(symbol) || (canRetry(symbol) && schedule(symbol, from, to)))
                status = Status.REFRESHING;
            else
                status = Status.UNAVAILABLE;
        }
        return new Snapshot(benchmark, coverage == null ? 0 : coverage.revision(),
                        new MarketData(symbol, listing.exchange(), listing.currency(),
                                        coverage == null ? null : coverage.provider(), status,
                                        cached.firstQuoteDate()));
    }

    private boolean schedule(String symbol, LocalDate from, LocalDate to)
    {
        if (!active.add(symbol))
            return true;
        try
        {
            executor.execute(() -> {
                try
                {
                    var range = missingRange(repository.coverage(symbol), from, to);
                    while (range != null)
                    {
                        var history = provider.historicalListing(symbol, range.from(), range.to());
                        if (!symbol.equals(history.listing().symbol()) || history.listing().currency() == null)
                            throw new IllegalStateException("Benchmark identity or trading currency was not confirmed");
                        repository.save(history, range.from(), range.to(), clock.instant());
                        range = missingRange(repository.coverage(symbol), from, to);
                    }
                }
                catch (Exception e)
                {
                    recordFailure(symbol);
                    LOG.warn("External benchmark quotes unavailable for {}", symbol, e);
                }
                finally
                {
                    active.remove(symbol);
                }
            });
            // The snapshot was read before the job started. Poll once even if it finished immediately.
            return true;
        }
        catch (RejectedExecutionException e)
        {
            recordFailure(symbol);
            active.remove(symbol);
            return false;
        }
    }

    private Range missingRange(Coverage stored, LocalDate from, LocalDate to)
    {
        if (stored == null)
            return new Range(from, to);
        if (from.isBefore(stored.from()))
            return new Range(from, stored.from().minusDays(1));

        // A day fetched intraday is provisional. Fetch it again when stale or
        // when extending past it, even if it is now in the past.
        boolean provisional = stored.to().equals(stored.checkedAt().atZone(clock.getZone()).toLocalDate());
        if (to.isAfter(stored.to()))
            return new Range(provisional ? stored.to() : stored.to().plusDays(1), to);
        if (to.equals(stored.to()) && provisional && !clock.instant().isBefore(stored.checkedAt().plus(freshness)))
            return new Range(to, to);
        return null;
    }

    private synchronized boolean canRetry(String symbol)
    {
        Instant next = retryAfter.get(symbol);
        if (next != null && clock.instant().isBefore(next))
            return false;
        retryAfter.remove(symbol);
        return true;
    }

    private synchronized void recordFailure(String symbol)
    {
        retryAfter.put(symbol, clock.instant().plus(Duration.ofMinutes(1)));
        if (retryAfter.size() > 512)
            retryAfter.pollFirstEntry();
    }

    static boolean isSymbol(String symbol)
    {
        return symbol != null && SYMBOL.matcher(symbol.strip()).matches();
    }

    static String normalizeSymbol(String symbol)
    {
        if (!isSymbol(symbol))
            throw new IllegalArgumentException("Invalid benchmark symbol");
        return symbol.strip().toUpperCase(Locale.ROOT);
    }

    @PreDestroy
    void close()
    {
        if (executor instanceof ExecutorService service)
            service.shutdownNow();
    }
}
