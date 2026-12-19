package name.abuchen.portfolio.headless;

import java.time.Clock;
import java.time.DayOfWeek;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.LongAdder;

import jakarta.annotation.PreDestroy;

import org.springframework.stereotype.Service;
import org.springframework.beans.factory.annotation.Autowired;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import name.abuchen.portfolio.headless.ApiDtos.MarketDataFreshness;
import name.abuchen.portfolio.headless.ApiDtos.MarketDataSummary;
import name.abuchen.portfolio.headless.ApiDtos.SecurityMarketDataStatus;
import name.abuchen.portfolio.model.Client;
import name.abuchen.portfolio.model.LatestSecurityPrice;
import name.abuchen.portfolio.model.Security;
import name.abuchen.portfolio.model.SecurityPrice;
import name.abuchen.portfolio.money.CurrencyConverterImpl;
import name.abuchen.portfolio.money.ExchangeRateProviderFactory;
import name.abuchen.portfolio.snapshot.ClientSnapshot;
import name.abuchen.portfolio.util.TradeCalendar;
import name.abuchen.portfolio.util.TradeCalendarManager;

@Service
class MarketDataDemandService
{
    private static final Logger LOG = LoggerFactory.getLogger(MarketDataDemandService.class);
    private static final long MAX_CONTINUOUS_PRICE_FACTOR = 100;

    record Diagnostics(long yahooCalls, Map<MarketDataDemandReason, Long> callsByReason,
                    long freshRequestsAvoided, long coalescedRequests, long nonHeldSecuritiesSkipped)
    {
    }

    private record ExchangeSession(ZoneId zone, LocalTime open, LocalTime close)
    {
    }

    private record RefreshResult(Set<String> successfulIds, boolean changed, String provider)
    {
    }

    private record ProviderFailure(Instant at, String message)
    {
    }

    private final DatabaseCsvWorkspaceAccess workspaces;
    private final MarketDataProviderGateway providers;
    private final MarketDataProperties properties;
    private final QuoteMonitoring monitoring;
    private final Clock clock;
    private final Executor executor;
    private final boolean ownsExecutor;
    private final ConcurrentHashMap<UUID, CompletableFuture<Void>> currentRefreshes = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, CompletableFuture<Void>> historicalRefreshes = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<UUID, Object> workspaceLocks = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, ProviderFailure> providerFailures = new ConcurrentHashMap<>();
    private record HistoricalRange(UUID workspaceId, String securityId, String ticker, String feed,
                    LocalDate from, LocalDate to) {}

    // Providers may legitimately return no price for the purchase date or today's unfinished session.
    // Bound retries as well as memory, rather than downloading the same unfillable range on every poll.
    private final Map<HistoricalRange, Instant> historicalAttempts = new LinkedHashMap<>();
    private final ConcurrentHashMap<String, CompletableFuture<Void>> historicalJobs = new ConcurrentHashMap<>();

    private final LongAdder yahooCalls = new LongAdder();
    private final LongAdder freshAvoided = new LongAdder();
    private final LongAdder coalesced = new LongAdder();
    private final LongAdder nonHeldSkipped = new LongAdder();
    private final Map<MarketDataDemandReason, LongAdder> reasonCalls = new ConcurrentHashMap<>();

    @Autowired
    MarketDataDemandService(DatabaseCsvWorkspaceAccess workspaces, MarketDataProviderGateway providers,
                    MarketDataProperties properties, QuoteMonitoring monitoring)
    {
        this(workspaces, providers, properties, Clock.systemUTC(),
                        Executors.newFixedThreadPool(properties.providerConcurrency()), true, monitoring);
    }

    MarketDataDemandService(DatabaseCsvWorkspaceAccess workspaces, MarketDataProviderGateway providers,
                    MarketDataProperties properties, Clock clock, Executor executor, QuoteMonitoring monitoring)
    {
        this(workspaces, providers, properties, clock, executor, false, monitoring);
    }

    private MarketDataDemandService(DatabaseCsvWorkspaceAccess workspaces, MarketDataProviderGateway providers,
                    MarketDataProperties properties, Clock clock, Executor executor, boolean ownsExecutor,
                    QuoteMonitoring monitoring)
    {
        this.workspaces = workspaces;
        this.providers = providers;
        this.properties = properties;
        this.monitoring = monitoring;
        this.clock = clock;
        this.executor = executor;
        this.ownsExecutor = ownsExecutor;
    }

    MarketDataSummary ensureCurrent(UUID workspaceId)
    {
        return ensureCurrent(workspaceId, false);
    }

