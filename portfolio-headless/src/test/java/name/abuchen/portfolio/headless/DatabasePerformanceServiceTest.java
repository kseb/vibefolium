package name.abuchen.portfolio.headless;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import java.time.LocalDate;
import java.util.Arrays;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;
import name.abuchen.portfolio.model.Account;
import name.abuchen.portfolio.model.AccountTransaction;
import name.abuchen.portfolio.model.Client;

class DatabasePerformanceServiceTest
{
    private static final LocalDate END = LocalDate.of(2024, 12, 31);
    private static final LocalDate START = END.minusYears(1);
    private final UUID workspaceId = UUID.randomUUID();
    private final AtomicLong version = new AtomicLong(1);
    private final AtomicBoolean allowed = new AtomicBoolean(true);
    private final WorkspaceService workspaces = mock(WorkspaceService.class);
    private final DatabaseClientReconstructionService reconstruction = mock(DatabaseClientReconstructionService.class);
    private final Client client = fixture();
    private final MarketDataDemandService marketData = mock(MarketDataDemandService.class);
    private final ExternalBenchmarkService externalBenchmarks = mock(ExternalBenchmarkService.class);

    private DatabaseWorkspaceService service()
    {
        when(workspaces.getEntityForCurrentUser(workspaceId)).thenAnswer(call -> {
            if (!allowed.get()) throw new ResourceNotFoundException("Workspace unavailable");
            return new Workspace(workspaceId, UUID.randomUUID(), "Portfolio", "EUR", "DATABASE", null, version.get(), 1, null);
        });
        when(reconstruction.reconstructCurrent(workspaceId)).thenAnswer(call ->
                        new DatabaseClientReconstructionService.VersionedClient(version.get(), client));
        return new DatabaseWorkspaceService(workspaces, mock(DatabasePortfolioRepository.class),
                        mock(DatabaseTransactionRepository.class), reconstruction, mock(AutomaticTaxonomyService.class),
                        mock(ClassificationPersistenceService.class), mock(AutomaticClassificationService.class),
                        marketData, mock(WealthProjectionService.class),
                        mock(SecurityIdentityResolver.class), externalBenchmarks);
    }

    @Test
    void splitResponsesMatchOriginalPpResultsAndDefaultKeepsHistory()
    {
        var database = service();
        var original = PerformanceAnalysis.enrich(client, new PortfolioService(client).getPerformance(START, END), null);
        var period = database.performance(workspaceId, START, END, null, null, false);
        var history = database.performanceHistory(workspaceId, END, null);
        assertThat(period.annualReturns()).isEmpty();
        assertThat(period.sinceInception()).isNull();
        assertThat(history.annualReturns()).isEqualTo(original.annualReturns());
        assertThat(history.sinceInception()).isEqualTo(original.sinceInception());
        assertThat(period.withHistory(history)).isEqualTo(original.withDataVersion(1));
        assertThat(database.performance(workspaceId, START, END, null)).isEqualTo(original.withDataVersion(1));
    }

    @Test
    void reusesResultsUntilRevisionChangesAndChecksAuthorizationOnCacheHits()
    {
        var database = service();
        var first = database.performance(workspaceId, START, END, null, null, false);
        var history = database.performanceHistory(workspaceId, END, null);
        assertThat(database.performance(workspaceId, START, END, null, null, false)).isSameAs(first);
        assertThat(database.performanceHistory(workspaceId, END, null)).isSameAs(history);
        version.incrementAndGet();
        var updated = database.performance(workspaceId, START, END, null, null, false);
        assertThat(updated).isNotSameAs(first);
        assertThat(updated.dataVersion()).isEqualTo(2);
        assertThat(database.performanceHistory(workspaceId, END, null).dataVersion()).isEqualTo(2);
        allowed.set(false);
        assertThatThrownBy(() -> database.performance(workspaceId, START, END, null, null, false))
                        .isInstanceOf(ResourceNotFoundException.class);
        assertThatThrownBy(() -> database.performanceHistory(workspaceId, END, null))
                        .isInstanceOf(ResourceNotFoundException.class);
    }

