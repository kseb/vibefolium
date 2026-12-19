package name.abuchen.portfolio.headless;

import java.util.List;
import java.util.UUID;
import java.time.LocalDate;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import name.abuchen.portfolio.headless.ApiDtos.AccountInfo;
import name.abuchen.portfolio.headless.ApiDtos.ClientInfo;
import name.abuchen.portfolio.headless.ApiDtos.DatabaseImportResult;
import name.abuchen.portfolio.headless.ApiDtos.PortfolioImportSummary;
import name.abuchen.portfolio.headless.ApiDtos.PortfolioInfo;
import name.abuchen.portfolio.headless.ApiDtos.SecurityDetail;
import name.abuchen.portfolio.headless.ApiDtos.SecurityInfo;
import name.abuchen.portfolio.headless.ApiDtos.StoredSecurityPrice;
import name.abuchen.portfolio.headless.ApiDtos.TransactionPage;
import name.abuchen.portfolio.headless.ApiDtos.Overview;
import name.abuchen.portfolio.headless.ApiDtos.Performance;
import name.abuchen.portfolio.headless.ApiDtos.TaxonomyInfo;
import name.abuchen.portfolio.headless.ApiDtos.TaxonomyDetail;
import name.abuchen.portfolio.headless.ApiDtos.ClassificationDetail;
import name.abuchen.portfolio.headless.VirtualBenchmarkPortfolio.Basis;
import name.abuchen.portfolio.model.Client;
import name.abuchen.portfolio.snapshot.filter.PortfolioClientFilter;

@Service
class DatabaseWorkspaceService
{
    private final WorkspaceService workspaces;
    private final DatabasePortfolioRepository databasePortfolios;
    private final DatabaseTransactionRepository databaseTransactions;
    private final DatabaseClientReconstructionService reconstruction;
    private final AutomaticTaxonomyService automaticTaxonomies;
    private final ClassificationPersistenceService classifications;
    private final AutomaticClassificationService automaticClassifications;
    private final MarketDataDemandService marketData;
    private final WealthProjectionService wealthProjections;
    private final SecurityIdentityResolver securityIdentities;
    private final ExternalBenchmarkService externalBenchmarks;

    private record PerformanceKey(UUID workspaceId, long version, LocalDate from, LocalDate to,
                    String portfolioId, String benchmarkId, String benchmarkSymbol, long benchmarkRevision,
                    Basis benchmarkBasis) {}
    private record HistoryKey(UUID workspaceId, long version, LocalDate to, String portfolioId) {}
    // Filtered PP clients follow the reconstruction service's shared read-only contract.
    private record ScopeKey(UUID workspaceId, long version, String portfolioId, Client sourceClient) {}
    private record PreparedScope(Client client, LocalDate availableFrom) {}
    private final PerformanceResultCache<ScopeKey, PreparedScope> performanceScopes = new PerformanceResultCache<>(
                    8, java.time.Duration.ofMinutes(5), System::nanoTime);
    private record PreparedPerformance(Client client, Client sourceClient, long version, LocalDate start, LocalDate end,
                    boolean refreshing, ExternalBenchmarkService.Snapshot externalBenchmark) {}
    private final PerformanceResultCache<PerformanceKey, Performance> performanceResults = new PerformanceResultCache<>();
    private final PerformanceResultCache<HistoryKey, ApiDtos.PerformanceHistory> historyResults = new PerformanceResultCache<>();

    void evictPerformance(UUID workspaceId)
    {
        performanceScopes.evict(key -> key.workspaceId().equals(workspaceId));
        performanceResults.evict(key -> key.workspaceId().equals(workspaceId));
        historyResults.evict(key -> key.workspaceId().equals(workspaceId));
    }

