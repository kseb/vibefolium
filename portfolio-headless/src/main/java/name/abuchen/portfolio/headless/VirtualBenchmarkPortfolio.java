package name.abuchen.portfolio.headless;

import java.math.BigDecimal;
import java.math.MathContext;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.TreeMap;

import name.abuchen.portfolio.headless.ApiDtos.MoneyValue;
import name.abuchen.portfolio.headless.ApiDtos.Performance;
import name.abuchen.portfolio.model.AccountTransaction;
import name.abuchen.portfolio.model.Client;
import name.abuchen.portfolio.model.PortfolioTransaction;
import name.abuchen.portfolio.model.Security;
import name.abuchen.portfolio.model.Transaction;
import name.abuchen.portfolio.money.CurrencyConverter;
import name.abuchen.portfolio.money.ExchangeRateProviderFactory;
import name.abuchen.portfolio.money.Money;
import name.abuchen.portfolio.money.Quote;
import name.abuchen.portfolio.money.Values;
import name.abuchen.portfolio.snapshot.ClientSnapshot;
import name.abuchen.portfolio.snapshot.PerformanceIndex;
import name.abuchen.portfolio.util.Interval;

/**
 * PP's security benchmark compares returns. This extension replays the public
 * client index's daily net external flows as fractional purchases and sales.
 */
final class VirtualBenchmarkPortfolio
{
    enum Basis
    {
        SINCE_INCEPTION, PERIOD_START
    }

    enum Status
    {
        AVAILABLE, NO_CASH_FLOWS, MISSING_QUOTES, MISSING_FX, INSUFFICIENT_VALUE, NEGATIVE_START_VALUE
    }

    record Point(LocalDate date, MoneyValue actualValue, MoneyValue virtualValue)
    {
    }

    record Result(Status status, LocalDate issueDate, LocalDate lastQuoteDate, MoneyValue actualEndValue,
                    MoneyValue virtualEndValue, MoneyValue difference, List<Point> series)
    {
    }

