package name.abuchen.portfolio.headless;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.LocalDate;
import java.time.LocalDateTime;

import org.junit.jupiter.api.Test;

import name.abuchen.portfolio.model.Account;
import name.abuchen.portfolio.model.AccountTransaction;
import name.abuchen.portfolio.model.BuySellEntry;
import name.abuchen.portfolio.model.Client;
import name.abuchen.portfolio.model.Portfolio;
import name.abuchen.portfolio.model.PortfolioTransaction;
import name.abuchen.portfolio.model.Security;
import name.abuchen.portfolio.model.SecurityPrice;
import name.abuchen.portfolio.model.Transaction;
import name.abuchen.portfolio.money.Money;
import name.abuchen.portfolio.money.Values;

class PortfolioSecurityTest
{
    private static final LocalDateTime FIRST_DATE = LocalDateTime.of(2024, 1, 10, 12, 0);

    @Test
    void findsSecurityAndUsesSnapshotsForHoldingsInMultiplePortfolios()
    {
        var fixture = new Fixture();
        addPortfolioTransaction(fixture.firstPortfolio, fixture.security, PortfolioTransaction.Type.BUY, 2,
                        FIRST_DATE);
        addPortfolioTransaction(fixture.secondPortfolio, fixture.security, PortfolioTransaction.Type.BUY, 3,
                        FIRST_DATE.plusDays(1));

        var detail = fixture.service.getSecurity(fixture.security.getUUID());

        assertThat(detail.id()).isEqualTo(fixture.security.getUUID());
        assertThat(detail.note()).isEqualTo("A useful note");
        assertThat(detail.latestPrice().amount()).isEqualByComparingTo("10.00000000");
        assertThat(detail.totalShares()).isEqualByComparingTo("5.00000000");
        assertThat(detail.currentMarketValue().amount()).isEqualByComparingTo("50.00");
        assertThat(detail.valueInBaseCurrency().amount()).isEqualByComparingTo("50.00");
        assertThat(detail.holdings()).hasSize(2);
        assertThat(detail.holdings()).extracting(ApiDtos.SecurityHolding::portfolioName)
                        .containsExactlyInAnyOrder("First", "Second");
        assertThat(detail.performance()).isNotNull();
        assertThat(detail.performance().costMethod()).isEqualTo("FIFO");
    }

    @Test
    void mapsLinkedBuysAndSellsOnceWithFeesTaxesAndOwners()
    {
        var fixture = new Fixture();
        var buy = addBuySell(fixture, PortfolioTransaction.Type.BUY, FIRST_DATE, 2, 20);
        buy.getPortfolioTransaction().addUnit(
                        new Transaction.Unit(Transaction.Unit.Type.FEE, Money.of("EUR", Values.Amount.factorize(1))));
        buy.getPortfolioTransaction().addUnit(
                        new Transaction.Unit(Transaction.Unit.Type.TAX, Money.of("EUR", Values.Amount.factorize(2))));
        addBuySell(fixture, PortfolioTransaction.Type.SELL, FIRST_DATE.plusDays(5), 1, 12);

        var dividend = new AccountTransaction(FIRST_DATE.plusDays(3), "EUR", Values.Amount.factorize(4),
                        fixture.security, AccountTransaction.Type.DIVIDENDS);
        dividend.addUnit(
                        new Transaction.Unit(Transaction.Unit.Type.TAX, Money.of("EUR", Values.Amount.factorize(1))));
        fixture.account.addTransaction(dividend);

        var transactions = fixture.service.getSecurityTransactions(fixture.security.getUUID(), null, null);

        assertThat(transactions).extracting(ApiDtos.SecurityTransaction::type)
                        .containsExactly("BUY", "DIVIDEND", "SELL");
        assertThat(transactions).filteredOn(transaction -> transaction.type().equals("BUY")).singleElement()
                        .satisfies(transaction -> {
                            assertThat(transaction.id()).isEqualTo(buy.getPortfolioTransaction().getUUID());
                            assertThat(transaction.portfolioName()).isEqualTo("First");
                            assertThat(transaction.accountName()).isEqualTo("Cash");
                            assertThat(transaction.shares()).isEqualByComparingTo("2.00000000");
                            assertThat(transaction.price().amount()).isEqualByComparingTo("8.50000000");
                            assertThat(transaction.amount().amount()).isEqualByComparingTo("20.00");
                            assertThat(transaction.grossAmount().amount()).isEqualByComparingTo("17.00");
                            assertThat(transaction.fees().amount()).isEqualByComparingTo("1.00");
                            assertThat(transaction.taxes().amount()).isEqualByComparingTo("2.00");
                        });
        assertThat(transactions).filteredOn(transaction -> transaction.type().equals("DIVIDEND")).singleElement()
                        .satisfies(transaction -> {
                            assertThat(transaction.portfolioId()).isNull();
                            assertThat(transaction.accountName()).isEqualTo("Cash");
                            assertThat(transaction.shares()).isNull();
                            assertThat(transaction.price()).isNull();
                            assertThat(transaction.amount().amount()).isEqualByComparingTo("4.00");
                            assertThat(transaction.grossAmount().amount()).isEqualByComparingTo("5.00");
                            assertThat(transaction.fees()).isNull();
                            assertThat(transaction.taxes().amount()).isEqualByComparingTo("1.00");
                        });
    }

