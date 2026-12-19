package name.abuchen.portfolio.headless;

import java.io.IOException;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Function;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import name.abuchen.portfolio.headless.ApiDtos.PriceValue;
import name.abuchen.portfolio.headless.ApiDtos.QuoteSkipReason;
import name.abuchen.portfolio.headless.ApiDtos.QuoteStatus;
import name.abuchen.portfolio.headless.ApiDtos.QuoteUpdatePhase;
import name.abuchen.portfolio.headless.ApiDtos.QuoteUpdatePhaseStatus;
import name.abuchen.portfolio.headless.ApiDtos.QuoteUpdateResult;
import name.abuchen.portfolio.headless.ApiDtos.QuoteUpdateResultStatus;
import name.abuchen.portfolio.headless.ApiDtos.QuoteUpdateSummary;
import name.abuchen.portfolio.headless.ApiDtos.SecurityQuoteStatus;
import name.abuchen.portfolio.model.LatestSecurityPrice;
import name.abuchen.portfolio.model.Security;
import name.abuchen.portfolio.model.SecurityPrice;
import name.abuchen.portfolio.model.SecurityProperty;
import name.abuchen.portfolio.money.Values;
import name.abuchen.portfolio.online.AuthenticationExpiredException;
import name.abuchen.portfolio.online.Factory;
import name.abuchen.portfolio.online.QuoteFeed;
import name.abuchen.portfolio.online.QuoteFeed.HistoricalUpdatePolicy;
import name.abuchen.portfolio.online.QuoteFeedData;
import name.abuchen.portfolio.online.impl.PortfolioPerformanceFeed;
import name.abuchen.portfolio.online.impl.YahooFinanceQuoteFeed;

@Service
public class QuoteUpdateService
{
    private static final String AUTHENTICATION_UNAVAILABLE = "AUTHENTICATION_UNAVAILABLE"; //$NON-NLS-1$
    private static final String HEADLESS_UNSUPPORTED = "HEADLESS_UNSUPPORTED"; //$NON-NLS-1$
    private static final String INVALID_RESPONSE = "INVALID_RESPONSE"; //$NON-NLS-1$
    private static final String NO_QUOTE = "NO_QUOTE"; //$NON-NLS-1$
    private static final String REMOTE_ERROR = "REMOTE_ERROR"; //$NON-NLS-1$

    private final PortfolioDocumentService documents;
    private final DatabaseCsvWorkspaceAccess databaseWorkspaces;
    private final Function<String, QuoteFeed> feedResolver;
    private final QuoteMonitoring monitoring;
    private final ConcurrentHashMap<String, ReentrantLock> documentLocks = new ConcurrentHashMap<>();

    @Autowired
    QuoteUpdateService(DatabaseCsvWorkspaceAccess databaseWorkspaces, QuoteMonitoring monitoring)
    {
        this(null, databaseWorkspaces, Factory::getQuoteFeedProvider, monitoring);
    }

    QuoteUpdateService(PortfolioDocumentService documents)
    {
        this(documents, null, Factory::getQuoteFeedProvider, null);
    }

    QuoteUpdateService(PortfolioDocumentService documents, Function<String, QuoteFeed> feedResolver)
    {
        this(documents, null, feedResolver, null);
    }

    QuoteUpdateService(DatabaseCsvWorkspaceAccess databaseWorkspaces, Function<String, QuoteFeed> feedResolver,
                    QuoteMonitoring monitoring)
    {
        this(null, databaseWorkspaces, feedResolver, monitoring);
    }

    private QuoteUpdateService(PortfolioDocumentService documents, DatabaseCsvWorkspaceAccess databaseWorkspaces,
                    Function<String, QuoteFeed> feedResolver, QuoteMonitoring monitoring)
    {
        this.documents = documents;
        this.databaseWorkspaces = databaseWorkspaces;
        this.feedResolver = feedResolver;
        this.monitoring = monitoring;
    }

