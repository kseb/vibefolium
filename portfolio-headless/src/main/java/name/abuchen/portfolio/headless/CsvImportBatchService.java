package name.abuchen.portfolio.headless;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

import jakarta.annotation.PreDestroy;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

import name.abuchen.portfolio.datatransfer.Extractor;
import name.abuchen.portfolio.datatransfer.Extractor.Item;
import name.abuchen.portfolio.datatransfer.ImportAction;
import name.abuchen.portfolio.datatransfer.ImportAction.Context;
import name.abuchen.portfolio.datatransfer.ImportAction.Status;
import name.abuchen.portfolio.datatransfer.actions.CheckCurrenciesAction;
import name.abuchen.portfolio.datatransfer.actions.CheckTransactionDateAction;
import name.abuchen.portfolio.datatransfer.actions.DetectDuplicatesAction;
import name.abuchen.portfolio.datatransfer.actions.InsertAction;
import name.abuchen.portfolio.datatransfer.csv.CSVImporter;
import name.abuchen.portfolio.headless.ApiDtos.CsvBatchAnalyzeRequest;
import name.abuchen.portfolio.headless.ApiDtos.CsvBatchDecisionRequest;
import name.abuchen.portfolio.headless.ApiDtos.CsvBatchFile;
import name.abuchen.portfolio.headless.ApiDtos.CsvBatchPreview;
import name.abuchen.portfolio.headless.ApiDtos.CsvBatchResult;
import name.abuchen.portfolio.headless.ApiDtos.CsvColumnMapping;
import name.abuchen.portfolio.headless.ApiDtos.CsvSecurityIdentifierCandidate;
import name.abuchen.portfolio.headless.ApiDtos.CsvImportPreview;
import name.abuchen.portfolio.headless.ApiDtos.CsvImportProfile;
import name.abuchen.portfolio.headless.ApiDtos.CsvImportTarget;
import name.abuchen.portfolio.headless.ApiDtos.CsvCreateAccountRequest;
import name.abuchen.portfolio.headless.ApiDtos.CsvCreatePortfolioRequest;
import name.abuchen.portfolio.headless.ApiDtos.CsvOpeningBalance;
import name.abuchen.portfolio.headless.ApiDtos.CsvMappingRequest;
import name.abuchen.portfolio.headless.ApiDtos.CsvNormalizedItem;
import name.abuchen.portfolio.headless.ApiDtos.CsvSecurityCorrelation;
import name.abuchen.portfolio.headless.ApiDtos.CsvTransferCandidate;
import name.abuchen.portfolio.headless.ApiDtos.MoneyValue;
import name.abuchen.portfolio.model.Account;
import name.abuchen.portfolio.model.AccountTransaction;
import name.abuchen.portfolio.model.AccountTransferEntry;
import name.abuchen.portfolio.model.Client;
import name.abuchen.portfolio.model.ClientReconstruction;
import name.abuchen.portfolio.model.Portfolio;
import name.abuchen.portfolio.model.PortfolioTransaction;
import name.abuchen.portfolio.model.Security;
import name.abuchen.portfolio.model.Transaction;
import name.abuchen.portfolio.model.Transaction.Unit;
import name.abuchen.portfolio.money.Money;
import name.abuchen.portfolio.money.Values;

@Service
public class CsvImportBatchService
{
    private static final Logger LOG = LoggerFactory.getLogger(CsvImportBatchService.class);

    private static final Duration BATCH_LIFETIME = Duration.ofMinutes(45);
    private static final int DEFAULT_DATE_TOLERANCE_DAYS = CsvTransferMatcher.DEFAULT_DATE_TOLERANCE_DAYS;

    private final PortfolioDocumentService documents;
    private final DatabaseCsvWorkspaceAccess databaseWorkspaces;
    private final CsvImportService csvImports;
    private final CsvImportProfileService profiles;
    private final Clock clock;
    private final Map<String, Batch> batches = new LinkedHashMap<>();

    public CsvImportBatchService(PortfolioDocumentService documents, CsvImportService csvImports)
    {
        this(documents, null, csvImports, null, Clock.systemUTC());
    }

    @Autowired
    public CsvImportBatchService(DatabaseCsvWorkspaceAccess databaseWorkspaces, CsvImportService csvImports,
                    CsvImportProfileService profiles)
    {
        this(null, databaseWorkspaces, csvImports, profiles, Clock.systemUTC());
    }

    CsvImportBatchService(PortfolioDocumentService documents, CsvImportService csvImports, Clock clock)
    {
        this(documents, csvImports, null, clock);
    }

    CsvImportBatchService(PortfolioDocumentService documents, CsvImportService csvImports,
                    CsvImportProfileService profiles, Clock clock)
    {
        this(documents, null, csvImports, profiles, clock);
    }

    private CsvImportBatchService(PortfolioDocumentService documents, DatabaseCsvWorkspaceAccess databaseWorkspaces,
                    CsvImportService csvImports, CsvImportProfileService profiles, Clock clock)
    {
        this.documents = documents;
        this.databaseWorkspaces = databaseWorkspaces;
        this.csvImports = csvImports;
        this.profiles = profiles;
        this.clock = clock;
    }

    public synchronized CsvBatchPreview create(String documentId)
    {
        cleanupExpired();
        Client client;
        long dataVersion;
        String classificationToken;
        if (databaseWorkspaces != null)
        {
            var snapshot = databaseWorkspaces.snapshot(documentId);
            client = snapshot.client();
            dataVersion = snapshot.dataVersion();
            classificationToken = snapshot.classificationToken();
        }
        else
        {
            client = documents.getClient(documentId);
            dataVersion = -1;
            classificationToken = null;
        }
        Instant createdAt = clock.instant();
        var batch = new Batch(UUID.randomUUID().toString(), documentId, client, dataVersion, classificationToken, createdAt,
                        createdAt.plus(BATCH_LIFETIME));
        batches.put(batch.id, batch);
        return preview(batch);
    }

    public synchronized CsvBatchPreview addFile(String documentId, String batchId, MultipartFile file,
                    String accountId, String portfolioId)
    {
        Batch batch = batch(documentId, batchId);
        if (accountId != null && !accountId.isBlank())
            requireAccount(batch.client, accountId);
        if (portfolioId != null && !portfolioId.isBlank())
            requirePortfolio(batch.client, portfolioId);

        CsvImportPreview uploaded;
        if (databaseWorkspaces != null)
        {
            uploaded = csvImports.upload(documentId, file, batch.client, batch.dataVersion,
                            batch.classificationToken);
            if (profiles != null)
                uploaded = profiles.detectAndApply(documentId, uploaded.importSessionId());
        }
        else
            uploaded = profiles != null ? profiles.uploadAndDetect(documentId, file) : csvImports.upload(documentId, file);
        try
        {
            List<CsvColumnMapping> columns = uploaded.sourceColumns().stream()
                            .map(column -> new CsvColumnMapping(column.columnIndex(), column.targetField(),
                                            column.decimalSeparator(), column.typeMappings(), column.exactTypeMappings()))
                            .toList();
            String selectedAccount = accountId != null && !accountId.isBlank() ? accountId : uploaded.accountId();
            String selectedPortfolio = portfolioId != null && !portfolioId.isBlank() ? portfolioId
                            : uploaded.portfolioId();
            CsvImportPreview configured = Objects.equals(selectedAccount, uploaded.accountId())
                            && Objects.equals(selectedPortfolio, uploaded.portfolioId()) ? uploaded
                                            : csvImports.updateMapping(documentId, uploaded.importSessionId(),
                                                            new CsvMappingRequest(uploaded.importType(),
                                                                            uploaded.delimiter(),
                                                                            BigDecimal.valueOf(uploaded.skipRows()),
                                                                            BigDecimal.valueOf(uploaded.skipTrailingRows()),
                                                                            columns, selectedAccount,
                                                                            selectedPortfolio, null,
                                                                            null));
            batch.sessionIds.add(configured.importSessionId());
            batch.analyzed = false;
            batch.candidates = List.of();
            batch.existingDuplicateItemIds = Set.of();
            batch.transferConflicts = Map.of();
            return preview(batch);
        }
        catch (RuntimeException e)
        {
            quietClose(documentId, uploaded.importSessionId());
            throw e;
        }
    }