    @Test
    void retainsClosedSecurityAndFiltersTransactionsInclusively()
    {
        var fixture = new Fixture();
        addBuySell(fixture, PortfolioTransaction.Type.BUY, FIRST_DATE, 2, 20);
        addBuySell(fixture, PortfolioTransaction.Type.SELL, FIRST_DATE.plusDays(5), 2, 24);

        var detail = fixture.service.getSecurity(fixture.security.getUUID());
        assertThat(detail.totalShares()).isEqualByComparingTo("0E-8");
        assertThat(detail.currentMarketValue().amount()).isEqualByComparingTo("0.00");
        assertThat(detail.holdings()).isEmpty();

        var transactions = fixture.service.getSecurityTransactions(fixture.security.getUUID(),
                        FIRST_DATE.plusDays(5).toLocalDate(), FIRST_DATE.plusDays(5).toLocalDate());
        assertThat(transactions).singleElement().extracting(ApiDtos.SecurityTransaction::type).isEqualTo("SELL");
    }

    @Test
    void rejectsUnknownSecurityAndReversedTransactionPeriod()
    {
        var fixture = new Fixture();

        assertThatThrownBy(() -> fixture.service.getSecurity("missing"))
                        .isInstanceOf(ResourceNotFoundException.class).hasMessage("Security not found: missing");
        assertThatThrownBy(() -> fixture.service.getSecurityTransactions(fixture.security.getUUID(),
                        LocalDate.parse("2024-02-01"), LocalDate.parse("2024-01-01")))
                        .isInstanceOf(IllegalArgumentException.class)
                        .hasMessage("Query parameter 'from' must not be after 'to'");
    }

    private static BuySellEntry addBuySell(Fixture fixture, PortfolioTransaction.Type type, LocalDateTime date,
                    double shares, double amount)
    {
        var entry = new BuySellEntry(fixture.firstPortfolio, fixture.account);
        entry.setType(type);
        entry.setDate(date);
        entry.setSecurity(fixture.security);
        entry.setShares(Values.Share.factorize(shares));
        entry.setMonetaryAmount(Money.of("EUR", Values.Amount.factorize(amount)));
        entry.insert();
        return entry;
    }

    private static void addPortfolioTransaction(Portfolio portfolio, Security security,
                    PortfolioTransaction.Type type, double shares, LocalDateTime date)
    {
        portfolio.addTransaction(new PortfolioTransaction(date, "EUR", Values.Amount.factorize(1), security,
                        Values.Share.factorize(shares), type, 0, 0));
    }

    private static final class Fixture
    {
        private final Client client = new Client();
        private final Account account = new Account("Cash");
        private final Portfolio firstPortfolio = new Portfolio("First");
        private final Portfolio secondPortfolio = new Portfolio("Second");
        private final Security security = new Security("Example ETF", "DE0000000001", "EXM.DE", "YAHOO");
        private final PortfolioService service;

        private Fixture()
        {
            account.setCurrencyCode("EUR");
            client.addAccount(account);
            firstPortfolio.setReferenceAccount(account);
            secondPortfolio.setReferenceAccount(account);
            client.addPortfolio(firstPortfolio);
            client.addPortfolio(secondPortfolio);

            security.setCurrencyCode("EUR");
            security.setWkn("ABC123");
            security.setNote("A useful note");
            security.addPrice(new SecurityPrice(LocalDate.now().minusDays(1), Values.Quote.factorize(10)));
            client.addSecurity(security);
            service = new PortfolioService(client);
        }
    }
}
