package name.abuchen.portfolio.headless;

import static org.assertj.core.api.Assertions.assertThat;
import static name.abuchen.portfolio.headless.VirtualBenchmarkPortfolio.Status.*;
import static name.abuchen.portfolio.headless.VirtualBenchmarkPortfolio.Basis.PERIOD_START;
import static name.abuchen.portfolio.headless.VirtualBenchmarkPortfolio.Basis.SINCE_INCEPTION;

import java.time.LocalDate;

import org.junit.jupiter.api.Test;

import name.abuchen.portfolio.model.Account;
import name.abuchen.portfolio.model.AccountTransaction;
import name.abuchen.portfolio.model.AccountTransferEntry;
import name.abuchen.portfolio.model.Client;
import name.abuchen.portfolio.model.Portfolio;
import name.abuchen.portfolio.model.PortfolioTransaction;
import name.abuchen.portfolio.model.Security;
import name.abuchen.portfolio.model.SecurityPrice;
import name.abuchen.portfolio.money.Values;

class VirtualBenchmarkPortfolioTest
{
    private static final LocalDate FRIDAY = LocalDate.of(2024, 1, 5);
    private static final LocalDate SATURDAY = FRIDAY.plusDays(1);
    private static final LocalDate MONDAY = FRIDAY.plusDays(3);
    private static final LocalDate TUESDAY = MONDAY.plusDays(1);
    private static final LocalDate WEDNESDAY = TUESDAY.plusDays(1);
    private final Client client = new Client();
    private final Account cash = new Account("Cash");
    private final Security benchmark = new Security("World ETF", "EUR");

    VirtualBenchmarkPortfolioTest()
    {
        client.setBaseCurrency("EUR");
        cash.setCurrencyCode("EUR");
        client.addAccount(cash);
        client.addSecurity(benchmark);
    }

    @Test
    void replaysDailyNetFlowsAtTheirPricesAndKeepsEndValueAcrossDisplayRanges()
    {
        var other = new Account("Other cash");
        other.setCurrencyCode("EUR");
        client.addAccount(other);
        cashFlow(cash, SATURDAY, 100, AccountTransaction.Type.DEPOSIT);
        cashFlow(cash, MONDAY, 55, AccountTransaction.Type.DEPOSIT);
        cashFlow(cash, MONDAY, 5, AccountTransaction.Type.REMOVAL);
        cashFlow(cash, TUESDAY, 30, AccountTransaction.Type.REMOVAL);
        var internal = new AccountTransferEntry(cash, other);
        internal.setDate(MONDAY.atTime(12, 0));
        internal.setCurrencyCode("EUR");
        internal.setAmount(2_000);
        internal.insert();
        cashFlow(other, TUESDAY, 10, AccountTransaction.Type.INTEREST);
        quote(benchmark, FRIDAY, 10);
        quote(benchmark, MONDAY, 20);
        quote(benchmark, TUESDAY, 15);
        quote(benchmark, WEDNESDAY, 30);

        var full = compare(client, FRIDAY, WEDNESDAY);
        var narrow = compare(client, TUESDAY, WEDNESDAY);
        assertThat(full.status()).isEqualTo(AVAILABLE);
        assertThat(full.series().get(1).virtualValue().amount()).isEqualByComparingTo("100");
        assertThat(full.virtualEndValue().amount()).isEqualByComparingTo("315");
        assertThat(full.actualEndValue().amount()).isEqualByComparingTo("130");
        assertThat(full.difference().amount()).isEqualByComparingTo("185");
        assertThat(full.lastQuoteDate()).isEqualTo(WEDNESDAY);
        assertThat(narrow.virtualEndValue()).isEqualTo(full.virtualEndValue());
        assertThat(narrow.series()).containsExactlyElementsOf(full.series().subList(4, 6));
    }

