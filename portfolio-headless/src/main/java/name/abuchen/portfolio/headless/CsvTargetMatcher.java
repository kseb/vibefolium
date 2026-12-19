package name.abuchen.portfolio.headless;

import java.text.Normalizer;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.function.Function;
import java.util.regex.Pattern;

import name.abuchen.portfolio.model.Account;
import name.abuchen.portfolio.model.Client;
import name.abuchen.portfolio.model.Portfolio;

/**
 * Matches user-owned names and identifiers, never institution-specific formats.
 * Only the filename and statement preamble are searched: payment counterparties
 * in transaction notes are not evidence for the statement's owner.
 */
final class CsvTargetMatcher
{
    record Result(String accountId, String portfolioId, String accountReason, String portfolioReason)
    {
    }

    private static final Set<String> ACCOUNT_SUBTYPES = Set.of("giro", "tagesgeld");
    private static final Pattern IBAN = Pattern.compile("\\b[A-Z]{2}[0-9]{2}(?:[ ]?[A-Z0-9]){11,30}\\b");

    static Result detect(Client client, String fileName, AutomaticCsvAnalyzer.Result report)
    {
        return detect(client, fileName, report, Set.of());
    }

    static Result detect(Client client, String fileName, AutomaticCsvAnalyzer.Result report, Set<String> documentLabels)
    {
        String preamble = preamble(report);
        String fileLabel = fileName.replaceFirst("(?i)\\.csv$", "");
        String subtype = statementSubtype(fileLabel, preamble);
        Set<String> statementIbans = ibans(preamble);
        Account account = unique(client.getActiveAccounts(), value -> {
            var identifiers = accountIbans(value);
            identifiers.retainAll(statementIbans);
            return identifiers.isEmpty() ? 0 : 100;
        });
        String accountReason = account != null ? "Statement account identifier matches the account metadata" : null;
        if (account == null)
        {
            account = named(client.getActiveAccounts(), Account::getName, fileLabel, preamble, documentLabels, subtype);
            if (account != null)
                accountReason = "Account name matches the filename or statement heading";
        }
        Portfolio portfolio = named(client.getActivePortfolios(), Portfolio::getName, fileLabel, preamble, documentLabels, null);
        String portfolioReason = portfolio != null ? "Portfolio name matches the filename or statement heading" : null;
        if (portfolio == null && account != null)
        {
            Account selected = account;
            var candidates = client.getActivePortfolios().stream().filter(value -> value.getReferenceAccount() == selected).toList();
            if (candidates.size() == 1)
            {
                portfolio = candidates.getFirst();
                portfolioReason = "The matched account is the reference account of exactly one portfolio";
            }
        }
        if (account == null && portfolio != null && client.getActiveAccounts().contains(portfolio.getReferenceAccount())
                        && compatibleSubtype(tokens(portfolio.getReferenceAccount().getName()), subtype))
        {
            account = portfolio.getReferenceAccount();
            accountReason = "Reference account of the matched portfolio";
        }
        return new Result(account != null ? account.getUUID() : null, portfolio != null ? portfolio.getUUID() : null,
                        accountReason, portfolioReason);
    }

    private static <T> T named(List<T> values, Function<T, String> name, String fileLabel, String heading,
                    Set<String> documentLabels, String subtype)
    {
        Set<String> fileTokens = tokens(fileLabel);
        Set<String> headingTokens = tokens(heading);
        return unique(values, value -> {
            Set<String> wanted = tokens(name.apply(value));
            if (wanted.isEmpty() || !compatibleSubtype(wanted, subtype))
                return 0;
            var label = tokens(name.apply(value).replace("+", "plus"));
            if (label.size() == 1 && label.iterator().next().length() >= 5
                            && (fileTokens.containsAll(label) || documentLabels.containsAll(label)))
                return 20 + wanted.size();
            // Full names beat partial overlaps; a single common word never breaks a tie.
            if (fileTokens.containsAll(wanted) || compact(fileLabel)
                            .matches(java.util.regex.Pattern.quote(compact(name.apply(value))) + "[0-9]*"))
                return 20 + wanted.size();
            if (headingTokens.containsAll(wanted))
                return 10 + wanted.size();
            var shared = new HashSet<>(wanted);
            shared.retainAll(fileTokens);
            if (subtype != null && wanted.contains(subtype) && shared.stream().anyMatch(token -> !ACCOUNT_SUBTYPES.contains(token)))
                return 15 + shared.size();
            String compactName = compact(name.apply(value));
            if (compactName.length() >= 8 && compact(heading).contains(compactName))
                return 10 + wanted.size();
            if (fileTokens.size() == 1 && fileTokens.stream()
                            .anyMatch(token -> token.length() >= 5 && wanted.stream().anyMatch(part -> part.startsWith(token))))
                return 2;
            wanted.retainAll(fileTokens);
            wanted.removeAll(Set.of("giro", "girokonto", "tagesgeld", "savings", "cash", "checking"));
            return wanted.size();
        });
    }

