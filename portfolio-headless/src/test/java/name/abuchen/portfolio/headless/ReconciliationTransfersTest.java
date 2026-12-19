package name.abuchen.portfolio.headless;

import static name.abuchen.portfolio.headless.ReconciliationModel.*;
import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.Test;

import name.abuchen.portfolio.model.Account;
import name.abuchen.portfolio.model.AccountTransaction;
import name.abuchen.portfolio.model.AccountTransferEntry;
import name.abuchen.portfolio.model.Client;
import name.abuchen.portfolio.model.ClientFactory;
import name.abuchen.portfolio.money.Money;

@SuppressWarnings("nls")
class ReconciliationTransfersTest
{
    private static final LocalDateTime DATE = LocalDateTime.parse("2026-12-01T10:00");

    @Test
    void matchesBothTransfersAndLeavesTheSeparateGiroWithdrawalAlone()
    {
        var client = new Client();
        var giro = account(client, "Giro");
        var savings = account(client, "Savings");
        var otherBank = account(client, "Other bank");
        var other = account(client, "Other owned account");

        var sources = new LinkedHashMap<String, Source>();
        var holiday = cash(giro, AccountTransaction.Type.REMOVAL, 150_000,
                        "Buchungstext: Urlaub Ref. AB0123400000", DATE);
        var credit = cash(giro, AccountTransaction.Type.DEPOSIT, 150_000,
                        "Auftraggeber: Example User Buchungstext: Uebertrag auf Girokonto Ref. AB0123400001", DATE.plusHours(1));
        var debit = cash(savings, AccountTransaction.Type.REMOVAL, 150_000,
                        "Empfänger: Example User Buchungstext: Übertrag auf Girokonto Ref. AB0123400002", DATE);
        var rival = cash(other, AccountTransaction.Type.REMOVAL, 150_000,
                        "Empfänger: Example User Buchungstext: Kaufsumme", DATE);
        var recurringDebit = cash(otherBank, AccountTransaction.Type.REMOVAL, 100_000, "Savings plan", DATE);
        var recurringCredit = cash(giro, AccountTransaction.Type.DEPOSIT, 100_000, "Savings plan", DATE);
        sources.put(holiday.getUUID(), new Source("giro", 6));
        sources.put(credit.getUUID(), new Source("giro", 7));
        sources.put(debit.getUUID(), new Source("savings", 6));
        sources.put(recurringDebit.getUUID(), new Source("other-bank", 2));
        sources.put(recurringCredit.getUUID(), new Source("giro", 5));

        var giroBalance = giro.getCurrentAmount(DATE.plusDays(1));
        var savingsBalance = savings.getCurrentAmount(DATE.plusDays(1));
        var otherBankBalance = otherBank.getCurrentAmount(DATE.plusDays(1));
        var transfers = ReconciliationTransfers.apply(client, Set.of(rival.getUUID()), sources, Map.of(), List.of(), Map.of());

        assertThat(transfers).filteredOn(TransferCandidate::selected).hasSize(2)
                        .allMatch(TransferCandidate::automatic);
        assertThat(transfers).anySatisfy(candidate -> {
            assertThat(candidate.withdrawal().source()).isEqualTo(new Source("savings", 6));
            assertThat(candidate.deposit().source()).isEqualTo(new Source("giro", 7));
            assertThat(candidate.withdrawal().amount()).isEqualTo(new BookingMoney("-1500.00", "EUR"));
            assertThat(candidate.deposit().amount()).isEqualTo(new BookingMoney("1500.00", "EUR"));
            assertThat(candidate.reasons()).contains("Matching transfer purpose");
        });
        assertThat(debit.getCrossEntry()).isInstanceOf(AccountTransferEntry.class).isSameAs(credit.getCrossEntry());
        assertThat(recurringDebit.getCrossEntry()).isInstanceOf(AccountTransferEntry.class)
                        .isSameAs(recurringCredit.getCrossEntry());
        assertThat(debit.getDateTime()).isEqualTo(DATE);
        assertThat(credit.getDateTime()).isEqualTo(DATE.plusHours(1));
        assertThat(debit.getAmount()).isEqualTo(150_000);
        assertThat(credit.getAmount()).isEqualTo(150_000);
        assertThat(holiday.getCrossEntry()).isNull();
        assertThat(rival.getCrossEntry()).isNull();
        assertThat(giro.getCurrentAmount(DATE.plusDays(1))).isEqualTo(giroBalance);
        assertThat(savings.getCurrentAmount(DATE.plusDays(1))).isEqualTo(savingsBalance);
        assertThat(otherBank.getCurrentAmount(DATE.plusDays(1))).isEqualTo(otherBankBalance);
    }