    @Test
    void replaysPpScopedDeliveriesAndUsesPpActualValuations()
    {
        var portfolio = new Portfolio("Broker");
        portfolio.setReferenceAccount(cash);
        client.addPortfolio(portfolio);
        var security = new Security("Actual holding", "EUR");
        client.addSecurity(security);
        portfolio.addTransaction(new PortfolioTransaction(SATURDAY.atTime(12, 0), "EUR", 12_000, security,
                        Values.Share.factorize(1), PortfolioTransaction.Type.DELIVERY_INBOUND, 0, 0));
        portfolio.addTransaction(new PortfolioTransaction(TUESDAY.atTime(12, 0), "EUR", 3_000, security,
                        Values.Share.factorize(.25), PortfolioTransaction.Type.DELIVERY_OUTBOUND, 0, 0));
        cashFlow(cash, SATURDAY, 500, AccountTransaction.Type.DEPOSIT);
        quote(security, FRIDAY, 120);
        quote(security, WEDNESDAY, 160);
        quote(benchmark, FRIDAY, 10);
        quote(benchmark, TUESDAY, 15);
        quote(benchmark, WEDNESDAY, 20);

        var scoped = DatabaseWorkspaceService.performanceClient(client, portfolio.getUUID());
        var pp = new PortfolioService(scoped).calculatePerformance(FRIDAY, WEDNESDAY, false);
        assertThat(pp.index().getTransferals()).containsExactly(0, 12_000, 0, 0, -3_000, 0);
        var result = compare(scoped, FRIDAY, WEDNESDAY);
        assertThat(result.actualEndValue()).isEqualTo(pp.performance().endValue());
        assertThat(result.virtualEndValue().amount()).isEqualByComparingTo("200");
        assertThat(compare(client, FRIDAY, WEDNESDAY).virtualEndValue().amount()).isEqualByComparingTo("1200");
    }

    @Test
    void usesPpExchangeRatesForBothFlowsAndBenchmarkValuation()
    {
        var foreignCash = new Account("USD cash");
        foreignCash.setCurrencyCode("USD");
        client.addAccount(foreignCash);
        benchmark.setCurrencyCode("USD");
        var fx = new Security("USD/EUR", "USD");
        fx.setTargetCurrencyCode("EUR");
        client.addSecurity(fx);
        quote(fx, FRIDAY, .5);
        quote(fx, MONDAY, .75);
        quote(benchmark, FRIDAY, 20);
        quote(benchmark, MONDAY, 20);
        cashFlow(cash, SATURDAY, 100, AccountTransaction.Type.DEPOSIT);
        cashFlow(foreignCash, SATURDAY, 100, AccountTransaction.Type.DEPOSIT);

        var result = compare(client, FRIDAY, MONDAY);
        assertThat(result.status()).isEqualTo(AVAILABLE);
        assertThat(result.virtualEndValue().amount()).isEqualByComparingTo("225");
        assertThat(result.actualEndValue().amount()).isEqualByComparingTo("175");
        assertThat(result.virtualEndValue().currency()).isEqualTo("EUR");
    }

    @Test
    void reportsMissingDataAndWithdrawalThatCannotBeFunded()
    {
        assertThat(compare(client, FRIDAY, MONDAY).status()).isEqualTo(NO_CASH_FLOWS);
        cashFlow(cash, SATURDAY, 100, AccountTransaction.Type.DEPOSIT);
        quote(benchmark, FRIDAY, 0);
        quote(benchmark, MONDAY, 5);
        var missing = compare(client, FRIDAY, TUESDAY);
        assertThat(missing.status()).isEqualTo(MISSING_QUOTES);
        assertThat(missing.issueDate()).isEqualTo(SATURDAY);
        assertThat(missing.series()).isEmpty();

        quote(benchmark, FRIDAY, 10);
        benchmark.setCurrencyCode("BTC");
        assertThat(compare(client, FRIDAY, MONDAY).status()).isEqualTo(MISSING_FX);
        benchmark.setCurrencyCode("EUR");
        cashFlow(cash, MONDAY, 60, AccountTransaction.Type.REMOVAL);
        var insufficient = compare(client, FRIDAY, MONDAY);
        assertThat(insufficient.status()).isEqualTo(INSUFFICIENT_VALUE);
        assertThat(insufficient.issueDate()).isEqualTo(MONDAY);
    }

    @Test
    void comparesAgainstZeroAfterTheActualPortfolioIsLiquidated()
    {
        cashFlow(cash, SATURDAY, 100, AccountTransaction.Type.DEPOSIT);
        cashFlow(cash, MONDAY, 100, AccountTransaction.Type.REMOVAL);
        quote(benchmark, FRIDAY, 10);
        quote(benchmark, MONDAY, 20);
        var result = compare(client, TUESDAY, WEDNESDAY);
        assertThat(result.status()).isEqualTo(AVAILABLE);
        assertThat(result.actualEndValue().amount()).isEqualByComparingTo("0");
        assertThat(result.virtualEndValue().amount()).isEqualByComparingTo("100");
        assertThat(result.lastQuoteDate()).isEqualTo(MONDAY);
    }