    DatabaseWorkspaceService(WorkspaceService workspaces,
                    DatabasePortfolioRepository databasePortfolios, DatabaseTransactionRepository databaseTransactions,
                    DatabaseClientReconstructionService reconstruction, AutomaticTaxonomyService automaticTaxonomies,
                    ClassificationPersistenceService classifications, AutomaticClassificationService automaticClassifications,
                    MarketDataDemandService marketData, WealthProjectionService wealthProjections,
                    SecurityIdentityResolver securityIdentities, ExternalBenchmarkService externalBenchmarks)
    {
        this.workspaces = workspaces;
        this.databasePortfolios = databasePortfolios;
        this.databaseTransactions = databaseTransactions;
        this.reconstruction = reconstruction;
        this.automaticTaxonomies = automaticTaxonomies;
        this.classifications = classifications;
        this.automaticClassifications = automaticClassifications;
        this.marketData = marketData;
        this.wealthProjections = wealthProjections;
        this.securityIdentities = securityIdentities;
        this.externalBenchmarks = externalBenchmarks;
    }

    @Transactional
    DatabaseImportResult importClient(name.abuchen.portfolio.model.Client client, String name)
    {
        String workspaceName = validateName(name);
        UUID ownerId = WorkspaceService.currentUserId();
        Workspace workspace = workspaces.createDatabase(ownerId, workspaceName, validateCurrency(client.getBaseCurrency()));
        var report = databasePortfolios.importClient(workspace.id(), client);
        automaticTaxonomies.ensureStandardTaxonomies(workspace.id());
        classifications.ensureEligibility(workspace.id());
        var validation = new PortfolioImportSummary(client.getBaseCurrency(), client.getAccounts().size(),
                        client.getPortfolios().size(), client.getSecurities().size(), client.getTaxonomies().size());
        return new DatabaseImportResult(workspaces.dto(workspaces.getEntityForCurrentUser(workspace.id())), report,
                        validation);
    }

    @Transactional
    ApiDtos.WorkspaceInfo createEmpty(String name, String baseCurrency)
    {
        Workspace workspace = workspaces.createDatabase(WorkspaceService.currentUserId(), validateName(name),
                        validateCurrency(baseCurrency));
        automaticTaxonomies.ensureStandardTaxonomies(workspace.id());
        return workspaces.dto(workspaces.getEntityForCurrentUser(workspace.id()));
    }

    ClientInfo client(UUID workspaceId)
    {
        Workspace workspace = databaseWorkspace(workspaceId);
        return databasePortfolios.client(workspaceId, workspace.baseCurrency());
    }

    List<AccountInfo> accounts(UUID workspaceId)
    {
        databaseWorkspace(workspaceId);
        return databasePortfolios.accounts(workspaceId);
    }

    List<PortfolioInfo> portfolios(UUID workspaceId)
    {
        databaseWorkspace(workspaceId);
        return databasePortfolios.portfolios(workspaceId);
    }

    List<SecurityInfo> securities(UUID workspaceId)
    {
        databaseWorkspace(workspaceId);
        return databasePortfolios.securities(workspaceId);
    }

    ApiDtos.SecurityTablePage<SecurityInfo> securities(UUID workspaceId, SecurityTableQuery query)
    {
        databaseWorkspace(workspaceId);
        return databasePortfolios.securities(workspaceId, query);
    }

    ApiDtos.SecurityTablePage<ApiDtos.Holding> holdings(UUID workspaceId, SecurityTableQuery query)
    {
        return portfolioService(workspaceId).holdings(LocalDate.now(), query);
    }

    SecurityDetail security(UUID workspaceId, String securityId, String period)
    {
        securityId = securityIdentities.resolve(workspaceId, securityId).getPpExternalId();
        // Resolve the PP identity in the owned workspace before requesting any market data.
        var interval = portfolioService(workspaceId).securityInterval(securityId, period);
        marketData.ensureCurrent(workspaceId);
        marketData.ensureHistorical(workspaceId, interval.getStart(), interval.getEnd(),
                        MarketDataDemandReason.SECURITY_CHART_RANGE_MISSING, java.util.Set.of(securityId));
        // Market data may have committed a new revision; calculate only on the current reconstruction.
        return portfolioService(workspaceId).getSecurity(securityId, interval.getStart(), interval.getEnd());
    }