    public QuoteStatus getStatus(String documentId)
    {
        var client = databaseWorkspaces != null ? databaseWorkspaces.currentClient(documentId)
                        : documents.getClient(documentId);
        List<SecurityQuoteStatus> securities = client.getSecurities().stream().map(this::status).toList();
        int configured = (int) securities.stream().filter(s -> "CONFIGURED".equals(s.configurationStatus())).count(); //$NON-NLS-1$
        return new QuoteStatus(securities.size(), configured, securities.size() - configured,
                        lock(documentId).isLocked(), securities);
    }

    public QuoteUpdateSummary updateAll(String documentId)
    {
        if (databaseWorkspaces != null)
            return withLock(documentId, () -> {
                var snapshot = databaseWorkspaces.snapshot(documentId);
                PriceSnapshot before = prices(snapshot.client().getSecurities());
                QuoteUpdateSummary summary = updateAll(snapshot.client(), snapshot.workspaceId());
                if (summary.updated() > 0)
                    commitDatabasePrices(snapshot, before, summary.results(), summary.finishedAt());
                return summary;
            });
        return withLock(documentId, () -> documents.withClientLock(documentId, client -> {
            QuoteUpdateSummary summary = updateAll(client, null);
            if (summary.updated() > 0)
                documents.markDirty(documentId, "MARKET_QUOTES"); //$NON-NLS-1$
            return summary;
        }));
    }

    private QuoteUpdateSummary updateAll(name.abuchen.portfolio.model.Client client, java.util.UUID workspaceId)
    {
        Instant startedAt = Instant.now();
        List<QuoteUpdateResult> results = client.getSecurities().stream().map(security -> update(security, workspaceId)).toList();
        Instant finishedAt = Instant.now();
        int updated = count(results, QuoteUpdateResultStatus.UPDATED);
        int unchanged = count(results, QuoteUpdateResultStatus.UNCHANGED);
        int skipped = count(results, QuoteUpdateResultStatus.SKIPPED);
        int failed = count(results, QuoteUpdateResultStatus.FAILED);
        int fallbackSucceeded = (int) results.stream().filter(QuoteUpdateResult::fallbackSucceeded).count();
        int fallbackFailed = (int) results.stream()
                        .filter(result -> result.fallbackUsed() && !result.fallbackSucceeded()).count();
        return new QuoteUpdateSummary(startedAt, finishedAt, results.size(), results.size() - skipped, updated,
                        unchanged, skipped, failed, fallbackSucceeded, fallbackFailed, results);
    }

    public QuoteUpdateResult updateSecurity(String documentId, String securityId)
    {
        if (databaseWorkspaces != null)
            return withLock(documentId, () -> {
                var snapshot = databaseWorkspaces.snapshot(documentId);
                PriceSnapshot before = prices(snapshot.client().getSecurities());
                QuoteUpdateResult result = update(findSecurity(snapshot.client(), securityId), snapshot.workspaceId());
                if (result.status() == QuoteUpdateResultStatus.UPDATED)
                    commitDatabasePrices(snapshot, before, List.of(result), Instant.now());
                return result;
            });
        return withLock(documentId, () -> documents.withClientLock(documentId, client -> {
            QuoteUpdateResult result = update(findSecurity(client, securityId), null);
            if (result.status() == QuoteUpdateResultStatus.UPDATED)
                documents.markDirty(documentId, "MARKET_QUOTES"); //$NON-NLS-1$
            return result;
        }));
    }

