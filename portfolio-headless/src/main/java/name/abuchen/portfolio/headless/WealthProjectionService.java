package name.abuchen.portfolio.headless;

import java.math.BigDecimal;
import java.math.MathContext;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.time.temporal.TemporalAdjusters;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.stereotype.Service;

import name.abuchen.portfolio.headless.ApiDtos.MoneyValue;

/** Deterministic, web-only future-value analysis. It never changes a PP client. */
@Service
public class WealthProjectionService
{
    private static final MathContext CALCULATION = new MathContext(24, RoundingMode.HALF_UP);
    private static final int MONEY_SCALE = 2;
    private static final List<BigDecimal> DEFAULT_MILESTONES = List.of(new BigDecimal("250000"),
                    new BigDecimal("500000"), new BigDecimal("750000"), new BigDecimal("1000000"));

    public enum ReturnMode
    {
        MANUAL, HISTORICAL_TTWROR
    }

    public record ScenarioRequest(String id, ReturnMode returnMode, BigDecimal annualReturn)
    {
    }

    public record Request(BigDecimal monthlyContribution, int horizonYears, BigDecimal annualInflation,
                    String primaryScenario, List<ScenarioRequest> scenarios, LocalDate targetDate)
    {
        public Request(BigDecimal monthlyContribution, int horizonYears, BigDecimal annualInflation,
                        String primaryScenario, List<ScenarioRequest> scenarios)
        {
            this(monthlyContribution, horizonYears, annualInflation, primaryScenario, scenarios, null);
        }
    }

    public record Inputs(LocalDate valuationDate, BigDecimal currentPortfolioValue, String workspaceCurrency,
                    HistoricalPerformance historicalPerformance)
    {
    }

    public record HistoricalPerformance(BigDecimal cumulativeTtwror, BigDecimal annualizedTtwror,
                    BigDecimal annualizedIrr, LocalDate historyStartDate, boolean annualizationAvailable)
    {
    }

    public record Result(LocalDate valuationDate, MoneyValue currentPortfolioValue, String workspaceCurrency,
                    HistoricalPerformance historicalPerformance, MoneyValue monthlyContribution,
                    BigDecimal annualInflation, int horizonYears, String primaryScenario,
                    List<ScenarioResult> scenarios, List<String> warnings)
    {
    }

    public record ScenarioResult(String id, ReturnMode returnMode, BigDecimal annualReturn, boolean available,
                    String unavailableReason, List<Point> points, List<Milestone> milestones)
    {
    }

    public record Point(LocalDate date, Integer year, MoneyValue nominalPortfolioValue,
                    MoneyValue inflationAdjustedPortfolioValue, MoneyValue currentPortfolioBase,
                    MoneyValue futureContributions, MoneyValue investmentGrowth)
    {
    }

    public record Milestone(MoneyValue amount, boolean alreadyReached, LocalDate crossingDate)
    {
    }

    public Result project(Inputs inputs, Request request)
    {
        validate(inputs, request);
        var results = new ArrayList<ScenarioResult>();
        for (ScenarioRequest scenario : request.scenarios())
        {
            BigDecimal annualReturn = scenario.returnMode() == ReturnMode.HISTORICAL_TTWROR
                            ? inputs.historicalPerformance() == null ? null
                                            : inputs.historicalPerformance().annualizedTtwror()
                            : scenario.annualReturn();
            if (scenario.returnMode() == ReturnMode.HISTORICAL_TTWROR && !historicalAvailable(inputs))
            {
                results.add(new ScenarioResult(scenario.id(), scenario.returnMode(), annualReturn, false,
                                "At least one year of history with an annualized TTWROR is required.", List.of(),
                                List.of()));
                continue;
            }
            validateRate(annualReturn, "annualReturn");
            results.add(calculate(inputs, request, scenario, annualReturn));
        }

        var warnings = results.stream().anyMatch(s -> s.returnMode() == ReturnMode.HISTORICAL_TTWROR && s.available())
                        ? List.of("Historical returns are not a forecast of future returns.") : List.<String>of();
        return new Result(inputs.valuationDate(), money(inputs.currentPortfolioValue(), inputs.workspaceCurrency()),
                        inputs.workspaceCurrency(), inputs.historicalPerformance(),
                        money(request.monthlyContribution(), inputs.workspaceCurrency()), request.annualInflation(),
                        request.horizonYears(), request.primaryScenario(), List.copyOf(results), warnings);
    }