    List<ApiDtos.SecurityTransaction> securityTransactions(UUID workspaceId, String securityId, LocalDate from,
                    LocalDate to)
    {
        securityId = securityIdentities.resolve(workspaceId, securityId).getPpExternalId();
        return portfolioService(workspaceId).getSecurityTransactions(securityId, from, to);
    }

    List<StoredSecurityPrice> prices(UUID workspaceId, UUID securityId)
    {
        databaseWorkspace(workspaceId);
        return databasePortfolios.prices(workspaceId, securityId);
    }

    TransactionPage transactions(UUID workspaceId, LocalDate from, LocalDate to, String type, String securityId,
                    String accountId, String portfolioId, int page, int size)
    {
        return transactions(workspaceId, from, to, type, securityId, accountId, portfolioId, page, size, false,
                        TransactionSort.DATE, TransactionSort.Direction.DESC);
    }

    TransactionPage transactions(UUID workspaceId, LocalDate from, LocalDate to, String type, String securityId,
                    String accountId, String portfolioId, int page, int size, boolean incomeOnly, TransactionSort sort,
                    TransactionSort.Direction direction)
    {
        databaseWorkspace(workspaceId);
        return databaseTransactions.transactions(workspaceId, from, to, type, securityId, accountId, portfolioId,
                        page, size, incomeOnly, sort, direction);
    }

    Overview overview(UUID workspaceId, boolean includeHoldings)
    {
        databaseWorkspace(workspaceId);
        var marketDataStatus = marketData.ensureCurrent(workspaceId);
        databaseWorkspace(workspaceId);
        var current = reconstruction.reconstructCurrent(workspaceId);
        var overview = new PortfolioService(current.client()).getOverview(LocalDate.now(), includeHoldings);
        return new Overview(overview.valuationDate(), overview.baseCurrency(), overview.totalCurrentValue(),
                        overview.totalCashValue(), overview.totalSecuritiesValue(), overview.accounts(),
                        overview.portfolios(), overview.holdings(), marketDataStatus, current.dataVersion());
    }

    Performance performance(UUID workspaceId, LocalDate from, LocalDate to, String portfolioId)
    {
        return performance(workspaceId, from, to, portfolioId, null);
    }

    Performance performance(UUID workspaceId, LocalDate from, LocalDate to, String portfolioId, String benchmarkSecurityId)
    {
        return performance(workspaceId, from, to, portfolioId, benchmarkSecurityId, true);
    }

    Performance performance(UUID workspaceId, LocalDate from, LocalDate to, String portfolioId,
                    String benchmarkSecurityId, boolean includeHistory)
    {
        return performance(workspaceId, from, to, portfolioId, benchmarkSecurityId, null, includeHistory);
    }

    Performance performance(UUID workspaceId, LocalDate from, LocalDate to, String portfolioId,
                    String benchmarkSecurityId, String benchmarkSymbol, boolean includeHistory)
    {
        return performance(workspaceId, from, to, portfolioId, benchmarkSecurityId, benchmarkSymbol, includeHistory,
                        Basis.SINCE_INCEPTION);
    }

