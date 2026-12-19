package name.abuchen.portfolio.headless;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayDeque;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Executor;

import org.junit.jupiter.api.Test;

import name.abuchen.portfolio.headless.ApiDtos.MarketDataFreshness;
import name.abuchen.portfolio.model.Account;
import name.abuchen.portfolio.model.Client;
import name.abuchen.portfolio.model.LatestSecurityPrice;
import name.abuchen.portfolio.model.Portfolio;
import name.abuchen.portfolio.model.PortfolioTransaction;
import name.abuchen.portfolio.model.Security;
import name.abuchen.portfolio.model.SecurityPrice;
import name.abuchen.portfolio.money.Values;

class MarketDataDemandServiceTest
{
    private static final UUID WORKSPACE_ID = UUID.randomUUID();
    private static final Instant ACTIVE_SESSION = Instant.parse("2026-08-14T15:00:00Z"); //$NON-NLS-1$

    @Test
    void inspectionOfMissingPricesDoesNotContactProvidersOrStartWork()
    {
        var client = heldClient(true); client.getSecurities().getFirst().removeAllPrices();
        Fixture fixture = fixture(ACTIVE_SESSION, client);
        assertThat(fixture.service.inspectCurrent(WORKSPACE_ID, Set.of()).status()).isEqualTo(MarketDataFreshness.MISSING);
        assertThat(fixture.providers.currentCalls).isZero();
        assertThat(fixture.providers.historicalCalls).isZero();
    }

    @Test
    void explicitBenchmarkHistoryIncludesAnUnheldSecurity()
    {
        var client = heldClient(false);
        Fixture fixture = fixture(ACTIVE_SESSION, client);
        fixture.service.ensureHistorical(WORKSPACE_ID, LocalDate.parse("2025-01-01"), LocalDate.parse("2025-12-31"),
                        MarketDataDemandReason.HISTORICAL_RANGE_MISSING, Set.of(client.getSecurities().getFirst().getUUID()));
        assertThat(fixture.providers.historicalCalls).isOne();
    }

    @Test
    void freshCurrentPriceAndRepeatedOverviewWithinTwoHoursCauseNoProviderCalls()
    {
        Fixture fixture = fixture(ACTIVE_SESSION, heldClient(true));
        fixture.observation(LocalDate.parse("2026-08-14"), ACTIVE_SESSION.minus(Duration.ofMinutes(30))); //$NON-NLS-1$

        assertThat(fixture.service.ensureCurrent(WORKSPACE_ID).status()).isEqualTo(MarketDataFreshness.FRESH);
        assertThat(fixture.service.ensureCurrent(WORKSPACE_ID).status()).isEqualTo(MarketDataFreshness.FRESH);

        assertThat(fixture.providers.currentCalls).isZero();
        assertThat(fixture.service.diagnostics().freshRequestsAvoided()).isEqualTo(2);
    }

    @Test
    void securityWithoutCurrentHoldingIsNeverRequested()
    {
        Fixture fixture = fixture(ACTIVE_SESSION, heldClient(false));

        assertThat(fixture.service.ensureCurrent(WORKSPACE_ID).relevantSecurities()).isZero();
        assertThat(fixture.providers.currentCalls).isZero();
        assertThat(fixture.service.diagnostics().nonHeldSecuritiesSkipped()).isOne();
    }

    @Test
    void soldSecurityIsNotRequestedForHistoricalPrices()
    {
        Fixture fixture = fixture(ACTIVE_SESSION, soldClient());

        fixture.service.ensureHistorical(WORKSPACE_ID, LocalDate.parse("2025-01-01"), //$NON-NLS-1$
                        LocalDate.parse("2025-12-31"), MarketDataDemandReason.HISTORICAL_RANGE_MISSING); //$NON-NLS-1$

        assertThat(fixture.providers.historicalCalls).isZero();
    }

    @Test
    void weekendKeepsPreviousTradingDayCurrentAcrossRepeatedRequests()
    {
        Fixture fixture = fixture(Instant.parse("2026-08-16T15:00:00Z"), heldClient(true)); //$NON-NLS-1$
        fixture.observation(LocalDate.parse("2026-08-14"), ACTIVE_SESSION); //$NON-NLS-1$

        assertThat(fixture.service.inspectCurrent(WORKSPACE_ID, Set.of()).status()).isEqualTo(MarketDataFreshness.FRESH);
        fixture.service.ensureCurrent(WORKSPACE_ID);
        fixture.service.ensureCurrent(WORKSPACE_ID);

        assertThat(fixture.providers.currentCalls).isZero();
    }

