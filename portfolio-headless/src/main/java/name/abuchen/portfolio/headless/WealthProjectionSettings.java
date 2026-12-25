package name.abuchen.portfolio.headless;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Map;

record WealthProjectionSettings(BigDecimal monthlyContribution, int horizonYears, boolean inflationEnabled,
                BigDecimal annualInflationPercent, String primaryScenario, boolean realChart,
                Map<String, Scenario> scenarios, LocalDate targetDate)
{
    record Scenario(boolean selected, BigDecimal annualReturnPercent)
    {
    }
}
