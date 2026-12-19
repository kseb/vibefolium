package name.abuchen.portfolio.headless;

import static name.abuchen.portfolio.headless.ReconciliationModel.*;
import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockMultipartFile;

import name.abuchen.portfolio.model.Account;
import name.abuchen.portfolio.model.AccountTransaction;
import name.abuchen.portfolio.model.Client;
import name.abuchen.portfolio.model.ClientFactory;
import name.abuchen.portfolio.model.Portfolio;
import name.abuchen.portfolio.model.PortfolioTransaction;
import name.abuchen.portfolio.model.Security;
import name.abuchen.portfolio.model.Transaction;
import name.abuchen.portfolio.money.Money;
import name.abuchen.portfolio.money.Values;

class ReconciliationEvidenceTest
{
    private static final String BANK_ID = "b9999999-3333-4444-5555-000000000001";
    private static final LocalDateTime DATE = LocalDate.of(2025, 9, 10).atStartOfDay();

    @Test
    void provesAnExistingDividendDuplicateAndKeepsTheTaxDebit() throws Exception
    {
        var original = new Client();
        var account = new Account("Broker");
        original.addAccount(account);
        var net = cash(account, AccountTransaction.Type.DIVIDENDS, 2158);
        var tax = cash(account, AccountTransaction.Type.TAXES, 374);
        var duplicate = cash(account, AccountTransaction.Type.DIVIDENDS, 2532);
        var working = ClientFactory.duplicate(original);
        var incoming = new AccountTransaction();
        incoming.setType(AccountTransaction.Type.DIVIDENDS);
        incoming.setDateTime(DATE);
        incoming.setMonetaryAmount(Money.of("EUR", 2158));
        incoming.addUnit(new Transaction.Unit(Transaction.Unit.Type.TAX, Money.of("EUR", 374)));
        var document = csv("2025-09-10;21.58;" + BANK_ID);
        var source = new Source(document.id(), 2);

        var actions = ReconciliationEvidence.localCorrections(original, working,
                        List.of(new ReconciliationImports.Income(account.getUUID(), incoming, source)),
                        Map.of(document.id(), document));
        assertThat(actions).containsExactly(new Action(ActionType.DELETE, source, duplicate.getUUID(), null, null, null, null));
        assertThat(actions).noneMatch(action -> action.transactionId().equals(net.getUUID())
                        || action.transactionId().equals(tax.getUUID()));
    }

    @Test
    void doesNotAddNetInterestIfGrossAndSeparateTaxAreAlreadyStored() throws Exception
    {
        var original = new Client();
        var account = new Account("Savings");
        original.addAccount(account);
        cash(account, AccountTransaction.Type.INTEREST, 1005);
        cash(account, AccountTransaction.Type.TAXES, 264);
        var working = ClientFactory.duplicate(original);
        var incoming = cash(working.getAccounts().getFirst(), AccountTransaction.Type.INTEREST, 741);
        var document = csv("2025-09-10;7.41;" + BANK_ID);
        var source = new Source(document.id(), 2);

        assertThat(ReconciliationEvidence.localCorrections(original, working,
                        List.of(new ReconciliationImports.Income(account.getUUID(), incoming, source)),
                        Map.of(document.id(), document)))
                        .containsExactly(new Action(ActionType.DELETE, source, incoming.getUUID(), null, null, null, null));
    }

