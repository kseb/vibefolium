package name.abuchen.portfolio.headless;

import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.function.Function;
import java.util.stream.Stream;

import name.abuchen.portfolio.headless.ApiDtos.SecurityTablePage;
import name.abuchen.portfolio.model.Security;

record SecurityTableQuery(String search, int page, int size, Sort sort, TransactionSort.Direction direction)
{
    enum Sort { NAME, TICKER, ISIN, CURRENCY }

    SecurityTableQuery
    {
        if (page < 0 || size < 1 || size > 200 || (long) page * size > Integer.MAX_VALUE)
            throw new IllegalArgumentException("Invalid security table page or size"); //$NON-NLS-1$
        search = search == null ? "" : search.strip().toLowerCase(Locale.ROOT); //$NON-NLS-1$
        if (search.length() > 200)
            throw new IllegalArgumentException("Security search must be at most 200 characters"); //$NON-NLS-1$
    }

    int offset()
    {
        return page * size;
    }

    <T> SecurityTablePage<T> result(List<T> rows, int total)
    {
        return new SecurityTablePage<>(rows, page, size, total, Math.ceilDiv(total, size));
    }

    boolean matches(Security security)
    {
        return search.isEmpty() || Stream.of(security.getName(), security.getTickerSymbol(), security.getIsin(),
                        security.getWkn(), security.getCurrencyCode()).anyMatch(
                                        text -> text != null && text.toLowerCase(Locale.ROOT).contains(search));
    }

    Comparator<Security> order()
    {
        Function<Security, String> key = switch (sort)
        {
            case NAME -> Security::getName;
            case TICKER -> Security::getTickerSymbol;
            case ISIN -> Security::getIsin;
            case CURRENCY -> Security::getCurrencyCode;
        };
        Comparator<String> values = direction == TransactionSort.Direction.ASC ? Comparator.naturalOrder()
                        : Comparator.reverseOrder();
        return Comparator.comparing((Security security) -> {
            var value = key.apply(security);
            return value == null ? null : value.toLowerCase(Locale.ROOT);
        }, Comparator.nullsLast(values)).thenComparing(Security::getUUID);
    }
}
