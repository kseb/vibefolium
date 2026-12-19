package name.abuchen.portfolio.headless;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;

import org.junit.jupiter.api.Test;

import name.abuchen.portfolio.model.Account;
import name.abuchen.portfolio.model.AccountTransferEntry;
import name.abuchen.portfolio.model.AccountTransaction;
import name.abuchen.portfolio.model.BuySellEntry;
import name.abuchen.portfolio.model.Client;
import name.abuchen.portfolio.model.Portfolio;
import name.abuchen.portfolio.model.PortfolioTransaction;
import name.abuchen.portfolio.model.Security;
import name.abuchen.portfolio.model.SecurityPrice;
import name.abuchen.portfolio.money.CurrencyConverterImpl;
import name.abuchen.portfolio.money.ExchangeRateProviderFactory;
import name.abuchen.portfolio.money.Money;
import name.abuchen.portfolio.money.Values;
import name.abuchen.portfolio.snapshot.PerformanceIndex;
import name.abuchen.portfolio.util.Interval;

class PortfolioPerformanceTest
{
    private static final LocalDate FROM = LocalDate.parse("2024-01-01");
    private static final LocalDate TO = LocalDate.parse("2024-01-06");

    @Test
    void mapsDailyValuationTtwrorAbsoluteChangeAndIrrDirectlyFromPpCalculations()
    {
        Client client = clientWithExternalCashFlows();
        var serviceResult = new PortfolioService(client).getPerformance(FROM, TO);

        var converter = new CurrencyConverterImpl(new ExchangeRateProviderFactory(client), client.getBaseCurrency());
        var index = PerformanceIndex.forClient(client, converter, Interval.of(FROM, TO), new ArrayList<>());
        var snapshot = index.getClientPerformanceSnapshot().orElseThrow();

        assertThat(serviceResult.hasData()).isTrue();
        assertThat(serviceResult.timeSeries()).hasSize(index.getDates().length);
        assertThat(serviceResult.startValue().amount()).isEqualByComparingTo("1000.00");
        assertThat(serviceResult.endValue().amount()).isEqualByComparingTo("1606.00");
        assertThat(serviceResult.ttwror().doubleValue()).isEqualTo(index.getFinalAccumulatedPercentage());
        assertThat(serviceResult.irr().doubleValue()).isEqualTo(snapshot.getPerformanceIRR());
        assertThat(serviceResult.absoluteChange()).isEqualTo(PortfolioService.moneyValue(snapshot.getAbsoluteDelta()));

        for (int ii = 0; ii < index.getDates().length; ii++)
        {
            assertThat(serviceResult.timeSeries().get(ii).date()).isEqualTo(index.getDates()[ii]);
            assertThat(serviceResult.timeSeries().get(ii).value().amount())
                            .isEqualByComparingTo(java.math.BigDecimal.valueOf(index.getTotals()[ii], 2));
            assertThat(serviceResult.timeSeries().get(ii).performance().doubleValue())
                            .isEqualTo(index.getAccumulatedPercentage()[ii]);
        }
    }

    @Test
    void depositsAndWithdrawalsDoNotDistortPpTtwror()
    {
        var withCashFlows = new PortfolioService(clientWithExternalCashFlows()).getPerformance(FROM, TO);
        var withoutCashFlows = new PortfolioService(clientWithoutExternalCashFlows()).getPerformance(FROM, TO);

        assertThat(withCashFlows.ttwror()).isEqualByComparingTo(withoutCashFlows.ttwror());
        assertThat(withCashFlows.ttwror()).isEqualByComparingTo("0.3310000000000004");
        assertThat(withCashFlows.endValue()).isNotEqualTo(withoutCashFlows.endValue());
    }