    @Test
    void startsWithPpOpeningValueAndAppliesLaterFlowsWithoutCountingTheStartDayTwice()
    {
        cashFlow(cash, FRIDAY, 100, AccountTransaction.Type.DEPOSIT);
        cashFlow(cash, MONDAY, 20, AccountTransaction.Type.DEPOSIT);
        cashFlow(cash, MONDAY, 30, AccountTransaction.Type.INTEREST);
        cashFlow(cash, TUESDAY, 20, AccountTransaction.Type.DEPOSIT);
        cashFlow(cash, WEDNESDAY, 15, AccountTransaction.Type.REMOVAL);
        quote(benchmark, MONDAY, 10);
        quote(benchmark, TUESDAY, 20);
        quote(benchmark, WEDNESDAY, 30);

        assertThat(compare(client, MONDAY, WEDNESDAY).issueDate()).isEqualTo(FRIDAY);
        var pp = new PortfolioService(client).getPerformance(MONDAY, WEDNESDAY);
        var result = compare(client, MONDAY, WEDNESDAY, PERIOD_START);
        assertThat(result.status()).isEqualTo(AVAILABLE);
        assertThat(result.series().getFirst().actualValue()).isEqualTo(pp.startValue());
        assertThat(result.series().getFirst().virtualValue()).isEqualTo(pp.startValue());
        assertThat(result.actualEndValue()).isEqualTo(pp.endValue());
        assertThat(result.virtualEndValue().amount()).isEqualByComparingTo("465");
        assertThat(result.difference().amount()).isEqualByComparingTo("310");
    }

    @Test
    void usesAPrecedingCloseForTheOpeningValueAndNeverLooksAhead()
    {
        cashFlow(cash, FRIDAY, 100, AccountTransaction.Type.DEPOSIT);
        quote(benchmark, MONDAY, 20);
        var missing = compare(client, SATURDAY, MONDAY, PERIOD_START);
        assertThat(missing.status()).isEqualTo(MISSING_QUOTES);
        assertThat(missing.issueDate()).isEqualTo(SATURDAY);

        quote(benchmark, FRIDAY, 10);
        var result = compare(client, SATURDAY, MONDAY, PERIOD_START);
        assertThat(result.series().getFirst().virtualValue().amount()).isEqualByComparingTo("100");
        assertThat(result.virtualEndValue().amount()).isEqualByComparingTo("200");
    }

    @Test
    void startsAtZeroBeforeTheFirstDepositAndRejectsANegativeOpeningValue()
    {
        cashFlow(cash, MONDAY, 100, AccountTransaction.Type.DEPOSIT);
        quote(benchmark, MONDAY, 10);
        var result = compare(client, FRIDAY, WEDNESDAY, PERIOD_START);
        assertThat(result.series().getFirst().virtualValue().amount()).isZero();
        assertThat(result.virtualEndValue().amount()).isEqualByComparingTo("100");
        cashFlow(cash, TUESDAY, 110, AccountTransaction.Type.REMOVAL);
        var negative = compare(client, TUESDAY, WEDNESDAY, PERIOD_START);
        assertThat(negative.status()).isEqualTo(NEGATIVE_START_VALUE);
        assertThat(negative.issueDate()).isEqualTo(TUESDAY);
    }

    private VirtualBenchmarkPortfolio.Result compare(Client scoped, LocalDate from, LocalDate to)
    {
        return compare(scoped, from, to, SINCE_INCEPTION);
    }

    private VirtualBenchmarkPortfolio.Result compare(Client scoped, LocalDate from, LocalDate to,
                    VirtualBenchmarkPortfolio.Basis basis)
    {
        var pp = new PortfolioService(scoped).calculatePerformance(from, to, false);
        return PerformanceAnalysis.enrich(scoped, pp.performance(), benchmark, pp.index(), basis).benchmark()
                        .virtualPortfolio();
    }

    private static void quote(Security security, LocalDate date, double value)
    {
        security.addPrice(new SecurityPrice(date, Values.Quote.factorize(value)));
    }

    private static void cashFlow(Account account, LocalDate date, long amount, AccountTransaction.Type type)
    {
        account.addTransaction(new AccountTransaction(date.atTime(12, 0), account.getCurrencyCode(),
                        Values.Amount.factorize(amount), null, type));
    }
}