    /** Inspect the same freshness rules as demand loading, without scheduling or fetching quotes. */
    MarketDataSummary inspectCurrent(UUID workspaceId, Set<String> pausedIds)
    {
        var snapshot = workspaces.inspectMarketData(workspaceId);
        var observations = workspaces.latestPriceObservations(snapshot);
        var statuses = new ArrayList<SecurityMarketDataStatus>();
        for (Security security : ClientSnapshot.create(snapshot.client(),
                        new CurrencyConverterImpl(new ExchangeRateProviderFactory(snapshot.client()), snapshot.client().getBaseCurrency()),
                        LocalDate.now(clock)).getJointPortfolio().getPositions().stream().filter(p -> p.getShares() != 0).map(p -> p.getSecurity())
                        .filter(security -> !pausedIds.contains(security.getUUID())).toList())
        {
            var observation = observations.get(security.getUUID());
            var freshness = security.getSecurityPrice(LocalDate.now(clock)).getValue() == 0
                            ? MarketDataFreshness.MISSING : freshness(security, observation, clock.instant());
            if (freshness != MarketDataFreshness.FRESH && recentFailure(workspaceId, security) != null)
                freshness = latestDate(security) == null ? MarketDataFreshness.MISSING
                                : MarketDataFreshness.STALE_PROVIDER_UNAVAILABLE;
            if (freshness != MarketDataFreshness.FRESH && currentRefreshes.containsKey(workspaceId))
                freshness = MarketDataFreshness.STALE_REFRESHING;
            statuses.add(status(workspaceId, security, observation, freshness));
        }
        return summary(statuses);
    }

    void refreshWorkspaceInBackground(UUID workspaceId)
    {
        ensureCurrent(workspaceId, true);
        var snapshot = workspaces.inspectMarketDataForBackground(workspaceId);
        Set<String> heldIds = activeHoldings(snapshot).stream().map(Security::getUUID)
                        .collect(java.util.stream.Collectors.toSet());
        if (!heldIds.isEmpty())
            ensureHistorical(workspaceId, LocalDate.now(clock).minusYears(1), LocalDate.now(clock),
                            MarketDataDemandReason.SCHEDULED_REFRESH, heldIds, true);
    }

    Collection<UUID> databaseWorkspaceIds()
    {
        return workspaces.databaseWorkspaceIds();
    }

    private MarketDataSummary ensureCurrent(UUID workspaceId, boolean background)
    {
        var snapshot = background ? workspaces.inspectMarketDataForBackground(workspaceId)
                        : workspaces.inspectMarketData(workspaceId);
        return ensureCurrent(workspaceId, background, snapshot, false);
    }