    public synchronized CsvBatchPreview createAccount(String documentId, String batchId,
                    CsvCreateAccountRequest request)
    {
        Batch batch = batch(documentId, batchId);
        CsvImportService.addAccount(batch.client, request, batch.openingBalances);
        batch.analyzed = false;
        return preview(batch);
    }

    public synchronized CsvBatchPreview createPortfolio(String documentId, String batchId,
                    CsvCreatePortfolioRequest request)
    {
        Batch batch = batch(documentId, batchId);
        if (request == null || request.name() == null || request.name().isBlank())
            throw error(HttpStatus.BAD_REQUEST, "Portfolio name is required"); //$NON-NLS-1$
        Account reference = requireAccount(batch.client, request.referenceAccountId());
        var portfolio = new Portfolio(request.name().strip());
        portfolio.setReferenceAccount(reference);
        batch.client.addPortfolio(portfolio);
        batch.analyzed = false;
        return preview(batch);
    }

    public synchronized CsvBatchPreview updateFile(String documentId, String batchId, String sessionId,
                    CsvMappingRequest request)
    {
        Batch batch = batch(documentId, batchId);
        requireSession(batch, sessionId);
        if (request == null || request.accountId() == null || request.accountId().isBlank())
            throw error(HttpStatus.BAD_REQUEST, "Each batch CSV file requires a destination account"); //$NON-NLS-1$
        requireAccount(batch.client, request.accountId());
        if (request.portfolioId() != null && !request.portfolioId().isBlank())
            requirePortfolio(batch.client, request.portfolioId());
        csvImports.updateMapping(documentId, sessionId, request);
        batch.analyzed = false;
        batch.candidates = List.of();
        batch.existingDuplicateItemIds = Set.of();
        batch.transferConflicts = Map.of();
        return preview(batch);
    }

    public synchronized CsvBatchPreview applyProfile(String documentId, String batchId, String sessionId,
                    CsvImportProfile profile)
    {
        Batch batch = batch(documentId, batchId);
        requireSession(batch, sessionId);
        csvImports.applyProfileManually(documentId, sessionId, profile);
        batch.analyzed = false;
        batch.candidates = List.of();
        batch.existingDuplicateItemIds = Set.of();
        batch.transferConflicts = Map.of();
        return preview(batch);
    }

    public synchronized CsvBatchPreview removeFile(String documentId, String batchId, String sessionId)
    {
        Batch batch = batch(documentId, batchId);
        requireSession(batch, sessionId);
        csvImports.closeBatchSession(documentId, sessionId);
        batch.sessionIds.remove(sessionId);
        batch.analyzed = false;
        batch.candidates = List.of();
        batch.existingDuplicateItemIds = Set.of();
        batch.transferConflicts = Map.of();
        return preview(batch);
    }

    public synchronized CsvBatchPreview analyze(String documentId, String batchId, CsvBatchAnalyzeRequest request)
    {
        Batch batch = batch(documentId, batchId);
        int tolerance = request != null && request.dateToleranceDays() != null ? request.dateToleranceDays()
                        : DEFAULT_DATE_TOLERANCE_DAYS;
        if (tolerance < 0 || tolerance > 31)
            throw error(HttpStatus.BAD_REQUEST, "Transfer date tolerance must be between 0 and 31 days"); //$NON-NLS-1$
        analyzeLocked(batch, tolerance, true);
        return preview(batch);
    }

    synchronized CsvBatchPreview analyzeForReconciliation(String documentId, String batchId)
    {
        Batch batch = batch(documentId, batchId);
        analyzeLocked(batch, DEFAULT_DATE_TOLERANCE_DAYS, false);
        return preview(batch, true);
    }

    private void analyzeLocked(Batch batch, int tolerance, boolean requireValid)
    {
        List<CsvImportService.BatchFileData> files = files(batch);
        if (files.isEmpty())
            throw error(HttpStatus.CONFLICT, "Add at least one CSV file before transfer analysis"); //$NON-NLS-1$
        batch.securityMatches = securityMatches(files, tolerance);
        List<String> errors = fileErrors(files, batch.securityMatches);
        if (requireValid && !errors.isEmpty())
            throw error(HttpStatus.CONFLICT, errors.getFirst());

        List<Normalized> normalized = normalize(files);
        var historical = existingTransfers(normalized, files, tolerance);
        batch.existingDuplicateItemIds = historical.duplicates();
        batch.transferConflicts = historical.conflicts();
        if (requireValid && !batch.transferConflicts.isEmpty())
            throw error(HttpStatus.CONFLICT, "Rows compete for the same existing transfer"); //$NON-NLS-1$
        normalized = withExistingTransferDuplicates(normalized, batch.existingDuplicateItemIds).stream()
                        .filter(item -> !batch.transferConflicts.getOrDefault(item.sessionId, Set.of())
                                        .contains(item.sourceRow))
                        .toList();
        batch.dateToleranceDays = tolerance;
        // Reconciliation links cash legs after CSV and PDF bookings have both been staged.
        batch.candidates = requireValid ? match(batch.client, normalized, tolerance) : List.of();
        batch.analyzed = true;
    }

    public synchronized CsvBatchPreview decide(String documentId, String batchId, String candidateId,
                    CsvBatchDecisionRequest request)
    {
        Batch batch = batch(documentId, batchId);
        if (!batch.analyzed)
            throw error(HttpStatus.CONFLICT, "Analyze the CSV batch before reviewing transfers"); //$NON-NLS-1$
        Decision decision;
        try
        {
            decision = Decision.valueOf(request != null && request.decision() != null
                            ? request.decision().toUpperCase(Locale.ROOT) : ""); //$NON-NLS-1$
        }
        catch (IllegalArgumentException e)
        {
            throw error(HttpStatus.BAD_REQUEST, "Transfer decision must be TRANSFER, SEPARATE, or IGNORE"); //$NON-NLS-1$
        }
        Candidate candidate = batch.candidates.stream().filter(value -> value.id.equals(candidateId)).findFirst()
                        .orElseThrow(() -> error(HttpStatus.NOT_FOUND, "Transfer candidate was not found")); //$NON-NLS-1$
        if (decision == Decision.TRANSFER && candidate.existingDuplicate)
            throw error(HttpStatus.CONFLICT, "The transfer already exists in the portfolio document"); //$NON-NLS-1$
        if (decision == Decision.TRANSFER && batch.candidates.stream().filter(value -> value != candidate)
                        .filter(value -> value.decision == Decision.TRANSFER)
                        .anyMatch(value -> value.uses(candidate.withdrawal.id) || value.uses(candidate.deposit.id)))
            throw error(HttpStatus.CONFLICT, "A transaction can belong to only one confirmed transfer"); //$NON-NLS-1$
        candidate.decision = decision;
        return preview(batch);
    }

    public synchronized CsvBatchResult confirm(String documentId, String batchId)
    {
        if (databaseWorkspaces != null)
            return confirmLocked(documentId, batchId);
        return documents.withClientLock(documentId, client -> confirmLocked(documentId, batchId));
    }

    private CsvBatchResult confirmLocked(String documentId, String batchId)
    {
        return finish(documentId, batchId, null);
    }

    record CorrelatedSource(String sessionId, int row) {}

    synchronized void prepareForReconciliation(String documentId, String batchId,
                    java.util.function.BiConsumer<Client, Map<String, CorrelatedSource>> prepared)
    {
        if (databaseWorkspaces == null)
            throw new IllegalStateException("Reconciliation requires a database workspace");
        finish(documentId, batchId, prepared);
    }

