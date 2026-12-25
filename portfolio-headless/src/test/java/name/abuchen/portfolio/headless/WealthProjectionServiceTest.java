package name.abuchen.portfolio.headless;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.Test;

import name.abuchen.portfolio.model.Account;
import name.abuchen.portfolio.model.AccountTransaction;
import name.abuchen.portfolio.model.Client;
import name.abuchen.portfolio.model.ClientFactory;
import name.abuchen.portfolio.money.Values;

class WealthProjectionServiceTest
{
    private static final LocalDate DATE = LocalDate.of(2026, 8, 10);
    private final WealthProjectionService service = new WealthProjectionService();

    @Test
    void zeroReturnIsContributionOnlyAndReconciles()
    {
        var result = project("1000", "100", 5, "0", manual("BASE", "0"));
        var end = scenario(result, "BASE").points().getLast();
        assertThat(end.nominalPortfolioValue().amount()).isEqualByComparingTo("7000.00");
        assertThat(end.futureContributions().amount()).isEqualByComparingTo("6000.00");
        assertThat(end.investmentGrowth().amount()).isEqualByComparingTo("0.00");
        assertReconciles(end);
    }

    @Test
    void zeroContributionCompoundsByTheEffectiveAnnualRate()
    {
        var end = project("1000", "0", 5, "0", manual("BASE", "0.07"))
                        .scenarios().getFirst().points().getLast();
        assertThat(end.nominalPortfolioValue().amount()).isEqualByComparingTo("1402.55");
        assertThat(end.futureContributions().amount()).isZero();
    }

    @Test
    void annualToMonthlyConversionReproducesOneYearAndUsesEndOfMonthContributions()
    {
        assertThat(WealthProjectionService.effectiveMonthlyRate(new BigDecimal("0.12")))
                        .isCloseTo(new BigDecimal("0.009488792934583"), within("0.000000000000001"));
        var end = project("1000", "100", 1, "0", manual("BASE", "0.12"))
                        .scenarios().getFirst().points().getLast();
        // Independently calculable ordinary-annuity formula: 1000*1.12 + 100*((1.12-1)/monthlyRate).
        assertThat(end.nominalPortfolioValue().amount()).isEqualByComparingTo("2384.65");
        assertThat(end.date()).isEqualTo(LocalDate.of(2027, 8, 31));
    }

    @Test
    void standardScenariosShareContributionsAndRemainOrdered()
    {
        var request = new WealthProjectionService.Request(new BigDecimal("2000"), 30, new BigDecimal("0.02"),
                        "BASE", List.of(manual("CONSERVATIVE", "0.04"), manual("BASE", "0.07"),
                                        manual("HIGH", "0.10")));
        var result = service.project(inputs("200000"), request);
        var conservative = scenario(result, "CONSERVATIVE").points().getLast();
        var base = scenario(result, "BASE").points().getLast();
        var high = scenario(result, "HIGH").points().getLast();
        assertThat(conservative.nominalPortfolioValue().amount()).isLessThan(base.nominalPortfolioValue().amount());
        assertThat(base.nominalPortfolioValue().amount()).isLessThan(high.nominalPortfolioValue().amount());
        assertThat(result.scenarios()).allSatisfy(s -> assertThat(s.points().getLast().futureContributions().amount())
                        .isEqualByComparingTo("720000.00"));
        assertThat(base.year()).isEqualTo(30);
    }

    @Test
    void historicalScenarioUsesAnnualizedTtwrorWithoutClamping()
    {
        var historical = new WealthProjectionService.ScenarioRequest("HISTORICAL",
                        WealthProjectionService.ReturnMode.HISTORICAL_TTWROR, null);
        var result = project("1000", "0", 5, "0", historical);
        assertThat(result.scenarios().getFirst().annualReturn()).isEqualByComparingTo("0.128");
        assertThat(result.warnings()).containsExactly("Historical returns are not a forecast of future returns.");
    }

    @Test
    void shortHistoryMakesHistoricalScenarioExplicitlyUnavailable()
    {
        var history = new WealthProjectionService.HistoricalPerformance(new BigDecimal("0.1"), null,
                        new BigDecimal("0.12"), DATE.minusMonths(3), false);
        var inputs = new WealthProjectionService.Inputs(DATE, new BigDecimal("1000"), "EUR", history);
        var historical = new WealthProjectionService.ScenarioRequest("HISTORICAL",
                        WealthProjectionService.ReturnMode.HISTORICAL_TTWROR, null);
        var result = service.project(inputs,
                        new WealthProjectionService.Request(BigDecimal.ZERO, 5, null, "HISTORICAL", List.of(historical)));
        assertThat(result.scenarios().getFirst().available()).isFalse();
        assertThat(result.scenarios().getFirst().unavailableReason()).contains("At least one year");
    }

