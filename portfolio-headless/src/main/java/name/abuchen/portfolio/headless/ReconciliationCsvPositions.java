package name.abuchen.portfolio.headless;

import java.math.BigDecimal;
import java.text.Normalizer;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

import name.abuchen.portfolio.money.Values;

/** Extracts quantities from a valuation table, separately from the core transaction importer. */
record ReconciliationCsvPositions(LocalDate date, int dateLine, List<Position> positions, List<String> issues)
{
    private static final Set<String> QUANTITY = Set.of("stuck nominale", "stuck", "stucke", "anzahl", "anteile",
                    "bestand", "stuckzahl", "shares", "quantity", "units", "position quantity");
    private static final Set<String> QUOTE = Set.of("aktueller kurs", "marktwert", "kurswert", "wert in eur",
                    "marktkurs pro stuck", "market value", "market price", "current price", "valuation", "position value");
    private static final Set<String> TRANSACTION = Set.of("transaktionstyp", "transaktionsart", "transaction type",
                    "buchungsart", "buchungstag", "buchungsdatum", "handelsdatum", "trade date", "execution date", "settlement date");
    private static final Set<String> STATEMENT_DATE = Set.of("datum", "stand", "stichtag", "auszugsdatum", "bewertungsstichtag",
                    "as of", "date", "statement date", "valuation date", "export date", "exported at");
    private static final Set<String> SUMMARY = Set.of("depotwert", "marktwert", "kaufwert", "veranderung",
                    "beleihungswert", "gesamt", "summe", "total", "total market value", "portfolio value");
    private static final Pattern ISIN = Pattern.compile("[A-Z]{2}[A-Z0-9]{9}[0-9]");
    private static final Pattern WKN = Pattern.compile("[A-Z0-9]{6}");
    private static final Pattern QUOTED_DECIMAL = Pattern.compile("[+-]?[0-9]+(?:[.,][0-9]+)*");
    private static final Pattern TRADE_TYPE = Pattern.compile("(?iu)buy|sell|kauf|verkauf|deposit|withdrawal|dividend|dividende");

    record Position(int line, String isin, String wkn, String name, BigDecimal quantity) {}
    private record Dated(LocalDate date, int line) {}

    Set<String> identifiersIn(name.abuchen.portfolio.model.Portfolio portfolio)
    {
        var identifiers = new java.util.LinkedHashSet<String>();
        var securities = portfolio.getTransactions().stream()
                        .filter(transaction -> date == null || !transaction.getDateTime().toLocalDate().isAfter(date))
                        .map(name.abuchen.portfolio.model.PortfolioTransaction::getSecurity).filter(java.util.Objects::nonNull).distinct().toList();
        for (var position : positions)
        {
            if (!position.isin().isEmpty() && securities.stream().anyMatch(s -> position.isin().equalsIgnoreCase(s.getIsin())))
                identifiers.add(position.isin());
            else if (!position.wkn().isEmpty() && securities.stream().anyMatch(s -> position.wkn().equalsIgnoreCase(s.getWkn())))
                identifiers.add(position.wkn());
        }
        return identifiers;
    }

    boolean supportsPortfolio(name.abuchen.portfolio.model.Client client, String portfolioId, int line)
    {
        var depot = client.getActivePortfolios().stream().filter(p -> p.getUUID().equals(portfolioId)).findFirst().orElse(null);
        if (depot == null)
            return false;
        var identifiers = identifiersIn(depot);
        return identifiers.size() >= 2 && positions.stream().anyMatch(position -> position.line() == line
                        && (identifiers.contains(position.isin()) || identifiers.contains(position.wkn())))
                        && client.getActivePortfolios().stream().filter(p -> p != depot)
                                        .noneMatch(other -> identifiersIn(other).size() >= identifiers.size());
    }

