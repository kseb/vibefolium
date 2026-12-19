package name.abuchen.portfolio.headless;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.LocalDate;
import java.time.LocalDateTime;

import org.junit.jupiter.api.Test;

import name.abuchen.portfolio.headless.ApiDtos.TransactionType;
import name.abuchen.portfolio.model.Account;
import name.abuchen.portfolio.model.AccountTransaction;
import name.abuchen.portfolio.model.AccountTransferEntry;
import name.abuchen.portfolio.model.BuySellEntry;
import name.abuchen.portfolio.model.Client;
import name.abuchen.portfolio.model.Portfolio;
import name.abuchen.portfolio.model.PortfolioTransaction;
import name.abuchen.portfolio.model.PortfolioTransferEntry;
import name.abuchen.portfolio.model.Security;
import name.abuchen.portfolio.model.Transaction;
import name.abuchen.portfolio.money.Money;
import name.abuchen.portfolio.money.Values;

class PortfolioTransactionsTest
{
    private static final LocalDateTime START = LocalDateTime.of(2024, 1, 1, 12, 0);

    @Test
    void mapsBuyAndSellCrossEntriesOnlyOnceWithPersistentIdsAndMonetaryDetails()
    {
        var fixture = new Fixture();
        BuySellEntry buy = fixture.buySell(PortfolioTransaction.Type.BUY, START, 2, 23);
        buy.getPortfolioTransaction().addUnit(unit(Transaction.Unit.Type.FEE, 1));
        buy.getPortfolioTransaction().addUnit(unit(Transaction.Unit.Type.TAX, 2));
        BuySellEntry sell = fixture.buySell(PortfolioTransaction.Type.SELL, START.plusDays(1), 1, 15);

        var result = fixture.service.getTransactions(null, null, null, null, null, null, 0, 50);

        assertThat(result.totalElements()).isEqualTo(2);
        assertThat(result.totals().amounts()).singleElement().satisfies(total -> {
            assertThat(total.currency()).isEqualTo("EUR");
            assertThat(total.amount()).isEqualByComparingTo("38.00");
        });
        assertThat(result.totals().fees()).singleElement().extracting(ApiDtos.MoneyValue::amount)
                        .isEqualTo(new java.math.BigDecimal("1.00"));
        assertThat(result.totals().shares()).isNull();
        assertThat(result.transactions()).extracting(ApiDtos.TransactionEvent::type)
                        .containsExactly(TransactionType.SELL, TransactionType.BUY);
        assertThat(result.transactions()).filteredOn(t -> t.type() == TransactionType.BUY).singleElement()
                        .satisfies(transaction -> {
                            assertThat(transaction.id()).isEqualTo(buy.getPortfolioTransaction().getUUID());
                            assertThat(transaction.id()).isNotEqualTo(buy.getAccountTransaction().getUUID());
                            assertThat(transaction.securityName()).isEqualTo("Example ETF");
                            assertThat(transaction.accountName()).isEqualTo("Cash");
                            assertThat(transaction.portfolioName()).isEqualTo("Brokerage");
                            assertThat(transaction.amount().amount()).isEqualByComparingTo("23.00");
                            assertThat(transaction.grossAmount().amount()).isEqualByComparingTo("20.00");
                            assertThat(transaction.fees().amount()).isEqualByComparingTo("1.00");
                            assertThat(transaction.taxes().amount()).isEqualByComparingTo("2.00");
                            assertThat(transaction.shares()).isEqualByComparingTo("2.00000000");
                            assertThat(transaction.price().amount()).isEqualByComparingTo("10.00000000");
                        });
        assertThat(result.transactions()).extracting(ApiDtos.TransactionEvent::id)
                        .contains(sell.getPortfolioTransaction().getUUID());
    }