    private MarketDataSummary ensureCurrent(UUID workspaceId, boolean background,
                    DatabaseCsvWorkspaceAccess.Snapshot snapshot, boolean isolated)
    {
        List<Security> held = activeHoldings(snapshot);
        nonHeldSkipped.add(Math.max(0, snapshot.client().getSecurities().size() - held.size()));
        Map<String, DatabasePortfolioRepository.PriceObservation> observations = workspaces
                        .latestPriceObservations(snapshot);

        List<Security> missing = new ArrayList<>();
        List<Security> stale = new ArrayList<>();
        Map<String, SecurityMarketDataStatus> statuses = new LinkedHashMap<>();
        for (Security security : held)
        {
            var observation = observations.get(security.getUUID());
            MarketDataFreshness freshness = freshness(security, observation, clock.instant());
            ProviderFailure failure = recentFailure(workspaceId, security);
            if (failure == null)
            {
                if (freshness == MarketDataFreshness.MISSING)
                    missing.add(security);
                else if (freshness != MarketDataFreshness.FRESH)
                    stale.add(security);
            }
            else
            {
                freshness = observation == null && latestDate(security) == null ? MarketDataFreshness.MISSING
                                : MarketDataFreshness.STALE_PROVIDER_UNAVAILABLE;
            }
            if (freshness == MarketDataFreshness.FRESH)
                freshAvoided.increment();
            statuses.put(security.getUUID(), status(workspaceId, security, observation, freshness));
        }

        // Read-only cache hits need neither a serialized Client copy nor a classification digest.
        // Copy only when a provider can mutate quotes; recheck freshness on that newer model.
        if (!isolated && (!missing.isEmpty() || (background && !stale.isEmpty())))
            return ensureCurrent(workspaceId, background, snapshot(workspaceId, background), true);

        if (!missing.isEmpty())
        {
            RefreshResult result = refreshCurrent(snapshot, missing,
                            background ? MarketDataDemandReason.SCHEDULED_REFRESH
                                            : MarketDataDemandReason.CURRENT_VALUATION_MISSING);
            for (Security security : missing)
            {
                if (result.successfulIds().contains(security.getUUID()))
                    statuses.put(security.getUUID(), status(workspaceId, security,
                                    new DatabasePortfolioRepository.PriceObservation(security.getUUID(),
                                                    latestDate(security), clock.instant(), result.provider(), "LATEST"), //$NON-NLS-1$
                                    MarketDataFreshness.FRESH));
                else
                    statuses.put(security.getUUID(), status(workspaceId, security, observations.get(security.getUUID()),
                                    MarketDataFreshness.MISSING));
            }
            if (result.changed())
            {
                snapshot = snapshot(workspaceId, background);
                observations = workspaces.latestPriceObservations(snapshot);
                Map<String, DatabasePortfolioRepository.PriceObservation> refreshedObservations = observations;
                stale = activeHoldings(snapshot).stream()
                                .filter(security -> freshness(security, refreshedObservations.get(security.getUUID()),
                                                clock.instant()) != MarketDataFreshness.FRESH)
                                .filter(security -> recentFailure(workspaceId, security) == null)
                                .filter(security -> latestDate(security) != null).toList();
            }
        }

        if (!stale.isEmpty())
        {
            if (background)
            {
                RefreshResult result;
                synchronized (workspaceLock(workspaceId))
                {
                    result = refreshCurrent(snapshot, stale, MarketDataDemandReason.SCHEDULED_REFRESH);
                }
                for (Security security : stale)
                {
                    MarketDataFreshness freshness = result.successfulIds().contains(security.getUUID())
                                    ? MarketDataFreshness.FRESH
                                    : MarketDataFreshness.STALE_PROVIDER_UNAVAILABLE;
                    statuses.put(security.getUUID(), status(workspaceId, security,
                                    result.successfulIds().contains(security.getUUID())
                                                    ? new DatabasePortfolioRepository.PriceObservation(
                                                                    security.getUUID(), latestDate(security),
                                                                    clock.instant(), result.provider(), "LATEST") //$NON-NLS-1$
                                                    : observations.get(security.getUUID()),
                                    freshness));
                }
                return summary(statuses.values());
            }

            Set<String> requestedIds = stale.stream().map(Security::getUUID).collect(java.util.stream.Collectors.toSet());
            CompletableFuture<Void> refresh = new CompletableFuture<>();
            CompletableFuture<Void> existing = currentRefreshes.putIfAbsent(workspaceId, refresh);
            if (existing == null)
            {
                executor.execute(() -> {
                    try
                    {
                                synchronized (workspaceLock(workspaceId))
                                {
                                    var working = snapshot(workspaceId, true);
                                    var requested = activeHoldings(working).stream()
                                                    .filter(security -> requestedIds.contains(security.getUUID())).toList();
                                    refreshCurrent(working, requested, MarketDataDemandReason.CURRENT_VALUATION_STALE);
                                }
                        refresh.complete(null);
                    }
                    catch (RuntimeException e)
                    {
                        refresh.completeExceptionally(e);
                    }
                    finally
                    {
                        currentRefreshes.remove(workspaceId, refresh);
                    }
                });
            }
            if (existing != null)
                coalesced.add(stale.size());
            for (Security security : stale)
                statuses.put(security.getUUID(), status(workspaceId, security, observations.get(security.getUUID()),
                                MarketDataFreshness.STALE_REFRESHING));
        }

        return summary(statuses.values());
    }

    void ensureHistorical(UUID workspaceId, LocalDate requestedFrom, LocalDate requestedTo,
                    MarketDataDemandReason reason)
    {
        ensureHistorical(workspaceId, requestedFrom, requestedTo, reason, null, false);
    }

    void ensureHistorical(UUID workspaceId, LocalDate requestedFrom, LocalDate requestedTo,
                    MarketDataDemandReason reason, Set<String> requestedSecurityIds)
    {
        ensureHistorical(workspaceId, requestedFrom, requestedTo, reason, requestedSecurityIds, false);
    }

    private void ensureHistorical(UUID workspaceId, LocalDate requestedFrom, LocalDate requestedTo,
                    MarketDataDemandReason reason, Set<String> requestedSecurityIds, boolean background)
    {
        if (requestedFrom == null || requestedTo == null || !requestedFrom.isBefore(requestedTo))
            return;
        String key = workspaceId + ":" + requestedFrom + ":" + requestedTo + ":" //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                        + (requestedSecurityIds == null ? "ALL" : requestedSecurityIds); //$NON-NLS-1$
        CompletableFuture<Void> created = new CompletableFuture<>();
        CompletableFuture<Void> existing = historicalRefreshes.putIfAbsent(key, created);
        if (existing != null)
        {
            coalesced.increment();
            existing.join();
            return;
        }
        try
        {
            synchronized (workspaceLock(workspaceId))
            {
                refreshHistorical(snapshot(workspaceId, background), requestedFrom, requestedTo, reason,
                                requestedSecurityIds);
            }
            created.complete(null);
        }
        catch (RuntimeException e)
        {
            created.completeExceptionally(e);
            throw e;
        }
        finally
        {
            historicalRefreshes.remove(key);
        }
    }