    @Test
    void filtersPerformanceAndHistoryToOnePortfolioWithoutItsReferenceAccount()
    {
        var client = new Client();
        client.setBaseCurrency("EUR"); //$NON-NLS-1$
        var account = new Account("Shared cash"); //$NON-NLS-1$
        account.setCurrencyCode("EUR"); //$NON-NLS-1$
        add(account, FROM, 500, AccountTransaction.Type.DEPOSIT);
        client.addAccount(account);

        var security = new Security("Fund", "DE0000000001", "FUND", "MANUAL"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        security.setCurrencyCode("EUR"); //$NON-NLS-1$
        security.addPrice(new SecurityPrice(FROM, Values.Quote.factorize(10)));
        security.addPrice(new SecurityPrice(TO, Values.Quote.factorize(12)));
        client.addSecurity(security);

        var first = new Portfolio("First"); //$NON-NLS-1$
        first.setReferenceAccount(account);
        first.addTransaction(new PortfolioTransaction(FROM.plusDays(1).atStartOfDay(), "EUR", //$NON-NLS-1$
                        Values.Amount.factorize(100), security, Values.Share.factorize(10),
                        PortfolioTransaction.Type.DELIVERY_INBOUND, 0, 0));
        client.addPortfolio(first);
        var second = new Portfolio("Second"); //$NON-NLS-1$
        second.setReferenceAccount(account);
        second.addTransaction(new PortfolioTransaction(FROM.atStartOfDay(), "EUR", Values.Amount.factorize(200), //$NON-NLS-1$
                        security, Values.Share.factorize(20), PortfolioTransaction.Type.DELIVERY_INBOUND, 0, 0));
        client.addPortfolio(second);

        var filtered = DatabaseWorkspaceService.performanceClient(client, first.getUUID());
        var result = new PortfolioService(filtered).getPerformance(FROM, TO);

        assertThat(filtered.getPortfolios()).singleElement().extracting(Portfolio::getName).isEqualTo("First"); //$NON-NLS-1$
        assertThat(result.availableFrom()).isEqualTo(FROM.plusDays(1));
        assertThat(result.endValue().amount()).isEqualByComparingTo("120.00"); //$NON-NLS-1$
        assertThat(result.annualReturns()).singleElement().extracting(row -> row.endValue().amount())
                        .isEqualTo(new java.math.BigDecimal("120.00")); //$NON-NLS-1$
        assertThat(new PortfolioService(client).getPerformance(FROM, TO).endValue().amount())
                        .isEqualByComparingTo("860.00"); //$NON-NLS-1$
    }

    @Test
    void rejectsUnknownPerformancePortfolio()
    {
        assertThatThrownBy(() -> DatabaseWorkspaceService.performanceClient(new Client(), "missing")) //$NON-NLS-1$
                        .isInstanceOf(ResourceNotFoundException.class).hasMessageContaining("Portfolio not found"); //$NON-NLS-1$
    }

    @Test
    void rejectsInvalidAndFutureDateRanges()
    {
        var service = new PortfolioService(new Client());

        assertThatThrownBy(() -> service.getPerformance(TO, FROM)).isInstanceOf(IllegalArgumentException.class)
                        .hasMessageContaining("'from' must be before 'to'");
        assertThatThrownBy(() -> service.getPerformance(LocalDate.now(), LocalDate.now().plusDays(1)))
                        .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("must not be in the future");
    }

    @Test
    void representsMissingHistoricalDataExplicitly()
    {
        var result = new PortfolioService(new Client()).getPerformance(FROM, TO);

        assertThat(result.hasData()).isFalse();
        assertThat(result.startValue()).isNull();
        assertThat(result.endValue()).isNull();
        assertThat(result.ttwror()).isNull();
        assertThat(result.irr()).isNull();
        assertThat(result.timeSeries()).isEmpty();
        assertThat(result.annualReturns()).isEmpty();
        assertThat(result.sinceInception()).isNull();
    }

    @Test
    void calculatesAnnualRowDirectlyFromPpAndSeparatesExternalCashFlows()
    {
        Client client = clientWithExternalCashFlows();
        var result = new PortfolioService(client).getPerformance(FROM, TO);
        var annual = result.annualReturns().get(0);

        var converter = new CurrencyConverterImpl(new ExchangeRateProviderFactory(client), client.getBaseCurrency());
        var pp = PerformanceIndex.forClient(client, converter,
                        Interval.of(LocalDate.parse("2023-12-31"), TO), new ArrayList<>());
        var snapshot = pp.getClientPerformanceSnapshot().orElseThrow();

        assertThat(annual.referenceDate()).isEqualTo(LocalDate.parse("2023-12-31"));
        assertThat(annual.from()).isEqualTo(FROM);
        assertThat(annual.partial()).isTrue();
        assertThat(annual.startValue().amount()).isZero();
        assertThat(annual.deposits().amount()).isEqualByComparingTo("1500.00");
        assertThat(annual.withdrawals().amount()).isEqualByComparingTo("300.00");
        assertThat(annual.netCashFlow().amount()).isEqualByComparingTo("1200.00");
        assertThat(annual.absolutePerformance()).isEqualTo(PortfolioService.moneyValue(snapshot.getAbsoluteDelta()));
        assertThat(annual.ttwror().doubleValue()).isEqualTo(pp.getFinalAccumulatedPercentage());
        assertThat(annual.irr().doubleValue()).isEqualTo(snapshot.getPerformanceIRR());
    }

    @Test
    void createsPartialFirstYearFullMiddleYearAndCurrentYtd()
    {
        var client = new Client();
        var account = new Account("Cash");
        account.setCurrencyCode("EUR");
        add(account, LocalDate.parse("2024-11-12"), 1000, AccountTransaction.Type.DEPOSIT);
        add(account, LocalDate.parse("2025-06-01"), 100, AccountTransaction.Type.INTEREST);
        add(account, LocalDate.now().withMonth(2).withDayOfMonth(1), 50, AccountTransaction.Type.INTEREST);
        client.addAccount(account);

        var rows = new PortfolioService(client).getPerformance(LocalDate.now().minusYears(1), LocalDate.now())
                        .annualReturns();

        assertThat(rows).extracting(row -> row.year()).containsExactly(2024, 2025, LocalDate.now().getYear());
        assertThat(rows.get(0).partial()).isTrue();
        assertThat(rows.get(0).from()).isEqualTo(LocalDate.parse("2024-11-12"));
        assertThat(rows.get(1).partial()).isFalse();
        assertThat(rows.get(1).deposits().amount()).isZero();
        assertThat(rows.get(1).withdrawals().amount()).isZero();
        assertThat(rows.get(2).partial()).isTrue();
        assertThat(rows.get(2).ytd()).isTrue();
    }

    @Test
    void sumsMonthlyDepositsWithoutTreatingThemAsPerformance()
    {
        var client = new Client();
        var account = new Account("Cash");
        account.setCurrencyCode("EUR");
        for (int month = 1; month <= 12; month++)
            add(account, LocalDate.of(2024, month, 1), 100, AccountTransaction.Type.DEPOSIT);
        client.addAccount(account);

        var annual = new PortfolioService(client).getPerformance(LocalDate.parse("2023-12-31"),
                        LocalDate.parse("2024-12-31")).annualReturns().get(0);

        assertThat(annual.startValue().amount()).isZero();
        assertThat(annual.deposits().amount()).isEqualByComparingTo("1200.00");
        assertThat(annual.netCashFlow().amount()).isEqualByComparingTo("1200.00");
        assertThat(annual.endValue().amount()).isEqualByComparingTo("1200.00");
        assertThat(annual.absolutePerformance().amount()).isZero();
        assertThat(annual.ttwror()).isZero();
    }

    @Test
    void calculatesInvestmentPerformanceWithNoExternalCashFlowsInTheYear()
    {
        var client = new Client();
        var account = new Account("Cash");
        account.setCurrencyCode("EUR");
        add(account, LocalDate.parse("2023-12-30"), 1000, AccountTransaction.Type.DEPOSIT);
        add(account, LocalDate.parse("2024-06-01"), 125, AccountTransaction.Type.INTEREST);
        client.addAccount(account);

        var annual = new PortfolioService(client).getPerformance(LocalDate.parse("2023-12-31"),
                        LocalDate.parse("2024-12-31")).annualReturns().get(1);

        assertThat(annual.netCashFlow().amount()).isZero();
        assertThat(annual.absolutePerformance().amount()).isEqualByComparingTo("125.00");
        assertThat(annual.endValue().amount()).isEqualByComparingTo("1125.00");
    }

    @Test
    void handlesZeroStartingValueUsingPpCashFlowAdjustedReturn()
    {
        var annual = new PortfolioService(clientWithExternalCashFlows()).getPerformance(FROM, TO)
                        .annualReturns().get(0);

        assertThat(annual.startValue().amount()).isZero();
        assertThat(annual.ttwror()).isNotNull();
        assertThat(annual.absolutePerformance().amount()).isEqualByComparingTo("406.00");
    }

    @Test
    void ignoresInternalAccountTransfersAndBuySellCashLegs()
    {
        var client = new Client();
        var source = new Account("Source");
        var target = new Account("Target");
        source.setCurrencyCode("EUR");
        target.setCurrencyCode("EUR");
        add(source, LocalDate.parse("2023-12-30"), 1000, AccountTransaction.Type.DEPOSIT);
        client.addAccount(source);
        client.addAccount(target);

        var transfer = new AccountTransferEntry(source, target);
        transfer.setDate(LocalDateTime.parse("2024-02-01T00:00:00"));
        transfer.setCurrencyCode("EUR");
        transfer.setAmount(Values.Amount.factorize(200));
        transfer.insert();

        var security = new Security("Fund", "DE0000000001", "FUND", "MANUAL");
        security.setCurrencyCode("EUR");
        security.addPrice(new SecurityPrice(LocalDate.parse("2024-03-01"), Values.Quote.factorize(10)));
        client.addSecurity(security);
        var portfolio = new Portfolio("Broker");
        portfolio.setReferenceAccount(source);
        client.addPortfolio(portfolio);
        var buy = new BuySellEntry(portfolio, source);
        buy.setType(PortfolioTransaction.Type.BUY);
        buy.setDate(LocalDateTime.parse("2024-03-01T00:00:00"));
        buy.setSecurity(security);
        buy.setShares(Values.Share.factorize(10));
        buy.setMonetaryAmount(Money.of("EUR", Values.Amount.factorize(100)));
        buy.insert();

        var annual = new PortfolioService(client).getPerformance(LocalDate.parse("2023-12-31"),
                        LocalDate.parse("2024-12-31")).annualReturns().get(1);
        assertThat(annual.deposits().amount()).isZero();
        assertThat(annual.withdrawals().amount()).isZero();
        assertThat(annual.netCashFlow().amount()).isZero();
    }

    @Test
    void annualizesSinceInceptionTtwrorOnlyAfterOneYear()
    {
        var client = new Client();
        var account = new Account("Cash");
        account.setCurrencyCode("EUR");
        LocalDate inception = LocalDate.parse("2022-01-01");
        LocalDate end = LocalDate.parse("2024-01-01");
        add(account, inception, 1000, AccountTransaction.Type.DEPOSIT);
        add(account, LocalDate.parse("2023-01-01"), 100, AccountTransaction.Type.INTEREST);
        client.addAccount(account);

        var result = new PortfolioService(client).getPerformance(end.minusYears(1), end);
        var converter = new CurrencyConverterImpl(new ExchangeRateProviderFactory(client), client.getBaseCurrency());
        var pp = PerformanceIndex.forClient(client, converter, Interval.of(inception.minusDays(1), end),
                        new ArrayList<>());

        assertThat(result.sinceInception().annualizationAvailable()).isTrue();
        assertThat(result.sinceInception().cumulativeTtwror().doubleValue())
                        .isEqualTo(pp.getFinalAccumulatedPercentage());
        assertThat(result.sinceInception().annualizedTtwror().doubleValue())
                        .isEqualTo(pp.getFinalAccumulatedAnnualizedPercentage());

        var shortResult = new PortfolioService(client).getPerformance(inception.minusDays(1),
                        inception.plusMonths(6));
        assertThat(shortResult.sinceInception().annualizationAvailable()).isFalse();
        assertThat(shortResult.sinceInception().annualizedTtwror()).isNull();
    }

    @Test
    void returnsNullIrrWhenAYearHasNoInvestmentOrReturnCashFlow()
    {
        var client = new Client();
        var account = new Account("Cash");
        account.setCurrencyCode("EUR");
        add(account, LocalDate.parse("2023-01-01"), 100, AccountTransaction.Type.DEPOSIT);
        add(account, LocalDate.parse("2023-12-31"), 100, AccountTransaction.Type.REMOVAL);
        client.addAccount(account);

        var result = new PortfolioService(client).getPerformance(LocalDate.parse("2024-01-01"),
                        LocalDate.parse("2024-12-31"));
        var emptyYear = result.annualReturns().stream().filter(row -> row.year() == 2024).findFirst().orElseThrow();
        assertThat(emptyYear.irr()).isNull();
    }

    private static Client clientWithExternalCashFlows()
    {
        var client = new Client();
        var account = new Account("Cash");
        account.setCurrencyCode("EUR");
        add(account, FROM, 1000, AccountTransaction.Type.DEPOSIT);
        add(account, FROM.plusDays(1), 100, AccountTransaction.Type.INTEREST);
        add(account, FROM.plusDays(2), 500, AccountTransaction.Type.DEPOSIT);
        add(account, FROM.plusDays(3), 160, AccountTransaction.Type.INTEREST);
        add(account, FROM.plusDays(4), 300, AccountTransaction.Type.REMOVAL);
        add(account, FROM.plusDays(5), 146, AccountTransaction.Type.INTEREST);
        client.addAccount(account);
        return client;
    }

    private static Client clientWithoutExternalCashFlows()
    {
        var client = new Client();
        var account = new Account("Cash");
        account.setCurrencyCode("EUR");
        add(account, FROM, 1000, AccountTransaction.Type.DEPOSIT);
        add(account, FROM.plusDays(1), 100, AccountTransaction.Type.INTEREST);
        add(account, FROM.plusDays(3), 110, AccountTransaction.Type.INTEREST);
        add(account, FROM.plusDays(5), 121, AccountTransaction.Type.INTEREST);
        client.addAccount(account);
        return client;
    }

    private static void add(Account account, LocalDate date, double amount, AccountTransaction.Type type)
    {
        account.addTransaction(new AccountTransaction(LocalDateTime.of(date, java.time.LocalTime.MIDNIGHT), "EUR",
                        Values.Amount.factorize(amount), null, type));
    }
}