    @Test
    void continuouslyTradedSecurityRefreshesStalePriceOnWeekend()
    {
        Instant sunday = Instant.parse("2026-08-16T15:00:00Z"); //$NON-NLS-1$
        Fixture fixture = fixture(sunday, heldClient(true));
        fixture.providers.continuouslyTraded = true;
        fixture.providers.current = new LatestSecurityPrice(LocalDate.parse("2026-08-16"), //$NON-NLS-1$
                        Values.Quote.factorize(11));
        fixture.observation(LocalDate.parse("2026-08-16"), sunday.minus(Duration.ofHours(3))); //$NON-NLS-1$

        fixture.service.ensureCurrent(WORKSPACE_ID);

        assertThat(fixture.providers.currentCalls).isOne();
        assertThat(fixture.workspaces.commits).isOne();
        assertThat(fixture.client.getSecurities().getFirst().getLatest().getValue())
                        .isEqualTo(Values.Quote.factorize(11));
    }

    @Test
    void continuouslyTradedSecurityRejectsCatastrophicCurrentPriceOutlier()
    {
        Instant sunday = Instant.parse("2026-08-16T15:00:00Z"); //$NON-NLS-1$
        Fixture fixture = fixture(sunday, heldClient(true));
        fixture.providers.continuouslyTraded = true;
        fixture.providers.current = new LatestSecurityPrice(LocalDate.parse("2026-08-16"), //$NON-NLS-1$
                        Values.Quote.factorize(0.00001));
        fixture.observation(LocalDate.parse("2026-08-16"), sunday.minus(Duration.ofHours(3))); //$NON-NLS-1$

        fixture.service.ensureCurrent(WORKSPACE_ID);

        assertThat(fixture.providers.currentCalls).isOne();
        assertThat(fixture.workspaces.commits).isZero();
        assertThat(fixture.client.getSecurities().getFirst().getLatest()).isNull();
    }

    @Test
    void beforeExchangeOpenPreviousCloseIsSufficient()
    {
        Instant beforeOpen = Instant.parse("2026-08-14T12:00:00Z"); //$NON-NLS-1$
        Fixture fixture = fixture(beforeOpen, heldClient(true));
        fixture.observation(LocalDate.parse("2026-08-13"), beforeOpen.minus(Duration.ofHours(12))); //$NON-NLS-1$

        assertThat(fixture.service.ensureCurrent(WORKSPACE_ID).status()).isEqualTo(MarketDataFreshness.FRESH);
        assertThat(fixture.providers.currentCalls).isZero();
    }

    @Test
    void staleHeldSecurityDuringActiveSessionHasOneCoalescedRefresh()
    {
        QueuedExecutor executor = new QueuedExecutor();
        Fixture fixture = fixture(ACTIVE_SESSION, heldClient(true), executor);
        fixture.observation(LocalDate.parse("2026-08-14"), ACTIVE_SESSION.minus(Duration.ofHours(3))); //$NON-NLS-1$
        fixture.providers.current = new LatestSecurityPrice(LocalDate.parse("2026-08-14"), //$NON-NLS-1$
                        Values.Quote.factorize(12));

        assertThat(fixture.service.ensureCurrent(WORKSPACE_ID).status())
                        .isEqualTo(MarketDataFreshness.STALE_REFRESHING);
        assertThat(fixture.service.ensureCurrent(WORKSPACE_ID).status())
                        .isEqualTo(MarketDataFreshness.STALE_REFRESHING);
        assertThat(fixture.workspaces.detachedSnapshots).isZero();
        executor.runNext();

        assertThat(fixture.providers.currentCalls).isOne();
        assertThat(fixture.workspaces.commits).isOne();
        assertThat(fixture.service.diagnostics().coalescedRequests()).isOne();
    }

