package name.abuchen.portfolio.headless;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDateTime;
import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import name.abuchen.portfolio.model.Account;
import name.abuchen.portfolio.model.AccountTransaction;
import name.abuchen.portfolio.model.AccountTransferEntry;
import name.abuchen.portfolio.model.Client;

class CsvTransferMatcherTest
{
    private Client client;
    private Account source;
    private Account target;

    @BeforeEach
    void setUp()
    {
        client = new Client();
        client.setBaseCurrency("EUR"); //$NON-NLS-1$
        source = account("Source"); //$NON-NLS-1$
        target = account("Target"); //$NON-NLS-1$
    }

    @Test
    void matchesNewIncomingAgainstEarlierOutgoing()
    {
        source.addTransaction(transaction(AccountTransaction.Type.REMOVAL, "2026-08-03T10:00", 100_000)); //$NON-NLS-1$

        var matches = CsvTransferMatcher.match(List.of(entry(target, AccountTransaction.Type.DEPOSIT,
                        "2026-08-03T12:00", 100_000)), client, 3); //$NON-NLS-1$

        assertThat(matches).singleElement().satisfies(match -> {
            assertThat(match.historical()).isTrue();
            assertThat(match.withdrawal().persisted()).isTrue();
            assertThat(match.confidenceLevel()).isEqualTo("HIGH"); //$NON-NLS-1$
        });
    }

    @Test
    void matchesNewOutgoingAgainstEarlierIncoming()
    {
        target.addTransaction(transaction(AccountTransaction.Type.DEPOSIT, "2026-08-03T10:00", 100_000)); //$NON-NLS-1$

        assertThat(CsvTransferMatcher.match(List.of(entry(source, AccountTransaction.Type.REMOVAL,
                        "2026-08-04T10:00", 100_000)), client, 3)).singleElement() //$NON-NLS-1$
                        .satisfies(match -> assertThat(match.deposit().persisted()).isTrue());
    }

    @Test
    void rejectsOutsideToleranceCurrencyAndSameAccount()
    {
        source.addTransaction(transaction(AccountTransaction.Type.REMOVAL, "2026-08-01T10:00", 100_000)); //$NON-NLS-1$
        assertThat(CsvTransferMatcher.match(List.of(entry(target, AccountTransaction.Type.DEPOSIT,
                        "2026-08-05T10:00", 100_000)), client, 3)).isEmpty(); //$NON-NLS-1$

        AccountTransaction usd = transaction(AccountTransaction.Type.DEPOSIT, "2026-08-01T10:00", 100_000); //$NON-NLS-1$
        usd.setCurrencyCode("USD"); //$NON-NLS-1$
        assertThat(CsvTransferMatcher.match(List.of(entry(target, usd)), client, 3)).isEmpty();
        assertThat(CsvTransferMatcher.match(List.of(entry(source, AccountTransaction.Type.DEPOSIT,
                        "2026-08-01T10:00", 100_000)), client, 3)).isEmpty(); //$NON-NLS-1$
    }

    @Test
    void excludesSameAccountInIndependentClientSnapshots() throws java.io.IOException
    {
        source.addTransaction(transaction(AccountTransaction.Type.REMOVAL, "2026-08-03T10:00", 100_000)); //$NON-NLS-1$
        var copy = name.abuchen.portfolio.model.ClientFactory.duplicate(client).getAccounts().getFirst();

        assertThat(copy).isNotSameAs(source);
        assertThat(CsvTransferMatcher.match(List.of(entry(copy, AccountTransaction.Type.DEPOSIT,
                        "2026-08-03T12:00", 100_000)), client, 3)).isEmpty(); //$NON-NLS-1$
    }

    @Test
    void excludesAlreadyLinkedTransferLegs()
    {
        var transfer = new AccountTransferEntry(source, target);
        transfer.setDate(LocalDateTime.parse("2026-08-03T10:00")); //$NON-NLS-1$
        transfer.setCurrencyCode("EUR"); //$NON-NLS-1$
        transfer.setAmount(100_000);
        transfer.insert();

        assertThat(CsvTransferMatcher.match(List.of(entry(target, AccountTransaction.Type.DEPOSIT,
                        "2026-08-03T10:00", 100_000)), client, 3)).isEmpty(); //$NON-NLS-1$
    }

    @Test
    void exposesEqualPersistedCandidatesAsAmbiguousAndOrdersDeterministically()
    {
        source.addTransaction(transaction(AccountTransaction.Type.REMOVAL, "2026-08-03T09:00", 100_000)); //$NON-NLS-1$
        Account other = account("Other"); //$NON-NLS-1$
        other.addTransaction(transaction(AccountTransaction.Type.REMOVAL, "2026-08-03T11:00", 100_000)); //$NON-NLS-1$

        var incoming = entry(target, AccountTransaction.Type.DEPOSIT, "2026-08-03T10:00", 100_000); //$NON-NLS-1$
        var first = CsvTransferMatcher.match(List.of(incoming), client, 3);
        var second = CsvTransferMatcher.match(List.of(incoming), client, 3);

        assertThat(first).hasSize(2).allSatisfy(match -> assertThat(match.ambiguous()).isTrue());
        assertThat(first).extracting(CsvTransferMatcher.Match::id)
                        .containsExactlyElementsOf(second.stream().map(CsvTransferMatcher.Match::id).toList());
    }

    private Account account(String name)
    {
        var account = new Account(name);
        account.setCurrencyCode("EUR"); //$NON-NLS-1$
        client.addAccount(account);
        return account;
    }

    private static CsvTransferMatcher.Entry entry(Account account, AccountTransaction.Type type, String date,
                    long amount)
    {
        return entry(account, transaction(type, date, amount));
    }

    private static CsvTransferMatcher.Entry entry(Account account, AccountTransaction transaction)
    {
        return new CsvTransferMatcher.Entry("new:" + transaction.getUUID(), "session", "new.csv", 2, account, //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                        transaction, transaction.getType() == AccountTransaction.Type.DEPOSIT
                                        ? CsvTransferMatcher.Direction.IN : CsvTransferMatcher.Direction.OUT,
                        false);
    }

    private static AccountTransaction transaction(AccountTransaction.Type type, String date, long amount)
    {
        var transaction = new AccountTransaction();
        transaction.setType(type);
        transaction.setDateTime(LocalDateTime.parse(date));
        transaction.setCurrencyCode("EUR"); //$NON-NLS-1$
        transaction.setAmount(amount);
        return transaction;
    }
}