    @Test
    void inflationUsesCompoundedEffectiveRateAndCanBeDisabled()
    {
        var inflated = project("1000", "0", 5, "0.10", manual("BASE", "0.10"))
                        .scenarios().getFirst().points().getLast();
        assertThat(inflated.inflationAdjustedPortfolioValue().amount()).isEqualByComparingTo("1000.00");
        var disabled = project("1000", "0", 5, null, manual("BASE", "0.10"))
                        .scenarios().getFirst().points().getLast();
        assertThat(disabled.inflationAdjustedPortfolioValue()).isEqualTo(disabled.nominalPortfolioValue());
    }

    @Test
    void milestonesDistinguishReachedCrossedAndNotReached()
    {
        var already = project("500000", "0", 5, "0", manual("BASE", "0"))
                        .scenarios().getFirst().milestones();
        assertThat(already.get(0).alreadyReached()).isTrue();
        assertThat(already.get(1).alreadyReached()).isTrue();
        assertThat(already.get(2).crossingDate()).isNull();

        var crossed = project("249000", "1000", 5, "0", manual("BASE", "0"))
                        .scenarios().getFirst().milestones().getFirst();
        assertThat(crossed.alreadyReached()).isFalse();
        assertThat(crossed.crossingDate()).isEqualTo(LocalDate.of(2026, 9, 30));
    }

    @Test
    void producesYearZeroPlusEveryRequestedYearDeterministically()
    {
        var first = project("1000", "100", 5, "0.02", manual("BASE", "0.07"));
        var second = project("1000", "100", 5, "0.02", manual("BASE", "0.07"));
        assertThat(first).isEqualTo(second);
        assertThat(first.scenarios().getFirst().points()).hasSize(6);
        assertThat(first.scenarios().getFirst().points().getFirst().year()).isZero();
    }

    @Test
    void rejectsAllInvalidInputsWithoutChangingThem()
    {
        assertThatThrownBy(() -> project("1000", "-1", 5, "0", manual("BASE", "0")))
                        .hasMessageContaining("monthlyContribution");
        assertThatThrownBy(() -> project("1000", "0", 0, "0", manual("BASE", "0")))
                        .hasMessageContaining("horizonYears");
        assertThatThrownBy(() -> project("1000", "0", 5, "-1", manual("BASE", "0")))
                        .hasMessageContaining("annualInflation");
        assertThatThrownBy(() -> project("1000", "0", 5, "0", manual("BASE", "-1")))
                        .hasMessageContaining("annualReturn");
        assertThatThrownBy(() -> service.project(inputs("1000"),
                        new WealthProjectionService.Request(BigDecimal.ZERO, 5, null, "BASE", List.of())))
                        .hasMessageContaining("At least one scenario");
        assertThatThrownBy(() -> service.project(new WealthProjectionService.Inputs(DATE, null, "EUR", null),
                        new WealthProjectionService.Request(BigDecimal.ZERO, 5, null, "BASE",
                                        List.of(manual("BASE", "0")))))
                        .hasMessageContaining("unavailable");
    }

    @Test
    void databaseBridgeUsesPpCurrentValuationWithoutRepositoryOrMarketDataWrites()
    {
        UUID workspaceId = UUID.randomUUID();
        var workspaces = mock(WorkspaceService.class);
        var portfolios = mock(DatabasePortfolioRepository.class);
        var transactions = mock(DatabaseTransactionRepository.class);
        var reconstruction = mock(DatabaseClientReconstructionService.class);
        var taxonomies = mock(AutomaticTaxonomyService.class);
        var classifications = mock(ClassificationPersistenceService.class);
        var automaticClassifications = mock(AutomaticClassificationService.class);
        var marketData = mock(MarketDataDemandService.class);
        when(workspaces.getEntityForCurrentUser(workspaceId)).thenReturn(new Workspace(workspaceId, UUID.randomUUID(),
                        "Projection", "EUR", "DATABASE", null, 1, 1, null));

        Client client = new Client();
        client.setBaseCurrency("EUR");
        Account account = new Account("Cash");
        account.setCurrencyCode("EUR");
        account.addTransaction(new AccountTransaction(DATE.minusYears(2).atStartOfDay(), "EUR",
                        Values.Amount.factorize(1000), null, AccountTransaction.Type.DEPOSIT));
        client.addAccount(account);
        when(reconstruction.reconstructCurrent(workspaceId))
                        .thenReturn(new DatabaseClientReconstructionService.VersionedClient(1, client));

        var database = new DatabaseWorkspaceService(workspaces, portfolios, transactions, reconstruction, taxonomies,
                        classifications, automaticClassifications, marketData, service, mock(SecurityIdentityResolver.class),
                        mock(ExternalBenchmarkService.class));
        var result = database.wealthProjection(workspaceId,
                        new WealthProjectionService.Request(BigDecimal.ZERO, 5, null, "BASE",
                                        List.of(manual("BASE", "0"))));

        assertThat(result.currentPortfolioValue().amount()).isEqualByComparingTo("1000.00");
        verifyNoInteractions(portfolios, transactions, taxonomies, classifications, automaticClassifications, marketData);
        assertThat(account.getTransactions()).hasSize(1);
    }