    private ScenarioResult calculate(Inputs inputs, Request request, ScenarioRequest scenario,
                    BigDecimal annualReturn)
    {
        String currency = inputs.workspaceCurrency();
        BigDecimal monthlyReturn = effectiveMonthlyRate(annualReturn);
        BigDecimal monthlyInflation = request.annualInflation() == null ? BigDecimal.ZERO
                        : effectiveMonthlyRate(request.annualInflation());
        BigDecimal value = inputs.currentPortfolioValue();
        BigDecimal contributions = BigDecimal.ZERO;
        BigDecimal inflationFactor = BigDecimal.ONE;
        var points = new ArrayList<Point>();
        points.add(point(inputs.valuationDate(), 0, value, inputs.currentPortfolioValue(), contributions,
                        inflationFactor, currency));

        Map<BigDecimal, LocalDate> crossings = new LinkedHashMap<>();
        DEFAULT_MILESTONES.forEach(m -> crossings.put(m, inputs.currentPortfolioValue().compareTo(m) >= 0
                        ? inputs.valuationDate() : null));

        // PP provides the valuation, but no forward savings simulation. Preserve the legacy
        // full-month periods for year presets. Exact dates use actual calendar month ends.
        LocalDate start = inputs.valuationDate();
        boolean dated = request.targetDate() != null;
        LocalDate end = dated ? request.targetDate()
                        : start.plusYears(request.horizonYears()).with(TemporalAdjusters.lastDayOfMonth());
        LocalDate date = start;
        while (date.isBefore(end))
        {
            LocalDate previous = date;
            LocalDate monthEnd = dated ? previous.plusDays(1).with(TemporalAdjusters.lastDayOfMonth())
                            : previous.plusMonths(1).with(TemporalAdjusters.lastDayOfMonth());
            date = monthEnd.isAfter(end) ? end : monthEnd;
            double fraction = dated ? (double) ChronoUnit.DAYS.between(previous, date) / date.lengthOfMonth() : 1;
            value = value.multiply(periodFactor(monthlyReturn, fraction), CALCULATION);
            inflationFactor = inflationFactor.multiply(periodFactor(monthlyInflation, fraction), CALCULATION);
            if (date.equals(monthEnd))
            {
                value = value.add(request.monthlyContribution(), CALCULATION);
                contributions = contributions.add(request.monthlyContribution(), CALCULATION);
            }
            for (BigDecimal milestone : DEFAULT_MILESTONES)
                if (crossings.get(milestone) == null && value.compareTo(milestone) >= 0)
                    crossings.put(milestone, date);
            if (dated && date.equals(end))
                points.add(point(date, null, value, inputs.currentPortfolioValue(), contributions,
                                inflationFactor, currency));
            else if (date.getMonth() == start.getMonth() && date.getYear() > start.getYear())
                points.add(point(date, date.getYear() - start.getYear(), value, inputs.currentPortfolioValue(), contributions,
                                inflationFactor, currency));
        }

        List<Milestone> milestones = DEFAULT_MILESTONES.stream()
                        .map(amount -> new Milestone(money(amount, currency),
                                        inputs.currentPortfolioValue().compareTo(amount) >= 0, crossings.get(amount)))
                        .toList();
        return new ScenarioResult(scenario.id(), scenario.returnMode(), annualReturn, true, null,
                        List.copyOf(points), milestones);
    }