    static ReconciliationCsvPositions read(ReconciliationDocument file)
    {
        var csv = file.csv();
        if (csv == null || csv.headerRecord() < 1 || csv.headerRecord() > csv.records().size())
            return null;
        var headers = csv.records().get(csv.headerRecord() - 1).cells().stream().map(ReconciliationCsvPositions::normalized).toList();
        int quantity = column(headers, QUANTITY);
        int isin = column(headers, Set.of("isin", "international securities identification number"));
        int wkn = column(headers, Set.of("wkn", "wertpapierkennnummer"));
        int name = column(headers, Set.of("bezeichnung", "wertpapierbezeichnung", "name", "name 1", "security name", "instrument name"));
        int type = column(headers, Set.of("typ", "type"));
        int rowDate = column(headers, STATEMENT_DATE);
        if (quantity < 0 || (isin < 0 && wkn < 0) || headers.stream().noneMatch(QUOTE::contains)
                        || headers.stream().anyMatch(TRANSACTION::contains))
            return null;
        var body = csv.records().subList(csv.headerRecord(), csv.records().size());
        if (type >= 0 && body.stream().map(row -> cell(row.cells(), type)).anyMatch(value -> TRADE_TYPE.matcher(value).matches()))
            return null;

        boolean german = body.stream().map(row -> cell(row.cells(), quantity)).filter(value -> QUOTED_DECIMAL.matcher(value).matches())
                        .anyMatch(value -> value.lastIndexOf(',') > value.lastIndexOf('.'));
        var issues = new ArrayList<String>();
        var positions = new ArrayList<Position>();
        var rowDates = new ArrayList<Dated>();
        boolean followingTable = true;
        for (var row : body)
        {
            var cells = row.cells();
            if (cells.stream().allMatch(String::isBlank) || SUMMARY.contains(normalized(cell(cells, 0))))
            {
                followingTable = positions.isEmpty() && followingTable;
                continue;
            }
            String globalId = cell(cells, isin).toUpperCase(Locale.ROOT);
            String localId = cell(cells, wkn).toUpperCase(Locale.ROOT);
            String raw = cell(cells, quantity);
            boolean hasIdentifier = ISIN.matcher(globalId).matches() || WKN.matcher(localId).matches();
            boolean hasQuantity = QUOTED_DECIMAL.matcher(raw).matches();
            int line = Math.toIntExact(row.number());
            if (!hasIdentifier && !hasQuantity && (!followingTable || cells.size() < headers.size()))
                continue;
            var amount = hasQuantity ? quantity(raw, german) : null;
            if (!hasIdentifier || amount == null || !globalId.isEmpty() && !ISIN.matcher(globalId).matches()
                            || !localId.isEmpty() && !WKN.matcher(localId).matches())
            {
                issues.add("A position row needs a unique security identifier and a valid quantity.");
                continue;
            }
            positions.add(new Position(line, globalId, localId, cell(cells, name), amount));
            if (rowDate >= 0)
                ReconciliationDocument.dates(cell(cells, rowDate)).stream().findFirst().ifPresent(date -> rowDates.add(new Dated(date, line)));
        }

        var explicit = csv.records().stream()
                        .filter(row -> row.number() != csv.headerRecord() && STATEMENT_DATE.contains(normalized(cell(row.cells(), 0))))
                        .flatMap(row -> ReconciliationDocument.dates(String.join(" ", row.cells())).stream()
                                        .map(date -> new Dated(date, Math.toIntExact(row.number())))).toList();
        Dated date = commonDate(explicit.isEmpty() && rowDates.size() == positions.size() ? rowDates : explicit);
        if (date == null)
            issues.add("The holdings statement has no unambiguous statement date.");
        if (positions.isEmpty())
            issues.add("No complete holding rows could be read.");
        return new ReconciliationCsvPositions(date == null ? null : date.date(), date == null ? 0 : date.line(),
                        List.copyOf(positions), issues.stream().distinct().toList());
    }

    private static Dated commonDate(List<Dated> dates)
    {
        return dates.isEmpty() || dates.stream().map(Dated::date).distinct().count() != 1 ? null : dates.getFirst();
    }

    private static BigDecimal quantity(String raw, boolean german)
    {
        boolean commaDecimal = raw.contains(",") && raw.contains(".") ? raw.lastIndexOf(',') > raw.lastIndexOf('.')
                        : german || raw.contains(",");
        String pattern = commaDecimal ? "[+-]?(?:[0-9]+|[0-9]{1,3}(?:\\.[0-9]{3})+)(?:,[0-9]+)?"
                        : "[+-]?(?:[0-9]+|[0-9]{1,3}(?:,[0-9]{3})+)(?:\\.[0-9]+)?";
        if (!raw.matches(pattern) || raw.length() > 25)
            return null;
        var amount = new BigDecimal(commaDecimal ? raw.replace(".", "").replace(',', '.') : raw.replace(",", "")).stripTrailingZeros();
        if (amount.scale() > Values.Share.precision() || amount.precision() - amount.scale() > 16)
            return null;
        try
        {
            amount.movePointRight(Values.Share.precision()).longValueExact();
            return amount;
        }
        catch (ArithmeticException e)
        {
            return null;
        }
    }

    private static int column(List<String> headers, Set<String> names)
    {
        int index = -1;
        for (int next = 0; next < headers.size(); next++)
        {
            if (!names.contains(headers.get(next)))
                continue;
            if (index >= 0)
                return -1;
            index = next;
        }
        return index;
    }

    private static String cell(List<String> cells, int index)
    {
        return index < 0 || index >= cells.size() ? "" : cells.get(index).strip();
    }

    private static String normalized(String value)
    {
        return Normalizer.normalize(value.toLowerCase(Locale.ROOT), Normalizer.Form.NFD).replaceAll("\\p{M}", "")
                        .replaceAll("[^a-z0-9]+", " ").strip();
    }

    static String comparableName(String value)
    {
        return normalized(value).replaceFirst(" (?:inc|incorporated|corp|corporation|ltd|limited|plc)$", "");
    }
}