    @Test
    void preservesManualChoicesAndDeclinedAutomaticLinksAcrossFreshTransactionIds() throws java.io.IOException
    {
        var original = new Client();
        var giro = account(original, "Giro");
        var savings = account(original, "Savings");
        var other = account(original, "Other");
        var credit = cash(giro, AccountTransaction.Type.DEPOSIT, 150_000, "Example User", DATE);
        var sameAccount = cash(giro, AccountTransaction.Type.REMOVAL, 150_000, "Example User", DATE);
        var existing = Set.of(credit.getUUID(), sameAccount.getUUID());

        var first = ClientFactory.duplicate(original);
        var candidates = stageDebits(first, savings, other, existing, Map.of());
        assertThat(candidates).hasSize(2).allMatch(candidate -> candidate.available() && !candidate.selected());
        String chosen = candidates.stream().filter(candidate -> candidate.withdrawal().owner().equals("Savings"))
                        .findFirst().orElseThrow().id();

        var second = ClientFactory.duplicate(original);
        var selected = stageDebits(second, savings, other, existing, Map.of(chosen, true));
        assertThat(selected).filteredOn(TransferCandidate::selected).singleElement().satisfies(candidate -> {
            assertThat(candidate.id()).isEqualTo(chosen);
            assertThat(candidate.deposit().existing()).isTrue();
            assertThat(candidate.automatic()).isFalse();
        });
        assertThat(selected).filteredOn(candidate -> !candidate.selected()).noneMatch(TransferCandidate::available);
        assertThat(second.getAccounts().getFirst().getTransactions()).hasSize(2);
        assertThat(original.getAccounts().getFirst().getTransactions()).allMatch(tx -> tx.getCrossEntry() == null);

        var third = ClientFactory.duplicate(original);
        var debit = cash(ImportedItemSupport.account(third, savings.getUUID()), AccountTransaction.Type.REMOVAL,
                        150_000, "Example User", DATE);
        var declined = ReconciliationTransfers.apply(third, existing, Map.of(debit.getUUID(), new Source("savings", 6)),
                        Map.of(), List.of(), Map.of(chosen, false));
        assertThat(declined).singleElement().satisfies(candidate -> {
            assertThat(candidate.id()).isEqualTo(chosen);
            assertThat(candidate.selected()).isFalse();
            assertThat(candidate.available()).isTrue();
        });
    }

    @Test
    void resolvesAnIbanFollowedByABankCodeLabelAndRejectsAnAttachedCharge()
    {
        var client = new Client();
        var savings = account(client, "Savings");
        var checking = account(client, "Checking");
        var other = account(client, "Other");
        checking.setNote("DE00000000000000000001");
        var debit = cash(savings, AccountTransaction.Type.REMOVAL, 150_000,
                        "IBAN: DE00 0000 0000 0000 0000 01 BLZ/BIC: EXAMPLE", DATE);
        var credit = cash(checking, AccountTransaction.Type.DEPOSIT, 150_000, "Credit", DATE);
        var rival = cash(other, AccountTransaction.Type.DEPOSIT, 150_000, "Credit", DATE);
        var charge = cash(other, AccountTransaction.Type.DEPOSIT, 150_000, "Credit with charge", DATE);
        charge.addUnit(new name.abuchen.portfolio.model.Transaction.Unit(
                        name.abuchen.portfolio.model.Transaction.Unit.Type.FEE, Money.of("EUR", 100)));

        var candidates = ReconciliationTransfers.apply(client, Set.of(rival.getUUID(), charge.getUUID()),
                        Map.of(debit.getUUID(), new Source("savings", 1), credit.getUUID(), new Source("checking", 1)),
                        Map.of(), List.of(), Map.of());

        assertThat(candidates).hasSize(2).filteredOn(TransferCandidate::selected).singleElement().satisfies(candidate -> {
            assertThat(candidate.deposit().owner()).isEqualTo("Checking");
            assertThat(candidate.reasons()).contains("Destination account IBAN matches");
        });
        assertThat(charge.getCrossEntry()).isNull();
    }

    private static List<TransferCandidate> stageDebits(Client client, Account savings, Account other, Set<String> existing,
                    Map<String, Boolean> selections)
    {
        var debit = cash(ImportedItemSupport.account(client, savings.getUUID()), AccountTransaction.Type.REMOVAL,
                        150_000, "Example User", DATE);
        var rival = cash(ImportedItemSupport.account(client, other.getUUID()), AccountTransaction.Type.REMOVAL,
                        150_000, "Example User", DATE);
        return ReconciliationTransfers.apply(client, existing,
                        Map.of(debit.getUUID(), new Source("savings", 6), rival.getUUID(), new Source("other", 2)),
                        Map.of(), List.of(), selections);
    }

    private static Account account(Client client, String name)
    {
        var account = new Account(name);
        client.addAccount(account);
        return account;
    }

    private static AccountTransaction cash(Account account, AccountTransaction.Type type, long amount, String note,
                    LocalDateTime date)
    {
        var booking = new AccountTransaction();
        booking.setType(type);
        booking.setDateTime(date);
        booking.setMonetaryAmount(Money.of("EUR", amount));
        booking.setNote(note);
        account.addTransaction(booking);
        return booking;
    }
}
