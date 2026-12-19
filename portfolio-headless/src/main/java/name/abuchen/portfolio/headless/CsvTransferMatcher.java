package name.abuchen.portfolio.headless;

import java.nio.charset.StandardCharsets;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.BiFunction;

import name.abuchen.portfolio.model.Account;
import name.abuchen.portfolio.model.AccountTransaction;
import name.abuchen.portfolio.model.Client;
import name.abuchen.portfolio.money.Money;

/**
 * Shared transfer-scoring stage used by one-file and multi-file CSV sessions.
 * Exact duplicates are removed by the PP importer before entries reach this
 * stage. Persisted candidates are limited to standalone transactions, so a leg
 * already represented by a completed PP transfer can never be reused.
 */
final class CsvTransferMatcher
{
    static final int DEFAULT_DATE_TOLERANCE_DAYS = 3;

    enum Direction { IN, OUT }

    record Entry(String id, String sessionId, String fileName, int sourceRow, Account account,
                    AccountTransaction transaction, Direction direction, boolean persisted)
    {
    }

    record Match(String id, Entry withdrawal, Entry deposit, double confidence, String confidenceLevel,
                    List<String> reasons, boolean ambiguous)
    {
        boolean historical()
        {
            return withdrawal.persisted() || deposit.persisted();
        }
    }

    private record Pair(Entry withdrawal, Entry deposit, int days, String evidence) {}

    private CsvTransferMatcher()
    {
    }

    static List<Entry> persisted(Client client)
    {
        var answer = new ArrayList<Entry>();
        for (Account account : client.getAccounts())
        {
            for (AccountTransaction transaction : account.getTransactions())
            {
                Direction direction = direction(transaction);
                if (direction == null || !standalone(transaction))
                    continue;
                answer.add(new Entry("persisted:" + transaction.getUUID(), null, "Existing transaction", 0, //$NON-NLS-1$ //$NON-NLS-2$
                                account, transaction, direction, true));
            }
        }
        return List.copyOf(answer);
    }

    static boolean standalone(AccountTransaction transaction)
    {
        return transaction.getCrossEntry() == null && transaction.getSecurity() == null
                        && transaction.getUnits().findAny().isEmpty() && transaction.getAmount() > 0
                        && transaction.getCurrencyCode() != null;
    }

    static Direction direction(AccountTransaction transaction)
    {
        return switch (transaction.getType())
        {
            case DEPOSIT -> Direction.IN;
            case REMOVAL -> Direction.OUT;
            default -> null;
        };
    }

    static List<Match> match(List<Entry> sessionEntries, Client client, int tolerance)
    {
        var pool = new ArrayList<>(sessionEntries);
        pool.addAll(persisted(client));
        return match(pool, tolerance, (out, in) -> null);
    }