    @Test
    void mapsCashTransactionsAndLeavesInapplicableFieldsNull()
    {
        var fixture = new Fixture();
        fixture.accountTransaction(AccountTransaction.Type.DIVIDENDS, START, 8, fixture.security)
                        .addUnit(unit(Transaction.Unit.Type.TAX, 2));
        fixture.accountTransaction(AccountTransaction.Type.DEPOSIT, START.plusDays(1), 100, null);
        fixture.accountTransaction(AccountTransaction.Type.REMOVAL, START.plusDays(2), 25, null);
        fixture.accountTransaction(AccountTransaction.Type.INTEREST, START.plusDays(3), 3, null);
        fixture.accountTransaction(AccountTransaction.Type.INTEREST_CHARGE, START.plusDays(4), 1, null);
        fixture.accountTransaction(AccountTransaction.Type.FEES, START.plusDays(5), 2, null);
        fixture.accountTransaction(AccountTransaction.Type.FEES_REFUND, START.plusDays(6), 1, null);
        fixture.accountTransaction(AccountTransaction.Type.TAXES, START.plusDays(7), 4, null);
        fixture.accountTransaction(AccountTransaction.Type.TAX_REFUND, START.plusDays(8), 2, null);

        var result = fixture.service.getTransactions(null, null, null, null, null, null, 0, 50);

        assertThat(result.transactions()).extracting(ApiDtos.TransactionEvent::type).containsExactly(
                        TransactionType.TAX_REFUND, TransactionType.TAXES, TransactionType.FEES_REFUND,
                        TransactionType.FEES, TransactionType.INTEREST_CHARGE, TransactionType.INTEREST,
                        TransactionType.WITHDRAWAL, TransactionType.DEPOSIT, TransactionType.DIVIDEND);
        assertThat(result.transactions()).filteredOn(t -> t.type() == TransactionType.DIVIDEND).singleElement()
                        .satisfies(transaction -> {
                            assertThat(transaction.amount().amount()).isEqualByComparingTo("8.00");
                            assertThat(transaction.grossAmount().amount()).isEqualByComparingTo("10.00");
                            assertThat(transaction.taxes().amount()).isEqualByComparingTo("2.00");
                            assertThat(transaction.shares()).isNull();
                            assertThat(transaction.price()).isNull();
                            assertThat(transaction.portfolioId()).isNull();
                        });
        assertThat(result.transactions()).filteredOn(t -> t.type() == TransactionType.DEPOSIT).singleElement()
                        .satisfies(transaction -> {
                            assertThat(transaction.grossAmount()).isNull();
                            assertThat(transaction.fees()).isNull();
                            assertThat(transaction.taxes()).isNull();
                        });
    }

    @Test
    void mapsAccountAndPortfolioTransfersOnceWithSourceAndDestination()
    {
        var fixture = new Fixture();
        var accountTransfer = new AccountTransferEntry(fixture.account, fixture.otherAccount);
        accountTransfer.setDate(START);
        accountTransfer.setCurrencyCode("EUR");
        accountTransfer.setAmount(Values.Amount.factorize(42));
        accountTransfer.insert();

        var portfolioTransfer = new PortfolioTransferEntry(fixture.portfolio, fixture.otherPortfolio);
        portfolioTransfer.setDate(START.plusDays(1));
        portfolioTransfer.setCurrencyCode("EUR");
        portfolioTransfer.setSecurity(fixture.security);
        portfolioTransfer.setShares(Values.Share.factorize(3));
        portfolioTransfer.setAmount(Values.Amount.factorize(30));
        portfolioTransfer.insert();

        var result = fixture.service.getTransactions(null, null, "TRANSFER", null, null, null, 0, 50);

        assertThat(result.transactions()).hasSize(2);
        assertThat(result.transactions()).filteredOn(t -> t.sourceAccount() != null).singleElement()
                        .satisfies(transaction -> {
                            assertThat(transaction.id()).isEqualTo(accountTransfer.getSourceTransaction().getUUID());
                            assertThat(transaction.sourceAccount().name()).isEqualTo("Cash");
                            assertThat(transaction.destinationAccount().name()).isEqualTo("Savings");
                            assertThat(transaction.sourceAmount().amount()).isEqualByComparingTo("42.00");
                            assertThat(transaction.destinationAmount().amount()).isEqualByComparingTo("42.00");
                        });
        assertThat(result.transactions()).filteredOn(t -> t.sourcePortfolio() != null).singleElement()
                        .satisfies(transaction -> {
                            assertThat(transaction.id()).isEqualTo(portfolioTransfer.getSourceTransaction().getUUID());
                            assertThat(transaction.sourcePortfolio().name()).isEqualTo("Brokerage");
                            assertThat(transaction.destinationPortfolio().name()).isEqualTo("Retirement");
                            assertThat(transaction.shares()).isEqualByComparingTo("3.00000000");
                        });
    }

    @Test
    void mapsDeliveriesAndAppliesDatesTypesOwnersAndPagination()
    {
        var fixture = new Fixture();
        fixture.portfolioTransaction(PortfolioTransaction.Type.DELIVERY_INBOUND, START, 2, 20);
        fixture.portfolioTransaction(PortfolioTransaction.Type.DELIVERY_OUTBOUND, START.plusDays(1), 1, 12);
        fixture.buySell(PortfolioTransaction.Type.BUY, START.plusDays(2), 1, 10);

        var filtered = fixture.service.getTransactions(LocalDate.parse("2024-01-02"),
                        LocalDate.parse("2024-01-03"), null, fixture.security.getUUID(), null,
                        fixture.portfolio.getUUID(), 0, 1);

        assertThat(filtered.totalElements()).isEqualTo(2);
        assertThat(filtered.totalPages()).isEqualTo(2);
        assertThat(filtered.totals().amounts()).singleElement().extracting(ApiDtos.MoneyValue::amount)
                        .isEqualTo(new java.math.BigDecimal("22.00"));
        assertThat(filtered.totals().shares()).isEqualByComparingTo("2.00000000");
        assertThat(filtered.transactions()).singleElement().extracting(ApiDtos.TransactionEvent::type)
                        .isEqualTo(TransactionType.BUY);
        var secondPage = fixture.service.getTransactions(LocalDate.parse("2024-01-02"),
                        LocalDate.parse("2024-01-03"), null, fixture.security.getUUID(), null,
                        fixture.portfolio.getUUID(), 1, 1);
        assertThat(secondPage.transactions()).singleElement().extracting(ApiDtos.TransactionEvent::type)
                        .isEqualTo(TransactionType.DELIVERY_OUTBOUND);
        assertThat(fixture.service.getTransactions(null, null, "DELIVERY_INBOUND", null, null, null, 0, 50)
                        .transactions()).singleElement();
    }