    private CsvBatchResult finish(String documentId, String batchId,
                    java.util.function.BiConsumer<Client, Map<String, CorrelatedSource>> prepared)
    {
        Batch batch = batch(documentId, batchId);
        if (!batch.analyzed)
            analyzeLocked(batch, batch.dateToleranceDays, true);
        List<CsvImportService.BatchFileData> files = files(batch);
        if (databaseWorkspaces == null && (documents.getClient(documentId) != batch.client
                        || files.stream().anyMatch(file -> file.client() != batch.client)))
            throw error(HttpStatus.CONFLICT,
                            "The portfolio document changed after this batch preview; create a new batch"); //$NON-NLS-1$
        List<String> errors = fileErrors(files, batch.securityMatches, batch.transferConflicts);
        if (prepared == null && !errors.isEmpty())
            throw error(HttpStatus.CONFLICT, errors.getFirst());

        Set<String> consumed = new HashSet<>();
        Set<String> consumedSourceRows = new HashSet<>();
        for (Candidate candidate : batch.candidates)
        {
            if (candidate.decision == Decision.TRANSFER
                            && (!consumed.add(candidate.withdrawal.id) || !consumed.add(candidate.deposit.id)))
                throw error(HttpStatus.CONFLICT, "A transaction can belong to only one confirmed transfer"); //$NON-NLS-1$
        }

        int transfers = 0;
        int imported = 0;
        int skipped = 0;
        int duplicates = 0;
        int warnings = 0;
        int failed = 0;
        int correlatedDuplicateAdjustment = 0;
        Set<Security> newSecurities = new HashSet<>();
        var insert = new InsertAction(batch.client);
        var correlatedSources = new HashMap<String, CorrelatedSource>();

        try
        {
            for (SecurityMatch match : batch.securityMatches)
            {
                consumedSourceRows.add(match.executionSession + ":" + match.executionRow); //$NON-NLS-1$
                consumedSourceRows.add(match.cashSession + ":" + match.cashRow); //$NON-NLS-1$
                try
                {
                    Security security = StatementSecurityResolver.resolve(batch.client, match.isin, match.wkn,
                                    null, match.portfolio.getUUID(), match.date.toLocalDate());
                    if (security == null)
                    {
                        security = new Security(match.name, match.isin, null, null);
                        security.setWkn(match.wkn);
                        security.setCurrencyCode(match.currency);
                    }
                    boolean wasNew = !batch.client.getSecurities().contains(security);
                    var entry = new name.abuchen.portfolio.model.BuySellEntry();
                    entry.setType(match.type());
                    entry.setDate(match.date);
                    entry.setCurrencyCode(match.currency);
                    entry.setAmount(CsvImportService.minor(match.amount.abs()));
                    entry.setShares(match.shares.abs().movePointRight(Values.Share.precision()).longValueExact());
                    entry.setSecurity(security);
                    var item = new Extractor.BuySellEntryItem(entry);
                    item.setAccountPrimary(match.account);
                    item.setPortfolioPrimary(match.portfolio);
                    if (hasHistoricalExecution(match, entry))
                    {
                        duplicates++;
                        correlatedDuplicateAdjustment++;
                        skipped++;
                        continue;
                    }
                    boolean rejected = false;
                    for (ImportAction action : List.of(new CheckTransactionDateAction(),
                                    new DetectDuplicatesAction(batch.client), new CheckCurrenciesAction()))
                    {
                        Status validation = item.apply(action, EMPTY_CONTEXT);
                        if (validation.getCode() == Status.Code.WARNING || validation.getCode() == Status.Code.SKIP)
                        {
                            duplicates++;
                            correlatedDuplicateAdjustment++;
                            skipped++;
                            rejected = true;
                            break;
                        }
                        if (validation.getCode() == Status.Code.ERROR)
                        {
                            failed++;
                            rejected = true;
                            break;
                        }
                    }
                    if (rejected)
                        continue;
                    if (wasNew)
                        new Extractor.SecurityItem(security).apply(insert, EMPTY_CONTEXT);
                    Status status = item.apply(insert, EMPTY_CONTEXT);
                    if (status.getCode() == Status.Code.ERROR)
                        failed++;
                    else
                    {
                        imported++;
                        var source = new CorrelatedSource(match.executionSession, match.executionRow);
                        correlatedSources.put(entry.getPortfolioTransaction().getUUID(), source);
                        correlatedSources.put(entry.getAccountTransaction().getUUID(), source);
                        if (wasNew)
                            newSecurities.add(security);
                    }
                }
                catch (RuntimeException e)
                {
                    failed++;
                }
            }
            for (Candidate candidate : batch.candidates)
            {
                if (candidate.decision != Decision.TRANSFER)
                    continue;
                if (candidate.historical())
                {
                    linkHistoricalTransfer(candidate);
                    transfers++;
                    continue;
                }
                var entry = transferEntry(candidate);
                var item = new Extractor.AccountTransferItem(entry, true);
                item.setAccountPrimary(candidate.withdrawal.account);
                item.setAccountSecondary(candidate.deposit.account);
                Status validation = validateTransfer(batch.client, item);
                if (validation.getCode() == Status.Code.WARNING || validation.getCode() == Status.Code.SKIP)
                {
                    duplicates++;
                    skipped++;
                    continue;
                }
                if (validation.getCode() == Status.Code.ERROR)
                {
                    failed++;
                    continue;
                }
                try
                {
                    Status status = item.apply(insert, EMPTY_CONTEXT);
                    if (status.getCode() == Status.Code.ERROR)
                        failed++;
                    else
                        transfers++;
                }
                catch (RuntimeException e)
                {
                    failed++;
                }
            }

            for (CsvImportService.BatchFileData file : files)
            {
                var unresolved = new HashSet<>(batch.transferConflicts.getOrDefault(file.sessionId(), Set.of()));
                if (prepared != null)
                    unresolved.addAll(unresolvedRowIssues(file.preview(), correlatedRows(file, batch.securityMatches)).keySet());
                for (CsvImportService.BatchEvaluatedItem candidate : file.items())
                {
                    if (candidate.item() instanceof Extractor.SecurityItem && candidate.item().getSecurity() != null
                                    && batch.securityMatches.stream().anyMatch(match ->
                                                    match.wkn != null && match.wkn.equalsIgnoreCase(candidate.item().getSecurity().getWkn())
                                                                    || match.isin != null && match.isin.equalsIgnoreCase(candidate.item().getSecurity().getIsin())))
                        continue;
                    Object source = candidate.item().getData(CSVImporter.SOURCE_ROW_DATA_KEY);
                    if (source instanceof Integer row
                                    && (unresolved.contains(row) || consumedSourceRows.contains(file.sessionId() + ":" + row))) //$NON-NLS-1$
                        continue;
                    if (consumed.contains(candidate.id()))
                        continue;
                    if (candidate.duplicate() || batch.existingDuplicateItemIds.contains(candidate.id()))
                    {
                        duplicates++;
                        skipped++;
                        continue;
                    }
                    if (candidate.blocking())
                    {
                        skipped++;
                        continue;
                    }
                    Item item = candidate.item();
                    boolean securityItem = item instanceof Extractor.SecurityItem;
                    boolean wasNew = item.getSecurity() != null
                                    && !batch.client.getSecurities().contains(item.getSecurity());
                    try
                    {
                        Status status = item.apply(insert, EMPTY_CONTEXT);
                        if (status.getCode() == Status.Code.ERROR)
                        {
                            failed++;
                            continue;
                        }
                        if (!securityItem)
                            imported++;
                        if (!securityItem && candidate.warning())
                            warnings++;
                        if (wasNew && batch.client.getSecurities().contains(item.getSecurity()))
                            newSecurities.add(item.getSecurity());
                    }
                    catch (RuntimeException e)
                    {
                        failed++;
                    }
                }
            }

            if (databaseWorkspaces != null)
            {
                CsvImportService.applyOpeningBalances(batch.client, batch.openingBalances);
                if (prepared != null)
                {
                    if (failed != 0)
                        throw error(HttpStatus.CONFLICT, "One or more CSV bookings could not be prepared");
                    prepared.accept(batch.client, Map.copyOf(correlatedSources));
                    return null;
                }
                var workspace = databaseWorkspaces.commit(documentId, batch.dataVersion,
                                batch.classificationToken, batch.client);
                return new CsvBatchResult(batch.id, transfers, imported, skipped, duplicates, warnings, failed,
                                newSecurities.size(), null, workspace,
                                batchCoverage(files, batch.securityMatches, batch.candidates,
                                                duplicates + correlatedDuplicateAdjustment, failed));
            }
            if (transfers + imported > 0)
                documents.markDirty(documentId, "CSV_BATCH_IMPORT"); //$NON-NLS-1$
            return new CsvBatchResult(batch.id, transfers, imported, skipped, duplicates, warnings, failed,
                            newSecurities.size(), documents.getDocument(documentId), null,
                            batchCoverage(files, batch.securityMatches, batch.candidates,
                                            duplicates + correlatedDuplicateAdjustment, failed));
        }
        finally
        {
            close(batch);
        }
    }