    @Test
    void separatesPeriodsAndRejectsInvalidRequestsBeforeCalculating()
    {
        var database = service();
        var first = database.performance(workspaceId, START, END, null, null, false);
        var other = database.performance(workspaceId, START.plusMonths(1), END, null, null, false);
        assertThat(other).isNotSameAs(first);
        assertThat(other.from()).isEqualTo(START.plusMonths(1));
        assertThatThrownBy(() -> database.performance(workspaceId, END, START, null, null, false))
                        .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> database.performance(workspaceId, START, END, "missing", null, false))
                        .isInstanceOf(ResourceNotFoundException.class);
    }

    @Test
    void preparesEachRevisionAndPortfolioOnceAcrossPeriodAndHistoryRequests()
    {
        var portfolio = new name.abuchen.portfolio.model.Portfolio("Broker");
        portfolio.setReferenceAccount(client.getAccounts().getFirst());
        client.addPortfolio(portfolio);
        var database = service();
        var filtered = DatabaseWorkspaceService.performanceClient(client, portfolio.getUUID());
        var expected = PerformanceAnalysis.enrich(filtered, new PortfolioService(filtered).getPerformance(START, END), null);
        assertThat(database.performance(workspaceId, START, END, portfolio.getUUID()))
                        .isEqualTo(expected.withDataVersion(1));
        database.performanceHistory(workspaceId, END, portfolio.getUUID());
        database.performance(workspaceId, START.plusMonths(1), END, portfolio.getUUID(), null, false);
        assertThat(database.performanceScopeDiagnostics().misses()).isEqualTo(1);
        version.incrementAndGet();
        assertThat(database.performanceHistory(workspaceId, END, portfolio.getUUID()).dataVersion()).isEqualTo(2);
        assertThat(database.performanceScopeDiagnostics().misses()).isEqualTo(2);
        database.performanceHistory(workspaceId, END, null);
        assertThat(database.performanceScopeDiagnostics().misses()).isEqualTo(3);
        var diagnostics = database.performanceScopeDiagnostics();
        allowed.set(false);
        assertThatThrownBy(() -> database.performanceHistory(workspaceId, END, null))
                        .isInstanceOf(ResourceNotFoundException.class);
        assertThat(database.performanceScopeDiagnostics()).isEqualTo(diagnostics);
    }

    @Test
    void cacheHitsKeepCheckingMarketDataAndUseTheRevisionCommittedDuringDemand()
    {
        var database = service();
        LocalDate end = LocalDate.now();
        var first = database.performance(workspaceId, end.minusYears(1), end, null, null, false);
        assertThat(database.performance(workspaceId, end.minusYears(1), end, null, null, false)).isSameAs(first);
        verify(marketData, times(2)).ensureCurrent(workspaceId);
        verify(marketData, times(2)).requestHistorical(eq(workspaceId), any(), eq(end), isNull());
        doAnswer(call -> { version.incrementAndGet(); return true; }).when(marketData)
                        .requestHistorical(eq(workspaceId), any(), eq(end), isNull());
        assertThat(database.performance(workspaceId, end.minusYears(1), end, null, null, false).dataVersion()).isEqualTo(2);
        assertThat(database.performanceScopeDiagnostics().misses()).isEqualTo(2);
    }

    @Test
    void refreshStateIsNotCachedWithFinancialResults()
    {
        var database = service();
        var expected = database.performance(workspaceId, START, END, null, null, false);
        var expectedHistory = database.performanceHistory(workspaceId, END, null);
        when(marketData.requestHistorical(eq(workspaceId), any(), eq(END), isNull())).thenReturn(true);
        assertThat(database.performance(workspaceId, START, END, null, null, false))
                        .isEqualTo(expected.withMarketDataRefreshing(true));
        assertThat(database.performanceHistory(workspaceId, END, null))
                        .isEqualTo(expectedHistory.withMarketDataRefreshing(true));
        when(marketData.requestHistorical(eq(workspaceId), any(), eq(END), isNull())).thenReturn(false);
        assertThat(database.performance(workspaceId, START, END, null, null, false)).isSameAs(expected);
        assertThat(database.performanceHistory(workspaceId, END, null)).isSameAs(expectedHistory);
        verify(marketData, never()).ensureHistorical(any(), any(), any(), any());
    }

    @Test
    void demandsBenchmarkQuotesBeforeTheFirstFlowEvenForAShortDisplayedPeriod()
    {
        var benchmark = new name.abuchen.portfolio.model.Security("World ETF", "EUR");
        client.addSecurity(benchmark);
        var database = service();
        var from = END.minusMonths(1);
        var quotesFrom = END.minusYears(12).minusDays(7);
        var securities = java.util.Set.of(benchmark.getUUID());
        when(marketData.requestHistorical(workspaceId, quotesFrom, END, securities)).thenReturn(true);
        var result = database.performance(workspaceId, from, END, null, benchmark.getUUID(), false);
        assertThat(result.marketDataRefreshing()).isTrue();
        assertThat(result.benchmark().virtualPortfolio().status()).isEqualTo(VirtualBenchmarkPortfolio.Status.MISSING_QUOTES);
        verify(marketData).requestHistorical(workspaceId, quotesFrom, END, securities);
    }

    @Test
    void requestsQuotesForTheReportingStartAndCachesEachBenchmarkBasisSeparately()
    {
        var benchmark = new name.abuchen.portfolio.model.Security("World ETF", "EUR");
        var from = END.minusMonths(1);
        benchmark.addPrice(new name.abuchen.portfolio.model.SecurityPrice(from, 100_000_000L));
        benchmark.addPrice(new name.abuchen.portfolio.model.SecurityPrice(END, 150_000_000L));
        client.addSecurity(benchmark);
        var service = service();

        var inception = service.performance(workspaceId, from, END, null, benchmark.getUUID(), false);
        var period = service.performance(workspaceId, from, END, null, benchmark.getUUID(), null, false,
                        VirtualBenchmarkPortfolio.Basis.PERIOD_START);
        verify(marketData).requestHistorical(workspaceId, from.minusDays(7), END, java.util.Set.of(benchmark.getUUID()));
        assertThat(inception.benchmark().virtualPortfolio().status()).isEqualTo(VirtualBenchmarkPortfolio.Status.MISSING_QUOTES);
        assertThat(period.benchmark().virtualPortfolio().status()).isEqualTo(VirtualBenchmarkPortfolio.Status.AVAILABLE);
        assertThat(period.endValue()).isEqualTo(inception.endValue());
    }

    @Test
    void incorporatesTheExternalQuoteRevisionWithoutChangingThePortfolioRevision()
    {
        var service = service();
        var from = END.minusMonths(1);
        var quotesFrom = END.minusYears(12).minusDays(7);
        var listing = new name.abuchen.portfolio.model.Security("External Fund", "EUR");
        var ready = new ExternalBenchmarkService.MarketData("FUND.DE", "Xetra", "EUR", "test",
                        ExternalBenchmarkService.Status.READY, quotesFrom);
        var stale = new ExternalBenchmarkService.MarketData("FUND.DE", null, null, null,
                        ExternalBenchmarkService.Status.REFRESHING, null);
        when(externalBenchmarks.request("FUND.DE", quotesFrom, END)).thenReturn(
                        new ExternalBenchmarkService.Snapshot(new name.abuchen.portfolio.model.Security("FUND.DE", null),
                                        0, stale),
                        new ExternalBenchmarkService.Snapshot(listing, 1, ready));

        var pending = service.performance(workspaceId, from, END, null, null, "fund.de", false);
        assertThat(pending.marketDataRefreshing()).isTrue();
        assertThat(pending.benchmark().virtualPortfolio().status()).isEqualTo(VirtualBenchmarkPortfolio.Status.MISSING_QUOTES);
        listing.addPrice(new name.abuchen.portfolio.model.SecurityPrice(quotesFrom, 100_000_000L));
        listing.addPrice(new name.abuchen.portfolio.model.SecurityPrice(END, 150_000_000L));

        var result = service.performance(workspaceId, from, END, null, null, "FUND.DE", false);
        assertThat(result.dataVersion()).isEqualTo(pending.dataVersion());
        assertThat(result.endValue()).isEqualTo(pending.endValue());
        assertThat(result.benchmark().marketData()).isEqualTo(ready);
        assertThat(result.benchmark().virtualPortfolio().status()).isEqualTo(VirtualBenchmarkPortfolio.Status.AVAILABLE);
        assertThat(client.getSecurities()).isEmpty();
        assertThat(result.marketDataRefreshing()).isFalse();
    }

    @Test
    void recordsComparableSyntheticTimingsWithoutTimingAssertions()
    {
        // Same twelve-year PP model, no provider/network time. Warm each code path before sampling.
        var database = service();
        long firstStarted = System.nanoTime();
        database.performance(workspaceId, START, END, null, null, false);
        double firstMs = (System.nanoTime() - firstStarted) / 1_000_000.0;
        long historyStarted = System.nanoTime();
        database.performanceHistory(workspaceId, END, null);
        double historyMs = (System.nanoTime() - historyStarted) / 1_000_000.0;
        for (int i = 0; i < 2; i++) {
            PerformanceAnalysis.enrich(client, new PortfolioService(client).getPerformance(START, END), null);
            database.performance(workspaceId, START, END, null, null, false);
        }
        long[] baseline = new long[3];
        long[] period = new long[3];
        long[] cached = new long[3];
        for (int i = 0; i < 3; i++) {
            long started = System.nanoTime();
            PerformanceAnalysis.enrich(client, new PortfolioService(client).getPerformance(START, END), null);
            baseline[i] = System.nanoTime() - started;
            started = System.nanoTime();
            var calculation = new PortfolioService(client).calculatePerformance(START, END, false);
            PerformanceAnalysis.enrich(client, calculation.performance(), null, calculation.index());
            period[i] = System.nanoTime() - started;
            started = System.nanoTime();
            database.performance(workspaceId, START, END, null, null, false);
            cached[i] = System.nanoTime() - started;
        }
        Arrays.sort(baseline); Arrays.sort(period); Arrays.sort(cached);
        long changedStarted = System.nanoTime();
        database.performance(workspaceId, START.plusMonths(1), END, null, null, false);
        double changedMs = (System.nanoTime() - changedStarted) / 1_000_000.0;
        System.out.printf("Synthetic PP milliseconds: firstPeriod=%.3f initialHistory=%.3f changedPeriod=%.3f; "
                        + "warmed medians previous=%.3f period=%.3f cached=%.3f%n", firstMs, historyMs, changedMs,
                        baseline[1] / 1_000_000.0, period[1] / 1_000_000.0, cached[1] / 1_000_000.0);
    }

    private static Client fixture()
    {
        var client = new Client();
        client.setBaseCurrency("EUR");
        var account = new Account("Cash");
        account.setCurrencyCode("EUR");
        for (LocalDate date = END.minusYears(12); date.isBefore(END); date = date.plusMonths(1))
            account.addTransaction(new AccountTransaction(date.atTime(12, 0), "EUR", 10000, null, AccountTransaction.Type.DEPOSIT));
        client.addAccount(account);
        return client;
    }
}