    @Test
    void pauseSkipsQueuedAndScheduledUpdatesAndExplicitHistoricalRequests()
    {
        QueuedExecutor executor = new QueuedExecutor();
        Fixture fixture = fixture(ACTIVE_SESSION, heldClient(true), executor);
        var security = fixture.client.getSecurities().getFirst();
        var securityId = security.getUUID();
        var quoteDate = LocalDate.of(2026, 8, 14);
        fixture.observation(quoteDate, ACTIVE_SESSION.minus(Duration.ofHours(3)));
        fixture.providers.current = new LatestSecurityPrice(quoteDate, Values.Quote.factorize(12));

        assertThat(fixture.service.ensureCurrent(WORKSPACE_ID).status())
                        .isEqualTo(MarketDataFreshness.STALE_REFRESHING);
        fixture.workspaces.pauses = Map.of(securityId, new QuoteRefreshPause(securityId, security.getName(), null, null));
        executor.runNext();

        assertThat(fixture.service.ensureCurrent(WORKSPACE_ID).securities()).isEmpty();
        assertThat(fixture.service.inspectCurrent(WORKSPACE_ID, Set.of(securityId)).securities()).isEmpty();
        fixture.service.refreshWorkspaceInBackground(WORKSPACE_ID);
        assertThat(fixture.service.requestHistorical(WORKSPACE_ID, quoteDate.minusMonths(1), quoteDate,
                        Set.of(securityId))).isFalse();
        assertThat(fixture.providers.currentCalls).isZero();
        assertThat(fixture.providers.historicalCalls).isZero();
        assertThat(security.getPrices()).hasSize(1);
        assertThat(security.getTickerSymbol()).isEqualTo("AAPL"); //$NON-NLS-1$

        fixture.workspaces.pauses = Map.of();
        fixture.service.ensureCurrent(WORKSPACE_ID);
        executor.runNext();
        assertThat(fixture.providers.currentCalls).isOne();
    }

    @Test
    void missingHeldPriceIsResolvedImmediately()
    {
        Client client = heldClient(true);
        client.getSecurities().getFirst().removeAllPrices();
        Fixture fixture = fixture(ACTIVE_SESSION, client);
        fixture.providers.current = new LatestSecurityPrice(LocalDate.parse("2026-08-14"), //$NON-NLS-1$
                        Values.Quote.factorize(12));

        assertThat(fixture.service.ensureCurrent(WORKSPACE_ID).status()).isEqualTo(MarketDataFreshness.FRESH);
        assertThat(fixture.providers.currentCalls).isOne();
        assertThat(fixture.providers.lastReason).isEqualTo(MarketDataDemandReason.CURRENT_VALUATION_MISSING);
    }

    @Test
    void providerFailureIsVisibleAndNotRetriedUntilFreshnessWindowExpires()
    {
        Client client = heldClient(true);
        client.getSecurities().getFirst().removeAllPrices();
        Fixture fixture = fixture(ACTIVE_SESSION, client);
        fixture.providers.currentFailure = new IllegalStateException("Yahoo chart request failed with HTTP 429"); //$NON-NLS-1$

        var first = fixture.service.ensureCurrent(WORKSPACE_ID);
        var second = fixture.service.ensureCurrent(WORKSPACE_ID);

        assertThat(first.status()).isEqualTo(MarketDataFreshness.MISSING);
        assertThat(first.securities().getFirst().message()).contains("HTTP 429"); //$NON-NLS-1$
        assertThat(second.securities().getFirst().message()).contains("HTTP 429"); //$NON-NLS-1$
        assertThat(fixture.providers.currentCalls).isOne();
        assertThat(fixture.monitoring.status(Map.of(WORKSPACE_ID, "Test workspace")).issues()).singleElement() //$NON-NLS-1$
                        .satisfies(issue -> {
                            assertThat(issue.kind()).isEqualTo(QuoteMonitoring.Kind.LATEST);
                            assertThat(issue.problem()).isEqualTo(QuoteMonitoring.Problem.RATE_LIMITED);
                        });
    }

    @Test
    void completeYtdHistoryMakesNoHistoricalProviderRequest()
    {
        Fixture fixture = fixture(ACTIVE_SESSION,
                        historicalClient(LocalDate.parse("2025-12-01"), LocalDate.parse("2026-01-01"), //$NON-NLS-1$ //$NON-NLS-2$
                                        LocalDate.parse("2026-08-14"))); //$NON-NLS-1$

        fixture.service.ensureHistorical(WORKSPACE_ID, LocalDate.parse("2026-01-01"), //$NON-NLS-1$
                        LocalDate.parse("2026-08-14"), MarketDataDemandReason.HISTORICAL_RANGE_MISSING); //$NON-NLS-1$

        assertThat(fixture.providers.historicalCalls).isZero();
    }