    public synchronized void cancel(String documentId, String batchId)
    {
        close(batch(documentId, batchId));
    }

    synchronized void discardForWorkspaces(Set<String> workspaceIds)
    {
        // The account cleanup removes CSV sessions and their files before discarding batch state.
        batches.values().removeIf(batch -> workspaceIds.contains(batch.documentId));
    }

    private CsvBatchPreview preview(Batch batch)
    {
        return preview(batch, batch.analyzed);
    }

    private CsvBatchPreview preview(Batch batch, boolean showCorrelations)
    {
        List<CsvImportService.BatchFileData> files = files(batch);
        List<Normalized> normalized = normalize(files);
        if (batch.analyzed)
            normalized = withExistingTransferDuplicates(normalized, batch.existingDuplicateItemIds);
        List<CsvBatchFile> fileDtos = files.stream()
                        .map(file -> fileDto(batch.client, file, batch.securityMatches, showCorrelations,
                                        batch.transferConflicts.getOrDefault(file.sessionId(), Set.of()))).toList();
        List<String> errors = fileErrors(files, batch.securityMatches, batch.transferConflicts);
        return new CsvBatchPreview(batch.id, batch.documentId, batch.createdAt, batch.expiresAt,
                        batch.dateToleranceDays, batch.analyzed, fileDtos,
                        normalized.stream().map(value -> normalizedDto(value, batch.securityMatches)).toList(),
                        batch.candidates.stream().map(this::candidateDto).toList(),
                        batch.securityMatches.stream().map(value -> securityCorrelationDto(value, files)).toList(),
                        accounts(batch.client),
                        portfolios(batch.client), List.copyOf(batch.openingBalances), errors);
    }

    private static CsvSecurityCorrelation securityCorrelationDto(SecurityMatch value,
                    List<CsvImportService.BatchFileData> files)
    {
        String executionFile = files.stream().filter(file -> file.sessionId().equals(value.executionSession))
                        .map(CsvImportService.BatchFileData::fileName).findFirst().orElse("CSV"); //$NON-NLS-1$
        String cashFile = files.stream().filter(file -> file.sessionId().equals(value.cashSession))
                        .map(CsvImportService.BatchFileData::fileName).findFirst().orElse("CSV"); //$NON-NLS-1$
        String eventId = UUID.nameUUIDFromBytes((value.executionSession + ":" + value.executionRow + ":" //$NON-NLS-1$ //$NON-NLS-2$
                        + value.cashSession + ":" + value.cashRow).getBytes(StandardCharsets.UTF_8)).toString(); //$NON-NLS-1$
        CsvImportService.BatchFileData execution = files.stream()
                        .filter(file -> file.sessionId().equals(value.executionSession)).findFirst().orElse(null);
        return new CsvSecurityCorrelation(eventId, value.executionSession, executionFile, value.executionRow,
                        value.cashSession, cashFile, value.cashRow, value.isin != null ? value.isin : value.wkn,
                        value.shares, sourceHeader(execution, "shares", "Shares"), 1d, //$NON-NLS-1$ //$NON-NLS-2$
                        List.of("same security identifier", "same absolute amount", "compatible dates", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                                        "execution supplies shares and price; cash leg supplies direction")); //$NON-NLS-1$
    }

    private static String sourceHeader(CsvImportService.BatchFileData file, String canonicalField, String fallback)
    {
        if (file == null || file.automatic() == null || file.automatic().headerRecord() <= 0)
            return fallback;
        Integer column = file.automatic().fields().stream()
                        .filter(value -> canonicalField.equals(value.canonicalField())).map(value -> value.columnIndex())
                        .findFirst().orElse(null);
        List<String> headers = file.automatic().records().get(file.automatic().headerRecord() - 1).cells();
        return column != null && column < headers.size() ? headers.get(column) : fallback;
    }

    private static ApiDtos.CsvCoverage batchCoverage(List<CsvImportService.BatchFileData> files,
                    List<SecurityMatch> matches, List<Candidate> candidates, int duplicates, int failed)
    {
        if (files.stream().anyMatch(file -> file.preview().automaticAnalysis() == null))
            return null;
        int logical = files.stream().filter(file -> file.preview().automaticAnalysis() != null)
                        .mapToInt(file -> file.preview().automaticAnalysis().coverage().logicalRecords()).sum();
        int structural = files.stream().filter(file -> file.preview().automaticAnalysis() != null)
                        .mapToInt(file -> file.preview().automaticAnalysis().coverage().structuralRecords()).sum();
        int data = files.stream().filter(file -> file.preview().automaticAnalysis() != null)
                        .mapToInt(file -> file.preview().automaticAnalysis().coverage().dataRecords()).sum();
        int ignored = files.stream().filter(file -> file.preview().automaticAnalysis() != null)
                        .mapToInt(file -> file.preview().automaticAnalysis().coverage().ignoredWithReason()).sum();
        int linked = candidates.stream().filter(candidate -> candidate.decision == Decision.TRANSFER)
                        .mapToInt(candidate -> (candidate.withdrawal.persisted ? 0 : 1)
                                        + (candidate.deposit.persisted ? 0 : 1))
                        .sum();
        int unresolved = failed;
        int importedRows = Math.max(0, data - duplicates - linked - ignored - unresolved);
        return new ApiDtos.CsvCoverage(logical, structural, data, importedRows, duplicates, linked, ignored,
                        unresolved);
    }

    private static CsvBatchFile fileDto(Client client, CsvImportService.BatchFileData file,
                    List<SecurityMatch> matches, boolean analyzed, Set<Integer> transferConflicts)
    {
        CsvImportPreview preview = file.preview();
        Account account = findAccount(client, preview.accountId());
        Portfolio portfolio = findPortfolio(client, preview.portfolioId());
        List<Integer> resolvedRows = analyzed ? correlatedRows(file, matches).stream().sorted().toList() : List.of();
        return new CsvBatchFile(file.sessionId(), file.fileName(), preview.accountId(),
                        account != null ? account.getName() : null, account != null ? account.getCurrencyCode() : null,
                        preview.portfolioId(), portfolio != null ? portfolio.getName() : null, preview,
                        effectiveErrors(file, matches, analyzed, transferConflicts), resolvedRows);
    }

    private CsvNormalizedItem normalizedDto(Normalized value, List<SecurityMatch> matches)
    {
        SecurityMatch securityMatch = matches.stream()
                        .filter(match -> (match.executionSession.equals(value.sessionId)
                                        && match.executionRow == value.sourceRow)
                                        || (match.cashSession.equals(value.sessionId) && match.cashRow == value.sourceRow))
                        .findFirst().orElse(null);
        return new CsvNormalizedItem(value.id, value.sessionId, value.fileName, value.sourceRow,
                        value.account.getUUID(), value.account.getName(), value.transaction.getDateTime(),
                        securityMatch != null ? securityMatch.type().name() : value.transaction.getType().name(), //$NON-NLS-1$
                        securityMatch != null ? securityMatch.shares
                                        : value.transaction.getShares() != 0
                                        ? BigDecimal.valueOf(value.transaction.getShares(), Values.Share.precision())
                                        : null,
                        money(value.transaction.getMonetaryAmount()), null,
                        securityMatch != null ? securityMatch.name : null,
                        value.transaction.getNote(), money(value.transaction.getUnitSum(Unit.Type.FEE)),
                        money(value.transaction.getUnitSum(Unit.Type.TAX)), value.direction != null,
                        securityMatch != null ? "MERGED" : value.status); //$NON-NLS-1$
    }

    private CsvTransferCandidate candidateDto(Candidate value)
    {
        return new CsvTransferCandidate(value.id, value.withdrawal.id, value.deposit.id,
                        value.withdrawal.account.getUUID(), value.withdrawal.account.getName(),
                        value.deposit.account.getUUID(), value.deposit.account.getName(),
                        value.withdrawal.transaction.getDateTime(), value.deposit.transaction.getDateTime(),
                        money(value.withdrawal.transaction.getMonetaryAmount()), value.confidence, value.level,
                        value.reasons, value.withdrawal.fileName, value.withdrawal.sourceRow, value.deposit.fileName,
                        value.deposit.sourceRow, value.decision.name(), value.existingDuplicate);
    }