    Performance performance(UUID workspaceId, LocalDate from, LocalDate to, String portfolioId,
                    String benchmarkSecurityId, String benchmarkSymbol, boolean includeHistory, Basis benchmarkBasis)
    {
        String securityId = normalizedId(benchmarkSecurityId);
        String symbol = normalizedId(benchmarkSymbol) == null ? null
                        : ExternalBenchmarkService.normalizeSymbol(benchmarkSymbol);
        if (securityId != null && symbol != null)
            throw new IllegalArgumentException("Select a workspace benchmark or an external benchmark");
        var prepared = PerformanceTimings.measure("prepare", () -> //$NON-NLS-1$
                        preparePerformance(workspaceId, from, to, portfolioId, securityId, symbol, benchmarkBasis));
        var external = prepared.externalBenchmark();
        var key = new PerformanceKey(workspaceId, prepared.version(), prepared.start(), prepared.end(),
                        normalizedId(portfolioId), securityId, symbol, external == null ? 0 : external.revision(), benchmarkBasis);
        var result = performanceResults.get(key, () -> PerformanceTimings.measure("period", () -> {
            var calculation = PerformanceTimings.measure("period-index", () ->
                            new PortfolioService(prepared.client()).calculatePerformance(prepared.start(), prepared.end(), false));
            var benchmark = external != null ? external.security()
                            : securityId == null ? null : ImportedItemSupport.security(prepared.sourceClient(), securityId);
            return PerformanceAnalysis.enrich(prepared.client(), calculation.performance(), benchmark, calculation.index(),
                            benchmarkBasis)
                            .withDataVersion(prepared.version());
        }));
        if (external != null)
            result = result.withBenchmarkMarketData(external.marketData());
        return (includeHistory ? result.withHistory(cachedHistory(workspaceId, prepared, portfolioId)) : result)
                        .withMarketDataRefreshing(prepared.refreshing());
    }

    ExternalBenchmarkService.SearchResult searchBenchmarks(UUID workspaceId, String query)
    {
        databaseWorkspace(workspaceId);
        return externalBenchmarks.search(query);
    }

    ApiDtos.PerformanceHistory performanceHistory(UUID workspaceId, LocalDate to, String portfolioId)
    {
        var prepared = PerformanceTimings.measure("prepare", () -> //$NON-NLS-1$
                        preparePerformance(workspaceId, null, to, portfolioId, null, null, Basis.SINCE_INCEPTION));
        return cachedHistory(workspaceId, prepared, portfolioId).withMarketDataRefreshing(prepared.refreshing());
    }

    private ApiDtos.PerformanceHistory cachedHistory(UUID workspaceId, PreparedPerformance prepared, String portfolioId)
    {
        var key = new HistoryKey(workspaceId, prepared.version(), prepared.end(), normalizedId(portfolioId));
        return historyResults.get(key, () -> PerformanceTimings.measure("history", () ->
                        new PortfolioService(prepared.client()).getPerformanceHistory(prepared.end())
                                        .withDataVersion(prepared.version())));
    }

    private PreparedPerformance preparePerformance(UUID workspaceId, LocalDate from, LocalDate to,
                    String portfolioId, String benchmarkSecurityId, String benchmarkSymbol, Basis benchmarkBasis)
    {
        // Always authorize, including requests that will be served from a result cache.
        databaseWorkspace(workspaceId);
        LocalDate end = to != null ? to : LocalDate.now();
        LocalDate start = from != null ? from : end.minusYears(1);
        if (!start.isBefore(end))
            throw new IllegalArgumentException("Query parameter 'from' must be before 'to'"); //$NON-NLS-1$
        if (end.isAfter(LocalDate.now()))
            throw new IllegalArgumentException("Query parameter 'to' must not be in the future"); //$NON-NLS-1$
        if (!end.isBefore(LocalDate.now()))
            PerformanceTimings.measure("current-quotes", () -> marketData.ensureCurrent(workspaceId));
        var initial = PerformanceTimings.measure("reconstruction", () -> reconstruction.reconstructCurrent(workspaceId));
        var scope = preparedScope(workspaceId, initial, portfolioId);
        LocalDate availableFrom = scope.availableFrom();
        LocalDate historicalStart = availableFrom != null && availableFrom.minusDays(1).isBefore(start)
                        ? availableFrom.minusDays(1) : start;
        boolean refreshing = PerformanceTimings.measure("historical-quotes", () ->
                        marketData.requestHistorical(workspaceId, historicalStart, end, null));
        if (benchmarkSecurityId != null)
        {
            ImportedItemSupport.security(initial.client(), benchmarkSecurityId);
            LocalDate quoteStart = benchmarkQuoteStart(start, availableFrom, benchmarkBasis);
            refreshing |= PerformanceTimings.measure("benchmark-quotes", () ->
                            marketData.requestHistorical(workspaceId, quoteStart, end, java.util.Set.of(benchmarkSecurityId)));
        }
        databaseWorkspace(workspaceId);
        var current = PerformanceTimings.measure("reconstruction", () -> reconstruction.reconstructCurrent(workspaceId));
        if (current.dataVersion() != initial.dataVersion() || current.client() != initial.client())
            scope = preparedScope(workspaceId, current, portfolioId);
        ExternalBenchmarkService.Snapshot external = null;
        if (benchmarkSymbol != null)
        {
            LocalDate externalStart = benchmarkQuoteStart(start, scope.availableFrom(), benchmarkBasis);
            external = externalBenchmarks.request(benchmarkSymbol, externalStart, end);
            refreshing |= external.refreshing();
        }
        return new PreparedPerformance(scope.client(), current.client(), current.dataVersion(), start, end, refreshing,
                        external);
    }