    private void commitDatabasePrices(DatabaseCsvWorkspaceAccess.Snapshot snapshot, PriceSnapshot before,
                    List<QuoteUpdateResult> updateResults, Instant finishedAt)
    {
        List<DatabasePortfolioRepository.LatestPriceUpdate> latest = new ArrayList<>();
        List<DatabasePortfolioRepository.HistoricalPriceUpdate> historical = new ArrayList<>();
        Set<String> observed = new java.util.HashSet<>();
        Map<String, QuoteUpdateResult> results = updateResults.stream()
                        .collect(java.util.stream.Collectors.toMap(QuoteUpdateResult::securityId, value -> value));

        for (Security security : snapshot.client().getSecurities())
        {
            LatestSecurityPrice previousLatest = before.latest().get(security.getUUID());
            LatestSecurityPrice currentLatest = security.getLatest();
            QuoteUpdateResult result = results.get(security.getUUID());
            if (result != null && result.latest().status() != QuoteUpdatePhaseStatus.FAILED
                            && result.latest().status() != QuoteUpdatePhaseStatus.UNAVAILABLE
                            && result.latest().status() != QuoteUpdatePhaseStatus.SKIPPED)
                observed.add(security.getUUID());
            if (!java.util.Objects.equals(previousLatest, currentLatest) && currentLatest != null)
                latest.add(new DatabasePortfolioRepository.LatestPriceUpdate(security.getUUID(),
                                currentLatest.getDate(), currentLatest.getValue(), available(currentLatest.getHigh()),
                                available(currentLatest.getLow()), available(currentLatest.getVolume())));

            Map<LocalDate, Long> previousPrices = before.historical().getOrDefault(security.getUUID(), Map.of());
            for (SecurityPrice price : security.getPrices())
                if (!java.util.Objects.equals(previousPrices.get(price.getDate()), price.getValue()))
                    historical.add(new DatabasePortfolioRepository.HistoricalPriceUpdate(security.getUUID(),
                                    price.getDate(), price.getValue()));
        }

        String provider = updateResults.stream().map(QuoteUpdateResult::effectiveProvider)
                        .filter(value -> value != null && !value.isBlank()).distinct().reduce((left, right) -> "MIXED") //$NON-NLS-1$
                        .orElse("MANUAL_QUOTE_UPDATE"); //$NON-NLS-1$
        databaseWorkspaces.commitMarketData(snapshot, latest, observed, finishedAt, historical, provider);
    }

    private static PriceSnapshot prices(Collection<Security> securities)
    {
        Map<String, LatestSecurityPrice> latest = new HashMap<>();
        Map<String, Map<LocalDate, Long>> historical = new HashMap<>();
        for (Security security : securities)
        {
            if (security.getLatest() != null)
            {
                LatestSecurityPrice price = security.getLatest();
                latest.put(security.getUUID(), new LatestSecurityPrice(price.getDate(), price.getValue(),
                                price.getHigh(), price.getLow(), price.getVolume()));
            }
            historical.put(security.getUUID(), security.getPrices().stream().collect(
                            java.util.stream.Collectors.toMap(SecurityPrice::getDate, SecurityPrice::getValue)));
        }
        return new PriceSnapshot(Map.copyOf(latest), Map.copyOf(historical));
    }