    @Test
    void filtersByEitherSideOfTransfersAndRejectsInvalidFilters()
    {
        var fixture = new Fixture();
        var accountTransfer = new AccountTransferEntry(fixture.account, fixture.otherAccount);
        accountTransfer.setDate(START);
        accountTransfer.setCurrencyCode("EUR");
        accountTransfer.setAmount(Values.Amount.factorize(42));
        accountTransfer.insert();

        assertThat(fixture.service.getTransactions(null, null, null, null, fixture.otherAccount.getUUID(), null, 0,
                        50).transactions()).singleElement();
        assertThatThrownBy(() -> fixture.service.getTransactions(LocalDate.parse("2024-02-01"),
                        LocalDate.parse("2024-01-01"), null, null, null, null, 0, 50))
                        .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> fixture.service.getTransactions(null, null, "UNKNOWN", null, null, null, 0, 50))
                        .isInstanceOf(IllegalArgumentException.class).hasMessage("Unknown transaction type: UNKNOWN");
        assertThatThrownBy(() -> fixture.service.getTransactions(null, null, null, "missing", null, null, 0, 50))
                        .isInstanceOf(ResourceNotFoundException.class).hasMessage("Security not found: missing");
        assertThatThrownBy(() -> fixture.service.getTransactions(null, null, null, null, "missing", null, 0, 50))
                        .isInstanceOf(ResourceNotFoundException.class).hasMessage("Account not found: missing");
        assertThatThrownBy(() -> fixture.service.getTransactions(null, null, null, null, null, "missing", 0, 50))
                        .isInstanceOf(ResourceNotFoundException.class).hasMessage("Portfolio not found: missing");
    }

    private static Transaction.Unit unit(Transaction.Unit.Type type, double amount)
    {
        return new Transaction.Unit(type, Money.of("EUR", Values.Amount.factorize(amount)));
    }

    private static final class Fixture
    {
        private final Client client = new Client();
        private final Account account = new Account("Cash");
        private final Account otherAccount = new Account("Savings");
        private final Portfolio portfolio = new Portfolio("Brokerage");
        private final Portfolio otherPortfolio = new Portfolio("Retirement");
        private final Security security = new Security("Example ETF", "DE0000000001", "EXM.DE", "YAHOO");
        private final PortfolioService service;

        private Fixture()
        {
            account.setCurrencyCode("EUR");
            otherAccount.setCurrencyCode("EUR");
            client.addAccount(account);
            client.addAccount(otherAccount);
            portfolio.setReferenceAccount(account);
            otherPortfolio.setReferenceAccount(otherAccount);
            client.addPortfolio(portfolio);
            client.addPortfolio(otherPortfolio);
            security.setCurrencyCode("EUR");
            client.addSecurity(security);
            service = new PortfolioService(client);
        }

        private BuySellEntry buySell(PortfolioTransaction.Type type, LocalDateTime date, double shares, double amount)
        {
            var entry = new BuySellEntry(portfolio, account);
            entry.setType(type);
            entry.setDate(date);
            entry.setSecurity(security);
            entry.setShares(Values.Share.factorize(shares));
            entry.setMonetaryAmount(Money.of("EUR", Values.Amount.factorize(amount)));
            entry.insert();
            return entry;
        }

        private AccountTransaction accountTransaction(AccountTransaction.Type type, LocalDateTime date, double amount,
                        Security transactionSecurity)
        {
            var transaction = new AccountTransaction(date, "EUR", Values.Amount.factorize(amount),
                            transactionSecurity, type);
            account.addTransaction(transaction);
            return transaction;
        }

        private void portfolioTransaction(PortfolioTransaction.Type type, LocalDateTime date, double shares,
                        double amount)
        {
            portfolio.addTransaction(new PortfolioTransaction(date, "EUR", Values.Amount.factorize(amount), security,
                            Values.Share.factorize(shares), type, 0, 0));
        }
    }
}
