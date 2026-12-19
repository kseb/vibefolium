package name.abuchen.portfolio.headless;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import name.abuchen.portfolio.model.Client;
import name.abuchen.portfolio.model.Security;
import name.abuchen.portfolio.money.CurrencyConverterImpl;
import name.abuchen.portfolio.money.ExchangeRateProviderFactory;
import name.abuchen.portfolio.snapshot.PerformanceIndex;
import name.abuchen.portfolio.util.Interval;

/**
 * All return and risk series are computed through PP's public PerformanceIndex
 * API.
 */
final class PerformanceAnalysis
{
    record Point(LocalDate date, BigDecimal portfolio, BigDecimal benchmark) {
    }

    record DrawdownPoint(LocalDate date, BigDecimal drawdown) {
    }

    record Risk(BigDecimal maxDrawdown, LocalDate maxDrawdownFrom, LocalDate maxDrawdownTo, LocalDate maxDurationFrom,
                    LocalDate maxDurationTo, long maxDurationDays, BigDecimal volatility, List<DrawdownPoint> series) {
    }

    record Benchmark(String securityId, String name, LocalDate from, LocalDate to, boolean shortened, String status,
                    String message, List<Point> series, VirtualBenchmarkPortfolio.Result virtualPortfolio,
                    ExternalBenchmarkService.MarketData marketData) {
        Benchmark withMarketData(ExternalBenchmarkService.MarketData data)
        {
            return new Benchmark(securityId, name, from, to, shortened, status, message, series, virtualPortfolio, data);
        }
    }

    static ApiDtos.Performance enrich(Client client, ApiDtos.Performance performance, Security security)
    {
        var errors = new ArrayList<Exception>();
        var converter = new CurrencyConverterImpl(new ExchangeRateProviderFactory(client), client.getBaseCurrency());
        var interval = Interval.of(performance.from(), performance.to());
        var index = PerformanceIndex.forClient(client, converter, interval, errors);
        return enrich(client, performance, security, index);
    }

    static ApiDtos.Performance enrich(Client client, ApiDtos.Performance performance, Security security,
                    PerformanceIndex index)
    {
        return enrich(client, performance, security, index, VirtualBenchmarkPortfolio.Basis.SINCE_INCEPTION);
    }

    static ApiDtos.Performance enrich(Client client, ApiDtos.Performance performance, Security security,
                    PerformanceIndex index, VirtualBenchmarkPortfolio.Basis benchmarkBasis)
    {
        var errors = new ArrayList<Exception>();
        var factory = new ExchangeRateProviderFactory(client);
        var converter = new CurrencyConverterImpl(factory, client.getBaseCurrency());
        long riskStarted = System.nanoTime();
        Risk risk = null;
        if (performance.hasData())
        {
            var drawdown = index.getDrawdown();
            var max = drawdown.getIntervalOfMaxDrawdown();
            var duration = drawdown.getMaxDrawdownDuration();
            var values = drawdown.getMaxDrawdownSerie();
            var dates = index.getDates();
            var series = new ArrayList<DrawdownPoint>();
            for (int i = 0; i < values.length; i++)
                series.add(new DrawdownPoint(dates[i], ratio(values[i])));
            risk = new Risk(ratio(drawdown.getMaxDrawdown()), max.getStart(), max.getEnd(), duration.getStart(),
                            duration.getEnd(), duration.getDays(), ratio(index.getVolatility().getStandardDeviation()),
                            List.copyOf(series));
        }
        PerformanceTimings.record("risk", riskStarted);
        long benchmarkStarted = System.nanoTime();
        Benchmark benchmark = null;
        if (security != null)
        {
            var virtualPortfolio = VirtualBenchmarkPortfolio.calculate(client, performance, index, security, factory,
                            converter, benchmarkBasis);
            try
            {
                if (security.getPrices().isEmpty())
                    throw new IllegalArgumentException("No usable benchmark history");
                var prices = security.getPricesIncludingLatest().stream().filter(p -> p.getValue() > 0).toList();
                LocalDate first = prices.stream().map(p -> p.getDate()).min(LocalDate::compareTo)
                                .orElseThrow(() -> new IllegalArgumentException("No usable benchmark prices"));
                LocalDate last = prices.stream().map(p -> p.getDate()).max(LocalDate::compareTo).orElseThrow();
                LocalDate from = index.getFirstDataPoint().orElse(performance.from());
                if (from.isBefore(performance.from()))
                    from = performance.from();
                if (from.isBefore(first))
                    from = first;
                LocalDate to = performance.to().isAfter(last) ? last : performance.to();
                if (!performance.hasData() || !from.isBefore(to))
                    throw new IllegalArgumentException("No common benchmark history");
                var financial = new PortfolioService(client);
                LocalDate comparisonFrom = from;
                if (security.getCurrencyCode() != null && prices.stream()
                                .filter(p -> !p.getDate().isBefore(comparisonFrom) && !p.getDate().isAfter(to))
                                .anyMatch(p -> !financial.canConvert(name.abuchen.portfolio.money.Money
                                                .of(security.getCurrencyCode(), p.getValue()), p.getDate())))
                    throw new IllegalArgumentException("Benchmark currency conversion unavailable");
                var comparison = from.equals(performance.from()) && to.equals(performance.to()) ? index
                                : PerformanceIndex.forClient(client, converter, Interval.of(from, to), errors);
                var reference = PerformanceIndex.forSecurity(comparison, security);
                var dates = comparison.getDates();
                var own = comparison.getAccumulatedPercentage();
                var other = reference.getAccumulatedPercentage();
                var benchmarkDates = reference.getDates();
                var lookup = new java.util.HashMap<LocalDate, BigDecimal>();
                for (int i = 0; i < benchmarkDates.length; i++)
                {
                    if (!Double.isFinite(other[i]))
                        throw new IllegalArgumentException("Benchmark has incomplete price data");
                    lookup.put(benchmarkDates[i], ratio(other[i]));
                }
                var points = new ArrayList<Point>();
                for (int i = 0; i < dates.length; i++)
                    if (lookup.containsKey(dates[i]))
                        points.add(new Point(dates[i], ratio(own[i]), lookup.get(dates[i])));
                benchmark = new Benchmark(security.getUUID(), security.getName(), from, to,
                                !from.equals(performance.from()) || !to.equals(performance.to()), "AVAILABLE",
                                "Price comparison in base currency; no additional distribution reinvestment is modeled",
                                List.copyOf(points), virtualPortfolio, null);
            }
            catch (RuntimeException e)
            {
                benchmark = new Benchmark(security.getUUID(), security.getName(), null, null, false, "UNAVAILABLE",
                                e.getMessage() == null ? "Benchmark unavailable" : e.getMessage(), List.of(),
                                virtualPortfolio, null);
            }
        }
        if (security != null) PerformanceTimings.record("benchmark", benchmarkStarted);
        return new ApiDtos.Performance(performance.from(), performance.to(), performance.availableFrom(),
                        performance.baseCurrency(), performance.startValue(), performance.endValue(),
                        performance.absoluteChange(), performance.ttwror(), performance.irr(), performance.hasData(),
                        performance.timeSeries(), performance.warnings(), performance.annualReturns(),
                        performance.sinceInception(), risk, benchmark, performance.dataVersion());
    }

    private static BigDecimal ratio(double value)
    {
        return Double.isFinite(value) ? BigDecimal.valueOf(value) : null;
    }
}
