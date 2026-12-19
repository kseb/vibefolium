package name.abuchen.portfolio.headless;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.time.LocalDate;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.beans.factory.annotation.Autowired;

import name.abuchen.portfolio.headless.ApiDtos.WorkspaceInfo;
import name.abuchen.portfolio.headless.ApiDtos.*;
import name.abuchen.portfolio.headless.ClassificationApiDtos.*;

@RestController
@RequestMapping("/api/workspaces")
class WorkspaceController
{
    private final WorkspaceService workspaces;
    private final DatabaseWorkspaceService databaseWorkspaces;
    private final PortfolioFileImportService imports;
    private final PortfolioExportService exports;
    private final CsvImportService csvImports;
    private final CsvImportBatchService csvBatches;
    private final CsvImportProfileService csvProfiles;
    private final AutomaticClassificationService automaticClassifications;
    private final ClassificationPersistenceService classificationPersistence;
    private final WorkspaceArtifacts artifacts;
    private final ClassificationResearchService classificationResearch;

    WorkspaceController(WorkspaceService workspaces, DatabaseWorkspaceService databaseWorkspaces,
                    PortfolioFileImportService imports, PortfolioExportService exports)
    {
        this(workspaces, databaseWorkspaces, imports, exports, null, null, null, null, null, null, null);
    }

    @Autowired
    WorkspaceController(WorkspaceService workspaces, DatabaseWorkspaceService databaseWorkspaces,
                    PortfolioFileImportService imports, PortfolioExportService exports,
                    CsvImportService csvImports, CsvImportBatchService csvBatches,
                    CsvImportProfileService csvProfiles,
                    AutomaticClassificationService automaticClassifications,
                    ClassificationPersistenceService classificationPersistence, WorkspaceArtifacts artifacts,
                    ClassificationResearchService classificationResearch)
    {
        this.workspaces = workspaces;
        this.databaseWorkspaces = databaseWorkspaces;
        this.imports = imports;
        this.exports = exports;
        this.csvImports = csvImports;
        this.csvBatches = csvBatches;
        this.csvProfiles = csvProfiles;
        this.automaticClassifications = automaticClassifications;
        this.classificationPersistence = classificationPersistence;
        this.artifacts = artifacts;
        this.classificationResearch = classificationResearch;
    }

    @GetMapping
    List<WorkspaceInfo> list()
    {
        return workspaces.listForCurrentUser();
    }

    @GetMapping("/{workspaceId}")
    WorkspaceInfo get(@PathVariable("workspaceId") UUID workspaceId)
    {
        return workspaces.getForCurrentUser(workspaceId);
    }

    @PostMapping("/{workspaceId}/open")
    WorkspaceInfo open(@PathVariable("workspaceId") UUID workspaceId)
    {
        return workspaces.markOpenedForCurrentUser(workspaceId);
    }

    @DeleteMapping("/{workspaceId}")
    ResponseEntity<Void> delete(@PathVariable("workspaceId") UUID workspaceId) throws IOException
    {
        workspaces.getEntityForCurrentUser(workspaceId);
        var ids = Set.of(workspaceId);
        artifacts.delete(ids);
        workspaces.deleteForCurrentUser(workspaceId);
        artifacts.invalidate(ids);
        return ResponseEntity.noContent().build();
    }

    @PostMapping
    WorkspaceInfo create(@RequestBody CreateWorkspaceRequest request)
    {
        return databaseWorkspaces.createEmpty(request.name(), request.baseCurrency());
    }