    private QuoteUpdateResult update(Security security, java.util.UUID workspaceId)
    {
        KnownPrice previous = latestKnownPrice(security);
        QuoteSkipReason skipReason = skipReason(security);
        if (skipReason != null)
            return skipped(security, previous, skipReason);

        String configuredHistoricalFeedId = security.getFeed();
        String configuredLatestFeedId = security.getLatestFeed() != null ? security.getLatestFeed()
                        : configuredHistoricalFeedId;
        String historicalFeedId = headlessFeedId(configuredHistoricalFeedId);
        String latestFeedId = headlessFeedId(configuredLatestFeedId);
        QuoteFeed historicalFeed = usableFeed(historicalFeedId);
        QuoteFeed latestFeed = usableFeed(latestFeedId);
        if (historicalFeed == null && latestFeed == null)
        {
            QuoteSkipReason reason = hasConfiguredProvider(configuredHistoricalFeedId)
                            || hasConfiguredProvider(configuredLatestFeedId)
                            ? QuoteSkipReason.UNSUPPORTED_PROVIDER : QuoteSkipReason.NO_PROVIDER;
            return skipped(security, previous, reason);
        }

        String configuredProvider = providers(configuredHistoricalFeedId, configuredLatestFeedId);
        String historicalEffective = historicalFeed != null ? historicalFeed.getId() : null;
        String latestEffective = latestFeed != null ? latestFeed.getId() : null;
        PhaseAttempt historical = historicalFeed != null ? historical(security, historicalFeed)
                        : PhaseAttempt.skipped("NO_HISTORICAL_PROVIDER"); //$NON-NLS-1$

        PhaseAttempt latest = latestFeed != null ? latest(security, latestFeed)
                        : PhaseAttempt.skipped("NO_LATEST_PROVIDER"); //$NON-NLS-1$
        if (workspaceId != null)
        {
            recordAttempt(workspaceId, security, historical, QuoteMonitoring.Kind.HISTORICAL);
            recordAttempt(workspaceId, security, latest, QuoteMonitoring.Kind.LATEST);
        }
        boolean fallbackUsed = PortfolioPerformanceFeed.ID.equals(configuredHistoricalFeedId)
                        || PortfolioPerformanceFeed.ID.equals(configuredLatestFeedId);
        boolean fallbackSucceeded = fallbackUsed
                        && (PortfolioPerformanceFeed.ID.equals(configuredHistoricalFeedId) && historical.successful()
                                        || PortfolioPerformanceFeed.ID.equals(configuredLatestFeedId)
                                                        && latest.successful());

        KnownPrice current = latestKnownPrice(security);
        QuoteUpdateResultStatus status = overallStatus(historical, latest);
        String effectiveProvider = providers(historicalEffective, latestEffective);
        String message = message(status, fallbackUsed, fallbackSucceeded, historical, latest);
        return new QuoteUpdateResult(security.getUUID(), security.getName(), configuredProvider, effectiveProvider,
                        fallbackUsed, fallbackSucceeded, status, null, historical.outcome(), latest.outcome(),
                        priceValue(previous, security), priceValue(current, security),
                        current != null ? current.date() : null, message);
    }

    private void recordAttempt(java.util.UUID workspaceId, Security security, PhaseAttempt attempt, QuoteMonitoring.Kind kind)
    {
        if (!attempt.attempted())
            return;
        var problem = switch (attempt.outcome().reason())
        {
            case null -> null;
            case AUTHENTICATION_UNAVAILABLE -> QuoteMonitoring.Problem.AUTHENTICATION;
            case INVALID_RESPONSE -> QuoteMonitoring.Problem.INVALID_DATA;
            case NO_QUOTE -> QuoteMonitoring.Problem.NO_DATA;
            default -> QuoteMonitoring.providerProblem(attempt.outcome().technicalDetails());
        };
        monitoring.attempted(workspaceId, security, kind, QuoteMonitoring.Source.MANUAL, problem);
    }

    private PhaseAttempt historical(Security security, QuoteFeed feed)
    {
        if (YahooFinanceQuoteFeed.ID.equals(feed.getId()) && isBlank(security.getTickerSymbol()))
            return PhaseAttempt.skipped(QuoteSkipReason.NO_TICKER.name());
        try
        {
            QuoteFeedData data = feed.getHistoricalQuotes(security, false);
            boolean modified = applyHistoricalQuotes(feed, security, data);
            if (data.getErrors().isEmpty())
                return PhaseAttempt.success(modified);
            String details = errorDetails(data.getErrors());
            if (modified || !data.getLatestPrices().isEmpty())
                return PhaseAttempt.partial(modified, failureReason(data.getErrors().getFirst()), details);
            return PhaseAttempt.failure(failureReason(data.getErrors().getFirst()), details,
                            containsAuthenticationFailure(data.getErrors()));
        }
        catch (Exception exception)
        {
            return PhaseAttempt.failure(failureReason(exception), safeMessage(exception),
                            containsAuthenticationFailure(exception));
        }
    }