    @Test
    void onlyRecentMissingHistoricalRangeIsRequested()
    {
        Fixture fixture = fixture(ACTIVE_SESSION,
                        historicalClient(LocalDate.parse("2025-12-01"), LocalDate.parse("2026-01-01"), //$NON-NLS-1$ //$NON-NLS-2$
                                        LocalDate.parse("2026-08-01"))); //$NON-NLS-1$
        fixture.providers.history = List.of(new LatestSecurityPrice(LocalDate.parse("2026-08-14"), //$NON-NLS-1$
                        Values.Quote.factorize(12)));

        fixture.service.ensureHistorical(WORKSPACE_ID, LocalDate.parse("2026-01-01"), //$NON-NLS-1$
                        LocalDate.parse("2026-08-14"), MarketDataDemandReason.HISTORICAL_RANGE_MISSING); //$NON-NLS-1$

        assertThat(fixture.providers.historicalCalls).isOne();
        assertThat(fixture.providers.lastFrom).isEqualTo(LocalDate.parse("2026-07-25")); //$NON-NLS-1$
    }

    @Test
    void maxHistoryAlreadyStoredDoesNotRedownloadHistory()
    {
        Fixture fixture = fixture(ACTIVE_SESSION,
                        historicalClient(LocalDate.parse("2020-01-02"), LocalDate.parse("2020-01-02"), //$NON-NLS-1$ //$NON-NLS-2$
                                        LocalDate.parse("2026-08-14"))); //$NON-NLS-1$

        fixture.service.ensureHistorical(WORKSPACE_ID, LocalDate.parse("2020-01-02"), //$NON-NLS-1$
                        LocalDate.parse("2026-08-14"), MarketDataDemandReason.HISTORICAL_RANGE_MISSING); //$NON-NLS-1$

        assertThat(fixture.providers.historicalCalls).isZero();
    }

    @Test
    void historicalChartsDoNotWaitForProvidersAndConcurrentReadersShareTheJob()
    {
        var executor = new QueuedExecutor();
        var fixture = fixture(ACTIVE_SESSION, heldClient(true), executor);
        var from = LocalDate.parse("2025-01-01");
        var to = LocalDate.parse("2026-08-14");
        assertThat(fixture.service.requestHistorical(WORKSPACE_ID, from, to, null)).isTrue();
        assertThat(fixture.service.requestHistorical(WORKSPACE_ID, from, to, null)).isTrue();
        assertThat(fixture.providers.historicalCalls).isZero();
        assertThat(fixture.workspaces.detachedSnapshots).isZero();
        assertThat(executor.tasks).hasSize(1);
        executor.runNext();
        assertThat(fixture.providers.historicalCalls).isOne();
        assertThat(fixture.workspaces.detachedSnapshots).isOne();
        // An empty response cannot fill the purchase-date gap. Polls must still finish.
        assertThat(fixture.service.requestHistorical(WORKSPACE_ID, from, to, null)).isFalse();
    }

    @Test
    void freshCurrentInspectionsNeverSerializeThePortfolio()
    {
        var fixture = fixture(ACTIVE_SESSION, heldClient(true));
        fixture.observation(LocalDate.parse("2026-08-14"), ACTIVE_SESSION);
        fixture.service.ensureCurrent(WORKSPACE_ID);
        fixture.service.inspectCurrent(WORKSPACE_ID, Set.of());
        assertThat(fixture.workspaces.detachedSnapshots).isZero();
    }