    boolean requestHistorical(UUID workspaceId, LocalDate from, LocalDate to, Set<String> securityIds)
    {
        if (from == null || to == null || !from.isBefore(to)) return false;
        var snapshot = workspaces.inspectMarketData(workspaceId); // authorize even when coalescing
        String key = workspaceId + ":" + from + ":" + to + ":" + (securityIds == null ? "ALL" : new java.util.TreeSet<>(securityIds));
        if (historicalJobs.containsKey(key)) return true;
        if (historicalCandidates(snapshot, securityIds).stream()
                        .noneMatch(security -> needsHistorical(snapshot, security, from, to, securityIds))) return false;
        var job = new CompletableFuture<Void>();
        if (historicalJobs.putIfAbsent(key, job) != null) return true;
        try
        {
            executor.execute(() -> {
                try
                {
                    ensureHistorical(workspaceId, from, to, MarketDataDemandReason.HISTORICAL_RANGE_MISSING,
                                    securityIds, true);
                    job.complete(null);
                }
                catch (RuntimeException e)
                {
                    LOG.warn("Background historical market-data update failed: {}", providerMessage(e));
                    job.completeExceptionally(e);
                }
                finally { historicalJobs.remove(key, job); }
            });
        }
        catch (RuntimeException e)
        {
            historicalJobs.remove(key, job);
            throw e;
        }
        // A provider may finish between the model read and response assembly. The caller must still
        // poll once, so it observes the revision committed after that read.
        return true;
    }

    private List<Security> historicalCandidates(DatabaseCsvWorkspaceAccess.Snapshot snapshot, Set<String> ids)
    {
        if (ids == null)
            return activeHoldings(snapshot);
        var paused = workspaces.quoteRefreshPauses(snapshot.workspaceId()).keySet();
        return snapshot.client().getSecurities().stream()
                        .filter(security -> ids.contains(security.getUUID()) && !paused.contains(security.getUUID()))
                        .toList();
    }

    private HistoricalRange historicalRange(DatabaseCsvWorkspaceAccess.Snapshot snapshot, Security security,
                    LocalDate requestedFrom, LocalDate to, Set<String> ids)
    {
        LocalDate first = ids == null ? firstRelevantDate(security, snapshot.client()) : requestedFrom;
        if (first == null || first.isAfter(to)) return null;
        return new HistoricalRange(snapshot.workspaceId(), security.getUUID(), security.getTickerSymbol(),
                        security.getFeed(), first.isAfter(requestedFrom) ? first : requestedFrom, to);
    }

    private boolean needsHistorical(DatabaseCsvWorkspaceAccess.Snapshot snapshot, Security security,
                    LocalDate from, LocalDate to, Set<String> ids)
    {
        var range = historicalRange(snapshot, security, from, to, ids);
        if (range == null) return false;
        boolean startCovered = security.getPrices().stream().anyMatch(p -> !p.getDate().isAfter(range.from()));
        LocalDate requiredEnd = previousOrSameTradingDay(security, to);
        boolean endCovered = security.getPrices().stream().anyMatch(p -> !p.getDate().isBefore(requiredEnd));
        if (startCovered && endCovered) return false;
        synchronized (historicalAttempts)
        {
            var attempted = historicalAttempts.get(range);
            return attempted == null || !attempted.plus(properties.currentPriceFreshness()).isAfter(clock.instant());
        }
    }

    private void recordHistoricalAttempt(HistoricalRange range)
    {
        synchronized (historicalAttempts)
        {
            historicalAttempts.remove(range);
            historicalAttempts.put(range, clock.instant());
            while (historicalAttempts.size() > 512)
                historicalAttempts.remove(historicalAttempts.keySet().iterator().next());
        }
    }

    private DatabaseCsvWorkspaceAccess.Snapshot snapshot(UUID workspaceId, boolean background)
    {
        return background ? workspaces.snapshotForBackground(workspaceId) : workspaces.snapshot(workspaceId.toString());
    }

    Diagnostics diagnostics()
    {
        Map<MarketDataDemandReason, Long> reasons = new java.util.EnumMap<>(MarketDataDemandReason.class);
        reasonCalls.forEach((reason, count) -> reasons.put(reason, count.sum()));
        return new Diagnostics(yahooCalls.sum(), Map.copyOf(reasons), freshAvoided.sum(),
                        coalesced.sum(), nonHeldSkipped.sum());
    }