    private PhaseAttempt latest(Security security, QuoteFeed feed)
    {
        Security fetchSecurity = withLatestTicker(security);
        if (YahooFinanceQuoteFeed.ID.equals(feed.getId()) && isBlank(fetchSecurity.getTickerSymbol()))
            return PhaseAttempt.skipped(QuoteSkipReason.NO_TICKER.name());
        try
        {
            Optional<LatestSecurityPrice> quote = feed.getLatestQuote(fetchSecurity);
            if (quote.isEmpty())
                return PhaseAttempt.unavailableAttempted(NO_QUOTE, "Provider returned no usable latest quote"); //$NON-NLS-1$
            var price = quote.get();
            if (price.getDate() == null || price.getValue() <= 0)
                return PhaseAttempt.failure(INVALID_RESPONSE, "Provider returned an invalid latest quote", false); //$NON-NLS-1$
            return PhaseAttempt.success(security.setLatest(price));
        }
        catch (Exception exception)
        {
            return PhaseAttempt.failure(failureReason(exception), safeMessage(exception),
                            containsAuthenticationFailure(exception));
        }
    }

    private boolean applyHistoricalQuotes(QuoteFeed feed, Security security, QuoteFeedData data)
    {
        List<SecurityPrice> validPrices = data.getLatestPrices().stream()
                        .filter(price -> price.getDate() != null && price.getValue() > 0)
                        .map(price -> new SecurityPrice(price.getDate(), price.getValue())).toList();
        HistoricalUpdatePolicy policy = feed.getHistoricalUpdatePolicy(security);
        if (policy == HistoricalUpdatePolicy.REPLACE)
            return replaceHistoricalQuotes(security, validPrices, data.getErrors(), null);
        if (policy == HistoricalUpdatePolicy.REPLACE_IF_SOURCE_CHANGED)
        {
            var identity = feed.getHistoricalDataIdentity(security);
            if (identity.isPresent())
            {
                String stored = security
                                .getPropertyValue(SecurityProperty.Type.FEED, QuoteFeed.HISTORICAL_DATA_IDENTITY)
                                .orElse(null);
                if (!identity.get().equals(stored))
                    return replaceHistoricalQuotes(security, validPrices, data.getErrors(), identity.get());
            }
        }
        return security.addAllPrices(List.copyOf(validPrices));
    }

    private boolean replaceHistoricalQuotes(Security security, List<SecurityPrice> prices, List<Exception> errors,
                    String identity)
    {
        if (!errors.isEmpty() || prices.isEmpty())
            return false;
        boolean hadPrices = !security.getPrices().isEmpty();
        security.removeAllPrices();
        boolean modified = security.addAllPrices(prices) || hadPrices;
        if (security.setPropertyValue(SecurityProperty.Type.FEED, QuoteFeed.HISTORICAL_DATA_IDENTITY, identity))
            modified = true;
        return modified;
    }

    private SecurityQuoteStatus status(Security security)
    {
        String configuredFeedId = security.getLatestFeed() != null ? security.getLatestFeed() : security.getFeed();
        String feedId = headlessFeedId(configuredFeedId);
        QuoteFeed feed = resolve(feedId);
        String configuration;
        if (security.isRetired())
            configuration = QuoteSkipReason.INACTIVE_SECURITY.name();
        else if (QuoteFeed.MANUAL.equals(feedId))
            configuration = QuoteSkipReason.MANUAL_SECURITY.name();
        else if (isBlank(feedId))
            configuration = QuoteSkipReason.NO_PROVIDER.name();
        else if (feed == null)
            configuration = QuoteSkipReason.UNSUPPORTED_PROVIDER.name();
        else if (YahooFinanceQuoteFeed.ID.equals(feedId) && isBlank(effectiveTicker(security)))
            configuration = QuoteSkipReason.NO_TICKER.name();
        else
            configuration = "CONFIGURED"; //$NON-NLS-1$
        KnownPrice latest = latestKnownPrice(security);
        return new SecurityQuoteStatus(security.getUUID(), security.getName(), configuredFeedId,
                        feed != null ? feed.getName() : null, configuration, effectiveTicker(security),
                        priceValue(latest, security), latest != null ? latest.date() : null);
    }

