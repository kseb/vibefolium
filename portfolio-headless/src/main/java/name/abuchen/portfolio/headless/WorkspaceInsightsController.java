package name.abuchen.portfolio.headless;

import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import name.abuchen.portfolio.model.PortfolioTransaction;
import name.abuchen.portfolio.money.CurrencyConverterImpl;
import name.abuchen.portfolio.money.ExchangeRateProviderFactory;
import name.abuchen.portfolio.snapshot.ClientSnapshot;

@RestController
@RequestMapping("/api/workspaces/{workspaceId}")
class WorkspaceInsightsController
{
    record Issue(String code, String severity, String message, String entityName, String securityId, String taxonomyId,
                    String transactionId, Instant observedAt) {
    }

    record QualityReport(long dataVersion, Instant observedAt, int issueCount, ApiDtos.MarketDataSummary marketData,
                    List<Issue> issues, List<String> warnings, List<QuoteRefreshPause> pausedQuoteRefreshes) {
    }

    private final WorkspaceService workspaces;
    private final DatabaseClientReconstructionService reconstruction;
    private final MarketDataDemandService marketData;
    private final DatabasePortfolioRepository portfolios;

    WorkspaceInsightsController(WorkspaceService workspaces, DatabaseClientReconstructionService reconstruction,
                    MarketDataDemandService marketData, DatabasePortfolioRepository portfolios)
    {
        this.workspaces = workspaces;
        this.reconstruction = reconstruction;
        this.marketData = marketData;
        this.portfolios = portfolios;
    }

    @GetMapping("/income")
    IncomeService.Report income(@PathVariable("workspaceId") UUID workspaceId,
                    @RequestParam(name = "from", required = false) LocalDate from,
                    @RequestParam(name = "to", required = false) LocalDate to,
                    @RequestParam(name = "gross", defaultValue = "false") boolean gross,
                    @RequestParam(name = "accountId", required = false) String accountId,
                    @RequestParam(name = "securityId", required = false) String securityId,
                    @RequestParam(name = "type", required = false) String type)
    {
        workspaces.getEntityForCurrentUser(workspaceId);
        var snapshot = reconstruction.reconstructCurrent(workspaceId);
        return IncomeService.calculate(snapshot.client(), snapshot.dataVersion(), from, to, gross, accountId,
                        securityId, type);
    }

    @GetMapping("/data-quality")
    QualityReport quality(@PathVariable("workspaceId") UUID workspaceId)
    {
        workspaces.getEntityForCurrentUser(workspaceId);
        var pauses = portfolios.quoteRefreshPauses(workspaceId);
        var quotes = marketData.inspectCurrent(workspaceId, pauses.keySet());
        var snapshot = reconstruction.reconstructCurrent(workspaceId);
        var pausedQuoteRefreshes = pauses.values().stream()
                        .sorted(Comparator.comparing(QuoteRefreshPause::reviewOn, Comparator.nullsLast(Comparator.naturalOrder()))
                                        .thenComparing(QuoteRefreshPause::name).thenComparing(QuoteRefreshPause::securityId))
                        .toList();
        return report(snapshot.client(), snapshot.dataVersion(), quotes, Instant.now(), LocalDate.now(),
                        pausedQuoteRefreshes);
    }

    static QualityReport report(name.abuchen.portfolio.model.Client client, long version,
                    ApiDtos.MarketDataSummary quotes, Instant now, LocalDate date,
                    List<QuoteRefreshPause> pausedQuoteRefreshes)
    {
        var issues = new ArrayList<Issue>();
        var warnings = new ArrayList<String>();
        for (var quote : quotes.securities())
        {
            if (quote.status() == ApiDtos.MarketDataFreshness.FRESH)
                continue;
            var name = client.getSecurities().stream().filter(s -> s.getUUID().equals(quote.securityId()))
                            .map(s -> s.getName()).findFirst().orElse(quote.securityId());
            String code = switch (quote.status())
            {
                case MISSING -> "MISSING_PRICE";
                case STALE_REFRESHING -> "PRICE_REFRESHING";
                case STALE_PROVIDER_UNAVAILABLE -> quote.message() == null ? "STALE_PRICE" : "PROVIDER_UNAVAILABLE";
                default -> throw new IllegalStateException("Unexpected quote status");
            };
            String meaning = switch (code)
            {
                case "MISSING_PRICE" -> "Current holding has no recorded price";
                case "PRICE_REFRESHING" -> "Quote update is currently running";
                case "STALE_PRICE" -> "Latest recorded price is out of date under the market calendar";
                default -> quote.message();
            };
            issues.add(new Issue(code, quote.status() == ApiDtos.MarketDataFreshness.MISSING ? "ERROR" : "WARNING",
                            meaning, name, quote.securityId(), null, null, now));
        }
        var converter = new CurrencyConverterImpl(new ExchangeRateProviderFactory(client), client.getBaseCurrency());
        var valuation = ClientSnapshot.create(client, converter, date);
        var positions = valuation.getJointPortfolio().getPositions();
        for (var position : positions)
            if (position.getShares() < 0)
                issues.add(new Issue("NEGATIVE_HOLDING", "ERROR", "Current share quantity is negative",
                                position.getSecurity().getName(), position.getSecurity().getUUID(), null, null, now));
        var overview = new PortfolioService(client).getOverview();
        for (var holding : overview.holdings())
            if (holding.valueInBaseCurrency() == null)
                issues.add(new Issue("MISSING_FX", "ERROR", "Holding cannot be converted to base currency",
                                holding.name(), holding.securityId(), null, null, now));
        for (var account : overview.accounts())
            if (account.valueInBaseCurrency() == null)
                issues.add(new Issue("MISSING_FX", "ERROR", "Account cannot be converted to base currency",
                                account.name(), null, null, null, now));
        for (var pair : client.getAllTransactions())
            if (pair.getTransaction() instanceof PortfolioTransaction tx && tx.getAmount() != 0 && tx.getShares() == 0
                            && (tx.getType() == PortfolioTransaction.Type.BUY
                                            || tx.getType() == PortfolioTransaction.Type.SELL))
                issues.add(new Issue("ZERO_SHARES", "ERROR", "Buy/sell has an amount but zero shares",
                                tx.getSecurity() == null ? "Transaction" : tx.getSecurity().getName(),
                                tx.getSecurity() == null ? null : tx.getSecurity().getUUID(), null, tx.getUUID(), now));
        for (var taxonomy : client.getTaxonomies())
        {
            try
            {
                var allocation = new TaxonomyAllocation(client, taxonomy, valuation);
                for (var warning : allocation.warnings)
                    issues.add(new Issue("TAXONOMY_WEIGHT", "WARNING", warning, taxonomy.getName(), null,
                                    taxonomy.getId(), null, now));
                for (var position : positions)
                {
                    if (position.getShares() == 0)
                        continue;
                    boolean unassigned = allocation.unassigned.stream().anyMatch(
                                    c -> c.assignment().getInvestmentVehicle().equals(position.getSecurity()));
                    if (unassigned)
                        issues.add(new Issue("UNCLASSIFIED", "WARNING",
                                        "Holding is not fully classified in " + taxonomy.getName(),
                                        position.getSecurity().getName(), position.getSecurity().getUUID(),
                                        taxonomy.getId(), null, now));
                }
            }
            catch (IllegalArgumentException e)
            {
                warnings.add(taxonomy.getName() + ": " + e.getMessage());
            }
        }
        return new QualityReport(version, now, issues.size(), quotes, issues, warnings, pausedQuoteRefreshes);
    }
}
