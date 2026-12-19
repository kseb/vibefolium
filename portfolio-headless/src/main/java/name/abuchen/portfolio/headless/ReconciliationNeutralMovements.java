package name.abuchen.portfolio.headless;

import static name.abuchen.portfolio.headless.ReconciliationModel.*;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import name.abuchen.portfolio.model.Client;
import name.abuchen.portfolio.model.CostMethod;
import name.abuchen.portfolio.model.Portfolio;
import name.abuchen.portfolio.model.Security;
import name.abuchen.portfolio.model.TaxesAndFees;
import name.abuchen.portfolio.money.CurrencyConverterImpl;
import name.abuchen.portfolio.money.ExchangeRateProviderFactory;
import name.abuchen.portfolio.money.Values;
import name.abuchen.portfolio.snapshot.PortfolioSnapshot;
import name.abuchen.portfolio.snapshot.filter.PortfolioClientFilter;
import name.abuchen.portfolio.snapshot.security.LazySecurityPerformanceSnapshot;
import name.abuchen.portfolio.util.Interval;

/**
 * PP models actual deliveries. A statement can also list technical movements
 * of the same position with carried cost. Recognize those rows without creating
 * a delivery that would replace the existing lots and their acquisition dates.
 */
@SuppressWarnings("nls")
final class ReconciliationNeutralMovements
{
    private record Position(Security security, LocalDate date, String currency) {}
    private record Row(int number, BigDecimal shares, BigDecimal price) {}

    private ReconciliationNeutralMovements()
    {
    }

    static List<RowResolution> covered(Client client, ReconciliationDocument file, String portfolioId)
    {
        if (portfolioId == null || file.csv() == null)
            return List.of();
        var csv = file.csv();
        var columns = new java.util.HashMap<String, Integer>();
        csv.fields().forEach(field -> columns.putIfAbsent(field.canonicalField(), field.columnIndex()));
        if (!columns.keySet().containsAll(List.of("bookingDate", "amount", "shares", "price"))
                        || !columns.containsKey("wkn") && !columns.containsKey("isin"))
            return List.of();

        var groups = new LinkedHashMap<Position, List<Row>>();
        for (int index = 0; index < csv.records().size(); index++)
        {
            if (csv.roles().get(index) != AutomaticCsvAnalyzer.Role.DATA)
                continue;
            var cells = csv.records().get(index).cells();
            var amount = CsvImportService.parseDecimal(cell(cells, columns, "amount"));
            var shares = CsvImportService.parseDecimal(cell(cells, columns, "shares"));
            var price = CsvImportService.parseDecimal(cell(cells, columns, "price"));
            var booking = CsvImportService.parseDate(cell(cells, columns, "bookingDate"));
            if (booking == null || amount == null || amount.signum() != 0 || shares == null || shares.signum() == 0
                            || !blankOrZero(cell(cells, columns, "tax")) || !blankOrZero(cell(cells, columns, "fee")))
                continue;
            String type = CsvTypeResolver.normalize(cell(cells, columns, "sourceType"));
            if (!type.isBlank() && !type.matches("DELIVERY_(?:INBOUND|OUTBOUND)|(?:TECHNICAL )?REBOOKING|UMBUCHUNG"))
                continue;

            String currency = cell(cells, columns, "currency").toUpperCase(java.util.Locale.ROOT);
            try
            {
                var security = StatementSecurityResolver.resolve(client, cell(cells, columns, "isin"),
                                cell(cells, columns, "wkn"), null, portfolioId, booking.toLocalDate());
                if (security == null)
                    continue;
                var position = new Position(security, booking.toLocalDate(),
                                currency.isBlank() ? security.getCurrencyCode() : currency);
                groups.computeIfAbsent(position, key -> new ArrayList<>())
                                .add(new Row(index + 1, shares, price));
            }
            catch (IllegalArgumentException e)
            {
                // The ordinary import reports conflicting identifiers on the original rows.
            }
        }

        var resolutions = new ArrayList<RowResolution>();
        Portfolio portfolio = ImportedItemSupport.portfolio(client, portfolioId);
        groups.forEach((position, rows) -> {
            if (rows.size() != 2)
                return;
            var outbound = rows.stream().filter(row -> row.shares.signum() < 0).findFirst().orElse(null);
            var inbound = rows.stream().filter(row -> row.shares.signum() > 0).findFirst().orElse(null);
            if (outbound != null && inbound != null && inbound.shares.compareTo(outbound.shares.negate()) == 0
                            && inbound.price != null && inbound.price.signum() > 0
                            && (outbound.price == null || outbound.price.signum() == 0 || outbound.price.compareTo(inbound.price) == 0)
                            && carriesCost(client, portfolio, position, inbound))
                resolutions.add(new RowResolution(List.of(new Source(file.id(), outbound.number),
                                new Source(file.id(), inbound.number)), "Carried acquisition cost and unchanged holding"));
        });
        return List.copyOf(resolutions);
    }

    private static boolean carriesCost(Client client, Portfolio portfolio, Position position, Row inbound)
    {
        if (portfolio.getReferenceAccount() == null || !Objects.equals(position.currency, position.security.getCurrencyCode()))
            return false;
        var date = position.date.minusDays(1);
        var converter = new CurrencyConverterImpl(new ExchangeRateProviderFactory(client), position.currency);
        var existing = PortfolioSnapshot.create(portfolio, converter, date).getPositionsBySecurity().get(position.security);
        if (existing == null || BigDecimal.valueOf(existing.getShares(), Values.Share.precision()).compareTo(inbound.shares) != 0)
            return false;
        if (portfolio.getTransactions().stream().anyMatch(tx -> position.security.equals(tx.getSecurity())
                        && position.date.equals(tx.getDateTime().toLocalDate())))
            return false;
        var filtered = new PortfolioClientFilter(portfolio).filter(client);
        var historyStart = portfolio.getTransactions().stream().map(tx -> tx.getDateTime().toLocalDate())
                        .min(LocalDate::compareTo).orElse(date);
        var record = LazySecurityPerformanceSnapshot.create(filtered, converter, Interval.of(historyStart.minusDays(1), date))
                        .getRecord(position.security).orElse(null);
        if (record == null)
            return false;
        var cost = record.getCost(CostMethod.FIFO, TaxesAndFees.INCLUDED);
        var reportedCost = inbound.shares.multiply(inbound.price).setScale(Values.Amount.precision(),
                        java.math.RoundingMode.HALF_UP);
        return reportedCost.compareTo(BigDecimal.valueOf(cost.getAmount(), Values.Amount.precision())) == 0;
    }

    private static boolean blankOrZero(String value)
    {
        if (value.isBlank())
            return true;
        var amount = CsvImportService.parseDecimal(value);
        return amount != null && amount.signum() == 0;
    }

    private static String cell(List<String> cells, Map<String, Integer> columns, String field)
    {
        Integer column = columns.get(field);
        return column == null || column >= cells.size() ? "" : cells.get(column).strip();
    }
}