    private static List<Normalized> normalize(List<CsvImportService.BatchFileData> files)
    {
        var answer = new ArrayList<Normalized>();
        for (CsvImportService.BatchFileData file : files)
        {
            for (CsvImportService.BatchEvaluatedItem evaluated : file.items())
            {
                Item item = evaluated.item();
                if (!(item.getSubject() instanceof AccountTransaction transaction) || item.getAccountPrimary() == null
                                || CsvImportService.OPENING_BALANCE_SOURCE.equals(transaction.getSource()))
                    continue;
                Object row = item.getData(CSVImporter.SOURCE_ROW_DATA_KEY);
                Direction direction = direction(transaction);
                if (transaction.getSecurity() != null)
                    direction = null;
                String status = evaluated.blocking() ? "ERROR" : evaluated.duplicate() ? "DUPLICATE" //$NON-NLS-1$ //$NON-NLS-2$
                                : evaluated.warning() ? "WARNING" : "VALID"; //$NON-NLS-1$ //$NON-NLS-2$
                if (evaluated.blocking() || evaluated.duplicate())
                    direction = null;
                answer.add(new Normalized(evaluated.id(), file.sessionId(), file.fileName(),
                                row instanceof Integer number ? number.intValue() : 0, item.getAccountPrimary(),
                                transaction, direction, status, false));
            }
        }
        return List.copyOf(answer);
    }

    private static Direction direction(AccountTransaction transaction)
    {
        return switch (transaction.getType())
        {
            case DEPOSIT, TRANSFER_IN -> Direction.IN;
            case REMOVAL, TRANSFER_OUT -> Direction.OUT;
            default -> null;
        };
    }

    private record ExistingTransfers(Set<String> duplicates, Map<String, Set<Integer>> conflicts) {}

    @SuppressWarnings("nls")
    private static ExistingTransfers existingTransfers(List<Normalized> items, List<CsvImportService.BatchFileData> files,
                    int tolerance)
    {
        var sourceFiles = new HashMap<String, CsvImportService.BatchFileData>();
        var identifiers = new HashMap<String, Set<String>>();
        for (var file : files)
        {
            sourceFiles.put(file.sessionId(), file);
            var ibans = CsvTargetMatcher.statementIbans(file.automatic());
            if (file.preview().accountId() != null && ibans.size() == 1)
                identifiers.computeIfAbsent(file.preview().accountId(), key -> new HashSet<>()).addAll(ibans);
        }

        var candidates = new LinkedHashMap<Normalized, List<AccountTransaction>>();
        var usages = new HashMap<String, Integer>();
        for (Normalized item : items)
        {
            Direction direction = direction(item.transaction);
            if (direction == null || item.transaction.getSecurity() != null || "ERROR".equals(item.status))
                continue;
            AccountTransaction.Type type = direction == Direction.IN ? AccountTransaction.Type.TRANSFER_IN
                            : AccountTransaction.Type.TRANSFER_OUT;
            var file = sourceFiles.get(item.sessionId);
            var record = file.automatic() != null && item.sourceRow > 0
                            && item.sourceRow <= file.automatic().records().size()
                                            ? file.automatic().records().get(item.sourceRow - 1) : null;
            String source = record == null ? item.transaction.getNote() : String.join(" | ", record.cells());
            var sourceIbans = CsvTargetMatcher.ibans(source == null ? "" : source);
            var references = ReconciliationEvidence.bankIds(source);
            var settlement = statementTransferSettlement(file.automatic(), record == null ? List.of() : record.cells());
            var compatible = item.account.getTransactions().stream().filter(tx ->
                            tx.getMonetaryAmount().equals(item.transaction.getMonetaryAmount())).toList();
            var exactReference = compatible.stream().filter(tx -> (tx.getType() == item.transaction.getType() || tx.getType() == type)
                            && transferDays(tx, item.transaction) == 0
                            && ReconciliationEvidence.bankIds(tx.getNote()).stream().anyMatch(references::contains)).toList();
            var linked = compatible.stream().filter(tx -> tx.getType() == type
                            && tx.getCrossEntry() instanceof AccountTransferEntry).toList();
            var exact = linked.stream().filter(tx -> transferDays(tx, item.transaction) == 0).toList();
            var matches = !exactReference.isEmpty() ? exactReference
                            : exact.isEmpty() && !"DUPLICATE".equals(item.status)
                                            ? linked.stream().filter(tx -> transferDays(tx, item.transaction) <= tolerance
                                                            && (transferEvidence(source, sourceIbans, tx, identifiers)
                                                                            || matchesSettlement(tx, settlement))).toList()
                                            : exact;
            if (matches.size() > 1)
            {
                var evidenced = matches.stream().filter(tx -> tx.getCrossEntry() instanceof AccountTransferEntry
                                && transferEvidence(source, sourceIbans, tx, identifiers)).toList();
                if (!evidenced.isEmpty())
                    matches = evidenced;
            }
            if (!matches.isEmpty())
            {
                candidates.put(item, matches);
                matches.forEach(tx -> usages.merge(tx.getUUID(), 1, Integer::sum));
            }
        }

        var duplicates = new HashSet<String>();
        var conflicts = new HashMap<String, Set<Integer>>();
        candidates.forEach((item, matches) -> {
            if (matches.size() == 1 && usages.get(matches.getFirst().getUUID()) == 1)
                duplicates.add(item.id);
            else
                conflicts.computeIfAbsent(item.sessionId, key -> new HashSet<>()).add(item.sourceRow);
        });
        return new ExistingTransfers(Set.copyOf(duplicates), Map.copyOf(conflicts));
    }

    @SuppressWarnings("nls")
    private static LocalDateTime statementTransferSettlement(AutomaticCsvAnalyzer.Result analysis, List<String> cells)
    {
        if (analysis == null)
            return null;
        var fields = analysis.fields().stream().collect(java.util.stream.Collectors.toMap(
                        value -> value.canonicalField(), value -> value.columnIndex(), (first, second) -> first));
        Integer type = fields.get("sourceType");
        Integer date = fields.get("valueDate");
        if (type == null || date == null || Math.max(type, date) >= cells.size()
                        || !CsvTypeResolver.normalize(cells.get(type)).matches(".*(?:TRANSFER|UBERTRAG|UBERWEISUNG).*"))
            return null;
        return CsvImportService.parseDate(cells.get(date));
    }

    private static boolean matchesSettlement(AccountTransaction booked, LocalDateTime settlement)
    {
        if (settlement == null || !settlement.toLocalDate().equals(booked.getDateTime().toLocalDate()))
            return false;
        var counterpart = booked.getCrossEntry().getCrossTransaction(booked);
        return counterpart != null && settlement.toLocalDate().equals(counterpart.getDateTime().toLocalDate());
    }

    private static long transferDays(AccountTransaction historical, AccountTransaction incoming)
    {
        return Math.abs(ChronoUnit.DAYS.between(historical.getDateTime().toLocalDate(),
                        incoming.getDateTime().toLocalDate()));
    }

    private static boolean transferEvidence(String source, Set<String> sourceIbans, AccountTransaction booked,
                    Map<String, Set<String>> statementIdentifiers)
    {
        var counterpart = (Account) booked.getCrossEntry().getCrossOwner(booked);
        if (counterpart == null)
            return false;
        var identifiers = CsvTargetMatcher.accountIbans(counterpart);
        identifiers.addAll(statementIdentifiers.getOrDefault(counterpart.getUUID(), Set.of()));
        if (identifiers.stream().anyMatch(sourceIbans::contains) || contains(source, counterpart.getName()))
            return true;
        String note = booked.getNote();
        return source != null && note != null && java.util.regex.Pattern.compile("[A-Za-z0-9-]{8,}") //$NON-NLS-1$
                        .matcher(note).results().map(java.util.regex.MatchResult::group)
                        .anyMatch(token -> token.chars().anyMatch(Character::isDigit) && contains(source, token));
    }