    static Result calculate(Client client, Performance performance, PerformanceIndex period, Security benchmark,
                    ExchangeRateProviderFactory factory, CurrencyConverter converter, Basis basis)
    {
        LocalDate firstTransaction = performance.availableFrom();
        if (firstTransaction == null || firstTransaction.isAfter(performance.to()))
            return unavailable(Status.NO_CASH_FLOWS, null);

        String baseCurrency = client.getBaseCurrency();
        LocalDate start = performance.from();
        boolean seedAtStart = basis == Basis.PERIOD_START;
        long[] actualValues = period.getTotals();
        if (seedAtStart)
        {
            if (!firstTransaction.isAfter(start) && !openingValueConvertible(client, factory, converter, start))
                return unavailable(Status.MISSING_FX, start);
            if (actualValues[0] < 0)
                return unavailable(Status.NEGATIVE_START_VALUE, start);
        }

        var history = !seedAtStart && firstTransaction.isBefore(start)
                        ? PerformanceIndex.forClient(client, converter, Interval.of(firstTransaction, performance.to()),
                                        new ArrayList<>())
                        : period;
        long[] flows = history.getTransferals();
        var dates = history.getDates();
        // PP already includes every transaction on the reference day in its
        // opening valuation. Use that value in place of that day's cash flows.
        if (seedAtStart)
            flows[0] = actualValues[0];

        // PP may fall back to a 1:1 conversion. Check the external transactions
        // identified by ClientIndex before using its converted flow totals.
        var missingFx = client.getAllTransactions().stream().map(pair -> pair.getTransaction())
                        .filter(VirtualBenchmarkPortfolio::isExternalFlow).filter(t -> t.getAmount() != 0)
                        .filter(t -> !seedAtStart || t.getDateTime().toLocalDate().isAfter(start))
                        .filter(t -> !t.getDateTime().toLocalDate().isAfter(performance.to()))
                        .filter(t -> !PortfolioService.canConvert(factory, t.getCurrencyCode(), baseCurrency,
                                        t.getDateTime().toLocalDate()))
                        .map(t -> t.getDateTime().toLocalDate()).min(LocalDate::compareTo);
        if (missingFx.isPresent())
            return unavailable(Status.MISSING_FX, missingFx.get());

        var quotes = new TreeMap<LocalDate, Long>();
        benchmark.getPricesIncludingLatest().stream().filter(price -> price.getValue() > 0)
                        .forEach(price -> quotes.put(price.getDate(), price.getValue()));
        String quoteCurrency = benchmark.getCurrencyCode();
        var points = new ArrayList<Point>();
        BigDecimal shares = BigDecimal.ZERO;
        LocalDate lastQuoteDate = null;
        Money endValue = Money.of(baseCurrency, 0L);
        for (int i = 0; i < dates.length; i++)
        {
            LocalDate date = dates[i];
            endValue = Money.of(baseCurrency, 0L);
            if (flows[i] != 0 || shares.signum() != 0)
            {
                var quote = quotes.floorEntry(date);
                if (quote == null)
                    return unavailable(Status.MISSING_QUOTES, date);
                if (quoteCurrency == null || !PortfolioService.canConvert(factory, quoteCurrency, baseCurrency, date))
                    return unavailable(Status.MISSING_FX, date);
                lastQuoteDate = quote.getKey();
                var converted = converter.convert(date, Quote.of(quoteCurrency, quote.getValue()));
                if (converted.getAmount() <= 0)
                    return unavailable(Status.MISSING_FX, date);
                var unitPrice = BigDecimal.valueOf(converted.getAmount(), Values.Quote.precision());
                var value = shares.multiply(unitPrice);
                if (flows[i] != 0)
                {
                    value = value.add(BigDecimal.valueOf(flows[i], Values.Money.precision()));
                    if (minorUnits(value) < 0)
                        return unavailable(Status.INSUFFICIENT_VALUE, date);
                    value = value.max(BigDecimal.ZERO);
                    shares = value.divide(unitPrice, MathContext.DECIMAL128);
                }
                endValue = Money.of(baseCurrency, minorUnits(value));
            }
            if (!date.isBefore(start))
            {
                var actual = Money.of(baseCurrency, actualValues[points.size()]);
                points.add(new Point(date, PortfolioService.moneyValue(actual), PortfolioService.moneyValue(endValue)));
            }
        }
        if (lastQuoteDate == null)
            return unavailable(Status.NO_CASH_FLOWS, null);

        var actualEnd = Money.of(baseCurrency, actualValues[actualValues.length - 1]);
        return new Result(Status.AVAILABLE, null, lastQuoteDate, PortfolioService.moneyValue(actualEnd),
                        PortfolioService.moneyValue(endValue), PortfolioService.moneyValue(endValue.subtract(actualEnd)),
                        List.copyOf(points));
    }

    private static boolean openingValueConvertible(Client client, ExchangeRateProviderFactory factory,
                    CurrencyConverter converter, LocalDate start)
    {
        var snapshot = ClientSnapshot.create(client, converter, start);
        return java.util.stream.Stream.concat(snapshot.getAccounts().stream().map(account -> account.getUnconvertedFunds()),
                        snapshot.getJointPortfolio().getPositions().stream().map(position -> position.calculateValue()))
                        .allMatch(value -> value.isZero() || PortfolioService.canConvert(factory,
                                        value.getCurrencyCode(), client.getBaseCurrency(), start));
    }

    private static boolean isExternalFlow(Transaction transaction)
    {
        return switch (transaction)
        {
            case AccountTransaction account -> account.getType() == AccountTransaction.Type.DEPOSIT
                            || account.getType() == AccountTransaction.Type.REMOVAL;
            case PortfolioTransaction position -> position.getType() == PortfolioTransaction.Type.DELIVERY_INBOUND
                            || position.getType() == PortfolioTransaction.Type.DELIVERY_OUTBOUND;
            default -> false;
        };
    }

    private static long minorUnits(BigDecimal value)
    {
        return value.movePointRight(Values.Money.precision()).setScale(0, RoundingMode.HALF_UP).longValueExact();
    }

    private static Result unavailable(Status status, LocalDate date)
    {
        return new Result(status, date, null, null, null, null, List.of());
    }
}
