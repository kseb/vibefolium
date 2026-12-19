package name.abuchen.portfolio.headless;

import java.io.IOException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.concurrent.Semaphore;
import java.util.concurrent.atomic.AtomicInteger;

import org.springframework.stereotype.Component;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;

import name.abuchen.portfolio.model.LatestSecurityPrice;
import name.abuchen.portfolio.model.Security;
import name.abuchen.portfolio.online.impl.YahooFinanceQuoteFeed;
import name.abuchen.portfolio.online.impl.YahooSearchProvider;

@Component
final class DefaultMarketDataProviderGateway implements MarketDataProviderGateway
{
    private static final int YAHOO_FAILURES_BEFORE_COOLDOWN = 1;
    private final MarketDataProperties properties;
    private final Clock clock;
    private final Semaphore concurrency;
    private final HeadlessYahooFinanceFeed yahoo;
    private final CoinGeckoMarketDataFeed coinGecko;
    private final Object yahooGate = new Object();
    private Instant nextYahooRequest = Instant.EPOCH;
    private Instant yahooCooldownUntil = Instant.EPOCH;
    private final AtomicInteger consecutiveYahooFailures = new AtomicInteger();

    @Autowired
    DefaultMarketDataProviderGateway(MarketDataProperties properties,
                    @Value("${portfolio.market-data.coingecko-demo-api-key:}") String coinGeckoDemoApiKey,
                    @Value("${portfolio.market-data.coingecko-api-key:}") String coinGeckoApiKey)
    {
        this(properties, Clock.systemUTC(),
                        new HeadlessYahooFinanceFeed(new YahooFinanceSessionClient(Duration.ofSeconds(12))),
                        new CoinGeckoMarketDataFeed(Duration.ofSeconds(12), coinGeckoDemoApiKey, coinGeckoApiKey));
    }

    DefaultMarketDataProviderGateway(MarketDataProperties properties, Clock clock,
                    HeadlessYahooFinanceFeed yahoo, CoinGeckoMarketDataFeed coinGecko)
    {
        this.properties = properties;
        this.clock = clock;
        this.yahoo = yahoo;
        this.coinGecko = coinGecko;
        this.concurrency = new Semaphore(properties.providerConcurrency());
    }

    @Override
    public CurrentQuote current(Security security, MarketDataDemandReason reason) throws Exception
    {
        requireReason(reason);
        return guarded(() -> {
            if (coinGecko.supports(security))
            {
                return new CurrentQuote(coinGecko.latest(security), CoinGeckoMarketDataFeed.ID);
            }

            return withYahoo(() -> new CurrentQuote(yahoo.latest(security), YahooFinanceQuoteFeed.ID));
        });
    }

    @Override
    public HistoricalQuotes historical(Security security, LocalDate from, LocalDate to,
                    MarketDataDemandReason reason) throws Exception
    {
        requireReason(reason);
        return guarded(() -> {
            if (coinGecko.supports(security))
            {
                return new HistoricalQuotes(coinGecko.historical(security, from, to), CoinGeckoMarketDataFeed.ID);
            }

            return withYahoo(() -> {
                List<LatestSecurityPrice> prices = yahoo.historical(security, from, to);
                if (prices.isEmpty())
                    throw new IOException("Yahoo returned no history"); //$NON-NLS-1$
                return new HistoricalQuotes(prices, YahooFinanceQuoteFeed.ID);
            });
        });
    }

    @Override
    public List<Listing> searchListings(String query) throws Exception
    {
        return guarded(() -> withYahoo(() -> new YahooSearchProvider().search(query).stream()
                        .filter(item -> ExternalBenchmarkService.isSymbol(item.getSymbol()))
                        .map(item -> new Listing(ExternalBenchmarkService.normalizeSymbol(item.getSymbol()),
                                        item.getName() == null || item.getName().isBlank() ? item.getSymbol()
                                                        : item.getName(),
                                        item.getExchange(), item.getCurrencyCode()))
                        .distinct().limit(25).toList()));
    }

    @Override
    public ListingHistory historicalListing(String symbol, LocalDate from, LocalDate to) throws Exception
    {
        return guarded(() -> withYahoo(() -> yahoo.historicalListing(symbol, from, to)));
    }

    private <T> T withYahoo(CheckedSupplier<T> supplier) throws Exception
    {
        if (!allowYahooProbe())
            throw new IOException("Yahoo is cooling down after repeated rate-limit failures"); //$NON-NLS-1$
        try
        {
            T result = supplier.get();
            yahooSucceeded();
            return result;
        }
        catch (Exception e)
        {
            if (isYahooRateLimit(e))
                yahooFailed(e);
            throw e;
        }
    }

    @Override
    public boolean isContinuouslyTraded(Security security)
    {
        return coinGecko.supports(security);
    }

    private boolean allowYahooProbe()
    {
        synchronized (yahooGate)
        {
            Instant now = clock.instant();
            if (now.isBefore(yahooCooldownUntil))
                return false;
            Duration wait = Duration.between(now, nextYahooRequest);
            if (!wait.isNegative() && !wait.isZero())
            {
                try
                {
                    Thread.sleep(wait);
                }
                catch (InterruptedException e)
                {
                    Thread.currentThread().interrupt();
                    return false;
                }
            }
            nextYahooRequest = clock.instant().plus(properties.yahooMinimumInterval());
            return true;
        }
    }

    private void yahooSucceeded()
    {
        consecutiveYahooFailures.set(0);
        yahooCooldownUntil = Instant.EPOCH;
    }

    private void yahooFailed(Exception failure)
    {
        int failures = Math.min(12, consecutiveYahooFailures.incrementAndGet());
        if (failures < YAHOO_FAILURES_BEFORE_COOLDOWN)
            return;

        long multiplier = 1L << Math.min(8, failures - YAHOO_FAILURES_BEFORE_COOLDOWN);
        Duration cooldown = properties.yahooInitialCooldown().multipliedBy(multiplier);
        if (cooldown.compareTo(properties.yahooMaximumCooldown()) > 0)
            cooldown = properties.yahooMaximumCooldown();
        yahooCooldownUntil = clock.instant().plus(cooldown);
    }

    private static boolean isYahooRateLimit(Exception failure)
    {
        Throwable current = failure;
        while (current != null)
        {
            if (current.getMessage() != null && current.getMessage().contains("HTTP 429")) //$NON-NLS-1$
                return true;
            current = current.getCause();
        }
        return false;
    }

    private <T> T guarded(CheckedSupplier<T> supplier) throws Exception
    {
        concurrency.acquire();
        try
        {
            return supplier.get();
        }
        finally
        {
            concurrency.release();
        }
    }

    private static void requireReason(MarketDataDemandReason reason)
    {
        if (reason == null)
            throw new IllegalArgumentException("Market-data requests require a demand reason"); //$NON-NLS-1$
    }

    @FunctionalInterface
    private interface CheckedSupplier<T>
    {
        T get() throws Exception;
    }
}