    private static List<Normalized> withExistingTransferDuplicates(List<Normalized> items, Set<String> duplicateIds)
    {
        if (duplicateIds.isEmpty())
            return items;
        return items.stream().map(item -> duplicateIds.contains(item.id)
                        ? new Normalized(item.id, item.sessionId, item.fileName, item.sourceRow, item.account,
                                        item.transaction, null, "DUPLICATE", item.persisted) //$NON-NLS-1$
                        : item).toList();
    }

    private static List<Candidate> match(Client client, List<Normalized> items, int tolerance)
    {
        List<CsvTransferMatcher.Entry> session = items.stream().filter(item -> item.direction != null)
                        .map(item -> new CsvTransferMatcher.Entry(item.id, item.sessionId, item.fileName,
                                        item.sourceRow, item.account, item.transaction,
                                        item.direction == Direction.IN ? CsvTransferMatcher.Direction.IN
                                                        : CsvTransferMatcher.Direction.OUT,
                                        false))
                        .toList();
        return CsvTransferMatcher.match(session, client, tolerance).stream().map(match -> {
            Normalized withdrawal = normalized(match.withdrawal());
            Normalized deposit = normalized(match.deposit());
            boolean duplicate = existingTransfer(withdrawal, deposit);
            String level = duplicate ? "DUPLICATE" : match.confidenceLevel(); //$NON-NLS-1$
            Decision decision = duplicate ? Decision.IGNORE
                            : "HIGH".equals(level) ? Decision.TRANSFER : Decision.SEPARATE; //$NON-NLS-1$
            return new Candidate(match.id(), withdrawal, deposit, match.confidence(), level, match.reasons(),
                            decision, duplicate);
        }).toList();
    }

    private static Normalized normalized(CsvTransferMatcher.Entry entry)
    {
        return new Normalized(entry.id(), entry.sessionId(), entry.fileName(), entry.sourceRow(), entry.account(),
                        entry.transaction(), entry.direction() == CsvTransferMatcher.Direction.IN ? Direction.IN
                                        : Direction.OUT,
                        entry.persisted() ? "EXISTING" : "VALID", entry.persisted()); //$NON-NLS-1$ //$NON-NLS-2$
    }

    private static boolean mentionsOtherAccount(Normalized withdrawal, Normalized deposit)
    {
        return contains(withdrawal.transaction.getNote(), deposit.account.getName())
                        || contains(deposit.transaction.getNote(), withdrawal.account.getName());
    }

    private static boolean contains(String text, String accountName)
    {
        return text != null && accountName != null && accountName.length() >= 3
                        && text.toLowerCase(Locale.ROOT).contains(accountName.toLowerCase(Locale.ROOT));
    }

    private static boolean sharedReference(String left, String right)
    {
        if (left == null || right == null)
            return false;
        Set<String> tokens = new HashSet<>(List.of(left.toLowerCase(Locale.ROOT).split("[^a-z0-9]+"))); //$NON-NLS-1$
        return List.of(right.toLowerCase(Locale.ROOT).split("[^a-z0-9]+")).stream() //$NON-NLS-1$
                        .anyMatch(token -> token.length() >= 5 && tokens.contains(token));
    }

    private static boolean existingTransfer(Normalized withdrawal, Normalized deposit)
    {
        return withdrawal.account.getTransactions().stream()
                        .filter(transaction -> transaction.getType() == AccountTransaction.Type.TRANSFER_OUT)
                        .filter(transaction -> transaction.getAmount() == withdrawal.transaction.getAmount())
                        .filter(transaction -> Objects.equals(transaction.getCurrencyCode(),
                                        withdrawal.transaction.getCurrencyCode()))
                        .filter(transaction -> transaction.getDateTime().toLocalDate()
                                        .equals(withdrawal.transaction.getDateTime().toLocalDate()))
                        .anyMatch(transaction -> transaction.getCrossEntry() != null
                                        && deposit.account.equals(transaction.getCrossEntry().getCrossOwner(transaction)));
    }

    private static AccountTransferEntry transferEntry(Candidate candidate)
    {
        var entry = new AccountTransferEntry(candidate.withdrawal.account, candidate.deposit.account);
        entry.setDate(candidate.withdrawal.transaction.getDateTime());
        entry.setCurrencyCode(candidate.withdrawal.transaction.getCurrencyCode());
        entry.setAmount(candidate.withdrawal.transaction.getAmount());
        String note = candidate.withdrawal.transaction.getNote();
        if (note == null || note.isBlank())
            note = candidate.deposit.transaction.getNote();
        entry.setNote(note);
        entry.setSource(candidate.withdrawal.fileName + " / " + candidate.deposit.fileName); //$NON-NLS-1$
        return entry;
    }

    private static void linkHistoricalTransfer(Candidate candidate)
    {
        AccountTransaction source = candidate.withdrawal.transaction;
        AccountTransaction target = candidate.deposit.transaction;
        ClientReconstruction.accountTransfer(candidate.withdrawal.account, source, candidate.deposit.account, target);
        if (!candidate.withdrawal.persisted)
            candidate.withdrawal.account.addTransaction(source);
        if (!candidate.deposit.persisted)
            candidate.deposit.account.addTransaction(target);
    }

    private static Status validateTransfer(Client client, Extractor.AccountTransferItem item)
    {
        for (ImportAction action : List.of(new CheckTransactionDateAction(), new CheckCurrenciesAction(),
                        new DetectDuplicatesAction(client)))
        {
            Status status = item.apply(action, EMPTY_CONTEXT);
            if (status.getCode() != Status.Code.OK)
                return status;
        }
        return Status.OK_STATUS;
    }

    private static List<String> fileErrors(List<CsvImportService.BatchFileData> files)
    {
        return fileErrors(files, List.of(), Map.of());
    }

    private static List<String> fileErrors(List<CsvImportService.BatchFileData> files, List<SecurityMatch> matches)
    {
        return fileErrors(files, matches, Map.of());
    }

    private static List<String> fileErrors(List<CsvImportService.BatchFileData> files, List<SecurityMatch> matches,
                    Map<String, Set<Integer>> transferConflicts)
    {
        var errors = new ArrayList<String>();
        for (CsvImportService.BatchFileData file : files)
        {
            if (file.preview().accountId() == null)
                errors.add(file.fileName() + ": select a destination account"); //$NON-NLS-1$
            List<String> effective = effectiveErrors(file, matches, true, transferConflicts.getOrDefault(file.sessionId(), Set.of()));
            if (!effective.isEmpty())
                errors.add(file.fileName() + ": " + String.join("; ", effective)); //$NON-NLS-1$ //$NON-NLS-2$
        }
        return List.copyOf(errors);
    }

    private static List<String> effectiveErrors(CsvImportService.BatchFileData file, List<SecurityMatch> matches,
                    boolean analyzed, Set<Integer> transferConflicts)
    {
        if (!analyzed)
            return file.preview().errors();

        var errors = new ArrayList<>(file.preview().errors());
        Set<Integer> resolvedRows = correlatedRows(file, matches);
        file.rowErrors().stream().filter(error -> resolvedRows.contains(error.sourceRow()))
                        .forEach(error -> errors.remove(error.message()));

        if (file.preview().automaticAnalysis() != null)
        {
            int original = file.preview().automaticAnalysis().coverage().unresolved();
            errors.remove(coverageError(original));
            var remaining = unresolvedRowIssues(file.preview(), resolvedRows);
            if (!remaining.isEmpty())
            {
                errors.add(coverageError(remaining.size()));
                remaining.forEach((row, message) -> errors.add("Row " + row + ": " + message)); //$NON-NLS-1$ //$NON-NLS-2$
            }
        }
        transferConflicts.stream().sorted().forEach(row -> errors.add(
                        "Row " + row + ": Rows compete for the same existing transfer")); //$NON-NLS-1$ //$NON-NLS-2$
        return List.copyOf(errors);
    }

    private static Set<Integer> correlatedRows(CsvImportService.BatchFileData file, List<SecurityMatch> matches)
    {
        var answer = new HashSet<Integer>();
        for (SecurityMatch match : matches)
        {
            if (file.sessionId().equals(match.executionSession))
                answer.add(match.executionRow);
            if (file.sessionId().equals(match.cashSession))
                answer.add(match.cashRow);
        }
        return answer;
    }

