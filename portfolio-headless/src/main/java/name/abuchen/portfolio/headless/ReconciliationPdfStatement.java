package name.abuchen.portfolio.headless;

import static name.abuchen.portfolio.headless.ReconciliationModel.*;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

import com.fasterxml.jackson.databind.JsonNode;

import name.abuchen.portfolio.model.AccountTransaction;

record ReconciliationPdfStatement(String currency, Balance closing, List<Booking> bookings)
{
    private static final Pattern DATE_AT_START = Pattern.compile(
                    "^\\s*\\|?\\s*(?:[0-9]{1,2}\\.[0-9]{1,2}\\.(?:[0-9]{4}|[0-9]{2})|[0-9]{4}-[0-9]{2}-[0-9]{2})\\s+");
    private static final Pattern TRAILING_AMOUNT = Pattern.compile(
                    "(?<![0-9.,+−-])([-+−]?(?:[0-9]{1,3}(?:[.,\\p{Zs}][0-9]{3})+|[0-9]{1,12})[.,][0-9]{2})(?:\\s+[A-Z]{3})?\\s*\\|?$");
    private static final Pattern BALANCE = Pattern.compile("(?iu)\\b(?:kontostand|saldo|balance|endsaldo|anfangssaldo)\\b");
    private static final Pattern OPENING = Pattern.compile("(?iu)anfangssaldo|alter saldo|opening balance|previous balance");
    private static final Pattern CLOSING = Pattern.compile("(?iu)endsaldo|neuer saldo|closing balance|ending balance");
    private static final Pattern EMPTY = Pattern.compile("(?iu)keine (?:transaktionen|umsätze|buchungen)|no (?:transactions|activity|bookings)");
    private static final Pattern ISIN = Pattern.compile("\\b[A-Z]{2}[A-Z0-9]{9}[0-9]\\b");
    private static final Pattern SHARE_COUNT = Pattern.compile(
                    "(?iu)^(?:STK\\.?|Stück|shares)\\s+([0-9]{1,10}(?:[.,][0-9]{1,8})?)$");
    private static final Pattern CURRENCY = Pattern.compile("\\b[A-Z]{3}\\b");
    private static final int MAX_BOOKINGS = 30;
    private static final Map<String, AccountTransaction.Type> TYPES = Map.of(
                    "DEPOSIT", AccountTransaction.Type.DEPOSIT, "WITHDRAWAL", AccountTransaction.Type.REMOVAL,
                    "INTEREST", AccountTransaction.Type.INTEREST, "INTEREST_CHARGE", AccountTransaction.Type.INTEREST_CHARGE,
                    "TAXES", AccountTransaction.Type.TAXES, "TAX_REFUND", AccountTransaction.Type.TAX_REFUND,
                    "FEES", AccountTransaction.Type.FEES, "FEES_REFUND", AccountTransaction.Type.FEES_REFUND,
                    "DIVIDEND", AccountTransaction.Type.DIVIDENDS);

    record Balance(int line, LocalDate date, BigDecimal amount) {}
    record Booking(int line, LocalDate date, BigDecimal amount, AccountTransaction.Type type, String isin, long shares) {}
    private record PrintedAmount(BigDecimal value, boolean signed) {}
    record Row(Line line, List<Line> continuation) {}
    record Evidence(Balance opening, Balance closing, List<Row> rows, Line empty, List<Integer> lines)
    {
        record Review(ReconciliationPdfStatement statement, boolean aiUsed) {}

        Review verify(ReconciliationDocument file, JsonNode suggestions, Set<Source> permitted)
        {
            if (rows.isEmpty() ? empty == null : opening == null || empty != null)
                return null;
            if (!lines.stream().allMatch(number -> permitted.contains(new Source(file.id(), number))))
                return null;

            var closingCurrencies = currencies(file.line(closing.line()).text()).toList();
            var statedCurrencies = closingCurrencies.isEmpty() ? file.lines().stream()
                            .filter(line -> lines.contains(line.number())).flatMap(line -> currencies(line.text())).distinct().toList()
                            : closingCurrencies;
            if (statedCurrencies.size() != 1)
                return null;
            String currency = statedCurrencies.getFirst();
            if (opening != null && currencies(file.line(opening.line()).text()).anyMatch(code -> !currency.equals(code)))
                return null;
            boolean aiUsed = suggestions.valueStream().anyMatch(entry -> references(entry, file, closing.line(), "BALANCE")
                            && currency.equals(entry.path("currency").asText()) && matchesValue(entry, closing.date(), closing.amount()));
            var bookings = new ArrayList<Booking>();
            for (var row : rows)
            {
                var booking = bookingFromEvidence(row, currency);
                if (booking == null || booking.date().isBefore(opening.date()) || booking.date().isAfter(closing.date()))
                    return null;
                aiUsed |= suggestions.valueStream().anyMatch(entry -> references(entry, file, booking.line(), "BOOKING")
                                && currency.equals(entry.path("currency").asText()) && TYPES.get(entry.path("role").asText()) == booking.type()
                                && booking.isin().equals(entry.path("identifier").asText())
                                && matchesValue(entry, booking.date(), booking.amount()));
                bookings.add(booking);
            }
            if (opening != null && opening.amount().add(bookings.stream().map(Booking::amount)
                            .reduce(BigDecimal.ZERO, BigDecimal::add)).compareTo(closing.amount()) != 0)
                return null;
            return new Review(new ReconciliationPdfStatement(currency, closing, List.copyOf(bookings)), aiUsed);
        }
    }