    private static LocalDate benchmarkQuoteStart(LocalDate start, LocalDate firstTransaction, Basis basis)
    {
        // Include a preceding close for a non-trading start or cash-flow day.
        return (basis == Basis.SINCE_INCEPTION && firstTransaction != null && firstTransaction.isBefore(start)
                        ? firstTransaction : start).minusDays(7);
    }

    private PreparedScope preparedScope(UUID workspaceId, DatabaseClientReconstructionService.VersionedClient versioned,
                    String portfolioId)
    {
        var key = new ScopeKey(workspaceId, versioned.dataVersion(), normalizedId(portfolioId), versioned.client());
        return PerformanceTimings.measure("scope-lookup", () -> performanceScopes.get(key, () -> //$NON-NLS-1$
                        PerformanceTimings.measure("scope-build", () -> { //$NON-NLS-1$
                            Client scoped = performanceClient(versioned.client(), portfolioId);
                            LocalDate availableFrom = scoped.getAllTransactions().stream()
                                            .map(pair -> pair.getTransaction().getDateTime().toLocalDate())
                                            .min(LocalDate::compareTo).orElse(null);
                            return new PreparedScope(scoped, availableFrom);
                        })));
    }

    PerformanceResultCache.Diagnostics performanceScopeDiagnostics() { return performanceScopes.diagnostics(); }

    private static String normalizedId(String id) { return id == null || id.isBlank() ? null : id; }

    static Client performanceClient(Client client, String portfolioId)
    {
        if (portfolioId == null || portfolioId.isBlank())
            return client;

        var portfolio = client.getPortfolios().stream().filter(item -> portfolioId.equals(item.getUUID())).findFirst()
                        .orElseThrow(() -> new ResourceNotFoundException("Portfolio not found: " + portfolioId)); //$NON-NLS-1$
        return new PortfolioClientFilter(portfolio).filter(client);
    }

    @Transactional(readOnly = true)
    WealthProjectionService.Result wealthProjection(UUID workspaceId, WealthProjectionService.Request request)
    {
        databaseWorkspace(workspaceId);
        var client = reconstruction.reconstructCurrent(workspaceId).client();
        var portfolio = new PortfolioService(client);
        var overview = portfolio.getOverview();
        if (overview.totalCurrentValue() == null)
            throw new IllegalArgumentException(
                            "Current portfolio value is unavailable because one or more positions have missing prices or exchange rates");

        var performance = portfolio.getPerformance(null, overview.valuationDate());
        var inception = performance.sinceInception();
        WealthProjectionService.HistoricalPerformance history = inception == null ? null
                        : new WealthProjectionService.HistoricalPerformance(inception.cumulativeTtwror(),
                                        inception.annualizedTtwror(), inception.annualizedIrr(), inception.from(),
                                        inception.annualizationAvailable());
        var inputs = new WealthProjectionService.Inputs(overview.valuationDate(),
                        overview.totalCurrentValue().amount(), overview.baseCurrency(), history);
        return wealthProjections.project(inputs, request);
    }