    private RefreshResult refreshCurrent(DatabaseCsvWorkspaceAccess.Snapshot snapshot, Collection<Security> securities,
                    MarketDataDemandReason reason)
    {
        Set<String> successful = ConcurrentHashMap.newKeySet();
        List<DatabasePortfolioRepository.LatestPriceUpdate> updates = new ArrayList<>();
        var source = source(reason);
        String provider = null;
        for (Security security : securities)
        {
            try
            {
                recordCall(reason);
                var result = providers.current(security, reason);
                recordProvider(result.provider());
                if (result.price() == null)
                {
                    recordCurrentFailure(snapshot, security, source, QuoteMonitoring.Problem.NO_DATA,
                                    "Provider returned no latest quote"); //$NON-NLS-1$
                    continue;
                }
                if (result.price().getDate() == null || result.price().getValue() <= 0)
                    throw new IllegalArgumentException("Provider returned an invalid latest quote"); //$NON-NLS-1$
                requirePlausibleCurrentPrice(security, result.price());
                LatestSecurityPrice previous = security.getLatest();
                if (previous == null || !previous.equals(result.price()))
                {
                    security.setLatest(result.price());
                    updates.add(new DatabasePortfolioRepository.LatestPriceUpdate(security.getUUID(),
                                    result.price().getDate(), result.price().getValue(),
                                    available(result.price().getHigh()), available(result.price().getLow()),
                                    available(result.price().getVolume())));
                }
                successful.add(security.getUUID());
                providerFailures.remove(failureKey(snapshot.workspaceId(), security));
                monitoring.attempted(snapshot.workspaceId(), security, QuoteMonitoring.Kind.LATEST, source, null);
                provider = provider == null ? result.provider()
                                : provider.equals(result.provider()) ? provider : "MIXED"; //$NON-NLS-1$
            }
            catch (Exception e)
            {
                String message = providerMessage(e);
                recordCurrentFailure(snapshot, security, source, problem(e, message), message);
            }
        }
        boolean changed = !successful.isEmpty() && workspaces.commitLatestMarketData(snapshot, updates, successful,
                        clock.instant(), provider);
        return new RefreshResult(Set.copyOf(successful), changed, provider);
    }

    private void recordCurrentFailure(DatabaseCsvWorkspaceAccess.Snapshot snapshot, Security security,
                    QuoteMonitoring.Source source, QuoteMonitoring.Problem problem, String message)
    {
        providerFailures.put(failureKey(snapshot.workspaceId(), security), new ProviderFailure(clock.instant(), message));
        monitoring.attempted(snapshot.workspaceId(), security, QuoteMonitoring.Kind.LATEST, source, problem);
        LOG.warn("Market-data update failed for security {} ({}): {}", security.getName(), //$NON-NLS-1$
                        security.getTickerSymbol(), message);
    }