    private QuoteSkipReason skipReason(Security security)
    {
        if (security.isRetired())
            return QuoteSkipReason.INACTIVE_SECURITY;
        String historical = headlessFeedId(security.getFeed());
        String latest = headlessFeedId(security.getLatestFeed());
        if (QuoteFeed.MANUAL.equals(historical) && (latest == null || QuoteFeed.MANUAL.equals(latest)))
            return QuoteSkipReason.MANUAL_SECURITY;
        if (isBlank(historical) && isBlank(latest))
            return QuoteSkipReason.NO_PROVIDER;
        if (YahooFinanceQuoteFeed.ID.equals(historical) && isBlank(security.getTickerSymbol())
                        && (isBlank(latest) || YahooFinanceQuoteFeed.ID.equals(latest)))
            return QuoteSkipReason.NO_TICKER;
        return null;
    }

    private QuoteUpdateResult skipped(Security security, KnownPrice price, QuoteSkipReason reason)
    {
        var phase = new QuoteUpdatePhase(QuoteUpdatePhaseStatus.SKIPPED, reason.name(), null);
        return new QuoteUpdateResult(security.getUUID(), security.getName(), providers(security.getFeed(),
                        security.getLatestFeed()), null, false, false, QuoteUpdateResultStatus.SKIPPED, reason, phase,
                        phase, priceValue(price, security), priceValue(price, security),
                        price != null ? price.date() : null, skipMessage(reason));
    }

    private static QuoteUpdateResultStatus overallStatus(PhaseAttempt historical, PhaseAttempt latest)
    {
        if (historical.modified() || latest.modified())
            return QuoteUpdateResultStatus.UPDATED;
        if (historical.successful() || latest.successful())
            return QuoteUpdateResultStatus.UNCHANGED;
        if (!historical.attempted() && !latest.attempted())
            return QuoteUpdateResultStatus.SKIPPED;
        return QuoteUpdateResultStatus.FAILED;
    }

    private static String message(QuoteUpdateResultStatus status, boolean fallbackUsed, boolean fallbackSucceeded,
                    PhaseAttempt historical, PhaseAttempt latest)
    {
        if (fallbackUsed && fallbackSucceeded)
            return status == QuoteUpdateResultStatus.UPDATED ? "Updated via Yahoo instead of PP" //$NON-NLS-1$
                            : "Yahoo completed without price changes"; //$NON-NLS-1$
        if (fallbackUsed)
            return "Yahoo replacement for PP failed: " + firstReason(historical, latest); //$NON-NLS-1$
        return switch (status)
        {
            case UPDATED -> "Quotes updated"; //$NON-NLS-1$
            case UNCHANGED -> "No price changes"; //$NON-NLS-1$
            case FAILED -> "Quote update failed: " + firstReason(historical, latest); //$NON-NLS-1$
            case SKIPPED -> "Quote update skipped"; //$NON-NLS-1$
        };
    }

    private static String firstReason(PhaseAttempt historical, PhaseAttempt latest)
    {
        if (historical.outcome().reason() != null)
            return historical.outcome().reason();
        if (latest.outcome().reason() != null)
            return latest.outcome().reason();
        return "PROVIDER_ERROR"; //$NON-NLS-1$
    }

