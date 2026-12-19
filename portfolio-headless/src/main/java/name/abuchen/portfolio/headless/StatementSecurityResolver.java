package name.abuchen.portfolio.headless;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

import name.abuchen.portfolio.model.Client;
import name.abuchen.portfolio.model.Security;

/**
 * Resolves source identifiers before PP extraction. PP SecurityCache looks up
 * global identifiers. Statement reconciliation can also use the target depot.
 */
@SuppressWarnings("nls")
final class StatementSecurityResolver
{
    private StatementSecurityResolver()
    {
    }

    static Security resolve(Client client, String isin, String wkn, String symbol, String portfolioId,
                    LocalDate date)
    {
        var identifiers = Map.<Function<Security, String>, String>of(Security::getIsin, empty(isin),
                        Security::getWkn, empty(wkn), Security::getTickerSymbol, empty(symbol));
        var candidates = client.getSecurities().stream().filter(security -> identifiers.entrySet().stream()
                        .anyMatch(entry -> matches(entry.getValue(), entry.getKey().apply(security)))).toList();
        if (candidates.isEmpty())
            return null;

        var compatible = candidates.stream().filter(security -> identifiers.entrySet().stream().noneMatch(entry -> {
            String stored = entry.getKey().apply(security);
            return !entry.getValue().isBlank() && !ImportedItemSupport.blank(stored)
                            && !matches(entry.getValue(), stored);
        })).toList();
        if (!empty(isin).isBlank())
        {
            var exactIsins = compatible.stream().filter(security -> matches(isin, security.getIsin())).toList();
            if (!exactIsins.isEmpty())
                compatible = exactIsins;
        }
        if (compatible.size() == 1)
            return compatible.getFirst();

        if (compatible.size() > 1 && portfolioId != null && date != null)
        {
            var portfolio = ImportedItemSupport.portfolio(client, portfolioId);
            var known = portfolio.getTransactions().stream().filter(tx -> !tx.getDateTime().toLocalDate().isAfter(date))
                            .map(tx -> tx.getSecurity()).distinct().toList();
            var local = compatible.stream().filter(known::contains).toList();
            if (local.size() == 1)
                return local.getFirst();
        }

        throw conflict(compatible.isEmpty() ? candidates : compatible, compatible.isEmpty());
    }

    private static IllegalArgumentException conflict(List<Security> candidates, boolean conflicting)
    {
        String names = candidates.stream().map(security -> security.getName() + " ("
                        + (ImportedItemSupport.blank(security.getIsin()) ? security.getCurrencyCode() : security.getIsin())
                        + ")").sorted().collect(java.util.stream.Collectors.joining(", "));
        return new IllegalArgumentException((conflicting ? "The security identifiers conflict: "
                        : "The security identifier is ambiguous: ") + names);
    }

    private static boolean matches(String value, String stored)
    {
        return !ImportedItemSupport.blank(value) && value.equalsIgnoreCase(stored);
    }

    private static String empty(String value)
    {
        return value == null ? "" : value.strip();
    }
}