    static Map<Integer, String> unresolvedRowIssues(CsvImportPreview preview, Set<Integer> resolvedRows)
    {
        if (preview.automaticAnalysis() == null || preview.automaticAnalysis().coverage().unresolved() == 0)
            return Map.of();

        var itemsByRow = preview.items().stream()
                        .collect(java.util.stream.Collectors.groupingBy(ApiDtos.CsvImportItem::sourceRow));
        var issues = new java.util.TreeMap<Integer, String>();
        for (var record : preview.automaticAnalysis().records())
        {
            int row = Math.toIntExact(record.logicalRecordNumber());
            if (!"UNRESOLVED".equals(record.terminalState()) || resolvedRows.contains(row)) //$NON-NLS-1$
                continue;
            var items = itemsByRow.getOrDefault(row, List.of());
            if (items.stream().anyMatch(item -> "DIVIDEND".equals(item.transactionType()) && item.securityName() == null)) //$NON-NLS-1$
                issues.put(row, "Dividend booking requires a security identifier"); //$NON-NLS-1$
            else if (!items.isEmpty())
            {
                String messages = items.stream().flatMap(item -> item.messages().stream()).distinct()
                                .collect(java.util.stream.Collectors.joining("; ")); //$NON-NLS-1$
                issues.put(row, messages.isBlank() ? "The transaction candidate failed import validation" : messages); //$NON-NLS-1$
            }
            else
                issues.put(row, String.join("; ", record.diagnostics())); //$NON-NLS-1$
        }
        return issues;
    }

    private static String coverageError(int unresolved)
    {
        return unresolved + " CSV data row(s) are unresolved and cannot be silently discarded"; //$NON-NLS-1$
    }

    private static List<SecurityMatch> securityMatches(List<CsvImportService.BatchFileData> files, int tolerance)
    {
        var executions = new ArrayList<SecurityMatch>();
        var cashLegs = new ArrayList<SecurityMatch>();
        for (var file : files)
        {
            if (file.automatic() == null)
                continue;
            Map<String, Integer> fields = file.automatic().fields().stream().collect(java.util.stream.Collectors.toMap(
                            value -> value.canonicalField(), value -> value.columnIndex(), (left, right) -> left));
            Integer date = fields.get("bookingDate"); //$NON-NLS-1$
            Integer amount = fields.get("amount"); //$NON-NLS-1$
            if (date == null || amount == null)
                continue;
            for (int index = 0; index < file.automatic().records().size(); index++)
            {
                if (file.automatic().roles().get(index) != AutomaticCsvAnalyzer.Role.DATA)
                    continue;
                List<String> cells = file.automatic().records().get(index).cells();
                if (Math.max(date, amount) >= cells.size())
                    continue;
                LocalDateTime day = CsvImportService.parseDate(cells.get(date));
                BigDecimal money = CsvImportService.parseDecimal(cells.get(amount));
                if (day == null || money == null || money.signum() == 0)
                    continue;
                int row = index + 1;
                CsvSecurityIdentifierCandidate identifier = selectedIdentifier(file.preview(), row);
                if (identifier == null)
                    continue;
                Integer sharesColumn = fields.get("shares"); //$NON-NLS-1$
                BigDecimal shares = sharesColumn == null || sharesColumn >= cells.size() ? null
                                : CsvImportService.parseDecimal(cells.get(sharesColumn));
                var account = findAccount(file.client(), file.preview().accountId());
                if (shares != null && shares.signum() != 0 && fields.containsKey("price")) //$NON-NLS-1$
                {
                    var portfolio = findPortfolio(file.client(), file.preview().portfolioId());
                    if (portfolio == null)
                        continue;
                    Integer nameColumn = fields.get("securityName"); //$NON-NLS-1$
                    String name = nameColumn != null && nameColumn < cells.size() ? cells.get(nameColumn)
                                    : "Imported security " + (identifier.isin() != null ? identifier.isin() : identifier.wkn()); //$NON-NLS-1$
                    executions.add(new SecurityMatch(file.sessionId(), row, null, 0, identifier.wkn(), identifier.isin(),
                                    name, day, null, money, shares, currency(file, cells, fields), account, portfolio));
                }
                else if (account != null && file.preview().identifierFindings().stream().anyMatch(finding ->
                                finding.sourceRow() == row && finding.executionCorrelationRequired()))
                {
                    cashLegs.add(new SecurityMatch(null, 0, file.sessionId(), row, identifier.wkn(), identifier.isin(),
                                    null, day, day, money, null, currency(file, cells, fields), account, null));
                }
            }
        }
        var answer = new ArrayList<SecurityMatch>();
        for (SecurityMatch execution : executions)
        {
            List<SecurityMatch> candidates = cashLegs.stream().filter(value -> sameSecurity(value, execution))
                            .filter(value -> value.currency.equals(execution.currency))
                            .filter(value -> !value.cashSession.equals(execution.executionSession))
                            .filter(value -> value.account.equals(execution.account)
                                            || value.account.equals(execution.portfolio.getReferenceAccount()))
                            .filter(value -> execution.shares.signum() > 0 || value.amount.signum() > 0)
                            .filter(value -> value.amount.abs().compareTo(execution.amount.abs()) == 0)
                            .filter(value -> Math.abs(ChronoUnit.DAYS.between(value.date, execution.date)) <= tolerance)
                            .toList();
            if (candidates.size() == 1)
            {
                SecurityMatch cash = candidates.getFirst();
                String wkn = execution.wkn != null ? execution.wkn : cash.wkn;
                String isin = execution.isin != null ? execution.isin : cash.isin;
                try
                {
                    StatementSecurityResolver.resolve(files.getFirst().client(), isin, wkn, null,
                                    execution.portfolio.getUUID(), execution.date.toLocalDate());
                    answer.add(new SecurityMatch(execution.executionSession, execution.executionRow, cash.cashSession,
                                    cash.cashRow, wkn, isin, execution.name, execution.date, cash.date, cash.amount,
                                    execution.shares, cash.currency, cash.account, execution.portfolio));
                }
                catch (IllegalArgumentException e)
                {
                    // Both rows keep their original errors when their shared identifier is ambiguous.
                }
            }
        }
        Map<String, Long> cashUsage = answer.stream().collect(java.util.stream.Collectors.groupingBy(
                        value -> value.cashSession + ":" + value.cashRow, java.util.stream.Collectors.counting())); //$NON-NLS-1$
        return answer.stream().filter(value -> cashUsage.get(value.cashSession + ":" + value.cashRow) == 1L) //$NON-NLS-1$
                        .toList();
    }

    private static boolean hasHistoricalExecution(SecurityMatch match, name.abuchen.portfolio.model.BuySellEntry entry)
    {
        var cash = entry.getAccountTransaction();
        var position = entry.getPortfolioTransaction();
        return match.account.getTransactions().stream().filter(booked -> booked.getType() == cash.getType()
                        && booked.getMonetaryAmount().equals(cash.getMonetaryAmount())
                        && Objects.equals(booked.getSecurity(), cash.getSecurity())
                        && booked.getCrossEntry() instanceof name.abuchen.portfolio.model.BuySellEntry linked
                        && match.portfolio.equals(linked.getPortfolio())
                        && linked.getPortfolioTransaction().getShares() == position.getShares()
                        && (booked.getDateTime().toLocalDate().equals(match.date.toLocalDate())
                                        || booked.getDateTime().toLocalDate().equals(match.cashDate.toLocalDate())))
                        .limit(2).count() == 1;
    }

    private static boolean sameSecurity(SecurityMatch left, SecurityMatch right)
    {
        if (left.isin != null && right.isin != null && !left.isin.equalsIgnoreCase(right.isin)
                        || left.wkn != null && right.wkn != null && !left.wkn.equalsIgnoreCase(right.wkn))
            return false;
        return left.isin != null && left.isin.equalsIgnoreCase(right.isin)
                        || left.wkn != null && left.wkn.equalsIgnoreCase(right.wkn);
    }