    private void refreshHistorical(DatabaseCsvWorkspaceAccess.Snapshot snapshot, LocalDate requestedFrom,
                    LocalDate requestedTo, MarketDataDemandReason reason, Set<String> requestedSecurityIds)
    {
        List<DatabasePortfolioRepository.HistoricalPriceUpdate> updates = new ArrayList<>();
        var source = source(reason);
        String provider = null;
        List<Security> candidates = historicalCandidates(snapshot, requestedSecurityIds);
        for (Security security : candidates)
        {
            if (!needsHistorical(snapshot, security, requestedFrom, requestedTo, requestedSecurityIds))
            {
                freshAvoided.increment();
                continue;
            }
            LocalDate firstRelevant = requestedSecurityIds == null ? firstRelevantDate(security, snapshot.client()) : requestedFrom;
            if (firstRelevant == null || firstRelevant.isAfter(requestedTo))
                continue;
            LocalDate from = firstRelevant.isAfter(requestedFrom) ? firstRelevant : requestedFrom;
            LocalDate requiredEnd = previousOrSameTradingDay(security, requestedTo);
            List<SecurityPrice> stored = security.getPrices();
            boolean startCovered = stored.stream().anyMatch(price -> !price.getDate().isAfter(from));
            LocalDate latest = stored.stream().map(SecurityPrice::getDate).max(Comparator.naturalOrder()).orElse(null);
            boolean endCovered = latest != null && !latest.isBefore(requiredEnd);
            if (startCovered && endCovered)
            {
                freshAvoided.increment();
                continue;
            }
            LocalDate fetchFrom = startCovered && latest != null ? latest.minusDays(7) : from;
            try
            {
                recordCall(reason);
                var result = providers.historical(security, fetchFrom, requestedTo, reason);
                recordProvider(result.provider());
                List<SecurityPrice> prices = result.prices().stream()
                                .map(price -> new SecurityPrice(price.getDate(), price.getValue())).toList();
                Map<LocalDate, Long> before = security.getPrices().stream()
                                .collect(java.util.stream.Collectors.toMap(SecurityPrice::getDate,
                                                SecurityPrice::getValue));
                if (security.addAllPrices(prices))
                {
                    Map<LocalDate, Long> after = security.getPrices().stream()
                                    .collect(java.util.stream.Collectors.toMap(SecurityPrice::getDate,
                                                    SecurityPrice::getValue));
                    prices.stream().map(SecurityPrice::getDate).distinct()
                                    .filter(date -> after.containsKey(date))
                                    .filter(date -> !java.util.Objects.equals(before.get(date), after.get(date)))
                                    .forEach(date -> updates.add(new DatabasePortfolioRepository.HistoricalPriceUpdate(
                                                    security.getUUID(), date, after.get(date))));
                }
                provider = provider == null ? result.provider()
                                : provider.equals(result.provider()) ? provider : "MIXED"; //$NON-NLS-1$
                monitoring.attempted(snapshot.workspaceId(), security, QuoteMonitoring.Kind.HISTORICAL, source,
                                prices.isEmpty() ? QuoteMonitoring.Problem.NO_DATA : null);
            }
            catch (Exception e)
            {
                String message = providerMessage(e);
                monitoring.attempted(snapshot.workspaceId(), security, QuoteMonitoring.Kind.HISTORICAL, source,
                                problem(e, message));
                LOG.warn("Historical market-data update failed for security {} ({}) from {} to {}: {}", //$NON-NLS-1$
                                security.getName(), security.getTickerSymbol(), fetchFrom, requestedTo,
                                message);
            }
            finally
            {
                recordHistoricalAttempt(historicalRange(snapshot, security, requestedFrom, requestedTo, requestedSecurityIds));
            }
        }
        if (!updates.isEmpty())
        {
            boolean committed = false;
            try { committed = workspaces.commitHistoricalMarketData(snapshot, updates, provider); }
            finally
            {
                if (!committed)
                {
                    // A concurrent edit can reject the quote revision. Do not suppress its retry.
                    synchronized (historicalAttempts)
                    {
                        historicalAttempts.keySet().removeIf(range -> range.workspaceId().equals(snapshot.workspaceId())
                                        && updates.stream().anyMatch(update -> update.securityExternalId().equals(range.securityId())));
                    }
                }
            }
        }
    }

    private static QuoteMonitoring.Source source(MarketDataDemandReason reason)
    {
        return reason == MarketDataDemandReason.SCHEDULED_REFRESH ? QuoteMonitoring.Source.SCHEDULED
                        : QuoteMonitoring.Source.DEMAND;
    }

    private static QuoteMonitoring.Problem problem(Exception failure, String message)
    {
        return failure instanceof IllegalArgumentException ? QuoteMonitoring.Problem.INVALID_DATA
                        : QuoteMonitoring.providerProblem(message);
    }

    private List<Security> activeHoldings(DatabaseCsvWorkspaceAccess.Snapshot snapshot)
    {
        var paused = workspaces.quoteRefreshPauses(snapshot.workspaceId()).keySet();
        return heldSecurities(snapshot.client(), LocalDate.now(clock)).stream()
                        .filter(security -> !paused.contains(security.getUUID())).toList();
    }

    private List<Security> heldSecurities(Client client, LocalDate date)
    {
        var converter = new CurrencyConverterImpl(new ExchangeRateProviderFactory(client), client.getBaseCurrency());
        Set<Security> held = java.util.Collections.newSetFromMap(new IdentityHashMap<>());
        ClientSnapshot.create(client, converter, date).getJointPortfolio().getPositions().stream()
                        .filter(position -> position.getShares() != 0).map(position -> position.getSecurity())
                        .filter(security -> !security.isRetired())
                        .filter(security -> security.getTickerSymbol() != null
                                        && !security.getTickerSymbol().isBlank())
                        .forEach(held::add);
        return List.copyOf(held);
    }

    private static LocalDate firstRelevantDate(Security security, Client client)
    {
        return security.getTransactions(client).stream().map(pair -> pair.getTransaction().getDateTime().toLocalDate())
                        .min(LocalDate::compareTo).orElse(null);
    }