    @Test
    @SuppressWarnings("nls")
    void coversOnlyUniqueZeroCashMovementsWhoseFullPositionAndCostAreProvenByCore()
                    throws Exception
    {
        var client = new Client();
        client.setBaseCurrency("EUR");
        var account = new Account("Settlement");
        account.setCurrencyCode("EUR");
        client.addAccount(account);
        var depot = new Portfolio("Target depot");
        depot.setReferenceAccount(account);
        client.addPortfolio(depot);
        var security = new Security("Fund in target depot", "LU1829220133", null, null);
        security.setWkn("A1JX52");
        security.setCurrencyCode("EUR");
        client.addSecurity(security);
        var duplicate = new Security("Same WKN outside the depot", "US0378331005", null, null);
        duplicate.setWkn("A1JX52");
        duplicate.setCurrencyCode("USD");
        client.addSecurity(duplicate);
        var position = new PortfolioTransaction(PortfolioTransaction.Type.DELIVERY_INBOUND);
        position.setSecurity(security);
        position.setDateTime(DATE.minusYears(2));
        position.setShares(Values.Share.factorize(5));
        position.setMonetaryAmount(Money.of("EUR", 12000));
        depot.addTransaction(position);

        String header = "Price;WKN;Amount;Shares;Currency;Booking date\n";
        String outbound = "0;A1JX52;0;-5;EUR;2025-09-10\n";
        String inbound = "24,00;A1JX52;0;5;EUR;2025-09-10\n";
        var statement = movementDocument(header + outbound + inbound);
        assertThat(ReconciliationNeutralMovements.covered(client, statement, depot.getUUID()))
                        .singleElement().satisfies(row -> assertThat(row.sources()).containsExactly(
                                        new Source(statement.id(), 2), new Source(statement.id(), 3)));
        assertThat(ReconciliationNeutralMovements.covered(client, movementDocument(header + outbound), depot.getUUID())).isEmpty();
        assertThat(ReconciliationNeutralMovements.covered(client,
                        movementDocument(header + outbound + inbound.replace("24,00", "25,00")), depot.getUUID())).isEmpty();
        assertThat(ReconciliationNeutralMovements.covered(client,
                        movementDocument(header + outbound + inbound + inbound), depot.getUUID())).isEmpty();
        assertThat(depot.getTransactions()).containsExactly(position);
        assertThat(StatementSecurityResolver.resolve(client, null, "A1JX52", null, depot.getUUID(), DATE.toLocalDate()))
                        .isSameAs(security);
        assertThat(StatementSecurityResolver.resolve(client, "US0378331005", "A1JX52", null,
                        depot.getUUID(), DATE.toLocalDate())).isSameAs(duplicate);
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> StatementSecurityResolver.resolve(client, null, "A1JX52", null,
                        depot.getUUID(), DATE.minusYears(3).toLocalDate())).hasMessageContaining("ambiguous");
    }

    private static ReconciliationDocument movementDocument(String csv) throws Exception
    {
        return new ReconciliationDocument(new MockMultipartFile("files", "other-name.csv", "text/csv",
                        csv.getBytes(java.nio.charset.StandardCharsets.UTF_8))); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
    }

    @Test
    void disclosesOnlyFinancialTokens() throws Exception
    {
        String payload = ReconciliationDocument.minimized(
                        "Ada Example | Main Street | DE00 0000 0000 0000 0000 01 | 2025-09-10 | 21,58 EUR | US0378331005");
        assertThat(payload).contains("2025-09-10", "21,58", "EUR", "US0378331005")
                        .doesNotContain("Ada", "Example", "Main", "Street", "3704", "0532");
        assertThat(ReconciliationDocument.dates("07.08.25")).containsExactly(LocalDate.of(2025, 8, 7));
        assertThat(ReconciliationDocument.dates("2026.11.01 - 21.11.2026"))
                        .containsExactly(LocalDate.of(2026, 11, 1), LocalDate.of(2026, 11, 21));
        assertThat(ReconciliationDocument.dates("DATUM 01 Sept. 2026 - 14 Nov. 2026"))
                        .containsExactly(LocalDate.of(2026, 9, 1), LocalDate.of(2026, 11, 14));
    }

    @Test
    void splitCorrectsOnlyTheChosenDepotAndPreservesAcquisitionCost()
    {
        var client = new Client();
        var account = new Account("Cash");
        client.addAccount(account);
        var first = new Portfolio("First");
        first.setReferenceAccount(account);
        client.addPortfolio(first);
        var second = new Portfolio("Second");
        second.setReferenceAccount(account);
        client.addPortfolio(second);
        var security = new Security("Security", "EUR");
        client.addSecurity(security);
        for (var depot : List.of(first, second))
        {
            var tx = new PortfolioTransaction();
            tx.setType(PortfolioTransaction.Type.DELIVERY_INBOUND);
            tx.setDateTime(DATE.minusDays(1));
            tx.setSecurity(security);
            tx.setShares(Values.Share.factor());
            tx.setMonetaryAmount(Money.of("EUR", 30000));
            depot.addTransaction(tx);
        }
        var action = new CorporateAction(first.getUUID(), security.getUUID(), null, null, null, DATE.toLocalDate(),
                        "4", "1", null, true);
        new ReconciliationChanges(null, null, null, null, null, null).apply(client,
                        new Action(ActionType.SPLIT, new Source("notice", 1), null, null, null, null, action),
                        new java.util.HashMap<>());
        assertThat(first.getTransactions().getFirst().getShares()).isEqualTo(4 * Values.Share.factor());
        assertThat(first.getTransactions().getFirst().getAmount()).isEqualTo(30000);
        assertThat(second.getTransactions().getFirst().getShares()).isEqualTo(Values.Share.factor());
    }

    @Test
    void matchesAReversedAndReissuedSpinOffToOneExistingAdjustment() throws Exception
    {
        var client = new Client();
        var depot = new Portfolio("Broker");
        client.addPortfolio(depot);
        var security = new Security("Spin-off", "EUR");
        security.setIsin("US69932A1135");
        client.addSecurity(security);
        var delivery = new PortfolioTransaction();
        delivery.setType(PortfolioTransaction.Type.DELIVERY_INBOUND);
        delivery.setDateTime(LocalDate.of(2026, 11, 15).atStartOfDay());
        delivery.setSecurity(security);
        delivery.setShares(Values.Share.factorize(6.1332));
        delivery.setMonetaryAmount(Money.of("EUR", 1234));
        delivery.setNote("Statement position adjustment (acquisition cost unknown)");
        depot.addTransaction(delivery);
        var report = """
                        date;account_type;category;type;symbol;shares;amount;fee;tax;transaction_id
                        2026-10-14;DEFAULT;CORPORATE_ACTION;SPIN_OFF;US69932A1135;6.1332;;;;b9999999-3333-4444-5555-000000000001
                        2026-10-14;DEFAULT;CORPORATE_ACTION;SPIN_OFF_CANCELLED;US69932A1135;-6.1332;;;;b9999999-3333-4444-5555-000000000002
                        2026-10-14;DEFAULT;CORPORATE_ACTION;SPIN_OFF;US69932A1135;6.1332;;;;b9999999-3333-4444-5555-000000000003
                        """;
        var statement = new ReconciliationDocument(new MockMultipartFile("files", "broker.csv", "text/csv",
                        report.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        var match = ReconciliationEvidence.coveredSpinOffs(client, statement, depot.getUUID());
        assertThat(match.covered()).containsExactlyInAnyOrder(2, 3, 4);
        assertThat(match.corrections()).singleElement().satisfies(action -> {
            assertThat(action.transactionId()).isEqualTo(delivery.getUUID());
            assertThat(action.source().line()).isEqualTo(4);
            assertThat(action.draft().dateTime()).isEqualTo(LocalDate.of(2026, 10, 14).atStartOfDay());
            assertThat(action.draft().amount()).isEqualTo("12.34");
        });
        delivery.setShares(Values.Share.factorize(7));
        assertThat(ReconciliationEvidence.coveredSpinOffs(client, statement, depot.getUUID()).covered()).isEmpty();
    }

    private static ReconciliationDocument csv(String row) throws Exception
    {
        return new ReconciliationDocument(new MockMultipartFile("files", "cash.csv", "text/csv",
                        ("date;amount;transaction_id\n" + row).getBytes(java.nio.charset.StandardCharsets.UTF_8)));
    }

    private static AccountTransaction cash(Account account, AccountTransaction.Type type, long amount)
    {
        var tx = new AccountTransaction();
        tx.setType(type);
        tx.setDateTime(DATE);
        tx.setMonetaryAmount(Money.of("EUR", amount));
        tx.setNote(BANK_ID);
        account.addTransaction(tx);
        return tx;
    }
}