    static Evidence read(ReconciliationDocument file)
    {
        if (!file.pdf() || ReconciliationImports.isPositionStatement(file))
            return null;
        var source = file.lines();
        var balanceLines = source.stream().filter(line -> BALANCE.matcher(line.text()).find())
                        .filter(line -> balance(line) != null).toList();
        if (balanceLines.isEmpty() || balanceLines.size() > 2)
            return null;
        var closingLine = balanceLines.getLast();
        if (OPENING.matcher(closingLine.text()).find())
            return null;
        var openingLine = balanceLines.size() == 2 ? balanceLines.getFirst() : null;
        if (openingLine != null && CLOSING.matcher(openingLine.text()).find())
            return null;
        var closing = balance(closingLine);
        var opening = openingLine == null ? null : balance(openingLine);
        if (opening != null && closing.date().isBefore(opening.date()))
            return null;
        var dated = source.stream().filter(line -> DATE_AT_START.matcher(line.text()).find())
                        .filter(line -> !balanceLines.contains(line)).toList();
        if (dated.size() > MAX_BOOKINGS || dated.stream().anyMatch(line -> line.number() >= closing.line()
                        || opening != null && line.number() <= opening.line()))
            return null;

        var evidence = new java.util.LinkedHashSet<Integer>();
        source.stream().limit(18).filter(line -> currencies(line.text()).findAny().isPresent())
                        .limit(4).forEach(line -> evidence.add(line.number()));
        balanceLines.forEach(line -> evidence.add(line.number()));
        var empty = source.stream().filter(line -> line.number() < closing.line() && EMPTY.matcher(line.text()).find()).findFirst().orElse(null);
        if (empty != null)
            evidence.add(empty.number());
        var rows = new ArrayList<Row>();
        for (int index = 0; index < dated.size(); index++)
        {
            var line = dated.get(index);
            int end = index + 1 < dated.size() ? dated.get(index + 1).number() : closing.line();
            var continuation = source.stream().filter(next -> next.number() > line.number() && next.number() < end)
                            .filter(next -> ISIN.matcher(next.text()).find() || SHARE_COUNT.matcher(next.text().strip()).matches()).toList();
            if (continuation.size() > 3)
                return null;
            evidence.add(line.number());
            continuation.forEach(next -> evidence.add(next.number()));
            rows.add(new Row(line, continuation));
        }
        return new Evidence(opening, closing, List.copyOf(rows), empty, evidence.stream().sorted().toList());
    }

    private static Booking bookingFromEvidence(Row row, String currency)
    {
        String text = row.line().text();
        var dates = ReconciliationDocument.dates(text);
        var printed = trailingAmount(text);
        var roles = TYPES.keySet().stream().filter(kind -> ReconciliationEvidence.printsBookingType(text, kind)).toList();
        if (roles.size() != 1 || printed == null || dates.isEmpty() || currencies(text).anyMatch(code -> !currency.equals(code)))
            return null;
        var type = TYPES.get(roles.getFirst());
        var magnitude = printed.value().abs();
        var amount = type.isDebit() ? magnitude.negate() : magnitude;
        if (amount.signum() == 0 || printed.signed() && amount.compareTo(printed.value()) != 0)
            return null;
        var identifiers = java.util.stream.Stream.concat(java.util.stream.Stream.of(row.line()), row.continuation().stream())
                        .flatMap(line -> ISIN.matcher(line.text()).results()).map(java.util.regex.MatchResult::group).distinct().toList();
        if (identifiers.size() > 1 || type == AccountTransaction.Type.DIVIDENDS && identifiers.size() != 1)
            return null;
        String identifier = identifiers.isEmpty() ? "" : identifiers.getFirst();
        var quantities = row.continuation().stream().map(line -> SHARE_COUNT.matcher(line.text().strip()))
                        .filter(java.util.regex.Matcher::matches).map(match -> new BigDecimal(match.group(1).replace(',', '.')))
                        .distinct().toList();
        if (quantities.size() > 1)
            return null;
        long shares = quantities.isEmpty() ? 0 : quantities.getFirst()
                        .movePointRight(name.abuchen.portfolio.money.Values.Share.precision()).longValueExact();
        return new Booking(row.line().number(), dates.getFirst(), amount, type, identifier, shares);
    }

    private static boolean references(JsonNode entry, ReconciliationDocument file, int line, String kind)
    {
        return file.id().equals(entry.path("fileId").asText()) && line == entry.path("line").asInt(-1)
                        && kind.equals(entry.path("kind").asText());
    }

    private static boolean matchesValue(JsonNode entry, LocalDate date, BigDecimal value)
    {
        String encoded = entry.path("amount").asText();
        return date.toString().equals(entry.path("date").asText()) && encoded.matches("[+-]?[0-9]{1,15}(?:\\.[0-9]{1,8})?")
                        && value.compareTo(new BigDecimal(encoded)) == 0;
    }

    private static Balance balance(Line line)
    {
        var dates = ReconciliationDocument.dates(line.text());
        var amount = trailingAmount(line.text());
        return dates.size() == 1 && amount != null ? new Balance(line.number(), dates.getFirst(), amount.value()) : null;
    }

    private static PrintedAmount trailingAmount(String text)
    {
        var match = TRAILING_AMOUNT.matcher(text.strip());
        if (!match.find())
            return null;
        String raw = match.group(1).replace('−', '-');
        int separator = raw.length() - 3;
        String normalized = raw.substring(0, separator).replaceAll("[.,\\p{Zs}]", "") + "." + raw.substring(separator + 1);
        return new PrintedAmount(new BigDecimal(normalized), raw.startsWith("-") || raw.startsWith("+"));
    }

    private static java.util.stream.Stream<String> currencies(String text)
    {
        return CURRENCY.matcher(text).results().map(java.util.regex.MatchResult::group)
                        .filter(code -> name.abuchen.portfolio.money.CurrencyUnit.getInstance(code) != null).distinct();
    }
}