    @Test
    void unavailableHistoryIsRetriedAfterCooldownAndDoesNotPoisonOtherRanges()
    {
        var fixture = fixture(ACTIVE_SESSION, heldClient(true));
        var now = new java.util.concurrent.atomic.AtomicReference<>(ACTIVE_SESSION);
        var clock = new Clock() {
            @Override public java.time.ZoneId getZone() { return ZoneOffset.UTC; }
            @Override public Clock withZone(java.time.ZoneId zone) { return this; }
            @Override public Instant instant() { return now.get(); }
        };
        var service = new MarketDataDemandService(fixture.workspaces, fixture.providers,
                        new MarketDataProperties(Duration.ofHours(2), Duration.ofHours(1), 2, Duration.ZERO,
                                        Duration.ofMinutes(1), Duration.ofMinutes(30)), clock, Runnable::run, fixture.monitoring);
        var from = LocalDate.parse("2025-01-01");
        var to = LocalDate.parse("2026-08-14");
        fixture.providers.historicalFailure = new IllegalStateException("Provider unavailable");
        assertThat(service.requestHistorical(WORKSPACE_ID, from, to, null)).isTrue();
        assertThat(service.requestHistorical(WORKSPACE_ID, from, to, null)).isFalse();
        assertThat(fixture.providers.historicalCalls).isOne();
        assertThat(service.requestHistorical(WORKSPACE_ID, from.minusYears(1), to,
                        Set.of(fixture.client.getSecurities().getFirst().getUUID()))).isTrue();
        now.set(ACTIVE_SESSION.plus(Duration.ofHours(2)));
        assertThat(service.requestHistorical(WORKSPACE_ID, from, to, null)).isTrue();
        assertThat(fixture.providers.historicalCalls).isEqualTo(3);
    }

    private static Fixture fixture(Instant now, Client client)
    {
        return fixture(now, client, Runnable::run);
    }

    private static Fixture fixture(Instant now, Client client, Executor executor)
    {
        var snapshot = new DatabaseCsvWorkspaceAccess.Snapshot(WORKSPACE_ID, 1L, null, client);
        var workspaces = new FakeWorkspaces(snapshot);
        var providers = new FakeProviders();
        var properties = new MarketDataProperties(Duration.ofHours(2), Duration.ofHours(1), 2, Duration.ZERO,
                        Duration.ofMinutes(1), Duration.ofMinutes(30));
        var clock = Clock.fixed(now, ZoneOffset.UTC);
        var monitoring = new QuoteMonitoring(new io.micrometer.core.instrument.simple.SimpleMeterRegistry(), clock);
        var service = new MarketDataDemandService(workspaces, providers, properties, clock, executor, monitoring);
        return new Fixture(client, workspaces, providers, service, monitoring);
    }

    private static Client heldClient(boolean held)
    {
        Client client = new Client();
        Account account = new Account("Cash"); //$NON-NLS-1$
        client.addAccount(account);
        Portfolio portfolio = new Portfolio("Broker"); //$NON-NLS-1$
        portfolio.setReferenceAccount(account);
        client.addPortfolio(portfolio);
        Security security = new Security("Apple", null, "AAPL", null); //$NON-NLS-1$ //$NON-NLS-2$
        security.setCurrencyCode("USD"); //$NON-NLS-1$
        security.addPrice(new SecurityPrice(LocalDate.parse("2026-08-14"), Values.Quote.factorize(10))); //$NON-NLS-1$
        client.addSecurity(security);
        if (held)
            portfolio.addTransaction(new PortfolioTransaction(LocalDateTime.parse("2025-01-01T00:00:00"), "USD", //$NON-NLS-1$ //$NON-NLS-2$
                            Values.Amount.factorize(10), security, Values.Share.factorize(1),
                            PortfolioTransaction.Type.DELIVERY_INBOUND, 0, 0));
        return client;
    }

    private static Client historicalClient(LocalDate transactionDate, LocalDate firstPrice, LocalDate lastPrice)
    {
        Client client = heldClient(false);
        Security security = client.getSecurities().getFirst();
        security.removeAllPrices();
        security.addPrice(new SecurityPrice(firstPrice, Values.Quote.factorize(10)));
        if (!lastPrice.equals(firstPrice))
            security.addPrice(new SecurityPrice(lastPrice, Values.Quote.factorize(11)));
        client.getPortfolios().getFirst().addTransaction(new PortfolioTransaction(transactionDate.atStartOfDay(),
                        "USD", Values.Amount.factorize(10), security, Values.Share.factorize(1), //$NON-NLS-1$
                        PortfolioTransaction.Type.DELIVERY_INBOUND, 0, 0));
        return client;
    }

    private static Client soldClient()
    {
        Client client = heldClient(true);
        Security security = client.getSecurities().getFirst();
        client.getPortfolios().getFirst().addTransaction(new PortfolioTransaction(
                        LocalDateTime.parse("2026-01-01T00:00:00"), "USD", Values.Amount.factorize(10), //$NON-NLS-1$ //$NON-NLS-2$
                        security, Values.Share.factorize(1), PortfolioTransaction.Type.DELIVERY_OUTBOUND, 0, 0));
        return client;
    }