    @PostMapping(value = "/imports", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    DatabaseImportResult importPortfolio(@RequestPart("file") MultipartFile file,
                    @RequestParam(name = "name", required = false) String name,
                    @RequestParam(name = "password", required = false) String password)
    {
        String workspaceName = name == null || name.isBlank() ? defaultName(file.getOriginalFilename()) : name;
        return databaseWorkspaces.importClient(imports.load(file, password), workspaceName);
    }

    @GetMapping("/{workspaceId}/export")
    ResponseEntity<byte[]> export(@PathVariable("workspaceId") UUID workspaceId)
    {
        Workspace workspace = workspaces.getEntityForCurrentUser(workspaceId);
        var exported = exports.export(workspace.name(), databaseWorkspaces.reconstructedClient(workspaceId));
        return ResponseEntity.ok()
                        .header(HttpHeaders.CONTENT_DISPOSITION,
                                        ContentDisposition.attachment().filename(exported.fileName()).build().toString())
                        .header("X-Portfolio-Export-Validated", "true") //$NON-NLS-1$ //$NON-NLS-2$
                        .header("X-Portfolio-Export-Accounts", Integer.toString(exported.validation().accounts())) //$NON-NLS-1$
                        .contentType(MediaType.APPLICATION_XML).contentLength(exported.content().length)
                        .body(exported.content());
    }

    @GetMapping("/{workspaceId}/client")
    ClientInfo client(@PathVariable("workspaceId") UUID workspaceId) { return databaseWorkspaces.client(workspaceId); }

    @GetMapping("/{workspaceId}/accounts")
    List<AccountInfo> accounts(@PathVariable("workspaceId") UUID workspaceId) { return databaseWorkspaces.accounts(workspaceId); }

    @GetMapping("/{workspaceId}/portfolios")
    List<PortfolioInfo> portfolios(@PathVariable("workspaceId") UUID workspaceId) { return databaseWorkspaces.portfolios(workspaceId); }

    @GetMapping("/{workspaceId}/securities")
    List<SecurityInfo> securities(@PathVariable("workspaceId") UUID workspaceId) { return databaseWorkspaces.securities(workspaceId); }

    @GetMapping("/{workspaceId}/security-list")
    ApiDtos.SecurityTablePage<SecurityInfo> securitiesPage(@PathVariable("workspaceId") UUID workspaceId,
                    @RequestParam(name = "q", defaultValue = "") String search,
                    @RequestParam(name = "page", defaultValue = "0") int page,
                    @RequestParam(name = "size", defaultValue = "25") int size,
                    @RequestParam(name = "sort", defaultValue = "NAME") SecurityTableQuery.Sort sort,
                    @RequestParam(name = "direction", defaultValue = "ASC") TransactionSort.Direction direction)
    {
        return databaseWorkspaces.securities(workspaceId, new SecurityTableQuery(search, page, size, sort, direction));
    }

    @GetMapping("/{workspaceId}/holdings")
    ApiDtos.SecurityTablePage<ApiDtos.Holding> holdings(@PathVariable("workspaceId") UUID workspaceId,
                    @RequestParam(name = "q", defaultValue = "") String search,
                    @RequestParam(name = "page", defaultValue = "0") int page,
                    @RequestParam(name = "size", defaultValue = "25") int size,
                    @RequestParam(name = "sort", defaultValue = "NAME") SecurityTableQuery.Sort sort,
                    @RequestParam(name = "direction", defaultValue = "ASC") TransactionSort.Direction direction)
    {
        return databaseWorkspaces.holdings(workspaceId, new SecurityTableQuery(search, page, size, sort, direction));
    }

    @GetMapping("/{workspaceId}/securities/{securityId}")
    SecurityDetail security(@PathVariable("workspaceId") UUID workspaceId, @PathVariable("securityId") String securityId,
                    @RequestParam(name = "period", defaultValue = "1Y") String period)
    { return databaseWorkspaces.security(workspaceId, securityId, period); }

    @GetMapping("/{workspaceId}/securities/{securityId}/transactions")
    List<ApiDtos.SecurityTransaction> securityTransactions(@PathVariable("workspaceId") UUID workspaceId,
                    @PathVariable("securityId") String securityId,
                    @RequestParam(name = "from", required = false) LocalDate from,
                    @RequestParam(name = "to", required = false) LocalDate to)
    { return databaseWorkspaces.securityTransactions(workspaceId, securityId, from, to); }

    @GetMapping("/{workspaceId}/securities/{securityId}/prices")
    List<StoredSecurityPrice> prices(@PathVariable("workspaceId") UUID workspaceId, @PathVariable("securityId") UUID securityId)
    { return databaseWorkspaces.prices(workspaceId, securityId); }

    @GetMapping("/{workspaceId}/transactions")
    TransactionPage transactions(@PathVariable("workspaceId") UUID workspaceId,
                    @RequestParam(name = "from", required = false) LocalDate from,
                    @RequestParam(name = "to", required = false) LocalDate to,
                    @RequestParam(name = "type", required = false) String type,
                    @RequestParam(name = "securityId", required = false) String securityId,
                    @RequestParam(name = "accountId", required = false) String accountId,
                    @RequestParam(name = "portfolioId", required = false) String portfolioId,
                    @RequestParam(name = "page", defaultValue = "0") int page,
                    @RequestParam(name = "size", defaultValue = "50") int size,
                    @RequestParam(name = "incomeOnly", defaultValue = "false") boolean incomeOnly,
                    @RequestParam(name = "sort", defaultValue = "DATE") TransactionSort sort,
                    @RequestParam(name = "direction", defaultValue = "DESC") TransactionSort.Direction direction)
    {
        return databaseWorkspaces.transactions(workspaceId, from, to, type, securityId, accountId, portfolioId,
                        page, size, incomeOnly, sort, direction);
    }

    @GetMapping("/{workspaceId}/overview")
    Overview overview(@PathVariable("workspaceId") UUID workspaceId,
                    @RequestParam(name = "includeHoldings", defaultValue = "true") boolean includeHoldings)
    {
        return databaseWorkspaces.overview(workspaceId, includeHoldings);
    }

    @GetMapping("/{workspaceId}/performance")
    Performance performance(@PathVariable("workspaceId") UUID workspaceId,
                    @RequestParam(name = "from", required = false) LocalDate from,
                    @RequestParam(name = "to", required = false) LocalDate to,
                    @RequestParam(name = "portfolioId", required = false) String portfolioId,
                    @RequestParam(name = "benchmarkSecurityId", required = false) String benchmarkSecurityId,
                    @RequestParam(name = "benchmarkSymbol", required = false) String benchmarkSymbol,
                    @RequestParam(name = "includeHistory", defaultValue = "true") boolean includeHistory,
                    @RequestParam(name = "benchmarkBasis", defaultValue = "SINCE_INCEPTION")
                    VirtualBenchmarkPortfolio.Basis benchmarkBasis)
    {
        return databaseWorkspaces.performance(workspaceId, from, to, portfolioId, benchmarkSecurityId, benchmarkSymbol,
                        includeHistory, benchmarkBasis);
    }

    @GetMapping("/{workspaceId}/benchmarks/search")
    ExternalBenchmarkService.SearchResult searchBenchmarks(@PathVariable("workspaceId") UUID workspaceId,
                    @RequestParam("q") String query)
    {
        return databaseWorkspaces.searchBenchmarks(workspaceId, query);
    }

    @GetMapping("/{workspaceId}/performance-history")
    ApiDtos.PerformanceHistory performanceHistory(@PathVariable("workspaceId") UUID workspaceId,
                    @RequestParam(name = "to", required = false) LocalDate to,
                    @RequestParam(name = "portfolioId", required = false) String portfolioId)
    {
        return databaseWorkspaces.performanceHistory(workspaceId, to, portfolioId);
    }

    @PostMapping("/{workspaceId}/wealth-projection")
    WealthProjectionService.Result wealthProjection(@PathVariable("workspaceId") UUID workspaceId,
                    @RequestBody WealthProjectionService.Request request)
    {
        return databaseWorkspaces.wealthProjection(workspaceId, request);
    }

    @GetMapping("/{workspaceId}/wealth-projection/settings") //$NON-NLS-1$
    ResponseEntity<WealthProjectionSettings> wealthProjectionSettings(@PathVariable("workspaceId") UUID workspaceId) //$NON-NLS-1$
    {
        return workspaces.wealthProjectionSettings(workspaceId).map(ResponseEntity::ok)
                        .orElseGet(() -> ResponseEntity.noContent().build());
    }

    @PutMapping("/{workspaceId}/wealth-projection/settings") //$NON-NLS-1$
    ResponseEntity<Void> saveWealthProjectionSettings(@PathVariable("workspaceId") UUID workspaceId, //$NON-NLS-1$
                    @RequestBody WealthProjectionSettings settings)
    {
        workspaces.saveWealthProjectionSettings(workspaceId, settings);
        return ResponseEntity.noContent().build();
    }

    @GetMapping("/{workspaceId}/taxonomies")
    List<TaxonomyInfo> taxonomies(@PathVariable("workspaceId") UUID workspaceId)
    {
        return databaseWorkspaces.taxonomies(workspaceId);
    }

    @GetMapping("/{workspaceId}/taxonomies/{taxonomyId}")
    TaxonomyDetail taxonomy(@PathVariable("workspaceId") UUID workspaceId,
                    @PathVariable("taxonomyId") String taxonomyId)
    {
        return databaseWorkspaces.taxonomy(workspaceId, taxonomyId);
    }

    @DeleteMapping("/{workspaceId}/taxonomies/{taxonomyId}") //$NON-NLS-1$
    ResponseEntity<Void> deleteTaxonomy(@PathVariable("workspaceId") UUID workspaceId,
                    @PathVariable("taxonomyId") String taxonomyId, @RequestParam("expectedDataVersion") long expectedDataVersion)
    {
        databaseWorkspaces.deleteTaxonomy(workspaceId, taxonomyId, expectedDataVersion);
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/{workspaceId}/taxonomies/{taxonomyId}/rebalance-preview")
    RebalancePreview rebalancePreview(@PathVariable("workspaceId") UUID workspaceId,
                    @PathVariable("taxonomyId") String taxonomyId, @RequestBody RebalancePreviewRequest request)
    {
        return databaseWorkspaces.rebalancePreview(workspaceId, taxonomyId, request);
    }

    @GetMapping("/{workspaceId}/taxonomies/{taxonomyId}/classifications/{classificationId}")
    ClassificationDetail classification(@PathVariable("workspaceId") UUID workspaceId,
                    @PathVariable("taxonomyId") String taxonomyId,
                    @PathVariable("classificationId") String classificationId)
    {
        return databaseWorkspaces.classification(workspaceId, taxonomyId, classificationId);
    }

    @GetMapping("/{workspaceId}/securities/{securityId}/classifications")
    SecurityClassifications securityClassifications(@PathVariable("workspaceId") UUID workspaceId,
                    @PathVariable("securityId") UUID securityId)
    {
        workspaces.getEntityForCurrentUser(workspaceId);
        automaticClassifications.ensureFresh(workspaceId, securityId);
        return classificationResearch.withDisclosure(workspaceId, classificationPersistence.details(workspaceId, securityId));
    }

    @PostMapping("/{workspaceId}/securities/{securityId}/classifications/ai-research") //$NON-NLS-1$
    ResearchPreview researchClassifications(@PathVariable("workspaceId") UUID workspaceId,
                    @PathVariable("securityId") UUID securityId, @RequestBody ResearchRequest request)
    {
        var workspace = workspaces.getEntityForCurrentUser(workspaceId);
        return classificationResearch.preview(workspace.ownerUserId(), workspaceId, securityId,
                        new ResearchDisclosure(request.recipient(), request.identifiers()), request.taxonomyKey());
    }

    @PostMapping("/{workspaceId}/securities/{securityId}/classifications/ai-research/apply") //$NON-NLS-1$
    SecurityClassifications applyResearchClassifications(@PathVariable("workspaceId") UUID workspaceId,
                    @PathVariable("securityId") UUID securityId, @RequestBody ResearchApplyRequest request)
    {
        var workspace = workspaces.getEntityForCurrentUser(workspaceId);
        return classificationResearch.apply(workspace.ownerUserId(), workspaceId, securityId, request.token());
    }

    @ExceptionHandler(ClassificationResearchService.RequestError.class)
    ResponseEntity<ApiError> classificationResearchError(ClassificationResearchService.RequestError error)
    {
        return ResponseEntity.status(error.getStatusCode())
                        .body(new ApiError("CLASSIFICATION_RESEARCH_FAILED", error.getReason(), null, Map.of())); //$NON-NLS-1$
    }

    @GetMapping("/{workspaceId}/classifications/coverage")
    ClassificationCoverage classificationCoverage(@PathVariable("workspaceId") UUID workspaceId)
    {
        workspaces.getEntityForCurrentUser(workspaceId);
        automaticClassifications.ensureFresh(workspaceId);
        return classificationPersistence.coverage(workspaceId);
    }

    @PostMapping("/{workspaceId}/securities/{securityId}/classifications/apply")
    SecurityClassifications applyClassificationProposals(@PathVariable("workspaceId") UUID workspaceId,
                    @PathVariable("securityId") UUID securityId)
    {
        workspaces.getEntityForCurrentUser(workspaceId);
        classificationPersistence.applyProposals(workspaceId, securityId);
        return classificationResearch.withDisclosure(workspaceId, classificationPersistence.details(workspaceId, securityId));
    }

    @PutMapping("/{workspaceId}/securities/{securityId}/classifications/{taxonomyKey}")
    SecurityClassifications updateSecurityClassification(@PathVariable("workspaceId") UUID workspaceId,
                    @PathVariable("securityId") UUID securityId, @PathVariable("taxonomyKey") String taxonomyKey,
                    @RequestBody ManualClassificationRequest request)
    {
        workspaces.getEntityForCurrentUser(workspaceId);
        classificationPersistence.setManual(workspaceId, securityId, taxonomyKey, request);
        return classificationResearch.withDisclosure(workspaceId, classificationPersistence.details(workspaceId, securityId));
    }

    @PostMapping(value = "/{workspaceId}/imports/csv", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    CsvImportPreview uploadCsv(@PathVariable("workspaceId") UUID workspaceId,
                    @RequestPart("file") MultipartFile file)
    {
        return csvProfiles.uploadAndDetect(workspaceId.toString(), file);
    }

    @PutMapping("/{workspaceId}/imports/csv/{sessionId}/mapping")
    CsvImportPreview updateCsv(@PathVariable("workspaceId") UUID workspaceId,
                    @PathVariable("sessionId") String sessionId, @RequestBody CsvMappingRequest request)
    {
        return csvImports.updateMapping(workspaceId.toString(), sessionId, request);
    }

    @PostMapping("/{workspaceId}/imports/csv/{sessionId}/accounts")
    CsvImportPreview createCsvAccount(@PathVariable("workspaceId") UUID workspaceId,
                    @PathVariable("sessionId") String sessionId, @RequestBody CsvCreateAccountRequest request)
    {
        return csvImports.createAccount(workspaceId.toString(), sessionId, request);
    }

    @PostMapping("/{workspaceId}/imports/csv/{sessionId}/portfolios")
    CsvImportPreview createCsvPortfolio(@PathVariable("workspaceId") UUID workspaceId,
                    @PathVariable("sessionId") String sessionId, @RequestBody CsvCreatePortfolioRequest request)
    {
        return csvImports.createPortfolio(workspaceId.toString(), sessionId, request);
    }

    @PostMapping("/{workspaceId}/imports/csv/{sessionId}/profile/{profileId}")
    CsvImportPreview applyCsvProfile(@PathVariable("workspaceId") UUID workspaceId,
                    @PathVariable("sessionId") String sessionId, @PathVariable("profileId") String profileId)
    {
        return csvImports.applyProfileManually(workspaceId.toString(), sessionId,
                        csvProfiles.profileForApply(workspaceId.toString(), profileId));
    }

    @PostMapping("/{workspaceId}/imports/csv/{sessionId}/confirm")
    CsvImportResult confirmCsv(@PathVariable("workspaceId") UUID workspaceId,
                    @PathVariable("sessionId") String sessionId)
    {
        return csvImports.confirm(workspaceId.toString(), sessionId);
    }

    @DeleteMapping("/{workspaceId}/imports/csv/{sessionId}")
    void cancelCsv(@PathVariable("workspaceId") UUID workspaceId, @PathVariable("sessionId") String sessionId)
    {
        csvImports.cancel(workspaceId.toString(), sessionId);
    }

    @GetMapping("/{workspaceId}/import-profiles/csv")
    List<CsvImportProfile> profiles(@PathVariable("workspaceId") UUID workspaceId)
    {
        return csvProfiles.list(workspaceId.toString());
    }

    @PostMapping("/{workspaceId}/import-profiles/csv")
    CsvImportProfile createProfile(@PathVariable("workspaceId") UUID workspaceId,
                    @RequestBody CsvProfileCreateRequest request)
    {
        return csvProfiles.createFromSession(workspaceId.toString(), request.name(), request.importSessionId());
    }

    @PutMapping("/{workspaceId}/import-profiles/csv/{profileId}")
    CsvImportProfile updateProfile(@PathVariable("workspaceId") UUID workspaceId,
                    @PathVariable("profileId") String profileId, @RequestBody CsvProfileUpdateRequest request)
    {
        return csvProfiles.update(workspaceId.toString(), profileId, request);
    }

    @PutMapping("/{workspaceId}/import-profiles/csv/{profileId}/from-session/{sessionId}")
    CsvImportProfile updateProfileFromSession(@PathVariable("workspaceId") UUID workspaceId,
                    @PathVariable("profileId") String profileId, @PathVariable("sessionId") String sessionId,
                    @RequestParam(name = "name", required = false) String name)
    {
        return csvProfiles.updateFromSession(workspaceId.toString(), profileId, name, sessionId);
    }

    @DeleteMapping("/{workspaceId}/import-profiles/csv/{profileId}")
    void deleteProfile(@PathVariable("workspaceId") UUID workspaceId,
                    @PathVariable("profileId") String profileId)
    {
        csvProfiles.delete(workspaceId.toString(), profileId);
    }

    @PostMapping("/{workspaceId}/imports/csv/batches")
    CsvBatchPreview createCsvBatch(@PathVariable("workspaceId") UUID workspaceId)
    {
        return csvBatches.create(workspaceId.toString());
    }

    @PostMapping(value = "/{workspaceId}/imports/csv/batches/{batchId}/files",
                    consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    CsvBatchPreview addCsvBatchFile(@PathVariable("workspaceId") UUID workspaceId,
                    @PathVariable("batchId") String batchId, @RequestPart("file") MultipartFile file,
                    @RequestParam(name = "accountId", required = false) String accountId,
                    @RequestParam(name = "portfolioId", required = false) String portfolioId)
    {
        return csvBatches.addFile(workspaceId.toString(), batchId, file, accountId, portfolioId);
    }

    @PostMapping("/{workspaceId}/imports/csv/batches/{batchId}/accounts")
    CsvBatchPreview createBatchAccount(@PathVariable("workspaceId") UUID workspaceId,
                    @PathVariable("batchId") String batchId, @RequestBody CsvCreateAccountRequest request)
    {
        return csvBatches.createAccount(workspaceId.toString(), batchId, request);
    }

    @PostMapping("/{workspaceId}/imports/csv/batches/{batchId}/portfolios")
    CsvBatchPreview createBatchPortfolio(@PathVariable("workspaceId") UUID workspaceId,
                    @PathVariable("batchId") String batchId, @RequestBody CsvCreatePortfolioRequest request)
    {
        return csvBatches.createPortfolio(workspaceId.toString(), batchId, request);
    }

    @PutMapping("/{workspaceId}/imports/csv/batches/{batchId}/files/{sessionId}/mapping")
    CsvBatchPreview updateBatchFile(@PathVariable("workspaceId") UUID workspaceId,
                    @PathVariable("batchId") String batchId, @PathVariable("sessionId") String sessionId,
                    @RequestBody CsvMappingRequest request)
    {
        return csvBatches.updateFile(workspaceId.toString(), batchId, sessionId, request);
    }

    @PostMapping("/{workspaceId}/imports/csv/batches/{batchId}/files/{sessionId}/profile/{profileId}")
    CsvBatchPreview applyBatchProfile(@PathVariable("workspaceId") UUID workspaceId,
                    @PathVariable("batchId") String batchId, @PathVariable("sessionId") String sessionId,
                    @PathVariable("profileId") String profileId)
    {
        return csvBatches.applyProfile(workspaceId.toString(), batchId, sessionId,
                        csvProfiles.profileForApply(workspaceId.toString(), profileId));
    }

    @DeleteMapping("/{workspaceId}/imports/csv/batches/{batchId}/files/{sessionId}")
    CsvBatchPreview removeBatchFile(@PathVariable("workspaceId") UUID workspaceId,
                    @PathVariable("batchId") String batchId, @PathVariable("sessionId") String sessionId)
    {
        return csvBatches.removeFile(workspaceId.toString(), batchId, sessionId);
    }

    @PostMapping("/{workspaceId}/imports/csv/batches/{batchId}/analyze")
    CsvBatchPreview analyzeBatch(@PathVariable("workspaceId") UUID workspaceId,
                    @PathVariable("batchId") String batchId, @RequestBody(required = false) CsvBatchAnalyzeRequest request)
    {
        return csvBatches.analyze(workspaceId.toString(), batchId, request);
    }

    @PutMapping("/{workspaceId}/imports/csv/batches/{batchId}/transfers/{candidateId}")
    CsvBatchPreview decideTransfer(@PathVariable("workspaceId") UUID workspaceId,
                    @PathVariable("batchId") String batchId, @PathVariable("candidateId") String candidateId,
                    @RequestBody CsvBatchDecisionRequest request)
    {
        return csvBatches.decide(workspaceId.toString(), batchId, candidateId, request);
    }

    @PostMapping("/{workspaceId}/imports/csv/batches/{batchId}/confirm")
    CsvBatchResult confirmBatch(@PathVariable("workspaceId") UUID workspaceId,
                    @PathVariable("batchId") String batchId)
    {
        return csvBatches.confirm(workspaceId.toString(), batchId);
    }

    @DeleteMapping("/{workspaceId}/imports/csv/batches/{batchId}")
    void cancelBatch(@PathVariable("workspaceId") UUID workspaceId, @PathVariable("batchId") String batchId)
    {
        csvBatches.cancel(workspaceId.toString(), batchId);
    }

    private static String defaultName(String fileName)
    {
        if (fileName == null || fileName.isBlank())
            return "Imported portfolio"; //$NON-NLS-1$
        String name = java.nio.file.Path.of(fileName).getFileName().toString();
        int extension = name.lastIndexOf('.');
        return extension > 0 ? name.substring(0, extension) : name;
    }
}