    private MarketDataFreshness freshness(Security security,
                    DatabasePortfolioRepository.PriceObservation observation, Instant now)
    {
        LocalDate priceDate = observation != null ? observation.priceDate() : latestDate(security);
        if (priceDate == null)
            return MarketDataFreshness.MISSING;

        if (providers.isContinuouslyTraded(security))
            return observation != null && observation.observedAt() != null
                            && !observation.observedAt().plus(properties.currentPriceFreshness()).isBefore(now)
                                            ? MarketDataFreshness.FRESH
                                            : MarketDataFreshness.STALE_PROVIDER_UNAVAILABLE;

        ExchangeSession session = session(security);
        ZonedDateTime localNow = now.atZone(session.zone());
        LocalDate today = localNow.toLocalDate();
        TradeCalendar calendar = TradeCalendarManager.getInstance(security);
        if (calendar.isHoliday(today))
            return !priceDate.isBefore(previousTradingDay(calendar, today)) ? MarketDataFreshness.FRESH
                            : MarketDataFreshness.STALE_PROVIDER_UNAVAILABLE;

        ZonedDateTime open = today.atTime(session.open()).atZone(session.zone());
        ZonedDateTime close = today.atTime(session.close()).atZone(session.zone());
        if (localNow.isBefore(open))
            return !priceDate.isBefore(previousTradingDay(calendar, today)) ? MarketDataFreshness.FRESH
                            : MarketDataFreshness.STALE_PROVIDER_UNAVAILABLE;
        if (!localNow.isAfter(close))
            return observation != null && observation.observedAt() != null
                            && !observation.observedAt().plus(properties.currentPriceFreshness()).isBefore(now)
                                            ? MarketDataFreshness.FRESH
                                            : MarketDataFreshness.STALE_PROVIDER_UNAVAILABLE;

        if (localNow.isBefore(close.plus(properties.postCloseDelay())))
            return !priceDate.isBefore(previousTradingDay(calendar, today)) ? MarketDataFreshness.FRESH
                            : MarketDataFreshness.STALE_PROVIDER_UNAVAILABLE;
        return priceDate.equals(today) && observation != null && observation.observedAt() != null
                        && !observation.observedAt().isBefore(close.toInstant()) ? MarketDataFreshness.FRESH
                                        : MarketDataFreshness.STALE_PROVIDER_UNAVAILABLE;
    }

    private static LocalDate previousTradingDay(TradeCalendar calendar, LocalDate date)
    {
        LocalDate candidate = date.minusDays(1);
        while (calendar.isHoliday(candidate))
            candidate = candidate.minusDays(1);
        return candidate;
    }

    private static LocalDate previousOrSameTradingDay(Security security, LocalDate date)
    {
        TradeCalendar calendar = TradeCalendarManager.getInstance(security);
        LocalDate candidate = date;
        while (calendar.isHoliday(candidate))
            candidate = candidate.minusDays(1);
        return candidate;
    }