    @Test
    void disposablePpPortfolioFixtureProducesTwentyYearSampleWithoutMutation() throws java.io.IOException
    {
        Client client = ClientFactory.load(getClass().getResourceAsStream("/client69.xml"));
        int transactionCount = client.getAllTransactions().size();
        var portfolio = new PortfolioService(client);
        var overview = portfolio.getOverview();
        var performance = portfolio.getPerformance(null, overview.valuationDate());
        var inception = performance.sinceInception();
        var history = inception == null ? null : new WealthProjectionService.HistoricalPerformance(
                        inception.cumulativeTtwror(), inception.annualizedTtwror(), inception.annualizedIrr(),
                        inception.from(), inception.annualizationAvailable());
        var inputs = new WealthProjectionService.Inputs(overview.valuationDate(),
                        overview.totalCurrentValue().amount(), overview.baseCurrency(), history);
        var scenarios = new java.util.ArrayList<WealthProjectionService.ScenarioRequest>();
        scenarios.add(manual("CONSERVATIVE", "0.04"));
        scenarios.add(manual("BASE", "0.07"));
        scenarios.add(manual("HIGH", "0.10"));
        scenarios.add(new WealthProjectionService.ScenarioRequest("HISTORICAL",
                        WealthProjectionService.ReturnMode.HISTORICAL_TTWROR, null));
        var result = service.project(inputs, new WealthProjectionService.Request(new BigDecimal("2000"), 20,
                        new BigDecimal("0.02"), "BASE", scenarios));

        assertThat(result.scenarios()).hasSize(4);
        assertThat(result.scenarios()).filteredOn(WealthProjectionService.ScenarioResult::available)
                        .allSatisfy(s -> assertReconciles(s.points().getLast()));
        assertThat(client.getAllTransactions()).hasSize(transactionCount);
    }

    private WealthProjectionService.Result project(String start, String contribution, int years, String inflation,
                    WealthProjectionService.ScenarioRequest... scenarios)
    {
        return service.project(inputs(start), new WealthProjectionService.Request(new BigDecimal(contribution), years,
                        inflation == null ? null : new BigDecimal(inflation), scenarios[0].id(), List.of(scenarios)));
    }

    @Test
    void exactDateAccruesPartialMonthsAndOnlyIncludesCompletedMonthEnds()
    {
        var result = dated(DATE.plusDays(1));
        assertThat(result.points()).hasSize(2);
        var end = result.points().getLast();
        assertThat(end.date()).isEqualTo(DATE.plusDays(1));
        assertThat(end.year()).isNull();
        assertThat(end.futureContributions().amount()).isZero();
        assertThat(end.nominalPortfolioValue().amount()).isGreaterThan(new BigDecimal("10000"));
        assertThat(end.inflationAdjustedPortfolioValue().amount()).isEqualByComparingTo("10000");
        assertThat(dated(LocalDate.of(2026, 8, 31)).points().getLast().futureContributions().amount())
                        .isEqualByComparingTo("100");
        var leap = dated(LocalDate.of(2028, 2, 29)).points();
        assertThat(leap).hasSize(3);
        assertThat(leap.getLast().futureContributions().amount()).isEqualByComparingTo("1900");
        assertReconciles(leap.getLast());
        assertThat(dated(DATE.plusYears(5).withDayOfMonth(31)).points()).hasSize(6);
    }

    @Test
    void rejectsExpiredAndExcessiveTargetDates()
    {
        for (LocalDate date : List.of(DATE.minusDays(1), DATE, DATE.plusYears(100).plusDays(1)))
            assertThatThrownBy(() -> dated(date)).isInstanceOf(IllegalArgumentException.class);
    }

    private WealthProjectionService.ScenarioResult dated(LocalDate date)
    {
        return service.project(inputs("10000"), new WealthProjectionService.Request(new BigDecimal("100"), 0,
                        new BigDecimal("0.05"), "BASE", List.of(manual("BASE", "0.05")), date)).scenarios().getFirst();
    }

    private static WealthProjectionService.Inputs inputs(String start)
    {
        var history = new WealthProjectionService.HistoricalPerformance(new BigDecimal("0.45"),
                        new BigDecimal("0.128"), new BigDecimal("0.14"), DATE.minusYears(3), true);
        return new WealthProjectionService.Inputs(DATE, new BigDecimal(start), "EUR", history);
    }

    private static WealthProjectionService.ScenarioRequest manual(String id, String rate)
    {
        return new WealthProjectionService.ScenarioRequest(id, WealthProjectionService.ReturnMode.MANUAL,
                        new BigDecimal(rate));
    }

    private static WealthProjectionService.ScenarioResult scenario(WealthProjectionService.Result result, String id)
    {
        return result.scenarios().stream().filter(s -> s.id().equals(id)).findFirst().orElseThrow();
    }

    private static void assertReconciles(WealthProjectionService.Point point)
    {
        assertThat(point.currentPortfolioBase().amount().add(point.futureContributions().amount())
                        .add(point.investmentGrowth().amount()))
                                        .isEqualByComparingTo(point.nominalPortfolioValue().amount());
    }

    private static org.assertj.core.data.Offset<BigDecimal> within(String value)
    {
        return org.assertj.core.data.Offset.offset(new BigDecimal(value));
    }
}