    private static String currency(CsvImportService.BatchFileData file, List<String> cells, Map<String, Integer> fields)
    {
        Integer column = fields.get("currency"); //$NON-NLS-1$
        return column != null && column < cells.size() && cells.get(column).matches("[A-Za-z]{3}") //$NON-NLS-1$
                        ? cells.get(column).toUpperCase(Locale.ROOT)
                        : file.client().getBaseCurrency();
    }

    private static CsvSecurityIdentifierCandidate selectedIdentifier(CsvImportPreview preview, int sourceRow)
    {
        return preview.identifierFindings().stream().filter(value -> value.sourceRow() == sourceRow)
                        .filter(value -> value.selectedCandidateId() != null).flatMap(value -> value.candidates().stream()
                                        .filter(candidate -> candidate.candidateId().equals(value.selectedCandidateId())))
                        .findFirst().orElse(null);
    }

    private List<CsvImportService.BatchFileData> files(Batch batch)
    {
        var answer = new ArrayList<CsvImportService.BatchFileData>();
        for (String sessionId : batch.sessionIds)
            answer.add(csvImports.batchData(batch.documentId, sessionId));
        return List.copyOf(answer);
    }

    private Batch batch(String documentId, String batchId)
    {
        cleanupExpired();
        Batch batch = batches.get(batchId);
        if (batch == null || !batch.expiresAt.isAfter(clock.instant()) || !batch.documentId.equals(documentId))
            throw error(HttpStatus.NOT_FOUND, "CSV import batch was not found or has expired"); //$NON-NLS-1$
        return batch;
    }

    private static void requireSession(Batch batch, String sessionId)
    {
        if (!batch.sessionIds.contains(sessionId))
            throw error(HttpStatus.NOT_FOUND, "CSV file does not belong to this import batch"); //$NON-NLS-1$
    }

    private static Account requireAccount(Client client, String id)
    {
        Account account = findAccount(client, id);
        if (account == null)
            throw error(HttpStatus.BAD_REQUEST, "Select a valid destination account for the CSV file"); //$NON-NLS-1$
        return account;
    }

    private static Portfolio requirePortfolio(Client client, String id)
    {
        Portfolio portfolio = findPortfolio(client, id);
        if (portfolio == null)
            throw error(HttpStatus.BAD_REQUEST, "Select a valid destination portfolio for the CSV file"); //$NON-NLS-1$
        return portfolio;
    }

    private static Account findAccount(Client client, String id)
    {
        return id == null ? null
                        : client.getAccounts().stream().filter(account -> id.equals(account.getUUID())).findFirst()
                                        .orElse(null);
    }

    private static Portfolio findPortfolio(Client client, String id)
    {
        return id == null ? null
                        : client.getPortfolios().stream().filter(portfolio -> id.equals(portfolio.getUUID())).findFirst()
                                        .orElse(null);
    }

    private static List<CsvImportTarget> accounts(Client client)
    {
        return client.getAccounts().stream().map(account -> new CsvImportTarget(account.getUUID(), account.getName(),
                        account.getCurrencyCode())).toList();
    }

    private static List<CsvImportTarget> portfolios(Client client)
    {
        return client.getPortfolios().stream().map(portfolio -> new CsvImportTarget(portfolio.getUUID(),
                        portfolio.getName(), null)).toList();
    }

    private static MoneyValue money(Money money)
    {
        return money == null ? null
                        : new MoneyValue(BigDecimal.valueOf(money.getAmount(), Values.Amount.precision()),
                                        money.getCurrencyCode());
    }

    private void cleanupExpired()
    {
        cleanupExpired(new CleanupJobs.Progress());
    }

    synchronized void cleanupExpired(CleanupJobs.Progress progress)
    {
        Instant now = clock.instant();
        var expired = batches.values().stream().filter(batch -> !batch.expiresAt.isAfter(now)).toList();
        for (var batch : expired)
        {
            batch.sessionIds.removeIf(sessionId -> {
                try
                {
                    csvImports.discardExpiredBatchSession(batch.documentId, sessionId);
                    return true;
                }
                catch (IOException e)
                {
                    progress.failed();
                    LOG.warn("Unable to remove expired CSV batch files"); //$NON-NLS-1$
                    return false;
                }
            });
            if (batch.sessionIds.isEmpty())
            {
                batches.remove(batch.id);
                progress.removed();
            }
        }
    }

    @PreDestroy
    synchronized void cleanupAll()
    {
        batches.values().stream().toList().forEach(this::close);
    }

    private void close(Batch batch)
    {
        batches.remove(batch.id);
        batch.sessionIds.forEach(sessionId -> quietClose(batch.documentId, sessionId));
        batch.sessionIds.clear();
    }

    private void quietClose(String documentId, String sessionId)
    {
        try
        {
            csvImports.closeBatchSession(documentId, sessionId);
        }
        catch (CsvImportException ignore)
        {
            // Session already expired or was removed.
        }
    }

    private static CsvImportException error(HttpStatus status, String message)
    {
        return new CsvImportException(status, message);
    }

    private static final Context EMPTY_CONTEXT = new Context()
    {
        @Override
        public Account getAccount(String currencyCode)
        {
            return null;
        }

        @Override
        public Portfolio getPortfolio()
        {
            return null;
        }

        @Override
        public Account getSecondaryAccount(String currencyCode)
        {
            return null;
        }

        @Override
        public Portfolio getSecondaryPortfolio()
        {
            return null;
        }
    };

    private enum Direction
    {
        IN, OUT
    }

    private enum Decision
    {
        TRANSFER, SEPARATE, IGNORE
    }

    private record Normalized(String id, String sessionId, String fileName, int sourceRow, Account account,
                    AccountTransaction transaction, Direction direction, String status, boolean persisted)
    {
    }

    private record Pair(Normalized withdrawal, Normalized deposit, int days)
    {
    }

    private record SecurityMatch(String executionSession, int executionRow, String cashSession, int cashRow,
                    String wkn, String isin, String name, LocalDateTime date, LocalDateTime cashDate,
                    BigDecimal amount, BigDecimal shares, String currency, Account account, Portfolio portfolio)
    {
        PortfolioTransaction.Type type()
        {
            return amount.signum() < 0 ? PortfolioTransaction.Type.BUY
                            : PortfolioTransaction.Type.SELL;
        }
    }

    private static final class Candidate
    {
        private final String id;
        private final Normalized withdrawal;
        private final Normalized deposit;
        private final double confidence;
        private final String level;
        private final List<String> reasons;
        private Decision decision;
        private final boolean existingDuplicate;

        private Candidate(String id, Normalized withdrawal, Normalized deposit, double confidence, String level,
                        List<String> reasons, Decision decision, boolean existingDuplicate)
        {
            this.id = id;
            this.withdrawal = withdrawal;
            this.deposit = deposit;
            this.confidence = confidence;
            this.level = level;
            this.reasons = reasons;
            this.decision = decision;
            this.existingDuplicate = existingDuplicate;
        }

        private boolean uses(String itemId)
        {
            return withdrawal.id.equals(itemId) || deposit.id.equals(itemId);
        }

        private boolean historical()
        {
            return withdrawal.persisted || deposit.persisted;
        }
    }

    private static final class Batch
    {
        private final String id;
        private final String documentId;
        private final Client client;
        private final long dataVersion;
        private final String classificationToken;
        private final Instant createdAt;
        private final Instant expiresAt;
        private final List<String> sessionIds = new ArrayList<>();
        private int dateToleranceDays = DEFAULT_DATE_TOLERANCE_DAYS;
        private boolean analyzed;
        private List<Candidate> candidates = List.of();
        private Set<String> existingDuplicateItemIds = Set.of();
        private Map<String, Set<Integer>> transferConflicts = Map.of();
        private List<SecurityMatch> securityMatches = List.of();
        private final List<CsvOpeningBalance> openingBalances = new ArrayList<>();

        private Batch(String id, String documentId, Client client, long dataVersion, String classificationToken,
                        Instant createdAt,
                        Instant expiresAt)
        {
            this.id = id;
            this.documentId = documentId;
            this.client = client;
            this.dataVersion = dataVersion;
            this.classificationToken = classificationToken;
            this.createdAt = createdAt;
            this.expiresAt = expiresAt;
        }
    }
}