    private static ExchangeSession session(Security security)
    {
        String ticker = security.getTickerSymbol() == null ? "" : security.getTickerSymbol().toUpperCase(); //$NON-NLS-1$
        if (ticker.endsWith(".DE") || ticker.endsWith(".F") || ticker.endsWith(".BE") //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                        || ticker.endsWith(".MU") || ticker.endsWith(".DU") || ticker.endsWith(".HM")) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            return new ExchangeSession(ZoneId.of("Europe/Berlin"), LocalTime.of(9, 0), LocalTime.of(17, 30)); //$NON-NLS-1$
        if (ticker.endsWith(".L")) //$NON-NLS-1$
            return new ExchangeSession(ZoneId.of("Europe/London"), LocalTime.of(8, 0), LocalTime.of(16, 30)); //$NON-NLS-1$
        if (ticker.endsWith(".T")) //$NON-NLS-1$
            return new ExchangeSession(ZoneId.of("Asia/Tokyo"), LocalTime.of(9, 0), LocalTime.of(15, 30)); //$NON-NLS-1$
        if (ticker.endsWith(".AX")) //$NON-NLS-1$
            return new ExchangeSession(ZoneId.of("Australia/Sydney"), LocalTime.of(10, 0), LocalTime.of(16, 0)); //$NON-NLS-1$
        if (ticker.endsWith(".TO") || ticker.endsWith(".V")) //$NON-NLS-1$ //$NON-NLS-2$
            return new ExchangeSession(ZoneId.of("America/Toronto"), LocalTime.of(9, 30), LocalTime.of(16, 0)); //$NON-NLS-1$
        if (!ticker.contains(".")) //$NON-NLS-1$
            return new ExchangeSession(ZoneId.of("America/New_York"), LocalTime.of(9, 30), LocalTime.of(16, 0)); //$NON-NLS-1$
        return new ExchangeSession(ZoneId.of("UTC"), LocalTime.of(8, 0), LocalTime.of(17, 0)); //$NON-NLS-1$
    }

    private SecurityMarketDataStatus status(UUID workspaceId, Security security,
                    DatabasePortfolioRepository.PriceObservation observation, MarketDataFreshness freshness)
    {
        ProviderFailure failure = recentFailure(workspaceId, security);
        return new SecurityMarketDataStatus(security.getUUID(), freshness,
                        observation != null ? observation.priceDate() : latestDate(security),
                        observation != null ? observation.observedAt() : null,
                        observation != null ? observation.provider() : null, failure != null ? failure.message() : null,
                        security.getName());
    }

    private ProviderFailure recentFailure(UUID workspaceId, Security security)
    {
        String key = failureKey(workspaceId, security);
        ProviderFailure failure = providerFailures.get(key);
        if (failure != null && failure.at().plus(properties.currentPriceFreshness()).isBefore(clock.instant()))
        {
            providerFailures.remove(key, failure);
            return null;
        }
        return failure;
    }

    private static String failureKey(UUID workspaceId, Security security)
    {
        return workspaceId + ":" + security.getUUID(); //$NON-NLS-1$
    }

    private static String providerMessage(Throwable exception)
    {
        Throwable current = exception;
        String message = null;
        while (current != null)
        {
            if (current.getMessage() != null && !current.getMessage().isBlank())
                message = current.getMessage();
            current = current.getCause();
        }
        String primary = message != null ? message : exception.getClass().getSimpleName();
        if (exception.getSuppressed().length == 0)
            return primary;

        String suppressed = providerMessage(exception.getSuppressed()[0]);
        return primary + "; primary provider: " + suppressed; //$NON-NLS-1$
    }

    private void requirePlausibleCurrentPrice(Security security, LatestSecurityPrice candidate)
    {
        if (!providers.isContinuouslyTraded(security) || candidate == null || candidate.getDate() == null)
            return;

        SecurityPrice reference = security.getPrices().stream()
                        .filter(price -> !price.getDate().isAfter(candidate.getDate()))
                        .max(Comparator.comparing(SecurityPrice::getDate)).orElse(null);
        if (reference == null || reference.getValue() <= 0 || candidate.getValue() <= 0)
            return;

        long smaller = Math.min(reference.getValue(), candidate.getValue());
        long larger = Math.max(reference.getValue(), candidate.getValue());
        if ((double) larger / smaller > MAX_CONTINUOUS_PRICE_FACTOR)
            throw new IllegalArgumentException("Current price differs implausibly from recent history"); //$NON-NLS-1$
    }

    private static LocalDate latestDate(Security security)
    {
        LocalDate historical = security.getPrices().stream().map(SecurityPrice::getDate).max(Comparator.naturalOrder())
                        .orElse(null);
        return security.getLatest() != null && security.getLatest().getDate() != null
                        && (historical == null || !security.getLatest().getDate().isBefore(historical))
                                        ? security.getLatest().getDate() : historical;
    }

    private static Long available(long value)
    {
        return value == LatestSecurityPrice.NOT_AVAILABLE ? null : value;
    }

    private static MarketDataSummary summary(Collection<SecurityMarketDataStatus> statuses)
    {
        List<SecurityMarketDataStatus> values = List.copyOf(statuses);
        int fresh = count(values, MarketDataFreshness.FRESH);
        int refreshing = count(values, MarketDataFreshness.STALE_REFRESHING);
        int missing = count(values, MarketDataFreshness.MISSING);
        MarketDataFreshness overall = missing > 0 ? MarketDataFreshness.MISSING
                        : refreshing > 0 ? MarketDataFreshness.STALE_REFRESHING
                                        : values.stream().anyMatch(item -> item.status()
                                                        == MarketDataFreshness.STALE_PROVIDER_UNAVAILABLE)
                                                                        ? MarketDataFreshness.STALE_PROVIDER_UNAVAILABLE
                                                                        : MarketDataFreshness.FRESH;
        return new MarketDataSummary(overall, values.size(), fresh, refreshing, missing, values);
    }

    private static int count(List<SecurityMarketDataStatus> values, MarketDataFreshness status)
    {
        return (int) values.stream().filter(value -> value.status() == status).count();
    }

    private void recordCall(MarketDataDemandReason reason)
    {
        reasonCalls.computeIfAbsent(reason, ignored -> new LongAdder()).increment();
    }

    private void recordProvider(String provider)
    {
        if ("YAHOO".equals(provider)) //$NON-NLS-1$
            yahooCalls.increment();
    }

    private Object workspaceLock(UUID workspaceId)
    {
        return workspaceLocks.computeIfAbsent(workspaceId, ignored -> new Object());
    }

    @PreDestroy
    void close()
    {
        if (ownsExecutor && executor instanceof ExecutorService service)
            service.shutdownNow();
    }
}
