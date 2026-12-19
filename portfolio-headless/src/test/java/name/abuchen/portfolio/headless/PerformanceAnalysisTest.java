package name.abuchen.portfolio.headless;

import static org.assertj.core.api.Assertions.*;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import org.junit.jupiter.api.Test;
import name.abuchen.portfolio.model.*;
import name.abuchen.portfolio.money.*;
import name.abuchen.portfolio.snapshot.PerformanceIndex;
import name.abuchen.portfolio.util.Interval;

class PerformanceAnalysisTest
{
    @Test
    void sharedIndexPreservesRiskAndBenchmarkResultsForBothScopesAndEmptyClients()
    {
        for (boolean empty : new boolean[] { false, true })
        {
            var client = empty ? new Client() : BookingModelTest.client();
            client.setBaseCurrency("EUR");
            if (!empty)
            {
                BookingModel.apply(client, BookingModelTest.draft(client, "BUY", "100"), null);
                var security = client.getSecurities().getFirst();
                security.addPrice(new SecurityPrice(LocalDate.of(2024, 1, 1), Values.Quote.factorize(50)));
                security.addPrice(new SecurityPrice(LocalDate.of(2024, 1, 31), Values.Quote.factorize(60)));
            }
            for (int scope = 0; scope < (empty ? 1 : 2); scope++)
            {
                var filtered = scope == 0 ? client : DatabaseWorkspaceService.performanceClient(client,
                                client.getPortfolios().getFirst().getUUID());
                var benchmark = empty ? null : client.getSecurities().getFirst();
                var legacy = new PortfolioService(filtered).getPerformance(LocalDate.of(2024, 1, 1), LocalDate.of(2024, 1, 31));
                var expected = PerformanceAnalysis.enrich(filtered, legacy, benchmark);
                var calculation = new PortfolioService(filtered).calculatePerformance(legacy.from(), legacy.to(), false);
                var actual = PerformanceAnalysis.enrich(filtered, calculation.performance(), benchmark, calculation.index());
                var history = new PortfolioService(filtered).getPerformanceHistory(legacy.to());
                assertThat(actual.withHistory(history)).isEqualTo(expected);
            }
        }
    }

    @Test
    void matchesPublicPpRiskAndRebasesBothSeriesOnCommonHistory()
    {
        var client = BookingModelTest.client();
        var account = client.getAccounts().getFirst();
        account.addTransaction(new AccountTransaction(LocalDateTime.of(2024, 1, 1, 12, 0), "EUR", 100000, null,
                        AccountTransaction.Type.DEPOSIT));
        BookingModel.apply(client, BookingModelTest.draft(client, "BUY", "100"), null);
        var security = client.getSecurities().getFirst();
        for (int day = 1; day <= 31; day++)
            security.addPrice(
                            new SecurityPrice(LocalDate.of(2024, 1, day), Values.Quote.factorize(day < 15 ? 50 : 40)));
        var benchmark = new Security("Benchmark", "EUR");
        client.addSecurity(benchmark);
        benchmark.addPrice(new SecurityPrice(LocalDate.of(2024, 1, 10), Values.Quote.factorize(10)));
        benchmark.addPrice(new SecurityPrice(LocalDate.of(2024, 1, 30), Values.Quote.factorize(12)));
        var base = new PortfolioService(client).getPerformance(LocalDate.of(2024, 1, 1), LocalDate.of(2024, 1, 31));
        var result = PerformanceAnalysis.enrich(client, base, benchmark);
        var index = PerformanceIndex.forClient(client,
                        new CurrencyConverterImpl(new ExchangeRateProviderFactory(client), "EUR"),
                        Interval.of(base.from(), base.to()), new ArrayList<>());
        assertThat(result.risk().maxDrawdown().doubleValue()).isEqualTo(index.getDrawdown().getMaxDrawdown());
        assertThat(result.risk().volatility().doubleValue()).isEqualTo(index.getVolatility().getStandardDeviation());
        assertThat(result.benchmark().status()).isEqualTo("AVAILABLE");
        assertThat(result.benchmark().shortened()).isTrue();
        assertThat(result.benchmark().series().getFirst().portfolio()).isZero();
        assertThat(result.benchmark().series().getFirst().benchmark()).isZero();
        assertThat(result.timeSeries()).isEqualTo(base.timeSeries());
    }

    @Test
    void missingBenchmarkDoesNotDiscardPortfolioResults()
    {
        var client = BookingModelTest.client();
        var base = new PortfolioService(client).getPerformance(LocalDate.of(2024, 1, 1), LocalDate.of(2024, 2, 1));
        var result = PerformanceAnalysis.enrich(client, base, client.getSecurities().getFirst());
        assertThat(result.benchmark().status()).isEqualTo("UNAVAILABLE");
        assertThat(result.timeSeries()).isEqualTo(base.timeSeries());
    }

    @Test
    void filteredPortfolioUsesTheSamePublicPpRiskAndShortHistoryRemainsUsable()
    {
        var client = BookingModelTest.client();
        BookingModel.apply(client, BookingModelTest.draft(client, "BUY", "100"), null);
        var security = client.getSecurities().getFirst();
        security.addPrice(new SecurityPrice(LocalDate.of(2024, 1, 5), Values.Quote.factorize(50)));
        security.addPrice(new SecurityPrice(LocalDate.of(2024, 1, 6), Values.Quote.factorize(40)));
        var filtered = DatabaseWorkspaceService.performanceClient(client, client.getPortfolios().getFirst().getUUID());
        var base = new PortfolioService(filtered).getPerformance(LocalDate.of(2024, 1, 5), LocalDate.of(2024, 1, 6));
        var actual = PerformanceAnalysis.enrich(filtered, base, security);
        var index = PerformanceIndex.forClient(filtered,
                        new CurrencyConverterImpl(new ExchangeRateProviderFactory(filtered), "EUR"),
                        Interval.of(base.from(), base.to()), new ArrayList<>());
        assertThat(actual.risk().maxDurationDays()).isEqualTo(index.getDrawdown().getMaxDrawdownDuration().getDays());
        assertThat(actual.risk().series()).hasSize(index.getDates().length);
        assertThat(actual.benchmark().status()).isEqualTo("AVAILABLE");
        var reference = PerformanceIndex.forSecurity(index, security);
        assertThat(actual.benchmark().series().getLast().benchmark().doubleValue())
                        .isEqualTo(reference.getFinalAccumulatedPercentage());
    }
}