    static List<Match> match(List<Entry> pool, int tolerance, BiFunction<Entry, Entry, String> evidence)
    {
        Map<Money, List<Entry>> deposits = new HashMap<>();
        Map<Money, List<Entry>> newDeposits = new HashMap<>();
        for (var entry : pool)
        {
            if (entry.direction != Direction.IN || !standalone(entry.transaction))
                continue;
            var amount = entry.transaction.getMonetaryAmount();
            deposits.computeIfAbsent(amount, key -> new ArrayList<>()).add(entry);
            if (!entry.persisted)
                newDeposits.computeIfAbsent(amount, key -> new ArrayList<>()).add(entry);
        }
        var edges = new ArrayList<Pair>();
        for (Entry left : pool)
        {
            if (left.direction != Direction.OUT || !standalone(left.transaction))
                continue;
            var eligible = left.persisted ? newDeposits : deposits;
            for (Entry right : eligible.getOrDefault(left.transaction.getMonetaryAmount(), List.of()))
            {
                if (left.account.getUUID().equals(right.account.getUUID()))
                    continue;
                long days = Math.abs(ChronoUnit.DAYS.between(left.transaction.getDateTime().toLocalDate(),
                                right.transaction.getDateTime().toLocalDate()));
                if (days <= tolerance)
                    edges.add(new Pair(left, right, (int) days, evidence.apply(left, right)));
            }
        }

        Map<String, Integer> degrees = new HashMap<>();
        Map<String, Integer> supportedDegrees = new HashMap<>();
        edges.forEach(edge -> {
            if (edge.evidence != null)
            {
                supportedDegrees.merge(edge.withdrawal.id, 1, Integer::sum);
                supportedDegrees.merge(edge.deposit.id, 1, Integer::sum);
            }
            degrees.merge(edge.withdrawal.id, 1, Integer::sum);
            degrees.merge(edge.deposit.id, 1, Integer::sum);
        });

        var answer = new ArrayList<Match>();
        for (Pair edge : edges)
        {
            boolean ambiguous = degrees.get(edge.withdrawal.id) > 1 || degrees.get(edge.deposit.id) > 1;
            var reasons = new ArrayList<String>();
            reasons.add("exact amount"); //$NON-NLS-1$
            reasons.add("same currency"); //$NON-NLS-1$
            reasons.add(edge.days == 0 ? "same booking date" : "date difference: " + edge.days + " day(s)"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            if (edge.withdrawal.persisted || edge.deposit.persisted)
                reasons.add("matched with an existing workspace transaction"); //$NON-NLS-1$
            double score = 0.65 + switch (edge.days)
            {
                case 0 -> 0.20;
                case 1 -> 0.16;
                case 2 -> 0.12;
                default -> 0.08;
            };
            if (!ambiguous)
            {
                score += 0.10;
                reasons.add("unique matching counterpart"); //$NON-NLS-1$
            }
            if (mentionsOtherAccount(edge.withdrawal, edge.deposit))
            {
                score += 0.05;
                reasons.add("description mentions the other account"); //$NON-NLS-1$
            }
            else if (sharedReference(edge.withdrawal.transaction.getNote(), edge.deposit.transaction.getNote()))
            {
                score += 0.04;
                reasons.add("matching reference text"); //$NON-NLS-1$
            }
            boolean supported = edge.evidence != null;
            boolean resolved = supported && supportedDegrees.get(edge.withdrawal.id) == 1
                            && supportedDegrees.get(edge.deposit.id) == 1;
            if (supported)
                reasons.add(edge.evidence);
            if (resolved)
            {
                ambiguous = false;
                score = Math.max(score, 0.95);
            }
            score = Math.min(1, score);
            String level = ambiguous ? "AMBIGUOUS" : score >= 0.90 ? "HIGH" : score >= 0.75 ? "MEDIUM" : "LOW"; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
            String id = UUID.nameUUIDFromBytes((edge.withdrawal.id + "|" + edge.deposit.id) //$NON-NLS-1$
                            .getBytes(StandardCharsets.UTF_8)).toString();
            answer.add(new Match(id, edge.withdrawal, edge.deposit, score, level, List.copyOf(reasons), ambiguous));
        }
        answer.sort((left, right) -> {
            int score = Double.compare(right.confidence, left.confidence);
            return score != 0 ? score : left.id.compareTo(right.id);
        });
        return List.copyOf(answer);
    }

    private static boolean mentionsOtherAccount(Entry withdrawal, Entry deposit)
    {
        return contains(withdrawal.transaction.getNote(), deposit.account.getName())
                        || contains(deposit.transaction.getNote(), withdrawal.account.getName());
    }

    private static boolean contains(String text, String accountName)
    {
        return text != null && accountName != null && accountName.length() >= 3
                        && text.toLowerCase(Locale.ROOT).contains(accountName.toLowerCase(Locale.ROOT));
    }

    private static boolean sharedReference(String left, String right)
    {
        if (left == null || right == null)
            return false;
        Set<String> tokens = new HashSet<>(List.of(left.toLowerCase(Locale.ROOT).split("[^a-z0-9]+"))); //$NON-NLS-1$
        return List.of(right.toLowerCase(Locale.ROOT).split("[^a-z0-9]+")).stream() //$NON-NLS-1$
                        .anyMatch(token -> token.length() >= 5 && tokens.contains(token));
    }
}
