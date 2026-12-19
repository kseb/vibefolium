package name.abuchen.portfolio.headless;

import static name.abuchen.portfolio.headless.ReconciliationModel.*;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import name.abuchen.portfolio.datatransfer.Extractor.Item;
import name.abuchen.portfolio.datatransfer.Extractor.TransactionItem;
import name.abuchen.portfolio.headless.ApiDtos.CsvAmountSemantics;
import name.abuchen.portfolio.model.AccountTransaction;
import name.abuchen.portfolio.model.Client;
import name.abuchen.portfolio.model.Transaction.Unit;
import name.abuchen.portfolio.money.Values;

/**
 * Tests the two CSV amount meanings against dated cash controls. Balances come
 * from PP accounts, and accepted bookings use the regular CSV amount normalizer.
 */
final class ReconciliationIncomeAmounts
{
    // Bound the subset search when many otherwise unsupported readings remain.
    private static final int MAX_CANDIDATES_PER_INTERVAL = 16;

    private record Candidate(AccountTransaction transaction, Source source, long charges)
    {
    }

    private ReconciliationIncomeAmounts()
    {
    }

    static List<RowResolution> resolve(Client client, List<ReconciliationImports.Income> income,
                    Collection<Control> controls, Map<String, Source> evidence, Set<String> ineligible)
    {
        var result = new ArrayList<RowResolution>();
        for (var account : client.getAccounts())
        {
            var accountControls = controls.stream().filter(control -> account.getUUID().equals(control.ownerId())
                            && ImportedItemSupport.blank(control.securityId()) && control.expected() != null
                            && control.date() != null)
                            .sorted(Comparator.comparing(Control::date)).toList();
            if (accountControls.isEmpty())
                continue;
            var ambiguous = income.stream().filter(row -> account.getUUID().equals(row.accountId())
                            && !row.amountVerified()).collect(Collectors.toMap(
                                            row -> row.transaction().getUUID(), ReconciliationImports.Income::source,
                                            (first, second) -> first));
            var candidates = new ArrayList<Candidate>();
            for (var tx : account.getTransactions())
            {
                var id = tx.getUUID();
                var source = ambiguous.get(id);
                if (source == null || !source.equals(evidence.get(id)) || ineligible.contains(id))
                    continue;
                long charges = tx.getUnitSum(Unit.Type.TAX, Unit.Type.FEE).getAmount();
                if (charges > 0 && charges < tx.getAmount() && tx.getUnit(Unit.Type.GROSS_VALUE).isEmpty())
                    candidates.add(new Candidate(tx, source, charges));
            }
            if (candidates.isEmpty())
                continue;

            var selected = new ArrayList<Candidate>();
            var sources = new LinkedHashSet<Source>();
            try
            {
                if (!matches(client, accountControls, candidates, selected, sources) || selected.isEmpty())
                    continue;
            }
            catch (IllegalArgumentException | ArithmeticException e)
            {
                // Invalid controls are reported by the normal comparison loop.
                continue;
            }
            var items = selected.stream().<Item> map(candidate -> new TransactionItem(candidate.transaction())).toList();
            CsvAmountSemanticsNormalizer.normalizeEmbedded(items, CsvAmountSemantics.AMOUNT_EXCLUDES_CHARGES, Set.of());
            selected.forEach(candidate -> sources.add(candidate.source()));
            result.add(new RowResolution(List.copyOf(sources),
                            "Gross amounts identified by the statement balances.")); //$NON-NLS-1$
        }
        return List.copyOf(result);
    }

    private static boolean matches(Client client, List<Control> controls, List<Candidate> candidates,
                    List<Candidate> selected, Set<Source> sources)
    {
        var previousDate = LocalDate.MIN;
        long previousReduction = 0;
        for (var control : controls)
        {
            long required = ReconciliationChanges.value(client, control).subtract(ReconciliationChanges.expected(control))
                            .movePointRight(Values.Amount.precision()).longValueExact();
            if (required < previousReduction)
                return false;
            if (required > previousReduction)
            {
                // A later booking cannot change an earlier cash control.
                var start = previousDate;
                long intervalReduction = required - previousReduction;
                var interval = candidates.stream().filter(candidate -> {
                    var date = candidate.transaction().getDateTime().toLocalDate();
                    return candidate.charges() <= intervalReduction && date.isAfter(start) && !date.isAfter(control.date());
                }).toList();
                var matches = new ArrayList<List<Candidate>>();
                if (interval.size() > MAX_CANDIDATES_PER_INTERVAL)
                    return false;
                findMatches(interval, 0, intervalReduction, new ArrayList<>(), matches);
                if (matches.size() != 1)
                    return false;
                selected.addAll(matches.getFirst());
                sources.add(control.source());
            }
            previousDate = control.date();
            previousReduction = required;
        }
        return true;
    }

    private static void findMatches(List<Candidate> candidates, int index, long remaining, List<Candidate> selected,
                    List<List<Candidate>> matches)
    {
        if (remaining == 0)
        {
            matches.add(List.copyOf(selected));
            return;
        }
        for (int i = index; i < candidates.size() && matches.size() < 2; i++)
        {
            var candidate = candidates.get(i);
            if (candidate.charges() > remaining)
                continue;
            selected.add(candidate);
            findMatches(candidates, i + 1, remaining - candidate.charges(), selected, matches);
            selected.removeLast();
        }
    }
}