    private static String skipMessage(QuoteSkipReason reason)
    {
        return switch (reason)
        {
            case NO_PROVIDER -> "No quote provider configured"; //$NON-NLS-1$
            case NO_TICKER -> "The configured quote provider requires a ticker symbol"; //$NON-NLS-1$
            case MANUAL_SECURITY -> "Security uses manual prices"; //$NON-NLS-1$
            case UNSUPPORTED_PROVIDER -> "Configured quote provider is unavailable in this process"; //$NON-NLS-1$
            case INACTIVE_SECURITY -> "Inactive security"; //$NON-NLS-1$
        };
    }

    private QuoteFeed usableFeed(String feedId)
    {
        if (!hasConfiguredProvider(feedId))
            return null;
        return resolve(feedId);
    }

    private static boolean hasConfiguredProvider(String feedId)
    {
        return !isBlank(feedId) && !QuoteFeed.MANUAL.equals(feedId);
    }

    private QuoteFeed resolve(String feedId)
    {
        return feedId != null ? feedResolver.apply(feedId) : null;
    }

    private static String headlessFeedId(String feedId)
    {
        return PortfolioPerformanceFeed.ID.equals(feedId) ? YahooFinanceQuoteFeed.ID : feedId;
    }

    private static Security findSecurity(name.abuchen.portfolio.model.Client client, String securityId)
    {
        return client.getSecurities().stream().filter(s -> securityId.equals(s.getUUID()))
                        .findFirst().orElseThrow(() -> new ResourceNotFoundException("Security not found: " + securityId)); //$NON-NLS-1$
    }

    private Security withLatestTicker(Security security)
    {
        var ticker = security.getPropertyValue(SecurityProperty.Type.FEED, QuoteFeed.TICKER_SYMBOL_LATEST);
        if (ticker.isEmpty())
            return security;
        Security copy = security.deepCopy();
        copy.setTickerSymbol(ticker.get());
        return copy;
    }

    private static String effectiveTicker(Security security)
    {
        return security.getPropertyValue(SecurityProperty.Type.FEED, QuoteFeed.TICKER_SYMBOL_LATEST)
                        .orElse(security.getTickerSymbol());
    }

    private static KnownPrice latestKnownPrice(Security security)
    {
        SecurityPrice historical = security.getPrices().isEmpty() ? null
                        : security.getPrices().get(security.getPrices().size() - 1);
        LatestSecurityPrice latest = security.getLatest();
        SecurityPrice selected = latest != null && latest.getDate() != null
                        && (historical == null || !latest.getDate().isBefore(historical.getDate())) ? latest : historical;
        return selected != null && selected.getDate() != null && selected.getValue() > 0
                        ? new KnownPrice(selected.getDate(), selected.getValue()) : null;
    }

    private static PriceValue priceValue(KnownPrice price, Security security)
    {
        return price != null ? new PriceValue(BigDecimal.valueOf(price.value(), Values.Quote.precision()),
                        security.getCurrencyCode()) : null;
    }

    private static String failureReason(Exception exception)
    {
        if (containsAuthenticationFailure(exception))
            return AUTHENTICATION_UNAVAILABLE;
        String message = safeMessage(exception).toLowerCase();
        if (exception instanceof UnsupportedOperationException || message.contains("unknown protocol: platform") //$NON-NLS-1$
                        || message.contains("display") || message.contains("bundle must not be null")) //$NON-NLS-1$ //$NON-NLS-2$
            return HEADLESS_UNSUPPORTED;
        if (hasCause(exception, IOException.class))
            return REMOTE_ERROR;
        if (exception instanceof IllegalArgumentException || message.contains("json") || message.contains("parse")) //$NON-NLS-1$ //$NON-NLS-2$
            return INVALID_RESPONSE;
        return "PROVIDER_ERROR"; //$NON-NLS-1$
    }

    private static boolean containsAuthenticationFailure(List<Exception> errors)
    {
        return errors.stream().anyMatch(QuoteUpdateService::containsAuthenticationFailure);
    }

    private static boolean containsAuthenticationFailure(Throwable exception)
    {
        return hasCause(exception, AuthenticationExpiredException.class);
    }