    static boolean matchesAccountSubtype(String fileName, AutomaticCsvAnalyzer.Result report, Account account)
    {
        return report == null || compatibleSubtype(tokens(account.getName()), statementSubtype(fileName, preamble(report)));
    }

    private static String preamble(AutomaticCsvAnalyzer.Result report)
    {
        return report.records().stream().limit(Math.max(0, report.headerRecord() - 1))
                        .map(record -> String.join(" ", record.cells())).collect(java.util.stream.Collectors.joining(" "));
    }

    private static String statementSubtype(String fileName, String heading)
    {
        String subtype = accountSubtype(tokens(heading));
        return subtype != null ? subtype : accountSubtype(tokens(fileName));
    }

    private static String accountSubtype(Set<String> tokens)
    {
        var matches = ACCOUNT_SUBTYPES.stream().filter(tokens::contains).toList();
        return matches.size() == 1 ? matches.getFirst() : null;
    }

    private static boolean compatibleSubtype(Set<String> tokens, String expected)
    {
        String actual = accountSubtype(tokens);
        return expected == null || actual == null || actual.equals(expected);
    }

    private static <T> T unique(List<T> values, Function<T, Integer> score)
    {
        int best = 0;
        T result = null;
        for (T value : values)
        {
            int current = score.apply(value);
            if (current > best)
            {
                best = current;
                result = value;
            }
            else if (current == best)
                result = null;
        }
        return result;
    }

    private static String compact(String value)
    {
        return Normalizer.normalize(value.toLowerCase(Locale.ROOT), Normalizer.Form.NFKD)
                        .replaceAll("\\p{M}", "").replace("ß", "ss").replaceAll("[^a-z0-9]", "");
    }

    private static Set<String> tokens(String value)
    {
        String normalized = Normalizer.normalize(value.toLowerCase(Locale.ROOT), Normalizer.Form.NFKD)
                        .replaceAll("\\p{M}", "").replace("ß", "ss");
        var result = new HashSet<>(Arrays.asList(normalized.split("[^a-z0-9]+")));
        if (result.remove("girokonto"))
            result.add("giro");
        if (result.remove("tagesgeldplus"))
        {
            result.add("tagesgeld");
            result.add("plus");
        }
        if (result.remove("tagesgeldkonto"))
            result.add("tagesgeld");
        result.removeIf(token -> token.length() < 3 || token.matches("[0-9]+")
                        || Set.of("konto", "account", "portfolio", "depot", "umsatze", "transactions", "csv").contains(token));
        return result;
    }

    static Set<String> accountIbans(Account account)
    {
        var identifiers = ibans(account.getName() + " | " + account.getNote());
        account.getAttributes().getAllValues().filter(String.class::isInstance)
                        .forEach(attribute -> identifiers.addAll(ibans((String) attribute)));
        return identifiers;
    }

    static Set<String> statementIbans(AutomaticCsvAnalyzer.Result report)
    {
        if (report == null)
            return Set.of();
        var preambleIds = report.records().stream().limit(Math.max(0, report.headerRecord() - 1))
                        .flatMap(record -> record.cells().stream()).flatMap(cell -> ibans(cell).stream())
                        .collect(java.util.stream.Collectors.toUnmodifiableSet());
        if (!preambleIds.isEmpty() || report.headerRecord() <= 0)
            return preambleIds;
        var headers = report.records().get(report.headerRecord() - 1).cells();
        for (int index = 0; index < headers.size(); index++)
        {
            if (!compact(headers.get(index)).matches("ownaccountiban|statementaccountiban|accountiban|ibanauftragskonto|ibanauftraggeberkonto"))
                continue;
            int column = index;
            var values = new HashSet<String>();
            for (int row = report.headerRecord(); row < report.records().size(); row++)
            {
                var cells = report.records().get(row).cells();
                if (report.roles().get(row) == AutomaticCsvAnalyzer.Role.DATA && column < cells.size())
                    values.addAll(ibans(cells.get(column)));
            }
            return Set.copyOf(values);
        }
        return Set.of();
    }

    static Set<String> ibans(String text)
    {
        var result = new HashSet<String>();
        IBAN.matcher(text.toUpperCase(Locale.ROOT)).results().forEach(match -> result.add(match.group().replace(" ", "")));
        return result;
    }
}