    private static Point point(LocalDate date, Integer year, BigDecimal nominal, BigDecimal base,
                    BigDecimal contributions, BigDecimal inflationFactor, String currency)
    {
        BigDecimal roundedNominal = rounded(nominal);
        BigDecimal roundedBase = rounded(base);
        BigDecimal roundedContributions = rounded(contributions);
        // Derive the displayed gain from displayed components so decomposition reconciles to cents.
        BigDecimal growth = roundedNominal.subtract(roundedBase).subtract(roundedContributions);
        BigDecimal real = nominal.divide(inflationFactor, CALCULATION);
        return new Point(date, year, money(roundedNominal, currency), money(real, currency),
                        money(roundedBase, currency), money(roundedContributions, currency), money(growth, currency));
    }

    private static BigDecimal periodFactor(BigDecimal rate, double fraction)
    {
        BigDecimal factor = BigDecimal.ONE.add(rate);
        return fraction == 1 ? factor : BigDecimal.valueOf(Math.pow(factor.doubleValue(), fraction));
    }

    static BigDecimal effectiveMonthlyRate(BigDecimal annualRate)
    {
        validateRate(annualRate, "annualRate");
        double result = Math.pow(BigDecimal.ONE.add(annualRate).doubleValue(), 1d / 12d) - 1d;
        if (!Double.isFinite(result))
            throw new IllegalArgumentException("annualRate is outside the supported calculation range");
        return BigDecimal.valueOf(result).round(CALCULATION);
    }

    private static void validate(Inputs inputs, Request request)
    {
        if (inputs == null || inputs.valuationDate() == null || inputs.workspaceCurrency() == null)
            throw new IllegalArgumentException("Current portfolio valuation is required");
        if (inputs.currentPortfolioValue() == null)
            throw new IllegalArgumentException("Current portfolio value is unavailable because one or more positions cannot be valued");
        if (request == null)
            throw new IllegalArgumentException("Projection request is required");
        if (request.monthlyContribution() == null || request.monthlyContribution().signum() < 0)
            throw new IllegalArgumentException("monthlyContribution must be zero or greater");
        if (request.targetDate() != null)
        {
            if (!request.targetDate().isAfter(inputs.valuationDate())
                            || request.targetDate().isAfter(inputs.valuationDate().plusYears(100)))
                throw new IllegalArgumentException("Select a future date within 100 years.");
        }
        else if (request.horizonYears() <= 0 || request.horizonYears() > 100)
            throw new IllegalArgumentException("horizonYears must be between 1 and 100");
        if (request.annualInflation() != null)
            validateRate(request.annualInflation(), "annualInflation");
        if (request.scenarios() == null || request.scenarios().isEmpty())
            throw new IllegalArgumentException("At least one scenario is required");
        if (request.primaryScenario() == null || request.primaryScenario().isBlank())
            throw new IllegalArgumentException("primaryScenario is required");
        var ids = new HashSet<String>();
        for (ScenarioRequest scenario : request.scenarios())
        {
            if (scenario == null || scenario.id() == null || scenario.id().isBlank() || scenario.returnMode() == null)
                throw new IllegalArgumentException("Every scenario requires an id and returnMode");
            if (!ids.add(scenario.id()))
                throw new IllegalArgumentException("Scenario ids must be unique");
            if (scenario.returnMode() == ReturnMode.MANUAL)
                validateRate(scenario.annualReturn(), "annualReturn");
        }
        if (!ids.contains(request.primaryScenario()))
            throw new IllegalArgumentException("primaryScenario must identify a requested scenario");
    }

    private static boolean historicalAvailable(Inputs inputs)
    {
        return inputs.historicalPerformance() != null && inputs.historicalPerformance().annualizationAvailable()
                        && inputs.historicalPerformance().annualizedTtwror() != null;
    }

    private static void validateRate(BigDecimal rate, String field)
    {
        if (rate == null || rate.compareTo(BigDecimal.ONE.negate()) <= 0)
            throw new IllegalArgumentException(field + " must be greater than -100%");
    }

    private static MoneyValue money(BigDecimal value, String currency)
    {
        return new MoneyValue(rounded(value), currency);
    }

    private static BigDecimal rounded(BigDecimal value)
    {
        return value.setScale(MONEY_SCALE, RoundingMode.HALF_UP);
    }
}