    private static boolean hasCause(Throwable exception, Class<? extends Throwable> type)
    {
        for (Throwable current = exception; current != null; current = current.getCause())
            if (type.isInstance(current))
                return true;
        return false;
    }

    private static String errorDetails(List<Exception> errors)
    {
        return errors.stream().map(QuoteUpdateService::safeMessage).reduce((left, right) -> left + "; " + right) //$NON-NLS-1$
                        .orElse(null);
    }

    private static String safeMessage(Throwable exception)
    {
        return exception.getMessage() != null && !exception.getMessage().isBlank() ? exception.getMessage()
                        : exception.getClass().getSimpleName();
    }

    private static String providers(String historical, String latest)
    {
        if (isBlank(historical))
            return latest;
        if (isBlank(latest) || historical.equals(latest))
            return historical;
        return historical + " / " + latest; //$NON-NLS-1$
    }

    private static boolean isBlank(String value)
    {
        return value == null || value.isBlank();
    }

    private static int count(List<QuoteUpdateResult> results, QuoteUpdateResultStatus status)
    {
        return (int) results.stream().filter(result -> result.status() == status).count();
    }

    private static Long available(long value)
    {
        return value == LatestSecurityPrice.NOT_AVAILABLE ? null : value;
    }

    private ReentrantLock lock(String documentId)
    {
        return documentLocks.computeIfAbsent(documentId, ignored -> new ReentrantLock());
    }

    private <T> T withLock(String documentId, java.util.function.Supplier<T> action)
    {
        ReentrantLock lock = lock(documentId);
        if (!lock.tryLock())
            throw new QuoteUpdateInProgressException("A quote update is already running for this document"); //$NON-NLS-1$
        try
        {
            return action.get();
        }
        finally
        {
            lock.unlock();
        }
    }

    private record KnownPrice(LocalDate date, long value)
    {
    }

    private record PriceSnapshot(Map<String, LatestSecurityPrice> latest,
                    Map<String, Map<LocalDate, Long>> historical)
    {
    }

    private record PhaseAttempt(QuoteUpdatePhase outcome, boolean modified, boolean attempted,
                    boolean authenticationFailure)
    {
        static PhaseAttempt success(boolean modified)
        {
            return new PhaseAttempt(new QuoteUpdatePhase(
                            modified ? QuoteUpdatePhaseStatus.UPDATED : QuoteUpdatePhaseStatus.UNCHANGED, null, null),
                            modified, true, false);
        }

        static PhaseAttempt partial(boolean modified, String reason, String details)
        {
            return new PhaseAttempt(new QuoteUpdatePhase(
                            modified ? QuoteUpdatePhaseStatus.UPDATED : QuoteUpdatePhaseStatus.UNCHANGED, reason,
                            details), modified, true, false);
        }

        static PhaseAttempt unavailableAttempted(String reason, String details)
        {
            return new PhaseAttempt(new QuoteUpdatePhase(QuoteUpdatePhaseStatus.UNAVAILABLE, reason, details), false,
                            true, false);
        }

        static PhaseAttempt failure(String reason, String details, boolean authenticationFailure)
        {
            QuoteUpdatePhaseStatus status = authenticationFailure ? QuoteUpdatePhaseStatus.UNAVAILABLE
                            : QuoteUpdatePhaseStatus.FAILED;
            return new PhaseAttempt(new QuoteUpdatePhase(status, reason, details), false, true,
                            authenticationFailure);
        }

        static PhaseAttempt skipped(String reason)
        {
            return new PhaseAttempt(new QuoteUpdatePhase(QuoteUpdatePhaseStatus.SKIPPED, reason, null), false, false,
                            false);
        }

        boolean successful()
        {
            return outcome.status() == QuoteUpdatePhaseStatus.UPDATED
                            || outcome.status() == QuoteUpdatePhaseStatus.UNCHANGED;
        }

    }
}