    private record Fixture(Client client, FakeWorkspaces workspaces, FakeProviders providers,
                    MarketDataDemandService service, QuoteMonitoring monitoring)
    {
        void observation(LocalDate priceDate, Instant observedAt)
        {
            Security security = client.getSecurities().getFirst();
            workspaces.observations = Map.of(security.getUUID(), new DatabasePortfolioRepository.PriceObservation(
                            security.getUUID(), priceDate, observedAt, "YAHOO", "LATEST")); //$NON-NLS-1$ //$NON-NLS-2$
        }
    }

    private static final class FakeWorkspaces extends DatabaseCsvWorkspaceAccess
    {
        private final Snapshot snapshot;
        private Map<String, DatabasePortfolioRepository.PriceObservation> observations = Map.of();
        private Map<String, QuoteRefreshPause> pauses = Map.of();
        private int commits;
        private int detachedSnapshots;

        FakeWorkspaces(Snapshot snapshot)
        {
            super(null, null, null, null, null);
            this.snapshot = snapshot;
        }

        @Override Snapshot snapshot(String workspaceId) { detachedSnapshots++; return snapshot; }
        @Override Snapshot inspectMarketData(UUID workspaceId) { return snapshot; }
        @Override Snapshot inspectMarketDataForBackground(UUID workspaceId) { return snapshot; }
        @Override Snapshot snapshotForBackground(UUID workspaceId) { detachedSnapshots++; return snapshot; }
        @Override Map<String, QuoteRefreshPause> quoteRefreshPauses(UUID workspaceId) { return pauses; }
        @Override Map<String, DatabasePortfolioRepository.PriceObservation> latestPriceObservations(Snapshot ignored)
        { return observations; }
        @Override boolean commitLatestMarketData(Snapshot ignored,
                        java.util.Collection<DatabasePortfolioRepository.LatestPriceUpdate> updates,
                        java.util.Collection<String> ids, Instant observedAt, String provider)
        {
            commits++;
            java.util.HashMap<String, DatabasePortfolioRepository.PriceObservation> updated = new java.util.HashMap<>(
                            observations);
            for (String id : ids)
            {
                Security security = ignored.client().getSecurities().stream().filter(item -> item.getUUID().equals(id))
                                .findFirst().orElseThrow();
                updated.put(id, new DatabasePortfolioRepository.PriceObservation(id, security.getLatest().getDate(),
                                observedAt, provider, "LATEST")); //$NON-NLS-1$
            }
            observations = Map.copyOf(updated);
            return !updates.isEmpty();
        }
        @Override boolean commitHistoricalMarketData(Snapshot ignored,
                        java.util.Collection<DatabasePortfolioRepository.HistoricalPriceUpdate> updates,
                        String provider)
        {
            commits++;
            return !updates.isEmpty();
        }
    }

    private static final class FakeProviders implements MarketDataProviderGateway
    {
        private int currentCalls;
        private int historicalCalls;
        private LatestSecurityPrice current;
        private List<LatestSecurityPrice> history = List.of();
        private LocalDate lastFrom;
        private MarketDataDemandReason lastReason;
        private RuntimeException currentFailure;
        private RuntimeException historicalFailure;
        private boolean continuouslyTraded;

        @Override
        public CurrentQuote current(Security security, MarketDataDemandReason reason)
        {
            currentCalls++;
            lastReason = reason;
            if (currentFailure != null)
                throw currentFailure;
            return new CurrentQuote(current, "YAHOO"); //$NON-NLS-1$
        }

        @Override
        public HistoricalQuotes historical(Security security, LocalDate from, LocalDate to,
                        MarketDataDemandReason reason)
        {
            historicalCalls++;
            if (historicalFailure != null) throw historicalFailure;
            lastFrom = from;
            lastReason = reason;
            return new HistoricalQuotes(history, "YAHOO"); //$NON-NLS-1$
        }

        @Override
        public boolean isContinuouslyTraded(Security security)
        {
            return continuouslyTraded;
        }
    }

    private static final class QueuedExecutor implements Executor
    {
        private final ArrayDeque<Runnable> tasks = new ArrayDeque<>();
        @Override public void execute(Runnable command) { tasks.add(command); }
        void runNext() { tasks.remove().run(); }
    }
}