    List<TaxonomyInfo> taxonomies(UUID workspaceId)
    {
        var taxonomies = taxonomyService(reconstructedClient(workspaceId)).getTaxonomies();
        var managed = databasePortfolios.managedTaxonomyIds(workspaceId);
        return taxonomies.stream().map(taxonomy -> taxonomy.withManaged(managed.contains(taxonomy.id()))).toList();
    }

    void deleteTaxonomy(UUID workspaceId, String taxonomyId, long expectedDataVersion)
    {
        databaseWorkspace(workspaceId);
        databasePortfolios.deleteTaxonomy(workspaceId, taxonomyId, expectedDataVersion);
    }

    TaxonomyDetail taxonomy(UUID workspaceId, String taxonomyId)
    {
        var versioned = taxonomyClient(workspaceId, taxonomyId);
        return taxonomyService(versioned.client()).getTaxonomy(taxonomyId)
                        .withDatabaseMetadata(versioned.dataVersion(),
                                        databasePortfolios.managedTaxonomyIds(workspaceId).contains(taxonomyId));
    }

    ApiDtos.RebalancePreview rebalancePreview(UUID workspaceId, String taxonomyId, ApiDtos.RebalancePreviewRequest request)
    {
        return taxonomyService(taxonomyClient(workspaceId, taxonomyId).client()).rebalancePreview(taxonomyId, request);
    }

    ClassificationDetail classification(UUID workspaceId, String taxonomyId, String classificationId)
    {
        return taxonomyService(taxonomyClient(workspaceId, taxonomyId).client()).getClassification(taxonomyId,
                        classificationId);
    }

    private DatabaseClientReconstructionService.VersionedClient taxonomyClient(UUID workspaceId, String taxonomyId)
    {
        databaseWorkspace(workspaceId);
        var versioned = reconstruction.reconstructCurrent(workspaceId);
        if (taxonomyService(versioned.client()).derivedView(taxonomyId) != null)
            return versioned;
        automaticClassifications.ensureFresh(workspaceId);
        return reconstruction.reconstructCurrent(workspaceId);
    }

    private TaxonomyService taxonomyService(name.abuchen.portfolio.model.Client client)
    {
        return new TaxonomyService(client, new name.abuchen.portfolio.money.ExchangeRateProviderFactory(client), true);
    }

    private PortfolioService portfolioService(UUID workspaceId)
    {
        databaseWorkspace(workspaceId);
        return new PortfolioService(reconstruction.reconstructCurrent(workspaceId).client());
    }

    private Workspace databaseWorkspace(UUID workspaceId)
    {
        Workspace workspace = workspaces.getEntityForCurrentUser(workspaceId);
        if (!"DATABASE".equals(workspace.storageMode())) //$NON-NLS-1$
            throw new IllegalArgumentException("Workspace is not database-backed: " + workspaceId); //$NON-NLS-1$
        return workspace;
    }

    name.abuchen.portfolio.model.Client reconstructedClient(UUID workspaceId)
    {
        databaseWorkspace(workspaceId);
        return reconstruction.reconstructCurrent(workspaceId).client();
    }

    private static String validateName(String name)
    {
        if (name == null || name.isBlank())
            throw new IllegalArgumentException("Workspace name is required"); //$NON-NLS-1$
        String value = name.strip();
        if (value.length() > 200)
            throw new IllegalArgumentException("Workspace name must not exceed 200 characters"); //$NON-NLS-1$
        return value;
    }

    private static String validateCurrency(String currency)
    {
        String value = currency == null ? "" : currency.strip().toUpperCase(java.util.Locale.ROOT); //$NON-NLS-1$
        if (!value.matches("[A-Z]{3}")) //$NON-NLS-1$
            throw new IllegalArgumentException("Base currency must be a three-letter ISO currency code"); //$NON-NLS-1$
        return value;
    }
}
