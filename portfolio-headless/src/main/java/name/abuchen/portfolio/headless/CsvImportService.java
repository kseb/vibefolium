package name.abuchen.portfolio.headless;

import java.io.IOException;
import java.io.InputStream;
import java.math.BigDecimal;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.text.MessageFormat;
import java.text.NumberFormat;
import java.text.ParsePosition;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

import jakarta.annotation.PreDestroy;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

import name.abuchen.portfolio.Messages;
import name.abuchen.portfolio.datatransfer.Extractor;
import name.abuchen.portfolio.datatransfer.Extractor.Item;
import name.abuchen.portfolio.datatransfer.ImportAction;
import name.abuchen.portfolio.datatransfer.ImportAction.Context;
import name.abuchen.portfolio.datatransfer.ImportAction.Status;
import name.abuchen.portfolio.datatransfer.SecurityCache;
import name.abuchen.portfolio.datatransfer.actions.DetectDuplicatesAction;
import name.abuchen.portfolio.datatransfer.actions.InsertAction;
import name.abuchen.portfolio.datatransfer.csv.CSVExtractor;
import name.abuchen.portfolio.datatransfer.csv.CSVImporter;
import name.abuchen.portfolio.datatransfer.csv.CSVImporter.AmountField;
import name.abuchen.portfolio.datatransfer.csv.CSVImporter.DateField;
import name.abuchen.portfolio.datatransfer.csv.CSVImporter.EnumField;
import name.abuchen.portfolio.datatransfer.csv.CSVImporter.EnumMapFormat;
import name.abuchen.portfolio.datatransfer.csv.CSVImporter.Field;
import name.abuchen.portfolio.datatransfer.csv.CSVImporter.FieldFormat;
import name.abuchen.portfolio.datatransfer.csv.HeadlessCsvExtractors;
import name.abuchen.portfolio.datatransfer.traderepublic.TradeRepublicCSVExtractor;
import name.abuchen.portfolio.datatransfer.xtb.XTBCSVExtractor;
import name.abuchen.portfolio.headless.ApiDtos.CsvAmountSemantics;
import name.abuchen.portfolio.headless.ApiDtos.CsvColumnMapping;
import name.abuchen.portfolio.headless.ApiDtos.CsvImportItem;
import name.abuchen.portfolio.headless.ApiDtos.CsvImportMode;
import name.abuchen.portfolio.headless.ApiDtos.CsvImportPreview;
import name.abuchen.portfolio.headless.ApiDtos.CsvImportResult;
import name.abuchen.portfolio.headless.ApiDtos.CsvImportProfile;
import name.abuchen.portfolio.headless.ApiDtos.CsvProfileDetection;
import name.abuchen.portfolio.headless.ApiDtos.CsvImportTarget;
import name.abuchen.portfolio.headless.ApiDtos.CsvCreateAccountRequest;
import name.abuchen.portfolio.headless.ApiDtos.CsvCreatePortfolioRequest;
import name.abuchen.portfolio.headless.ApiDtos.CsvIdentifierSelection;
import name.abuchen.portfolio.headless.ApiDtos.CsvOpeningBalance;
import name.abuchen.portfolio.headless.ApiDtos.CsvMappingRequest;
import name.abuchen.portfolio.headless.ApiDtos.CsvSecurityIdentifierCandidate;
import name.abuchen.portfolio.headless.ApiDtos.CsvSecurityIdentifierFinding;
import name.abuchen.portfolio.headless.ApiDtos.CsvSourceColumn;
import name.abuchen.portfolio.headless.ApiDtos.CsvProfileColumn;
import name.abuchen.portfolio.headless.ApiDtos.CsvTargetField;
import name.abuchen.portfolio.headless.ApiDtos.CsvTypeMapping;
import name.abuchen.portfolio.headless.ApiDtos.MoneyValue;
import name.abuchen.portfolio.model.Account;
import name.abuchen.portfolio.model.AccountTransaction;
import name.abuchen.portfolio.model.AccountTransferEntry;
import name.abuchen.portfolio.model.BuySellEntry;
import name.abuchen.portfolio.model.Client;
import name.abuchen.portfolio.model.ClientReconstruction;
import name.abuchen.portfolio.model.Portfolio;
import name.abuchen.portfolio.model.PortfolioTransaction;
import name.abuchen.portfolio.model.PortfolioTransferEntry;
import name.abuchen.portfolio.model.Security;
import name.abuchen.portfolio.model.Transaction;
import name.abuchen.portfolio.model.Transaction.Unit;
import name.abuchen.portfolio.money.Money;
import name.abuchen.portfolio.money.Values;

/**
 * Canonical CSV import-session pipeline. A direct upload is a session with one
 * file; {@link CsvImportBatchService} composes one or more of these same file
 * sessions and adds only cross-file review orchestration.
 */
@Service
public class CsvImportService
{
    private static final Logger LOG = LoggerFactory.getLogger(CsvImportService.class);

    private static final long MAX_CSV_BYTES = 10L * 1024 * 1024;
    private static final Duration DEFAULT_SESSION_LIFETIME = Duration.ofMinutes(45);
    static final String UNIFIED_TRANSACTION_EXTRACTOR = HeadlessCsvExtractors.MIXED_TRANSACTIONS;
    private static final Map<String, java.util.function.Function<Client, Extractor>> CORE_FORMATS = Map.of(
                    "trade-republic", TradeRepublicCSVExtractor::new,
                    "xtb", XTBCSVExtractor::new);
    private static final Set<String> TRANSACTION_EXTRACTORS = Set.of("transaction", //$NON-NLS-1$
                    "account-transaction", "portfolio-transaction"); //$NON-NLS-1$ //$NON-NLS-2$

    static final String OPENING_BALANCE_SOURCE = "MANUAL_OPENING_BALANCE"; //$NON-NLS-1$

    private final PortfolioDocumentService documents;
    private final DatabaseCsvWorkspaceAccess databaseWorkspaces;
    private final Clock clock;
    private final Duration sessionLifetime;
    private final Map<String, CsvSession> sessions = new ConcurrentHashMap<>();

    @Autowired
    public CsvImportService(DatabaseCsvWorkspaceAccess databaseWorkspaces)
    {
        this(null, databaseWorkspaces, Clock.systemUTC(), DEFAULT_SESSION_LIFETIME);
    }

    public CsvImportService(PortfolioDocumentService documents)
    {
        this(documents, Clock.systemUTC(), DEFAULT_SESSION_LIFETIME);
    }

    CsvImportService(PortfolioDocumentService documents, Clock clock, Duration sessionLifetime)
    {
        this(documents, null, clock, sessionLifetime);
    }

    private CsvImportService(PortfolioDocumentService documents, DatabaseCsvWorkspaceAccess databaseWorkspaces,
                    Clock clock, Duration sessionLifetime)
    {
        this.documents = documents;
        this.databaseWorkspaces = databaseWorkspaces;
        this.clock = clock;
        this.sessionLifetime = sessionLifetime;
    }

    public synchronized CsvImportPreview upload(String documentId, MultipartFile upload)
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
        return upload(documentId, upload, client, dataVersion, classificationToken);
    }

    synchronized CsvImportPreview upload(String documentId, MultipartFile upload, Client client, long dataVersion)
    {
        return upload(documentId, upload, client, dataVersion, null);
    }

    synchronized CsvImportPreview upload(String documentId, MultipartFile upload, Client client, long dataVersion,
                    String classificationToken)
    {
        if (upload == null || upload.isEmpty())
            throw error(HttpStatus.BAD_REQUEST, "Select a non-empty CSV file"); //$NON-NLS-1$

        String fileName = safeFileName(upload.getOriginalFilename());
        Path original = null;
        Path temporary = null;
        try
        {
            original = Files.createTempFile("pp-csv-import-", ".csv"); //$NON-NLS-1$ //$NON-NLS-2$
            stream(upload, original);
            DecodedCsv decoded = decode(Files.readAllBytes(original));
            String content = decoded.content;
            if (content.indexOf('\0') >= 0)
                throw error(HttpStatus.UNPROCESSABLE_ENTITY, "CSV file contains invalid control characters"); //$NON-NLS-1$
            temporary = original;
            if (!StandardCharsets.UTF_8.name().equals(decoded.encoding))
            {
                temporary = Files.createTempFile("pp-csv-utf8-", ".csv");
                Files.writeString(temporary, content, StandardCharsets.UTF_8);
            }
            AutomaticCsvAnalyzer.Result automatic = AutomaticCsvAnalyzer.analyze(content, decoded.encoding);
            int skipRows = Math.max(0, automatic.headerRecord() - 1);
            char delimiter = automatic.delimiter();
            int skipTrailingRows = automaticTrailingRows(automatic);

            var importer = new CSVImporter(client, temporary.toFile());
            importer.setExtractor(HeadlessCsvExtractors.mixed(importer));
            importer.setEncoding(StandardCharsets.UTF_8);
            importer.setDelimiter(delimiter);
            importer.setSkipLines(parserSkipRows(automatic, skipRows));
            importer.setSkipLinesAtEnd(parserTrailingRows(automatic, skipTrailingRows));
            importer.processFile(true);
            applyAutomaticMappings(importer, automatic);

            Instant createdAt = clock.instant();
            var session = new CsvSession(UUID.randomUUID().toString(), documentId, fileName, temporary, original, content,
                            createdAt, createdAt.plus(sessionLifetime), client, dataVersion, classificationToken,
                            importer);
            session.skipRows = skipRows;
            session.skipTrailingRows = skipTrailingRows;
            session.sourceEncoding = decoded.encoding;
            session.automatic = automatic;
            session.statementReconciliation = upload instanceof ReconciliationDocument;
            session.parserRows = automatic.records().stream().filter(record -> !record.raw().isBlank())
                            .mapToInt(record -> Math.toIntExact(record.number())).toArray();
            var target = CsvTargetMatcher.detect(client, fileName, automatic);
            session.accountId = target.accountId();
            session.portfolioId = target.portfolioId();
            session.targetDetection = new ApiDtos.CsvTargetDetection(target.accountReason(), target.portfolioReason());
            var preview = refresh(session);
            sessions.put(session.id, session);
            temporary = null;
            original = null;
            return preview;
        }
        catch (CsvImportException e)
        {
            throw e;
        }
        catch (IOException | RuntimeException e)
        {
            LOG.warn("Unable to analyze CSV import {}", fileName, e); //$NON-NLS-1$
            throw error(HttpStatus.UNPROCESSABLE_ENTITY, "The CSV file could not be parsed safely"); //$NON-NLS-1$
        }
        finally
        {
            deleteFiles(temporary, original);
        }
    }

    public synchronized CsvImportPreview createAccount(String documentId, String sessionId,
                    CsvCreateAccountRequest request)
    {
        CsvSession session = session(documentId, sessionId);
        Account account = addAccount(session.client, request, session.openingBalances);
        session.accountId = account.getUUID();
        return refresh(session);
    }

    public synchronized CsvImportPreview createPortfolio(String documentId, String sessionId,
                    CsvCreatePortfolioRequest request)
    {
        CsvSession session = session(documentId, sessionId);
        if (request == null || request.name() == null || request.name().isBlank())
            throw error(HttpStatus.BAD_REQUEST, "Portfolio name is required"); //$NON-NLS-1$
        Account reference = session.client.getAccounts().stream()
                        .filter(account -> account.getUUID().equals(request.referenceAccountId())).findFirst()
                        .orElseThrow(() -> error(HttpStatus.BAD_REQUEST, "Select a valid reference account")); //$NON-NLS-1$
        var portfolio = new Portfolio(request.name().strip());
        portfolio.setReferenceAccount(reference);
        session.client.addPortfolio(portfolio);
        session.portfolioId = portfolio.getUUID();
        return refresh(session);
    }

    public synchronized CsvImportPreview updateMapping(String documentId, String sessionId, CsvMappingRequest request)
    {
        CsvSession session = session(documentId, sessionId);
        if (request == null)
            throw error(HttpStatus.BAD_REQUEST, "CSV mapping is required"); //$NON-NLS-1$

        String previousImportType = importType(session);
        String importType = request.importType() != null ? request.importType() : previousImportType;
        if (isCoreFormat(importType))
            return useCoreFormat(session, importType, request.accountId(), request.portfolioId());

        CSVExtractor extractor = HeadlessCsvExtractors.find(session.importer, importType)
                        .filter(candidate -> TRANSACTION_EXTRACTORS.contains(candidate.getCode()))
                        .orElseThrow(() -> error(HttpStatus.BAD_REQUEST, "Unsupported CSV transaction import type")); //$NON-NLS-1$
        session.importer.setExtractor(extractor);

        int skipRows = request.skipRows() != null ? parseSkipRows(request.skipRows()) : session.skipRows;
        if (skipRows < 0)
            throw error(HttpStatus.BAD_REQUEST, "skipRows must be zero or greater"); //$NON-NLS-1$
        int skipTrailingRows = request.skipTrailingRows() != null ? parseSkipRows(request.skipTrailingRows())
                        : session.skipTrailingRows;
        if (skipTrailingRows < 0)
            throw error(HttpStatus.BAD_REQUEST, "skipTrailingRows must be zero or greater"); //$NON-NLS-1$
        boolean skipRowsChanged = skipRows != session.skipRows;
        char delimiter = skipRowsChanged ? detectDelimiter(session.content, skipRows)
                        : parseDelimiter(request.delimiter(), session.importer.getDelimiter());
        session.importer.setSkipLines(session.automatic != null ? parserSkipRows(session.automatic, skipRows) : skipRows);
        session.importer.setSkipLinesAtEnd(session.automatic != null
                        ? parserTrailingRows(session.automatic, skipTrailingRows)
                        : skipTrailingRows);
        session.importer.setDelimiter(delimiter);
        try
        {
            session.importer.processFile(true);
        }
        catch (IOException e)
        {
            throw error(HttpStatus.UNPROCESSABLE_ENTITY, "The CSV file could not be parsed safely"); //$NON-NLS-1$
        }
        validateSkippedContent(session.importer, skipRows);

        if (session.coreFormat != null)
        {
            if (UNIFIED_TRANSACTION_EXTRACTOR.equals(importType))
                applyAutomaticMappings(session.importer, session.automatic);
            session.exactTypes.clear();
        }
        else if (!skipRowsChanged)
        {
            applyMappings(session.importer, request.columns());
            rememberExactTypes(session, request.columns());
            normalizeAutomaticTypes(session.importer,
                            request.columns() != null ? request.columns() : List.of());
            applyZeroValueDeliveries(session.importer, request.columns());
        }
        session.coreFormat = null;
        session.skipRows = skipRows;
        session.skipTrailingRows = skipTrailingRows;
        if (!Objects.equals(session.accountId, request.accountId()) || !Objects.equals(session.portfolioId, request.portfolioId()))
            session.targetDetection = null;
        session.accountId = request.accountId();
        session.portfolioId = request.portfolioId();
        session.amountSemanticsExplicit |= request.amountSemantics() != null;
        session.amountSemantics = request.amountSemantics() != null ? request.amountSemantics()
                        : session.amountSemantics;
        applyIdentifierSelections(session, request.identifierSelections());
        session.profileErrors = List.of();
        return refresh(session);
    }

    private static void applyIdentifierSelections(CsvSession session,
                    List<CsvIdentifierSelection> identifierSelections)
    {
        if (identifierSelections != null)
        {
            var selections = new HashMap<Integer, String>();
            for (CsvIdentifierSelection selection : identifierSelections)
            {
                if (selection == null || selection.sourceRow() <= 0 || selection.candidateId() == null
                                || selection.candidateId().isBlank())
                    throw error(HttpStatus.BAD_REQUEST, "Invalid CSV security identifier selection"); //$NON-NLS-1$
                if (selections.put(selection.sourceRow(), selection.candidateId()) != null)
                    throw error(HttpStatus.BAD_REQUEST, "Select at most one security identifier per CSV row"); //$NON-NLS-1$
            }
            session.identifierSelections.clear();
            session.identifierSelections.putAll(selections);
        }
    }

    public synchronized CsvImportPreview applyProfile(String documentId, String sessionId, CsvImportProfile profile)
    {
        CsvSession session = session(documentId, sessionId);
        if (profile == null || !documentId.equals(profile.documentId()))
            throw error(HttpStatus.BAD_REQUEST, "CSV profile belongs to a different portfolio document"); //$NON-NLS-1$

        if (isCoreFormat(profile.importType()))
            return useCoreFormat(session, profile.importType(), profile.targetAccountId(), profile.targetPortfolioId());

        CSVExtractor extractor = HeadlessCsvExtractors.find(session.importer, profile.importType())
                        .filter(candidate -> TRANSACTION_EXTRACTORS.contains(candidate.getCode()))
                        .orElseThrow(() -> error(HttpStatus.BAD_REQUEST, "CSV profile uses an unsupported import type")); //$NON-NLS-1$
        session.importer.setExtractor(extractor);
        char delimiter = parseDelimiter(profile.delimiter(), session.importer.getDelimiter());
        session.importer.setSkipLines(profile.skipRows());
        session.importer.setSkipLinesAtEnd(profile.skipTrailingRows());
        session.importer.setDelimiter(delimiter);
        try
        {
            session.importer.processFile(true);
        }
        catch (IOException e)
        {
            throw error(HttpStatus.UNPROCESSABLE_ENTITY, "The CSV file could not be parsed safely"); //$NON-NLS-1$
        }
        validateSkippedContent(session.importer, profile.skipRows());

        var available = new HashMap<HeaderIdentity, Integer>();
        var occurrences = new HashMap<String, Integer>();
        for (CSVImporter.Column column : session.importer.getColumns())
        {
            int occurrence = occurrences.merge(column.getLabel(), 1, Integer::sum) - 1;
            available.put(new HeaderIdentity(column.getLabel(), occurrence), column.getColumnIndex());
        }
        var errors = new ArrayList<String>();
        var mappings = new ArrayList<CsvColumnMapping>();
        for (CsvProfileColumn column : profile.columns())
        {
            Integer index = available.get(new HeaderIdentity(column.sourceHeader(), column.headerOccurrence()));
            if (index == null)
            {
                errors.add("Profile expects CSV column '" + column.sourceHeader() + "'" //$NON-NLS-1$ //$NON-NLS-2$
                                + (column.headerOccurrence() > 0 ? " (occurrence " + (column.headerOccurrence() + 1) + ")" : "")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                continue;
            }
            mappings.add(new CsvColumnMapping(index, column.targetField(), column.decimalSeparator(),
                            column.typeMappings(), column.exactTypeMappings()));
        }
        applyMappings(session.importer, mappings);
        rememberExactTypes(session, mappings);
        normalizeAutomaticTypes(session.importer, mappings);
        applyZeroValueDeliveries(session.importer, mappings);
        session.coreFormat = null;
        session.skipRows = profile.skipRows();
        session.skipTrailingRows = profile.skipTrailingRows();
        session.targetDetection = null;
        session.accountId = profile.targetAccountId();
        session.portfolioId = profile.targetPortfolioId();
        session.amountSemanticsExplicit = true;
        session.amountSemantics = profile.amountSemantics() != null ? profile.amountSemantics()
                        : CsvAmountSemantics.AMOUNT_IS_FINAL;
        session.profileErrors = List.copyOf(errors);
        return refresh(session);
    }

    public synchronized CsvImportPreview applyProfileManually(String documentId, String sessionId,
                    CsvImportProfile profile)
    {
        applyProfile(documentId, sessionId, profile);
        CsvSession session = session(documentId, sessionId);
        session.profileDetection = null;
        return refresh(session);
    }

    synchronized ProfileConfiguration profileConfiguration(String documentId, String sessionId)
    {
        CsvSession session = session(documentId, sessionId);
        if (session.preview == null || session.preview.errorCount() > 0)
            throw error(HttpStatus.CONFLICT, "Resolve all CSV mapping errors before saving a profile"); //$NON-NLS-1$
        var occurrences = new HashMap<String, Integer>();
        var columns = new ArrayList<CsvProfileColumn>();
        for (CsvSourceColumn column : session.preview.sourceColumns())
        {
            int occurrence = occurrences.merge(column.header(), 1, Integer::sum) - 1;
            if (session.coreFormat == null && column.targetField() != null)
                columns.add(new CsvProfileColumn(column.header(), occurrence, column.targetField(),
                                column.decimalSeparator(), column.typeMappings(), column.exactTypeMappings()));
        }
        return new ProfileConfiguration(session.preview.importType(), session.preview.amountSemantics(), session.skipRows,
                        session.skipTrailingRows,
                        session.preview.delimiter(), session.accountId, session.portfolioId, List.copyOf(columns),
                        session.preview.sourceColumns().stream().map(CsvSourceColumn::header).toList(),
                        session.preview.sourceColumns().size(), session.fileName);
    }

    synchronized CsvStructure structure(String documentId, String sessionId, int skipRows, String delimiter)
    {
        CsvSession session = session(documentId, sessionId);
        char configured = parseDelimiter(delimiter, session.importer.getDelimiter());
        try
        {
            char detected = detectDelimiter(session.content, skipRows);
            var importer = new CSVImporter(session.client, session.file.toFile());
            importer.setEncoding(StandardCharsets.UTF_8);
            importer.setSkipLines(skipRows);
            importer.setDelimiter(configured);
            importer.processFile(true);
            validateSkippedContent(importer, skipRows);
            return new CsvStructure(importer.getColumns() == null ? List.of()
                            : java.util.Arrays.stream(importer.getColumns()).map(CSVImporter.Column::getLabel).toList(),
                            printableDelimiter(detected));
        }
        catch (IOException | RuntimeException e)
        {
            return new CsvStructure(List.of(), printableDelimiter(configured));
        }
    }

    synchronized void setProfileDetection(String documentId, String sessionId, CsvProfileDetection detection)
    {
        CsvSession session = session(documentId, sessionId);
        session.profileDetection = detection;
        if (session.preview != null)
            refresh(session);
    }

    synchronized CsvImportPreview restore(String documentId, String sessionId, CsvImportPreview snapshot)
    {
        session(documentId, sessionId).amountSemanticsExplicit = snapshot.amountDetection() != null
                        && snapshot.amountDetection().explicitSelection();
        List<CsvColumnMapping> mappings = snapshot.sourceColumns().stream()
                        .map(column -> new CsvColumnMapping(column.columnIndex(), column.targetField(),
                                        column.decimalSeparator(), column.typeMappings(), column.exactTypeMappings()))
                        .toList();
        var request = new CsvMappingRequest(snapshot.importType(), snapshot.delimiter(),
                        BigDecimal.valueOf(snapshot.skipRows()), BigDecimal.valueOf(snapshot.skipTrailingRows()),
                        mappings, snapshot.accountId(), snapshot.portfolioId(), snapshot.identifierFindings().stream()
                                        .filter(value -> "SELECTED".equals(value.status())) //$NON-NLS-1$
                                        .map(value -> new CsvIdentifierSelection(value.sourceRow(),
                                                        value.selectedCandidateId()))
                                        .toList(), snapshot.amountDetection() != null && snapshot.amountDetection().explicitSelection()
                                                        ? snapshot.amountSemantics() : null);

        // A skip-row change deliberately reparses before applying mappings. Apply the same
        // request twice so the second pass restores the uploaded preview's exact mapping.
        updateMapping(documentId, sessionId, request);
        return updateMapping(documentId, sessionId, request);
    }

    public synchronized CsvImportResult confirm(String documentId, String sessionId)
    {
        if (databaseWorkspaces != null)
            return confirmLocked(documentId, sessionId);
        return documents.withClientLock(documentId, client -> confirmLocked(documentId, sessionId));
    }

    private CsvImportResult confirmLocked(String documentId, String sessionId)
    {
        CsvSession session = session(documentId, sessionId);
        if (databaseWorkspaces == null && documents.getClient(documentId) != session.client)
            throw error(HttpStatus.CONFLICT,
                            "The portfolio document changed after this CSV preview; create a new import session"); //$NON-NLS-1$
        if (session.preview == null || session.preview.errorCount() > 0)
            throw error(HttpStatus.CONFLICT, "Resolve all blocking CSV import errors before confirmation"); //$NON-NLS-1$

        int imported = 0;
        int skipped = 0;
        int duplicates = 0;
        int warnings = 0;
        int failed = 0;
        Set<Security> newSecurities = new HashSet<>();
        var insert = new InsertAction(session.client);
        var context = context(session);

        try
        {
            Set<String> transferRows = new HashSet<>();
            for (CsvTransferMatcher.Match match : session.transferMatches)
            {
                if (!"HIGH".equals(match.confidenceLevel()) //$NON-NLS-1$
                                || !transferRows.add(match.withdrawal().id())
                                || !transferRows.add(match.deposit().id()))
                    continue;
                linkTransfer(match);
                imported += (match.withdrawal().persisted() ? 0 : 1) + (match.deposit().persisted() ? 0 : 1);
            }

            for (int index = 0; index < session.evaluated.size(); index++)
            {
                EvaluatedItem candidate = session.evaluated.get(index);
                if (transferRows.contains(session.id + ":" + index)) //$NON-NLS-1$
                    continue;
                if (candidate.duplicate)
                {
                    duplicates++;
                    skipped++;
                    continue;
                }
                if (candidate.blocking)
                {
                    skipped++;
                    continue;
                }

                boolean securityItem = candidate.item instanceof Extractor.SecurityItem;
                boolean wasNew = candidate.item.getSecurity() != null
                                && !session.client.getSecurities().contains(candidate.item.getSecurity());
                try
                {
                    Status status = candidate.item.apply(insert, context);
                    if (status.getCode() == Status.Code.ERROR)
                    {
                        failed++;
                        continue;
                    }
                    if (!securityItem)
                        imported++;
                    if (!securityItem && candidate.warning)
                        warnings++;
                    if (wasNew && session.client.getSecurities().contains(candidate.item.getSecurity()))
                        newSecurities.add(candidate.item.getSecurity());
                }
                catch (RuntimeException e)
                {
                    failed++;
                    LOG.error("CSV import item failed for session {}", session.id, e); //$NON-NLS-1$
                }
            }

            if (databaseWorkspaces != null)
            {
                applyOpeningBalances(session.client, session.openingBalances);
                var workspace = databaseWorkspaces.commit(documentId, session.dataVersion,
                                session.classificationToken, session.client);
                return new CsvImportResult(session.id, imported, skipped, duplicates, warnings, failed,
                                newSecurities.size(), null, workspace, finalCoverage(session, duplicates, failed));
            }
            if (imported > 0)
                documents.markDirty(documentId, "CSV_IMPORT"); //$NON-NLS-1$

            return new CsvImportResult(session.id, imported, skipped, duplicates, warnings, failed,
                            newSecurities.size(), documents.getDocument(documentId), null,
                            finalCoverage(session, duplicates, failed));
        }
        finally
        {
            sessions.remove(session.id);
            deleteFiles(session.file, session.originalFile);
        }
    }

    private static ApiDtos.CsvCoverage finalCoverage(CsvSession session, int duplicates, int failed)
    {
        if (session.preview == null || session.preview.automaticAnalysis() == null)
            return null;
        var before = session.preview.automaticAnalysis().coverage();
        int unresolved = failed;
        int importedRows = Math.max(0,
                        before.dataRecords() - duplicates - before.linkedAsTransfer() - before.ignoredWithReason()
                                        - unresolved);
        return new ApiDtos.CsvCoverage(before.logicalRecords(), before.structuralRecords(), before.dataRecords(),
                        importedRows, duplicates, before.linkedAsTransfer(), before.ignoredWithReason(), unresolved);
    }

    public synchronized void cancel(String documentId, String sessionId)
    {
        CsvSession session = session(documentId, sessionId);
        sessions.remove(session.id);
        deleteFiles(session.file, session.originalFile);
    }

    synchronized void discardForWorkspaces(Set<String> workspaceIds) throws IOException
    {
        for (var session : sessions.values())
            if (workspaceIds.contains(session.documentId))
                deleteSessionFiles(session);
    }

    private void deleteSessionFiles(CsvSession session) throws IOException
    {
        if (session.file != null)
            Files.deleteIfExists(session.file);
        if (session.originalFile != null && !session.originalFile.equals(session.file))
            Files.deleteIfExists(session.originalFile);
        sessions.remove(session.id);
    }

    synchronized BatchFileData batchData(String documentId, String sessionId)
    {
        CsvSession session = session(documentId, sessionId);
        var items = new ArrayList<BatchEvaluatedItem>();
        for (int index = 0; index < session.evaluated.size(); index++)
        {
            EvaluatedItem evaluated = session.evaluated.get(index);
            items.add(new BatchEvaluatedItem(session.id + ":" + index, evaluated.item, evaluated.blocking, //$NON-NLS-1$
                            evaluated.warning, evaluated.duplicate, evaluated.messages));
        }
        return new BatchFileData(session.id, session.fileName, session.client, session.preview,
                        List.copyOf(items), session.coreFormat == null ? session.automatic : null, session.rowErrors);
    }

    synchronized void closeBatchSession(String documentId, String sessionId)
    {
        CsvSession session = session(documentId, sessionId);
        sessions.remove(session.id);
        deleteFiles(session.file, session.originalFile);
    }

    synchronized void discardExpiredBatchSession(String documentId, String sessionId) throws IOException
    {
        var session = sessions.get(sessionId);
        if (session != null && session.documentId.equals(documentId))
            deleteSessionFiles(session);
    }

    record BatchEvaluatedItem(String id, Item item, boolean blocking, boolean warning, boolean duplicate,
                    List<String> messages)
    {
    }

    record BatchFileData(String sessionId, String fileName, Client client, CsvImportPreview preview,
                    List<BatchEvaluatedItem> items, AutomaticCsvAnalyzer.Result automatic,
                    List<RowExtractionError> rowErrors)
    {
    }

    record RowExtractionError(int sourceRow, String message)
    {
    }

    private CsvImportPreview refresh(CsvSession session)
    {
        var globalErrors = new ArrayList<>(session.profileErrors);
        if (session.coreFormat == null)
        {
            validateStructure(session.importer, globalErrors);
            validateMappings(session.importer, globalErrors);
        }

        Account account = resolveAccount(session.client, session.accountId, globalErrors);
        Portfolio portfolio = resolvePortfolio(session.client, session.portfolioId, globalErrors);

        List<Exception> extractionErrors = new ArrayList<>();
        List<Item> extracted;
        if (session.coreFormat != null)
        {
            var extractor = CORE_FORMATS.get(session.coreFormat).apply(session.client);
            var input = new Extractor.InputFile(session.originalFile.toFile())
            {
                @Override
                public String getName()
                {
                    return session.fileName;
                }
            };
            var cache = new SecurityCache(session.client);
            extracted = new ArrayList<>(extractor.extract(cache, input, extractionErrors));
            extractor.postProcessing(extracted);
            cache.addMissingSecurityItems(Map.of(extractor, extracted));
        }
        else
        {
            extracted = new ArrayList<>(session.importer.createItems(extractionErrors));
            CsvAmountSemanticsNormalizer.attachMappedCharges(session.importer, extracted);
        }
        if (session.automatic != null)
        {
            for (Item item : extracted)
            {
                Object sourceRow = item.getData(CSVImporter.SOURCE_ROW_DATA_KEY);
                if (sourceRow instanceof Integer parserRecord)
                    item.setData(CSVImporter.SOURCE_ROW_DATA_KEY,
                                    logicalRowForParserRecord(session, parserRecord));
            }
        }
        List<CsvSecurityIdentifierFinding> identifierFindings = session.coreFormat != null ? List.of()
                        : identifierFindings(session);
        Map<Integer, CsvSecurityIdentifierFinding> identifiersByRow = identifierFindings.stream().collect(
                        java.util.stream.Collectors.toMap(CsvSecurityIdentifierFinding::sourceRow, value -> value));
        if (session.coreFormat == null)
        {
            supplementTextIdentifiedRows(session, extracted, identifiersByRow);
            supplementTextEncodedIncomeRows(session, extracted, identifiersByRow);
            applyTextIdentifiers(session, extracted, identifiersByRow);
            session.amountDetection = detectTextAmounts(session, extracted, globalErrors);
            boolean hasAmountEvidence = session.amountSemanticsExplicit
                            || "DETECTED".equals(session.amountDetection.status()); //$NON-NLS-1$
            Set<Item> inferredGross = session.statementReconciliation && !hasAmountEvidence
                            && "UNVERIFIED".equals(session.amountDetection.status()) //$NON-NLS-1$
                                            ? inferredGrossStatements(session, account, extracted) : Set.of();
            extracted.stream().filter(item -> hasAmountEvidence || inferredGross.contains(item))
                            .forEach(item -> item.setData("headless.csv.verifiedAmount", Boolean.TRUE)); //$NON-NLS-1$
            CsvAmountSemanticsNormalizer.normalizeEmbedded(extracted, session.amountSemantics, inferredGross);
        }
        else
        {
            session.amountDetection = null;
        }
        pruneUnreferencedSecurityItems(extracted);
        Set<Integer> resolvedExtractionRows = extracted.stream()
                        .filter(item -> !(item instanceof Extractor.SecurityItem))
                        .map(item -> item.getData(CSVImporter.SOURCE_ROW_DATA_KEY)).filter(Integer.class::isInstance)
                        .map(Integer.class::cast).collect(java.util.stream.Collectors.toSet());
        List<RowExtractionError> missingInformation = missingInformation(session, identifiersByRow,
                        resolvedExtractionRows);
        Set<Integer> explainedRows = missingInformation.stream().map(RowExtractionError::sourceRow)
                        .collect(java.util.stream.Collectors.toSet());
        var extractionMessages = new LinkedHashSet<String>();
        var rowErrors = new ArrayList<RowExtractionError>();
        for (Exception error : extractionErrors)
        {
            var rowError = rowExtractionError(session, error);
            if (rowError == null)
            {
                if (error.getMessage() != null)
                    extractionMessages.add(error.getMessage());
                continue;
            }
            rowErrors.add(rowError);
            if ((resolvedExtractionRows.contains(rowError.sourceRow()) || explainedRows.contains(rowError.sourceRow()))
                            && isSecurityExtractionError(error, rowError.message()))
                continue;
            extractionMessages.add(rowError.message());
        }
        globalErrors.addAll(extractionMessages);
        missingInformation.forEach(error -> globalErrors.add(error.message()));
        rowErrors.addAll(missingInformation);
        session.rowErrors = List.copyOf(rowErrors);

        boolean needsAccount = extracted.stream().anyMatch(item -> {
            var subject = item.getSubject();
            return subject instanceof AccountTransaction || subject instanceof AccountTransferEntry
                            || subject instanceof BuySellEntry;
        });
        boolean needsPortfolio = extracted.stream().anyMatch(item -> {
            var subject = item.getSubject();
            return subject instanceof PortfolioTransaction || subject instanceof PortfolioTransferEntry
                            || subject instanceof BuySellEntry;
        });
        if (needsAccount && account == null)
            globalErrors.add("Select a destination account"); //$NON-NLS-1$
        if (needsPortfolio && portfolio == null)
            globalErrors.add("Select a destination portfolio"); //$NON-NLS-1$

        var context = new SelectedContext(account, portfolio);
        var evaluated = new ArrayList<EvaluatedItem>();
        for (Item item : extracted)
        {
            if (!(item instanceof Extractor.SecurityItem) && account != null)
                item.setAccountPrimary(account);
            if (!(item instanceof Extractor.SecurityItem) && portfolio != null)
                item.setPortfolioPrimary(portfolio);
            EvaluatedItem value = evaluate(session.client, item, context);
            Object sourceRow = item.getData(CSVImporter.SOURCE_ROW_DATA_KEY);
            if (sourceRow instanceof Integer row && identifiersByRow.containsKey(row)
                            && "AMBIGUOUS".equals(identifiersByRow.get(row).status())) //$NON-NLS-1$
            {
                var messages = new ArrayList<>(value.messages);
                messages.add("Multiple security identifiers were found in this CSV row; select the correct one"); //$NON-NLS-1$
                value = new EvaluatedItem(item, true, value.warning, value.duplicate, List.copyOf(messages));
            }
            if (sourceRow instanceof Integer row && identifiersByRow.containsKey(row)
                            && identifiersByRow.get(row).executionCorrelationRequired())
            {
                var messages = new ArrayList<>(value.messages);
                messages.add("Shares are missing: import this security cash booking in a batch with its execution row"); //$NON-NLS-1$
                value = new EvaluatedItem(item, true, value.warning, value.duplicate, List.copyOf(messages));
            }
            if (session.coreFormat == null && ambiguousUnsignedSecurityExecution(session.automatic, item))
            {
                var messages = new ArrayList<>(value.messages);
                messages.add("Security direction is unresolved: shares, price and security are present but no reliable buy/sell evidence exists"); //$NON-NLS-1$
                value = new EvaluatedItem(item, true, value.warning, value.duplicate, List.copyOf(messages));
            }
            if (session.statementReconciliation && !value.blocking && !value.duplicate && account != null
                            && sourceRow instanceof Integer row && item.getSubject() instanceof AccountTransaction tx
                            && hasExistingCashEvidence(session, account, tx, row))
            {
                var messages = new ArrayList<>(value.messages);
                messages.add("The statement matches an existing cash booking"); //$NON-NLS-1$
                value = new EvaluatedItem(item, false, true, true, List.copyOf(messages));
            }
            evaluated.add(value);
        }
        session.evaluated = evaluated;
        session.transferMatches = transferMatches(session);

        List<EvaluatedItem> transactions = evaluated.stream()
                        .filter(item -> !(item.item instanceof Extractor.SecurityItem)).toList();
        List<CsvImportItem> items = transactions.stream().map(item -> dto(session.client, item)).toList();
        Map<String, Integer> typeCounts = new HashMap<>();
        transactions.stream().map(item -> transactionType(item.item)).filter(Objects::nonNull)
                        .forEach(type -> typeCounts.merge(type, 1, Integer::sum));
        int itemErrors = (int) evaluated.stream().filter(item -> item.blocking).count();
        int warningCount = (int) transactions.stream().filter(item -> item.warning && !item.duplicate).count();
        int duplicateCount = (int) transactions.stream().filter(item -> item.duplicate).count();
        int validCount = (int) transactions.stream().filter(item -> !item.blocking && !item.duplicate).count();
        Set<Integer> importedRows = new HashSet<>();
        Set<Integer> duplicateRows = new HashSet<>();
        Set<Integer> linkedRows = session.transferMatches.stream()
                        .filter(match -> "HIGH".equals(match.confidenceLevel())) //$NON-NLS-1$
                        .flatMap(match -> java.util.stream.Stream.of(match.withdrawal(), match.deposit()))
                        .filter(entry -> !entry.persisted()).map(CsvTransferMatcher.Entry::sourceRow)
                        .collect(java.util.stream.Collectors.toCollection(HashSet::new));
        Set<Integer> ignoredRows = new HashSet<>();
        Map<Integer, String> eventIds = new HashMap<>();
        for (int index = 0; index < transactions.size(); index++)
        {
            EvaluatedItem value = transactions.get(index);
            Object rawRow = value.item.getData(CSVImporter.SOURCE_ROW_DATA_KEY);
            if (!(rawRow instanceof Integer row))
                continue;
            if (value.duplicate)
                duplicateRows.add(row);
            else if (!value.blocking)
                importedRows.add(row);
            eventIds.put(row, session.id + ":" + index); //$NON-NLS-1$
        }
        importedRows.removeAll(linkedRows);
        if (session.automatic != null)
        {
            int lastIncluded = session.automatic.records().size() - session.skipTrailingRows;
            for (int index = 0; index < session.automatic.roles().size(); index++)
            {
                var role = session.automatic.roles().get(index);
                int row = index + 1;
                if ((role == AutomaticCsvAnalyzer.Role.DATA || role == AutomaticCsvAnalyzer.Role.MALFORMED_DATA)
                                && (row <= session.skipRows || row > lastIncluded))
                    ignoredRows.add(row);
            }
        }
        var automaticAnalysis = session.automatic != null && session.coreFormat == null
                        ? session.automatic.dto(importedRows, duplicateRows, linkedRows, ignoredRows, eventIds)
                        : null;
        if (automaticAnalysis != null && automaticAnalysis.coverage().unresolved() > 0)
            globalErrors.add(automaticAnalysis.coverage().unresolved()
                            + " CSV data row(s) are unresolved and cannot be silently discarded"); //$NON-NLS-1$
        boolean mappingRequired = !globalErrors.isEmpty() || itemErrors > 0 || items.isEmpty();

        var preview = new CsvImportPreview(session.id, session.documentId, session.fileName, session.createdAt,
                        session.expiresAt, printableDelimiter(session.importer.getDelimiter()), session.skipRows,
                        session.skipTrailingRows, session.sourceEncoding, importType(session),
                        session.coreFormat == null ? session.amountSemantics : CsvAmountSemantics.AMOUNT_IS_FINAL,
                        mappingRequired,
                        session.importer.getRawValues() != null ? session.importer.getRawValues().size() : 0,
                        validCount, warningCount, globalErrors.size() + itemErrors, duplicateCount, modes(session),
                        session.coreFormat != null ? List.of() : targetFields(session.importer),
                        session.coreFormat != null ? List.of() : sourceColumns(session), targets(session.client),
                        portfolioTargets(session.client), session.accountId, session.portfolioId, items,
                        List.copyOf(globalErrors), session.profileDetection, List.copyOf(session.openingBalances),
                        Map.copyOf(typeCounts), automaticAnalysis, identifierFindings,
                        transferDtos(session.transferMatches), session.amountDetection, session.targetDetection);
        session.preview = preview;
        return preview;
    }

    private static boolean hasExistingCashEvidence(CsvSession session, Account account, AccountTransaction tx, int row)
    {
        if (row <= 0 || row > session.automatic.records().size())
            return false;
        Map<String, Integer> fields = session.automatic.fields().stream().collect(java.util.stream.Collectors.toMap(
                        value -> value.canonicalField(), value -> value.columnIndex(), (left, right) -> left));
        var cells = session.automatic.records().get(row - 1).cells();
        var dates = new HashSet<LocalDate>();
        dates.add(tx.getDateTime().toLocalDate());
        var settlement = parseDate(csvCell(cells, fields.get("valueDate"))); //$NON-NLS-1$
        if (settlement != null)
            dates.add(settlement.toLocalDate());
        LocalDateTime timestamp = explicitTimestamp(csvCell(cells, fields.get("tradeDateTime"))); //$NON-NLS-1$
        return ReconciliationEvidence.hasExistingCashEvidence(account, tx, dates, timestamp, String.join(" | ", cells)); //$NON-NLS-1$
    }

    private static LocalDateTime explicitTimestamp(String value)
    {
        if (value == null || !value.contains("T")) //$NON-NLS-1$
            return null;
        try
        {
            return java.time.OffsetDateTime.parse(value).withOffsetSameInstant(java.time.ZoneOffset.UTC).toLocalDateTime();
        }
        catch (DateTimeParseException e)
        {
            try
            {
                return LocalDateTime.parse(value);
            }
            catch (DateTimeParseException ignored)
            {
                return null;
            }
        }
    }

    private static String csvCell(List<String> cells, Integer column)
    {
        return column == null || column >= cells.size() ? null : cells.get(column);
    }

    private static Set<Item> inferredGrossStatements(CsvSession session, Account account, List<Item> extracted)
    {
        var items = new HashSet<>(ReconciliationEvidence.inferredGrossIncome(account, extracted));
        items.addAll(inferredGrossTrades(session, account, extracted));
        return items;
    }

    private static Set<Item> inferredGrossTrades(CsvSession session, Account account, List<Item> extracted)
    {
        if (account == null)
            return Set.of();
        Integer priceColumn = session.automatic.fields().stream().filter(field -> "price".equals(field.canonicalField())) //$NON-NLS-1$
                        .map(field -> field.columnIndex()).findFirst().orElse(null);
        if (priceColumn == null)
            return Set.of();
        var result = new HashSet<Item>();
        for (Item item : extracted)
        {
            if (!(item.getSubject() instanceof BuySellEntry entry)
                            || !(item.getData(CSVImporter.SOURCE_ROW_DATA_KEY) instanceof Integer row)
                            || row <= 0 || row > session.automatic.records().size())
                continue;
            var tx = entry.getPortfolioTransaction();
            long charges = tx.getUnitSum(Unit.Type.TAX, Unit.Type.FEE).getAmount();
            if (charges == 0)
                continue;
            var cash = entry.getAccountTransaction();
            var prior = account.getTransactions().stream().filter(booked -> booked.getType() == cash.getType()
                            && booked.getCrossEntry() instanceof BuySellEntry existing
                            && booked.getDateTime().toLocalDate().equals(cash.getDateTime().toLocalDate())
                            && booked.getCurrencyCode().equals(cash.getCurrencyCode())
                            && Objects.equals(booked.getSecurity(), cash.getSecurity())
                            && existing.getPortfolioTransaction().getShares() == tx.getShares()).toList();
            if (prior.stream().anyMatch(booked -> booked.getAmount() == tx.getAmount()))
                continue;

            var price = parseDecimal(csvCell(session.automatic.records().get(row - 1).cells(), priceColumn));
            if (price != null && price.signum() > 0 && prior.isEmpty() && tx.getSecurity() != null
                            && tx.getCurrencyCode().equals(tx.getSecurity().getCurrencyCode()))
            {
                var shares = BigDecimal.valueOf(tx.getShares(), Values.Share.precision());
                var total = price.multiply(shares).setScale(Values.Amount.precision(), java.math.RoundingMode.HALF_UP);
                if (total.compareTo(BigDecimal.valueOf(tx.getAmount(), Values.Amount.precision())) == 0)
                    result.add(item);
                continue;
            }
            // Existing PP transactions can establish settlement where the quote
            // is rounded or stated in a different currency.
            long settled = Math.addExact(tx.getAmount(), CsvTextIncome.isCashDebit(tx) ? charges : -charges);
            long matches = prior.stream().filter(booked -> booked.getAmount() == settled)
                            .map(booked -> ((BuySellEntry) booked.getCrossEntry()).getPortfolioTransaction())
                            .filter(booked -> booked.getUnitSum(Unit.Type.TAX).equals(tx.getUnitSum(Unit.Type.TAX))
                                            && booked.getUnitSum(Unit.Type.FEE).equals(tx.getUnitSum(Unit.Type.FEE)))
                            .limit(2).count();
            if (matches == 1)
                result.add(item);
        }
        return result;
    }

    private static ApiDtos.CsvAmountDetection detectTextAmounts(CsvSession session, List<Item> extracted,
                    List<String> errors)
    {
        var evidence = new ArrayList<ApiDtos.CsvAmountEvidence>();
        boolean invalid = false;
        for (Item item : extracted)
        {
            Transaction transaction = transaction(item);
            if (!(item.getSubject() instanceof BuySellEntry)
                            && !(transaction instanceof AccountTransaction account
                                            && (account.getType() == AccountTransaction.Type.INTEREST
                                                            || account.getType() == AccountTransaction.Type.DIVIDENDS)))
                continue;
            String text = transaction.getNote() != null ? transaction.getNote() : "";
            Object source = item.getData(CSVImporter.SOURCE_ROW_DATA_KEY);
            List<String> cells = source instanceof Integer row && session.automatic != null && row > 0
                            && row <= session.automatic.records().size()
                                            ? session.automatic.records().get(row - 1).cells() : List.of(text);
            text = String.join(" ", cells);
            var finding = CsvTextIncome.analyze(transaction, text);
            String diagnostic = finding.error();
            if (diagnostic == null && (item.getData("headless.csv.mappedTax") instanceof Long tax && tax != finding.taxes()
                            || item.getData("headless.csv.mappedFee") instanceof Long fee && fee != finding.fees()))
                diagnostic = "Text charge amount conflicts with the mapped charge amount";
            if (diagnostic == null && transaction instanceof AccountTransaction account
                            && account.getType() == AccountTransaction.Type.DIVIDENDS)
            {
                try
                {
                    CsvTextIncome.applyDividendDetails(account, CsvTextIncome.dividendDetails(String.join(" | ", cells)), //$NON-NLS-1$
                                    finding.gross());
                }
                catch (IllegalArgumentException e)
                {
                    diagnostic = e.getMessage();
                }
            }
            if (diagnostic != null)
            {
                item.setFailureMessage(diagnostic);
                invalid = true;
            }
            else if (finding.semantics() != null)
            {
                String currency = transaction.getCurrencyCode();
                evidence.add(new ApiDtos.CsvAmountEvidence(source instanceof Integer row ? row : 0,
                                finding.semantics(), money(transaction.getMonetaryAmount()),
                                money(Money.of(currency, finding.gross())), money(Money.of(currency, finding.fees())),
                                money(Money.of(currency, finding.taxes())), CsvTextIncome.isCashDebit(transaction)));
            }
        }
        var meanings = evidence.stream().map(ApiDtos.CsvAmountEvidence::semantics).distinct().toList();
        CsvAmountSemantics detected = meanings.size() == 1 ? meanings.getFirst() : null;
        String status = invalid ? "CONFLICT" : meanings.size() > 1 ? "MIXED" : detected == null ? "UNVERIFIED" : "DETECTED";
        if (meanings.size() > 1)
            errors.add("CSV rows use different amount meanings; split the file or correct the mapping");
        if (detected != null && !invalid)
        {
            if (!session.amountSemanticsExplicit)
                session.amountSemantics = detected;
            else if (session.amountSemantics != detected)
            {
                status = "CONFLICT";
                errors.add("The selected CSV amount meaning conflicts with the labelled income amounts");
            }
        }
        return new ApiDtos.CsvAmountDetection(status, detected, session.amountSemanticsExplicit, List.copyOf(evidence));
    }

    private static List<CsvTransferMatcher.Match> transferMatches(CsvSession session)
    {
        var entries = new ArrayList<CsvTransferMatcher.Entry>();
        for (int index = 0; index < session.evaluated.size(); index++)
        {
            EvaluatedItem evaluated = session.evaluated.get(index);
            if (evaluated.blocking || evaluated.duplicate || evaluated.item.getAccountPrimary() == null
                            || !(evaluated.item.getSubject() instanceof AccountTransaction transaction)
                            || transaction.getSecurity() != null
                            || OPENING_BALANCE_SOURCE.equals(transaction.getSource()))
                continue;
            CsvTransferMatcher.Direction direction = switch (transaction.getType())
            {
                case DEPOSIT, TRANSFER_IN -> CsvTransferMatcher.Direction.IN;
                case REMOVAL, TRANSFER_OUT -> CsvTransferMatcher.Direction.OUT;
                default -> null;
            };
            if (direction == null)
                continue;
            Object row = evaluated.item.getData(CSVImporter.SOURCE_ROW_DATA_KEY);
            entries.add(new CsvTransferMatcher.Entry(session.id + ":" + index, session.id, session.fileName, //$NON-NLS-1$
                            row instanceof Integer value ? value : 0, evaluated.item.getAccountPrimary(), transaction,
                            direction, false));
        }
        return CsvTransferMatcher.match(entries, session.client, CsvTransferMatcher.DEFAULT_DATE_TOLERANCE_DAYS);
    }

    private static List<ApiDtos.CsvTransferCandidate> transferDtos(List<CsvTransferMatcher.Match> matches)
    {
        return matches.stream().map(match -> new ApiDtos.CsvTransferCandidate(match.id(),
                        match.withdrawal().id(), match.deposit().id(), match.withdrawal().account().getUUID(),
                        match.withdrawal().account().getName(), match.deposit().account().getUUID(),
                        match.deposit().account().getName(), match.withdrawal().transaction().getDateTime(),
                        match.deposit().transaction().getDateTime(),
                        money(match.withdrawal().transaction().getMonetaryAmount()), match.confidence(),
                        match.confidenceLevel(), match.reasons(), match.withdrawal().fileName(),
                        match.withdrawal().sourceRow(), match.deposit().fileName(), match.deposit().sourceRow(),
                        "HIGH".equals(match.confidenceLevel()) ? "TRANSFER" : "SEPARATE", false)) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                        .toList();
    }

    private static void linkTransfer(CsvTransferMatcher.Match match)
    {
        AccountTransaction source = match.withdrawal().transaction();
        AccountTransaction target = match.deposit().transaction();
        ClientReconstruction.accountTransfer(match.withdrawal().account(), source, match.deposit().account(), target);
        if (!match.withdrawal().persisted())
            match.withdrawal().account().addTransaction(source);
        if (!match.deposit().persisted())
            match.deposit().account().addTransaction(target);
    }

    private static EvaluatedItem evaluate(Client client, Item item, Context context)
    {
        var messages = new ArrayList<String>();
        boolean blocking = item.isFailure() || item.isSkipped();
        boolean warning = false;
        boolean duplicate = false;

        if (item.getFailureMessage() != null)
            messages.add(item.getFailureMessage());
        if (!blocking)
        {
            List<ImportAction> actions = ImportedItemSupport.actions(client);
            for (ImportAction action : actions)
            {
                try
                {
                    Status status = item.apply(action, context);
                    if (status.getMessage() != null)
                        messages.add(status.getMessage());
                    if (status.getCode() == Status.Code.ERROR || status.getCode() == Status.Code.SKIP)
                        blocking = true;
                    else if (status.getCode() == Status.Code.WARNING)
                    {
                        warning = true;
                        if (action instanceof DetectDuplicatesAction)
                            duplicate = true;
                    }
                }
                catch (RuntimeException e)
                {
                    blocking = true;
                    messages.add(e.getMessage() != null ? e.getMessage() : "CSV validation failed"); //$NON-NLS-1$
                }
            }
        }
        String source = item.getSource();
        if (!blocking && source != null && source.startsWith("CSV-AUTO-") //$NON-NLS-1$
                        && client.getAccounts().stream().flatMap(account -> account.getTransactions().stream())
                                        .anyMatch(transaction -> source.equals(transaction.getSource())))
        {
            duplicate = true;
            warning = true;
            messages.add("The source record was already imported"); //$NON-NLS-1$
        }
        return new EvaluatedItem(item, blocking, warning, duplicate, List.copyOf(messages));
    }

    private static boolean ambiguousUnsignedSecurityExecution(AutomaticCsvAnalyzer.Result analysis, Item item)
    {
        if (analysis == null || item instanceof Extractor.SecurityItem)
            return false;
        Set<String> fields = analysis.fields().stream().map(value -> value.canonicalField()).collect(java.util.stream.Collectors.toSet());
        return fields.contains("shares") && fields.contains("price") //$NON-NLS-1$ //$NON-NLS-2$
                        && (fields.contains("isin") || fields.contains("wkn") || fields.contains("securityName")) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                        && !fields.contains("sourceType") && !fields.contains("category"); //$NON-NLS-1$ //$NON-NLS-2$
    }

    private static List<RowExtractionError> missingInformation(CsvSession session,
                    Map<Integer, CsvSecurityIdentifierFinding> identifiers, Set<Integer> representedRows)
    {
        if (session.automatic == null || session.coreFormat != null)
            return List.of();
        Set<String> fields = session.automatic.fields().stream().map(value -> value.canonicalField())
                        .collect(java.util.stream.Collectors.toSet());
        boolean unsignedExecution = fields.containsAll(Set.of("shares", "price"))
                        && !fields.contains("sourceType") && !fields.contains("category");
        var errors = new ArrayList<RowExtractionError>();
        for (int index = session.skipRows; index < session.automatic.records().size() - session.skipTrailingRows; index++)
        {
            int row = index + 1;
            if (session.automatic.roles().get(index) != AutomaticCsvAnalyzer.Role.DATA)
                continue;
            CsvSecurityIdentifierFinding identifier = identifiers.get(row);
            if (selected(identifier) == null)
                continue;
            if (representedRows.contains(row) && !unsignedExecution && !identifier.executionCorrelationRequired())
                continue;
            String message = identifier.executionCorrelationRequired()
                            ? "Shares are missing: import this security cash booking in a batch with its execution row"
                            : unsignedExecution
                                            ? "Security direction is unresolved: import this execution in a batch with its cash booking"
                                            : null;
            if (message != null)
                errors.add(new RowExtractionError(row, "Row " + row + ": " + message));
        }
        return List.copyOf(errors);
    }

    private static boolean isSecurityExtractionError(Throwable error, String rowMessage)
    {
        String cause = error.getCause() != null ? error.getCause().getMessage() : rowMessage;
        if (cause == null)
            return false;
        var position = new ParsePosition(0);
        var arguments = new MessageFormat(Messages.CSVImportMissingSecurity).parse(cause, position);
        if (arguments != null && position.getIndex() == cause.length())
            return true;
        String normalized = asciiUpper(cause);
        return normalized.contains("SECURITY") //$NON-NLS-1$
                        || normalized.contains("WERTPAPIER") || normalized.startsWith("UNMAPPED TRANSACTION TYPE"); //$NON-NLS-1$ //$NON-NLS-2$
    }

    private static RowExtractionError rowExtractionError(CsvSession session, Throwable error)
    {
        String message = error.getMessage();
        if (message == null)
            return null;

        // BaseCSVExtractor includes the parser record and the raw CSV fields in a localized PP message.
        var format = new MessageFormat(Messages.CSVLineXwithMsgY);
        format.setFormatByArgumentIndex(0, NumberFormat.getIntegerInstance());
        var position = new ParsePosition(0);
        Object[] arguments = format.parse(message, position);
        if (arguments != null && position.getIndex() == message.length())
        {
            int row = logicalRowForParserRecord(session, ((Number) arguments[0]).intValue());
            String conciseFormat = Messages.CSVLineXwithMsgY.substring(0,
                            Messages.CSVLineXwithMsgY.indexOf("{1}") + 3); //$NON-NLS-1$
            return new RowExtractionError(row, MessageFormat.format(conciseFormat, row, arguments[1]));
        }

        // Native importers may report a row without using BaseCSVExtractor's message.
        var matcher = Pattern.compile("(?i)((?:row|line|zeile)\\s+)(\\d+)").matcher(message); //$NON-NLS-1$
        if (!matcher.find())
            return null;
        int row = logicalRowForParserRecord(session, Integer.parseInt(matcher.group(2)));
        return new RowExtractionError(row, message.substring(0, matcher.start(2)) + row + message.substring(matcher.end(2)));
    }

    private static List<CsvSecurityIdentifierFinding> identifierFindings(CsvSession session)
    {
        if (session.automatic == null)
            return List.of();
        List<String> headers = session.automatic.headerRecord() > 0
                        && session.automatic.headerRecord() <= session.automatic.records().size()
                                        ? session.automatic.records().get(session.automatic.headerRecord() - 1).cells()
                                        : List.of();
        Map<String, Integer> fields = session.automatic.fields().stream().collect(java.util.stream.Collectors.toMap(
                        value -> value.canonicalField(), value -> value.columnIndex(), (left, right) -> left));
        Integer explicitIsin = mappedColumn(session.importer, "isin"); //$NON-NLS-1$
        Integer explicitWkn = mappedColumn(session.importer, "wkn"); //$NON-NLS-1$
        if (explicitIsin == null)
            explicitIsin = fields.get("isin"); //$NON-NLS-1$
        if (explicitWkn == null)
            explicitWkn = fields.get("wkn"); //$NON-NLS-1$
        var answer = new ArrayList<CsvSecurityIdentifierFinding>();
        Map<String, Long> knownWknCounts = session.client.getSecurities().stream().map(Security::getWkn)
                        .filter(Objects::nonNull).map(value -> value.toUpperCase(Locale.ROOT))
                        .collect(java.util.stream.Collectors.groupingBy(value -> value,
                                        java.util.stream.Collectors.counting()));
        Set<String> uniqueKnownWkns = knownWknCounts.entrySet().stream().filter(entry -> entry.getValue() == 1L)
                        .map(Map.Entry::getKey).collect(java.util.stream.Collectors.toSet());
        Integer typeColumn = mappedColumn(session.importer, "type"); //$NON-NLS-1$
        Map<Integer, String> effectiveTypes = typeColumn == null ? Map.of() : effectiveTypeRows(session, typeColumn);
        int lastIncluded = session.automatic.records().size() - session.skipTrailingRows;
        var validSelections = new HashSet<Integer>();
        for (int index = 0; index < session.automatic.records().size(); index++)
        {
            int sourceRow = index + 1;
            if (session.automatic.roles().get(index) != AutomaticCsvAnalyzer.Role.DATA || sourceRow <= session.skipRows
                            || sourceRow > lastIncluded)
                continue;
            List<CsvSecurityIdentifierExtractor.Candidate> candidates = CsvSecurityIdentifierExtractor.extract(
                            sourceRow, session.automatic.records().get(index).cells(), headers, explicitIsin,
                            explicitWkn, uniqueKnownWkns, "DIVIDENDS".equals(effectiveTypes.get(sourceRow))); //$NON-NLS-1$
            candidates = splitExistingSecurityConflicts(session, sourceRow, candidates);
            if (candidates.isEmpty())
                continue;
            String requested = session.identifierSelections.get(sourceRow);
            String selected = requested != null && candidates.stream().anyMatch(value -> value.id().equals(requested))
                            ? requested
                            : candidates.size() == 1 ? candidates.getFirst().id() : null;
            if (requested != null && requested.equals(selected))
                validSelections.add(sourceRow);
            String status = requested != null && requested.equals(selected) ? "SELECTED" //$NON-NLS-1$
                            : selected != null ? "AUTO_SELECTED" : "AMBIGUOUS"; //$NON-NLS-1$ //$NON-NLS-2$
            answer.add(new CsvSecurityIdentifierFinding(sourceRow, status, selected,
                            candidates.stream().map(value -> new CsvSecurityIdentifierCandidate(value.id(),
                                            value.isin(), value.wkn(), value.columnIndex(), value.sourceHeader(),
                                            value.excerpt())).toList(),
                            requiresExecutionCorrelation(session.automatic.records().get(index).cells(), fields, effectiveTypes.get(sourceRow))));
        }
        session.identifierSelections.keySet().retainAll(validSelections);
        return List.copyOf(answer);
    }

    private static boolean requiresExecutionCorrelation(List<String> cells, Map<String, Integer> fields,
                    String effectiveType)
    {
        if (effectiveType != null && Set.of("DIVIDENDS", "INTEREST", "INTEREST_CHARGE", "TAXES", "TAX_REFUND",
                        "FEES", "FEES_REFUND").contains(effectiveType)) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$ //$NON-NLS-7$
            return false;
        Integer sharesColumn = fields.get("shares"); //$NON-NLS-1$
        if (sharesColumn != null && sharesColumn < cells.size())
        {
            BigDecimal shares = parseDecimal(cells.get(sharesColumn));
            if (shares != null && shares.signum() != 0)
                return false;
        }
        Integer amountColumn = fields.get("amount"); //$NON-NLS-1$
        if (amountColumn == null || amountColumn >= cells.size())
            return false;
        BigDecimal amount = parseDecimal(cells.get(amountColumn));
        if (amount == null || amount.signum() == 0)
            return false;
        if (amount.signum() > 0)
            return "SELL".equals(effectiveType); //$NON-NLS-1$
        Integer typeColumn = fields.get("sourceType"); //$NON-NLS-1$
        String sourceType = typeColumn != null && typeColumn < cells.size() ? asciiUpper(cells.get(typeColumn)) : ""; //$NON-NLS-1$
        return !sourceType.matches(".*(DIVIDEND|ERTRAEGNIS|AUSSCHUTT|DISTRIBUTION|TAX|STEUER|FEE|GEBUEHR).*"); //$NON-NLS-1$
    }

    private static List<CsvSecurityIdentifierExtractor.Candidate> splitExistingSecurityConflicts(CsvSession session,
                    int sourceRow, List<CsvSecurityIdentifierExtractor.Candidate> candidates)
    {
        var answer = new ArrayList<CsvSecurityIdentifierExtractor.Candidate>();
        for (var candidate : candidates)
        {
            try
            {
                statementSecurity(session, sourceRow, candidate.isin(), candidate.wkn());
                answer.add(candidate);
            }
            catch (IllegalArgumentException e)
            {
                if (candidate.isin() != null && candidate.wkn() != null)
                    answer.addAll(CsvSecurityIdentifierExtractor.separate(sourceRow, candidate));
                else
                    answer.add(candidate);
            }
        }
        return List.copyOf(answer);
    }

    private static Integer mappedColumn(CSVImporter importer, String fieldCode)
    {
        if (importer.getColumns() == null)
            return null;
        return java.util.Arrays.stream(importer.getColumns()).filter(column -> column.getField() != null)
                        .filter(column -> fieldCode.equals(column.getField().getCode())).map(CSVImporter.Column::getColumnIndex)
                        .findFirst().orElse(null);
    }

    private static void applyTextIdentifiers(CsvSession session, List<Item> extracted,
                    Map<Integer, CsvSecurityIdentifierFinding> findings)
    {
        var additions = new ArrayList<Item>();
        for (Item item : extracted)
        {
            if (item instanceof Extractor.SecurityItem || !supportsTextIdentifier(item))
                continue;
            Object rawRow = item.getData(CSVImporter.SOURCE_ROW_DATA_KEY);
            if (!(rawRow instanceof Integer row))
                continue;
            CsvSecurityIdentifierCandidate selected = selected(findings.get(row));
            if (selected == null)
                continue;
            String currency = item.getAmount() != null ? item.getAmount().getCurrencyCode()
                            : session.client.getBaseCurrency();
            var details = item.getSubject() instanceof AccountTransaction account
                            && account.getType() == AccountTransaction.Type.DIVIDENDS
                                            ? CsvTextIncome.dividendDetails(String.join(" | ", //$NON-NLS-1$
                                                            session.automatic.records().get(row - 1).cells()))
                                            : null;
            Security resolved;
            try
            {
                resolved = statementSecurity(session, row, selected.isin(), selected.wkn());
            }
            catch (IllegalArgumentException e)
            {
                item.setFailureMessage(e.getMessage());
                continue;
            }
            Security security = resolved != null ? resolved : extracted.stream().map(Item::getSecurity).filter(Objects::nonNull)
                                .filter(value -> !session.client.getSecurities().contains(value))
                                .filter(value -> selected.isin() != null
                                                ? selected.isin().equalsIgnoreCase(value.getIsin())
                                                : selected.wkn() != null && selected.wkn().equalsIgnoreCase(value.getWkn()))
                                .findFirst().orElseGet(() -> inferredSecurity(session, selected.isin(), selected.wkn(),
                                                currency, details));
            if (!session.client.getSecurities().contains(security))
            {
                if (security.getWkn() == null)
                    security.setWkn(selected.wkn());
                if (security.getIsin() == null)
                    security.setIsin(selected.isin());
                if (details != null && details.identifies(selected.wkn()))
                {
                    String key = selected.isin() != null ? selected.isin() : selected.wkn();
                    if (MessageFormat.format(Messages.CSVImportedSecurityLabel, key).equals(security.getName()))
                        security.setName(details.issuer());
                    if (mappedColumn(session.importer, "currencyGross") == null) //$NON-NLS-1$
                        security.setCurrencyCode(details.currency());
                }
            }
            if (item.getSubject() instanceof BuySellEntry entry)
                entry.setSecurity(security);
            else if (item.getSubject() instanceof Transaction transaction)
                transaction.setSecurity(security);
            if (!session.client.getSecurities().contains(security)
                            && extracted.stream().noneMatch(value -> value instanceof Extractor.SecurityItem
                                            && value.getSecurity() == security))
                additions.add(new Extractor.SecurityItem(security));
        }
        additions.stream().filter(addition -> extracted.stream().noneMatch(value -> value instanceof Extractor.SecurityItem
                        && value.getSecurity() == addition.getSecurity())).forEach(extracted::add);
    }

    private static boolean supportsTextIdentifier(Item item)
    {
        if (item.getSubject() instanceof BuySellEntry || item.getSubject() instanceof PortfolioTransaction)
            return true;
        if (item.getSubject() instanceof AccountTransaction transaction)
            return switch (transaction.getType())
            {
                case BUY, SELL, DIVIDENDS, FEES, FEES_REFUND, TAXES, TAX_REFUND -> true;
                default -> false;
            };
        return false;
    }

    private static void pruneUnreferencedSecurityItems(List<Item> extracted)
    {
        Set<Security> referenced = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
        extracted.stream().filter(item -> !(item instanceof Extractor.SecurityItem)).map(Item::getSecurity)
                        .filter(Objects::nonNull).forEach(referenced::add);
        extracted.removeIf(item -> item instanceof Extractor.SecurityItem && !referenced.contains(item.getSecurity()));
    }

    private static CsvSecurityIdentifierCandidate selected(CsvSecurityIdentifierFinding finding)
    {
        if (finding == null || finding.selectedCandidateId() == null)
            return null;
        return finding.candidates().stream()
                        .filter(value -> value.candidateId().equals(finding.selectedCandidateId())).findFirst()
                        .orElse(null);
    }

    /** Re-run PP extraction with a selected text identifier projected into its identifier field. */
    private static void supplementTextIdentifiedRows(CsvSession session, List<Item> extracted,
                    Map<Integer, CsvSecurityIdentifierFinding> findings)
    {
        Integer noteColumn = mappedColumn(session.importer, "note");
        if (session.automatic == null)
            return;
        Set<Integer> covered = extracted.stream().filter(item -> !(item instanceof Extractor.SecurityItem))
                        .map(item -> item.getData(CSVImporter.SOURCE_ROW_DATA_KEY)).filter(Integer.class::isInstance)
                        .map(Integer.class::cast).collect(java.util.stream.Collectors.toSet());
        var fields = new HashMap<String, CSVImporter.Column>();
        for (CSVImporter.Column column : session.importer.getColumns())
            if (column.getField() != null && !"note".equals(column.getField().getCode()))
                fields.put(column.getField().getCode(), column);
        int start = session.importer.getSkipLines() + (session.importer.isFirstLineHeader() ? 1 : 0);
        for (int index = 0; index < session.importer.getRawValues().size(); index++)
        {
            int parserRow = start + index + 1;
            int row = logicalRowForParserRecord(session, parserRow);
            CsvSecurityIdentifierFinding finding = findings.get(row);
            CsvSecurityIdentifierCandidate identifier = selected(finding);
            if (covered.contains(row) || identifier == null || finding.executionCorrelationRequired())
                continue;
            String identifierField = identifier.isin() != null ? "isin" : "wkn"; //$NON-NLS-1$ //$NON-NLS-2$
            var mappedIdentifier = fields.get(identifierField);
            Integer identifierColumn = mappedIdentifier == null ? noteColumn : Integer.valueOf(mappedIdentifier.getColumnIndex());
            Security resolved;
            try
            {
                resolved = statementSecurity(session, row, identifier.isin(), identifier.wkn());
            }
            catch (IllegalArgumentException e)
            {
                continue; // Preserve the original row-level PP validation failure.
            }
            String[] values = session.importer.getRawValues().get(index).clone();
            if (identifierColumn == null || identifierColumn >= values.length)
                continue;
            String note = java.util.Arrays.stream(session.importer.getColumns())
                            .filter(column -> column.getField() != null && "note".equals(column.getField().getCode()))
                            .map(column -> column.getColumnIndex() < values.length ? values[column.getColumnIndex()] : "")
                            .filter(value -> value != null && !value.isBlank()).collect(java.util.stream.Collectors.joining("\n"));
            values[identifierColumn] = identifier.isin() != null ? identifier.isin() : identifier.wkn();
            var projected = new HashMap<>(fields);
            projected.put(identifierField, session.importer.getColumns()[identifierColumn]);
            var extractor = session.importer.getExtractor();
            if (resolved != null && UNIFIED_TRANSACTION_EXTRACTOR.equals(extractor.getCode()))
            {
                // PP's global cache cannot pick a depot-specific duplicate. Scope its retry to the
                // resolved PP security and pass the transaction back through the usual validation.
                var scoped = new Client();
                scoped.setBaseCurrency(session.client.getBaseCurrency());
                scoped.addSecurity(resolved);
                extractor = HeadlessCsvExtractors.mixed(new CSVImporter(scoped, session.file.toFile()));
            }
            List<Exception> errors = new ArrayList<>();
            List<Item> candidates = extractor.extract(parserRow - 1,
                            java.util.Collections.singletonList(values), projected, errors);
            if (!errors.isEmpty())
                continue; // Original extraction diagnostics remain authoritative on failure.
            CsvAmountSemanticsNormalizer.attachMappedCharges(session.importer, candidates);
            for (Item item : candidates)
            {
                if (!(item instanceof Extractor.SecurityItem))
                {
                    item.setData(CSVImporter.SOURCE_ROW_DATA_KEY, row);
                    item.getSubject().setNote(note);
                }
                extracted.add(item);
            }
        }
    }

    /**
     * Headless extension: PP's CSV extractor requires dedicated type/identifier
     * columns and does not interpret report prose. Retain its model and import
     * validation for the narrowly inferred income rows, including missing securities.
     */
    private static void supplementTextEncodedIncomeRows(CsvSession session, List<Item> extracted,
                    Map<Integer, CsvSecurityIdentifierFinding> findings)
    {
        if (session.automatic == null)
            return;
        Set<Integer> covered = extracted.stream().map(item -> item.getData(CSVImporter.SOURCE_ROW_DATA_KEY))
                        .filter(Integer.class::isInstance).map(Integer.class::cast)
                        .collect(java.util.stream.Collectors.toSet());
        Map<String, Integer> columns = session.automatic.fields().stream().collect(java.util.stream.Collectors.toMap(
                        value -> value.canonicalField(), value -> value.columnIndex(), (left, right) -> left));
        Integer dateColumn = columns.get("bookingDate"); //$NON-NLS-1$
        Integer amountColumn = columns.get("amount"); //$NON-NLS-1$
        Integer typeColumn = columns.get("sourceType"); //$NON-NLS-1$
        if (dateColumn == null || amountColumn == null || typeColumn == null)
            return;
        if (!Objects.equals(dateColumn, mappedColumn(session.importer, "date"))
                        || !Objects.equals(amountColumn, mappedColumn(session.importer, "value"))
                        || !Objects.equals(typeColumn, mappedColumn(session.importer, "type")))
            return;

        Map<Integer, String> effectiveTypes = effectiveTypeRows(session, typeColumn);

        for (int index = 0; index < session.automatic.records().size(); index++)
        {
            int sourceRow = index + 1;
            if (covered.contains(sourceRow) || session.automatic.roles().get(index) != AutomaticCsvAnalyzer.Role.DATA
                            || sourceRow <= session.skipRows
                            || sourceRow > session.automatic.records().size() - session.skipTrailingRows)
                continue;
            List<String> cells = session.automatic.records().get(index).cells();
            if (Math.max(dateColumn, Math.max(amountColumn, typeColumn)) >= cells.size())
                continue;
            String sourceType = effectiveTypes.get(sourceRow);
            boolean dividend = "DIVIDENDS".equals(sourceType);
            String text = String.join(" ", cells);
            if (!dividend && !"INTEREST".equals(sourceType))
                continue;
            CsvSecurityIdentifierFinding finding = findings.get(sourceRow);
            CsvSecurityIdentifierCandidate identifier = selected(finding);
            LocalDateTime date = parseDate(cells.get(dateColumn));
            BigDecimal amount = parseDecimal(cells.get(amountColumn));
            if (date == null || amount == null || amount.signum() < 0)
                continue;
            String currency = inferredCurrency(session, cells, columns, amountColumn);
            Security security = null;
            if (identifier != null)
            {
                try
                {
                    security = statementSecurity(session, sourceRow, identifier.isin(), identifier.wkn());
                }
                catch (IllegalArgumentException e)
                {
                    continue;
                }
                if (security == null)
                    security = inferredSecurity(session, identifier.isin(), identifier.wkn(), currency,
                                    dividend ? CsvTextIncome.dividendDetails(String.join(" | ", cells)) : null); //$NON-NLS-1$
            }
            Security identifiedSecurity = security;
            if (security != null && !session.client.getSecurities().contains(security)
                            && extracted.stream().noneMatch(item -> item instanceof Extractor.SecurityItem
                                            && item.getSecurity() == identifiedSecurity))
                extracted.add(new Extractor.SecurityItem(security));
            var transaction = new AccountTransaction(
                            dividend ? AccountTransaction.Type.DIVIDENDS : AccountTransaction.Type.INTEREST);
            transaction.setDateTime(date);
            transaction.setCurrencyCode(currency);
            transaction.setAmount(minor(amount.abs()));
            transaction.setSecurity(security);
            transaction.setSource("CSV-AUTO-" + UUID.nameUUIDFromBytes( //$NON-NLS-1$
                            session.automatic.records().get(index).raw().getBytes(StandardCharsets.UTF_8)));
            transaction.setNote(text.strip());
            var item = new Extractor.TransactionItem(transaction);
            item.setData(CSVImporter.SOURCE_ROW_DATA_KEY, sourceRow);
            extracted.add(item);
        }
    }

    private static Security statementSecurity(CsvSession session, int row, String isin, String wkn)
    {
        Integer dateColumn = mappedColumn(session.importer, "date"); //$NON-NLS-1$
        var cells = session.automatic.records().get(row - 1).cells();
        var date = dateColumn == null || dateColumn >= cells.size() ? null : parseDate(cells.get(dateColumn));
        return StatementSecurityResolver.resolve(session.client, isin, wkn, null, session.portfolioId,
                        date == null ? null : date.toLocalDate());
    }

    private static Security inferredSecurity(CsvSession session, String isin, String wkn, String currency,
                    CsvTextIncome.DividendDetails details)
    {
        String key = isin != null ? isin : wkn;
        return session.inferredSecurities.computeIfAbsent(key, ignored -> {
            boolean hasDividendDetails = details != null && details.identifies(wkn);
            var security = new Security(hasDividendDetails ? details.issuer() : "Imported security " + key, //$NON-NLS-1$
                            isin, null, null);
            security.setWkn(wkn);
            security.setCurrencyCode(hasDividendDetails ? details.currency() : currency);
            return security;
        });
    }

    private static String inferredCurrency(CsvSession session, List<String> cells, Map<String, Integer> columns,
                    int amountColumn)
    {
        Integer column = columns.get("currency"); //$NON-NLS-1$
        if (column != null && column < cells.size() && cells.get(column).strip().matches("[A-Za-z]{3}")) //$NON-NLS-1$
            return cells.get(column).strip().toUpperCase(Locale.ROOT);
        String header = session.automatic.records().get(session.automatic.headerRecord() - 1).cells().get(amountColumn);
        String embedded = group(header, "(?i)\\b([A-Z]{3})\\b"); //$NON-NLS-1$
        return embedded != null ? embedded.toUpperCase(Locale.ROOT) : session.client.getBaseCurrency();
    }

    private static String group(String text, String expression)
    {
        if (text == null)
            return null;
        var matcher = Pattern.compile(expression).matcher(text);
        return matcher.find() ? matcher.group(1) : null;
    }

    private static String asciiUpper(String value)
    {
        return java.text.Normalizer.normalize(value, java.text.Normalizer.Form.NFD).replaceAll("\\p{M}+", "") //$NON-NLS-1$ //$NON-NLS-2$
                        .toUpperCase(Locale.ROOT);
    }

    static LocalDateTime parseDate(String value)
    {
        if (value == null)
            return null;
        try
        {
            return LocalDate.parse(value.strip(), DateTimeFormatter.ISO_LOCAL_DATE).atStartOfDay();
        }
        catch (DateTimeParseException e)
        {
            LocalDate date = CsvDottedDates.parse(value);
            return date != null ? date.atStartOfDay() : null;
        }
    }

    static BigDecimal parseDecimal(String value)
    {
        if (value == null)
            return null;
        String normalized = value.strip().replace(" ", ""); //$NON-NLS-1$ //$NON-NLS-2$
        boolean trailingMinus = normalized.endsWith("-"); //$NON-NLS-1$
        if (trailingMinus)
            normalized = normalized.substring(0, normalized.length() - 1);
        int comma = normalized.lastIndexOf(',');
        int dot = normalized.lastIndexOf('.');
        normalized = comma > dot ? normalized.replace(".", "").replace(',', '.') : normalized.replace(",", ""); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        try
        {
            BigDecimal result = new BigDecimal(normalized);
            return trailingMinus ? result.negate() : result;
        }
        catch (NumberFormatException e)
        {
            return null;
        }
    }

    static long minor(BigDecimal value)
    {
        return value.movePointRight(Values.Amount.precision()).longValueExact();
    }

    private static CsvImportItem dto(Client client, EvaluatedItem candidate)
    {
        Item item = candidate.item;
        Security security = item.getSecurity();
        boolean createsSecurity = security != null && !client.getSecurities().contains(security);
        Transaction transaction = transaction(item);
        Money fees = transaction != null ? transaction.getUnitSum(Unit.Type.FEE) : null;
        Money taxes = transaction != null ? transaction.getUnitSum(Unit.Type.TAX) : null;
        Object row = item.getData(CSVImporter.SOURCE_ROW_DATA_KEY);
        String status = candidate.blocking ? "ERROR" : candidate.duplicate ? "DUPLICATE" //$NON-NLS-1$ //$NON-NLS-2$
                        : candidate.warning ? "WARNING" : "VALID"; //$NON-NLS-1$ //$NON-NLS-2$
        return new CsvImportItem(row instanceof Integer value ? value.intValue() : 0, status, transactionType(item),
                        item.getDate(), security != null ? security.getName() : null,
                        security != null && !createsSecurity ? security.getUUID() : null,
                        security == null ? "NONE" : createsSecurity ? "CREATE" : "REUSE", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                        item.getShares() != 0 ? java.math.BigDecimal.valueOf(item.getShares(), Values.Share.precision())
                                        : null,
                        money(item.getAmount()), money(fees), money(taxes),
                        item.getAccountPrimary() != null ? item.getAccountPrimary().getUUID() : null,
                        item.getAccountPrimary() != null ? item.getAccountPrimary().getName() : null,
                        item.getPortfolioPrimary() != null ? item.getPortfolioPrimary().getUUID() : null,
                        item.getPortfolioPrimary() != null ? item.getPortfolioPrimary().getName() : null,
                        candidate.messages);
    }

    private static Transaction transaction(Item item)
    {
        if (item.getSubject() instanceof Transaction value)
            return value;
        if (item.getSubject() instanceof BuySellEntry value)
            return value.getPortfolioTransaction();
        return null;
    }

    private static String transactionType(Item item)
    {
        if (item.getSubject() instanceof AccountTransaction transaction)
            return switch (transaction.getType())
            {
                case DIVIDENDS -> "DIVIDEND"; //$NON-NLS-1$
                case REMOVAL -> "WITHDRAWAL"; //$NON-NLS-1$
                default -> transaction.getType().name();
            };
        if (item.getSubject() instanceof PortfolioTransaction transaction)
            return transaction.getType().name();
        if (item.getSubject() instanceof BuySellEntry entry)
            return entry.getPortfolioTransaction().getType().name();
        return item.getTypeInformation();
    }

    private static MoneyValue money(Money value)
    {
        return value == null ? null
                        : new MoneyValue(java.math.BigDecimal.valueOf(value.getAmount(), Values.Amount.precision()),
                                        value.getCurrencyCode());
    }

    static boolean isCoreFormat(String code)
    {
        return code != null && CORE_FORMATS.containsKey(code);
    }

    private CsvImportPreview useCoreFormat(CsvSession session, String format, String accountId, String portfolioId)
    {
        session.coreFormat = format;
        session.accountId = accountId;
        session.portfolioId = portfolioId;
        session.targetDetection = null;
        session.profileErrors = List.of();
        return refresh(session);
    }

    private static List<CsvImportMode> modes(CsvSession session)
    {
        var modes = new ArrayList<CsvImportMode>();
        CSVExtractor mixed = HeadlessCsvExtractors.mixed(session.importer);
        modes.add(new CsvImportMode(mixed.getCode(), mixed.getLabel(), false));
        CSVExtractor selected = session.importer.getExtractor();
        if (!mixed.getCode().equals(selected.getCode()))
            modes.add(new CsvImportMode(selected.getCode(), selected.getLabel(), false));
        CORE_FORMATS.keySet().stream().sorted().forEach(code ->
                        modes.add(new CsvImportMode(code, CORE_FORMATS.get(code).apply(session.client).getLabel(), true)));
        return List.copyOf(modes);
    }

    private static String importType(CsvSession session)
    {
        return session.coreFormat != null ? session.coreFormat : session.importer.getExtractor().getCode();
    }

    private static List<CsvTargetField> targetFields(CSVImporter importer)
    {
        return importer.getExtractor().getFields().stream().map(field -> new CsvTargetField(field.getCode(),
                        field.getName(), !field.isOptional(), fieldKind(field),
                        field.getAvailableFieldFormats().stream()
                                        .map(format -> format.getCode() != null ? format.getCode() : format.toPattern())
                                        .filter(Objects::nonNull).toList(), defaultTypeMappings(importer, field)))
                        .toList();
    }

    private static String fieldKind(Field field)
    {
        if (field instanceof AmountField)
            return "AMOUNT"; //$NON-NLS-1$
        if (field instanceof DateField)
            return "DATE"; //$NON-NLS-1$
        if (field instanceof EnumField)
            return "ENUM"; //$NON-NLS-1$
        return "TEXT"; //$NON-NLS-1$
    }

    private static List<CsvTypeMapping> defaultTypeMappings(CSVImporter importer, Field field)
    {
        return field instanceof EnumField ? typeMappings(field, field.guessFormat(importer.getClient(), null))
                        : List.of();
    }

    private static List<CsvSourceColumn> sourceColumns(CsvSession session)
    {
        CSVImporter importer = session.importer;
        if (importer.getColumns() == null)
            return List.of();
        var answer = new ArrayList<CsvSourceColumn>();
        for (CSVImporter.Column column : importer.getColumns())
        {
            var samples = new ArrayList<String>();
            if (importer.getRawValues() != null)
            {
                for (String[] row : importer.getRawValues())
                {
                    if (column.getColumnIndex() < row.length && row[column.getColumnIndex()] != null
                                    && !row[column.getColumnIndex()].isBlank()
                                    && !samples.contains(row[column.getColumnIndex()]))
                        samples.add(row[column.getColumnIndex()]);
                    if (samples.size() == 3)
                        break;
                }
            }
            Field field = column.getField();
            var typeValues = sourceTypeValues(session, column);
            if (field != null && "type".equals(field.getCode()))
            {
                samples.clear();
                typeValues.stream().map(ApiDtos.CsvSourceTypeValue::sourceValue).filter(value -> !value.isBlank())
                                .limit(3).forEach(samples::add);
            }
            answer.add(new CsvSourceColumn(column.getColumnIndex(), column.getLabel(), List.copyOf(samples),
                            field != null ? field.getCode() : null, decimalSeparator(field, column.getFormat()),
                            typeMappings(field, column.getFormat()),
                            session.exactTypes.getOrDefault(column.getColumnIndex(), List.of()),
                            typeValues));
        }
        return answer;
    }

    private static Map<Integer, String> effectiveTypeRows(CsvSession session, int columnIndex)
    {
        var result = new HashMap<Integer, String>();
        if (session.automatic == null || session.importer.getRawValues() == null)
            return result;
        int start = session.importer.getSkipLines() + (session.importer.isFirstLineHeader() ? 2 : 1);
        for (int index = 0; index < session.importer.getRawValues().size(); index++)
        {
            String[] row = session.importer.getRawValues().get(index);
            if (columnIndex < row.length)
                result.put(logicalRowForParserRecord(session, start + index), row[columnIndex]);
        }
        return result;
    }

    private static List<ApiDtos.CsvSourceTypeValue> sourceTypeValues(CsvSession session, CSVImporter.Column column)
    {
        if (column.getField() == null || !"type".equals(column.getField().getCode()) || session.automatic == null)
            return List.of();
        var rows = new java.util.LinkedHashMap<String, List<Integer>>();
        for (int index = session.skipRows; index < session.automatic.records().size() - session.skipTrailingRows; index++)
        {
            if (session.automatic.roles().get(index) != AutomaticCsvAnalyzer.Role.DATA)
                continue;
            var cells = session.automatic.records().get(index).cells();
            if (column.getColumnIndex() < cells.size())
                rows.computeIfAbsent(cells.get(column.getColumnIndex()), key -> new ArrayList<>()).add(index + 1);
        }
        var typesByRow = new HashMap<Integer, String>();
        Map<Integer, String> effectiveTypes = effectiveTypeRows(session, column.getColumnIndex());
        for (var candidate : session.evaluated)
            if (!(candidate.item() instanceof Extractor.SecurityItem)
                            && candidate.item().getData(CSVImporter.SOURCE_ROW_DATA_KEY) instanceof Integer row)
                typesByRow.putIfAbsent(row, switch (transactionType(candidate.item()))
                {
                    case "DIVIDEND" -> "DIVIDENDS";
                    case "WITHDRAWAL" -> "REMOVAL";
                    default -> transaction(candidate.item()) == null
                                    ? effectiveTypes.getOrDefault(row, "UNRESOLVED") : transactionType(candidate.item());
                });
        return rows.entrySet().stream().map(entry -> {
            var counts = new java.util.LinkedHashMap<String, Integer>();
            entry.getValue().forEach(row -> counts.merge(typesByRow.getOrDefault(row, "UNRESOLVED"), 1, Integer::sum));
            String selected = session.exactTypes.getOrDefault(column.getColumnIndex(), List.of()).stream()
                            .filter(mapping -> entry.getKey().equals(mapping.sourceValue()))
                            .map(ApiDtos.CsvExactTypeMapping::targetType).findFirst().orElse(null);
            return new ApiDtos.CsvSourceTypeValue(entry.getKey(), List.copyOf(entry.getValue()), selected, Map.copyOf(counts));
        }).toList();
    }

    private static String decimalSeparator(Field field, FieldFormat format)
    {
        if (!(field instanceof AmountField) || format == null)
            return null;
        String code = field.formatToText(format);
        return "0.000,00".equals(code) ? "," : "0,000.00".equals(code) ? "." : null; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
    }

    private static List<CsvTypeMapping> typeMappings(Field field, FieldFormat fieldFormat)
    {
        if (!(field instanceof EnumField) || fieldFormat == null
                        || !(fieldFormat.getFormat() instanceof EnumMapFormat<?> format))
            return List.of();
        var mappings = new ArrayList<CsvTypeMapping>();
        for (Map.Entry<?, String> entry : format.map().entrySet())
        {
            Enum<?> target = (Enum<?>) entry.getKey();
            mappings.add(new CsvTypeMapping(target.name(), CsvTypeResolver.label(target.name(), target.toString()), entry.getValue(),
                            typeGroup(target.name()), CsvTypeResolver.description(target.name())));
        }
        mappings.sort((left, right) -> left.targetType().compareTo(right.targetType()));
        return List.copyOf(mappings);
    }

    private static String typeGroup(String targetType)
    {
        return switch (targetType)
        {
            case "BUY", "SELL" -> "Trading"; //$NON-NLS-1$ //$NON-NLS-2$
            case "DELIVERY_INBOUND", "DELIVERY_OUTBOUND" -> "Security movements"; //$NON-NLS-1$ //$NON-NLS-2$
            case "DEPOSIT", "REMOVAL", "DIVIDENDS", "INTEREST", "INTEREST_CHARGE", "FEES", "FEES_REFUND", "TAXES", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$ //$NON-NLS-7$ //$NON-NLS-8$ //$NON-NLS-9$
                            "TAX_REFUND" -> "Cash"; //$NON-NLS-1$ //$NON-NLS-2$
            case "TRANSFER_IN", "TRANSFER_OUT", "PORTFOLIO_TRANSFER_IN", "PORTFOLIO_TRANSFER_OUT" -> "Transfers"; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
            default -> ""; //$NON-NLS-1$
        };
    }

    private static List<CsvImportTarget> targets(Client client)
    {
        return client.getAccounts().stream().map(account -> new CsvImportTarget(account.getUUID(), account.getName(),
                        account.getCurrencyCode())).toList();
    }

    private static List<CsvImportTarget> portfolioTargets(Client client)
    {
        return client.getPortfolios().stream().map(portfolio -> new CsvImportTarget(portfolio.getUUID(),
                        portfolio.getName(), null)).toList();
    }

    private static void validateStructure(CSVImporter importer, List<String> errors)
    {
        if (importer.getColumns() == null || importer.getColumns().length == 0)
        {
            errors.add("The CSV file has no usable header columns"); //$NON-NLS-1$
            return;
        }
        int width = importer.getColumns().length;
        if (importer.getRawValues() == null || importer.getRawValues().isEmpty())
            errors.add("The CSV file contains no transaction rows"); //$NON-NLS-1$
        else if (importer.getRawValues().stream().anyMatch(row -> row.length != width))
            errors.add("CSV rows contain an inconsistent number of columns"); //$NON-NLS-1$
    }

    private static void validateMappings(CSVImporter importer, List<String> errors)
    {
        Set<String> mapped = new HashSet<>();
        for (CSVImporter.Column column : importer.getColumns())
        {
            if (column.getField() != null && !mapped.add(column.getField().getCode())
                            && !"note".equals(column.getField().getCode())) //$NON-NLS-1$
                errors.add("Target field is mapped more than once: " + column.getField().getName()); //$NON-NLS-1$
        }
        importer.getExtractor().getFields().stream().filter(field -> !field.isOptional())
                        .filter(field -> !mapped.contains(field.getCode()))
                        .forEach(field -> errors.add("Required target field is not mapped: " + field.getName())); //$NON-NLS-1$
    }

    private static void applyMappings(CSVImporter importer, List<CsvColumnMapping> mappings)
    {
        Map<Integer, CsvColumnMapping> requested = new HashMap<>();
        if (mappings != null)
            mappings.forEach(mapping -> requested.put(mapping.columnIndex(), mapping));
        for (CSVImporter.Column column : importer.getColumns())
        {
            CsvColumnMapping mapping = requested.get(column.getColumnIndex());
            String code = mapping != null ? mapping.targetField() : null;
            var field = code != null ? importer.getExtractor().getField(code) : null;
            column.setField(field);
            if (field != null)
            {
                String sample = importer.getFirstNonEmptyValue(column);
                if (field instanceof AmountField && mapping.decimalSeparator() != null)
                {
                    column.setFormat(amountFormat(field, mapping.decimalSeparator()));
                }
                else if (field instanceof AmountField)
                {
                    column.setFormat(amountFormat(field, inferredDecimal(importer, column.getColumnIndex())));
                }
                else if (field instanceof EnumField && mapping.typeMappings() != null
                                && !mapping.typeMappings().isEmpty())
                {
                    column.setFormat(enumFormat(field, mapping.typeMappings()));
                }
                else
                {
                    FieldFormat format = field instanceof DateField date ? CsvDottedDates.format(date, sample) : null;
                    column.setFormat(format != null ? format : field.guessFormat(importer.getClient(), sample));
                }
            }
        }
        normalizeTrailingMinusAmounts(importer);
    }

    private static void applyAutomaticMappings(CSVImporter importer, AutomaticCsvAnalyzer.Result analysis)
    {
        if (importer.getColumns() == null || importer.getRawValues() == null
                        || importer.getRawValues().stream().anyMatch(row -> row.length != importer.getColumns().length))
            return;
        if (!UNIFIED_TRANSACTION_EXTRACTOR.equals(importer.getExtractor().getCode()))
            importer.setExtractor(HeadlessCsvExtractors.mixed(importer));

        Map<String, String> targets = Map.ofEntries( //
                        Map.entry("bookingDate", "date"), //$NON-NLS-1$ //$NON-NLS-2$
                        Map.entry("tradeDateTime", "date"), //$NON-NLS-1$ //$NON-NLS-2$
                        Map.entry("amount", "value"), //$NON-NLS-1$ //$NON-NLS-2$
                        Map.entry("currency", "currency"), //$NON-NLS-1$ //$NON-NLS-2$
                        Map.entry("sourceType", "type"), //$NON-NLS-1$ //$NON-NLS-2$
                        Map.entry("description", "note"), //$NON-NLS-1$ //$NON-NLS-2$
                        Map.entry("counterparty", "note"), //$NON-NLS-1$ //$NON-NLS-2$
                        Map.entry("sourceReference", "note"), //$NON-NLS-1$ //$NON-NLS-2$
                        Map.entry("securityName", "name"), //$NON-NLS-1$ //$NON-NLS-2$
                        Map.entry("isin", "isin"), //$NON-NLS-1$ //$NON-NLS-2$
                        Map.entry("wkn", "wkn"), //$NON-NLS-1$ //$NON-NLS-2$
                        Map.entry("shares", "shares"), //$NON-NLS-1$ //$NON-NLS-2$
                        Map.entry("fee", "fees"), //$NON-NLS-1$ //$NON-NLS-2$
                        Map.entry("tax", "taxes"), //$NON-NLS-1$ //$NON-NLS-2$
                        Map.entry("grossAmount", "gross")); //$NON-NLS-1$ //$NON-NLS-2$
        Set<String> selected = new HashSet<>();
        var mappings = new ArrayList<CsvColumnMapping>();
        analysis.fields().stream().sorted((left, right) -> Double.compare(right.confidence(), left.confidence()))
                        .filter(inference -> inference.confidence() >= 0.78d)
                        .filter(inference -> inference.competingFields().isEmpty()
                                        || inference.evidence().contains("normalized header alias")) //$NON-NLS-1$
                        .forEach(inference -> {
                            String target = targets.get(inference.canonicalField());
                            if ("date".equals(target) && "tradeDateTime".equals(inference.canonicalField()) //$NON-NLS-1$ //$NON-NLS-2$
                                            && analysis.fields().stream().anyMatch(value -> "bookingDate" //$NON-NLS-1$
                                                            .equals(value.canonicalField())))
                                return;
                            if (target == null || !"note".equals(target) && !selected.add(target)) //$NON-NLS-1$
                                return;
                            String decimal = Set.of("value", "shares", "fees", "taxes", "gross", "exchangeRate") //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$
                                            .contains(target)
                                                            ? inferredDecimal(importer, inference.columnIndex())
                                                            : null;
                            mappings.add(new CsvColumnMapping(inference.columnIndex(), target, decimal, List.of()));
                        });
        applyMappings(importer, mappings);
        normalizeAutomaticTypes(importer, mappings);
    }

    private static void normalizeAutomaticTypes(CSVImporter importer, List<CsvColumnMapping> mappings)
    {
        CsvColumnMapping type = mappings.stream().filter(value -> "type".equals(value.targetField())).findFirst().orElse(null);
        CsvColumnMapping amount = mappings.stream().filter(value -> "value".equals(value.targetField())).findFirst().orElse(null);
        if (type == null || amount == null || importer.getRawValues() == null)
            return;
        var tax = mappings.stream().filter(value -> "taxes".equals(value.targetField())).findFirst().orElse(null); //$NON-NLS-1$
        Field field = importer.getColumns()[type.columnIndex()].getField();
        List<CsvTypeMapping> defaults = defaultTypeMappings(importer, field);
        List<CsvTypeMapping> custom = (type.typeMappings() == null ? java.util.stream.Stream.<CsvTypeMapping>empty()
                        : type.typeMappings().stream()).filter(mapping -> defaults.stream().noneMatch(value ->
                                        value.targetType().equals(mapping.targetType()) && value.csvValue().equals(mapping.csvValue())))
                        .toList();
        EnumMapFormat<?> customFormat = (EnumMapFormat<?>) enumFormat(field, custom).getFormat();
        customFormat.map().keySet().removeIf(key -> custom.stream().noneMatch(value -> value.targetType().equals(key.name())));
        List<ApiDtos.CsvExactTypeMapping> exact = type.exactTypeMappings() != null ? type.exactTypeMappings() : List.of();
        Set<String> seen = new HashSet<>();
        Set<String> validTypes = defaults.stream().map(CsvTypeMapping::targetType).collect(java.util.stream.Collectors.toSet());
        for (var mapping : exact)
            if (mapping.sourceValue() == null || !seen.add(mapping.sourceValue()) || !validTypes.contains(mapping.targetType()))
                throw error(HttpStatus.BAD_REQUEST, "Exact transaction type mapping contains duplicate values or invalid targets");
        for (String[] row : importer.getRawValues())
        {
            if (type.columnIndex() >= row.length || amount.columnIndex() >= row.length)
                continue;
            String raw = row[type.columnIndex()];
            if (raw == null)
                continue;
            String classified = exact.stream().filter(value -> raw.equals(value.sourceValue()))
                            .map(ApiDtos.CsvExactTypeMapping::targetType).findFirst().orElse(null);
            if (classified == null && !custom.isEmpty())
            {
                var position = new java.text.ParsePosition(0);
                Enum<?> parsed = customFormat.parseObject(raw, position);
                if (parsed != null)
                    classified = parsed.name();
            }
            if (classified == null)
                classified = CsvTypeResolver.automatic(raw, String.join(" ", row), row[amount.columnIndex()]);
            if (classified != null)
                row[type.columnIndex()] = tax == null ? classified
                                : normalizeStandaloneTax(importer, row, amount.columnIndex(), tax.columnIndex(), classified, raw);
        }
    }

    private static void rememberExactTypes(CsvSession session, List<CsvColumnMapping> columns)
    {
        session.exactTypes.clear();
        if (columns != null)
            columns.stream().filter(column -> "type".equals(column.targetField()))
                            .forEach(column -> session.exactTypes.put(column.columnIndex(),
                                            column.exactTypeMappings() == null ? List.of() : List.copyOf(column.exactTypeMappings())));
    }

    private static boolean negative(String value)
    {
        return value != null && (value.strip().startsWith("-") || value.strip().endsWith("-")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    private static void normalizeTrailingMinusAmounts(CSVImporter importer)
    {
        if (importer.getRawValues() == null)
            return;
        for (CSVImporter.Column column : importer.getColumns())
        {
            if (!(column.getField() instanceof AmountField))
                continue;
            for (String[] row : importer.getRawValues())
            {
                if (column.getColumnIndex() >= row.length || row[column.getColumnIndex()] == null)
                    continue;
                String value = row[column.getColumnIndex()].strip();
                if (value.endsWith("-") && value.length() > 1) //$NON-NLS-1$
                    row[column.getColumnIndex()] = "-" + value.substring(0, value.length() - 1).strip(); //$NON-NLS-1$
            }
        }
    }

    private static String normalizeStandaloneTax(CSVImporter importer, String[] row, int amountColumn, int taxColumn,
                    String type, String rawType)
    {
        if (taxColumn >= row.length || !"TAX_REFUND".equals(type) && !"TAXES".equals(type)) //$NON-NLS-1$ //$NON-NLS-2$
            return type;
        String rawAmount = row[amountColumn];
        BigDecimal amount = rawAmount == null || rawAmount.isBlank() ? BigDecimal.ZERO : parseDecimal(rawAmount);
        BigDecimal tax = parseDecimal(row[taxColumn]);
        if (amount == null || amount.signum() != 0 || tax == null || tax.signum() == 0)
            return type;
        var format = importer.getColumns()[amountColumn].getFormat();
        if (format == null || format.getCode() == null)
            return type;
        char decimal = "0.000,00".equals(format.getCode()) ? ',' : '.'; //$NON-NLS-1$
        row[amountColumn] = tax.abs().toPlainString().replace('.', decimal);
        row[taxColumn] = ""; //$NON-NLS-1$
        if (CsvTypeResolver.isTaxAdjustment(rawType))
            return tax.signum() < 0 ? "TAXES" : "TAX_REFUND"; //$NON-NLS-1$ //$NON-NLS-2$
        return type;
    }

    /**
     * PP AmountField.guessFormat uses the runtime locale, not CSV contents. Infer
     * the source notation across the column, then let PP's AmountFormat parse it.
     * Integers carry no evidence; a single three-digit group is ambiguous and
     * must not outweigh unambiguous fractional values elsewhere in the column.
     */
    private static String inferredDecimal(CSVImporter importer, int column)
    {
        int commas = 0;
        int points = 0;
        String fallback = ".";
        boolean hasFallback = false;
        if (importer.getRawValues() == null)
            return fallback;
        for (String[] row : importer.getRawValues())
        {
            if (column >= row.length || row[column] == null || row[column].isBlank())
                continue;
            String value = row[column].strip().replace(" ", "").replace("\u00a0", "")
                            .replaceAll("^[+-]|[+-]$", "");
            if (!value.matches("[0-9]+(?:[.,][0-9]+)*"))
                continue;
            int comma = value.lastIndexOf(',');
            int point = value.lastIndexOf('.');
            if (comma < 0 && point < 0)
                continue;
            String separator = comma > point ? "," : ".";
            if (!hasFallback)
            {
                fallback = separator;
                hasFallback = true;
            }
            if (comma >= 0 && point >= 0)
            {
                if (comma > point)
                    commas++;
                else
                    points++;
            }
            else if (value.matches("[0-9]{1,3}(?:[.,][0-9]{3})+"))
            {
                // Several groups prove a thousands separator. A single group
                // (e.g. 1.234) is ambiguous until another row supplies evidence.
                if (value.indexOf(separator) != value.lastIndexOf(separator))
                {
                    if (separator.equals("."))
                        commas++;
                    else
                        points++;
                }
            }
            else if (separator.equals(","))
                commas++;
            else
                points++;
        }
        return commas == points ? fallback : commas > points ? "," : ".";
    }

    private static void applyZeroValueDeliveries(CSVImporter importer, List<CsvColumnMapping> mappings)
    {
        if (mappings == null)
            return;

        CsvColumnMapping value = mappings.stream().filter(mapping -> "value".equals(mapping.targetField())) //$NON-NLS-1$
                        .findFirst().orElse(null);
        CsvColumnMapping type = mappings.stream().filter(mapping -> "type".equals(mapping.targetField())) //$NON-NLS-1$
                        .findFirst().orElse(null);
        if (value == null || type == null || type.typeMappings() == null)
            return;

        List<Pattern> deliveryPatterns = type.typeMappings().stream()
                        .filter(mapping -> "DELIVERY_INBOUND".equals(mapping.targetType()) //$NON-NLS-1$
                                        || "DELIVERY_OUTBOUND".equals(mapping.targetType())) //$NON-NLS-1$
                        .map(CsvTypeMapping::csvValue).filter(Objects::nonNull).filter(pattern -> !pattern.isBlank())
                        .map(Pattern::compile).toList();
        for (String[] row : importer.getRawValues())
        {
            if (value.columnIndex() >= row.length || type.columnIndex() >= row.length
                            || row[value.columnIndex()] != null && !row[value.columnIndex()].isBlank())
                continue;

            String rawType = row[type.columnIndex()];
            if (rawType != null && ("DELIVERY_INBOUND".equals(rawType) || "DELIVERY_OUTBOUND".equals(rawType)
                            || deliveryPatterns.stream().anyMatch(pattern -> pattern.matcher(rawType).find())))
                row[value.columnIndex()] = "0"; //$NON-NLS-1$
        }
    }

    private static FieldFormat amountFormat(Field field, String decimalSeparator)
    {
        return switch (decimalSeparator)
        {
            case "," -> field.textToFormat("0.000,00"); //$NON-NLS-1$ //$NON-NLS-2$
            case "." -> field.textToFormat("0,000.00"); //$NON-NLS-1$ //$NON-NLS-2$
            default -> throw error(HttpStatus.BAD_REQUEST, "Decimal separator must be comma or point"); //$NON-NLS-1$
        };
    }

    @SuppressWarnings({ "rawtypes", "unchecked" })
    private static FieldFormat enumFormat(Field field, List<CsvTypeMapping> requested)
    {
        FieldFormat answer = field.guessFormat(null, null);
        EnumMapFormat format = (EnumMapFormat) answer.getFormat();
        Map<String, Enum<?>> targets = new HashMap<>();
        for (Object candidate : format.map().keySet())
        {
            Enum<?> target = (Enum<?>) candidate;
            targets.put(target.name(), target);
        }

        Set<String> configured = new HashSet<>();
        for (CsvTypeMapping mapping : requested)
        {
            if (mapping == null || mapping.targetType() == null || !configured.add(mapping.targetType()))
                throw error(HttpStatus.BAD_REQUEST, "Transaction type mapping contains duplicate or missing targets"); //$NON-NLS-1$
            Enum<?> target = targets.get(mapping.targetType());
            if (target == null)
                throw error(HttpStatus.BAD_REQUEST, "Unknown Portfolio Performance transaction type: " //$NON-NLS-1$
                                + mapping.targetType());
            if (mapping.csvValue() == null || mapping.csvValue().isBlank())
                throw error(HttpStatus.BAD_REQUEST, "CSV transaction type value must not be empty"); //$NON-NLS-1$
            try
            {
                Pattern.compile(mapping.csvValue());
            }
            catch (PatternSyntaxException e)
            {
                throw error(HttpStatus.BAD_REQUEST, "Invalid transaction type pattern for " + mapping.targetType()); //$NON-NLS-1$
            }
            format.map().put(target, mapping.csvValue());
        }
        return answer;
    }

    private static Account resolveAccount(Client client, String id, List<String> errors)
    {
        if (id == null || id.isBlank())
            return null;
        return client.getAccounts().stream().filter(account -> id.equals(account.getUUID())).findFirst().orElseGet(() -> {
            errors.add("Selected destination account no longer exists"); //$NON-NLS-1$
            return null;
        });
    }

    private static Portfolio resolvePortfolio(Client client, String id, List<String> errors)
    {
        if (id == null || id.isBlank())
            return null;
        return client.getPortfolios().stream().filter(portfolio -> id.equals(portfolio.getUUID())).findFirst()
                        .orElseGet(() -> {
                            errors.add("Selected destination portfolio no longer exists"); //$NON-NLS-1$
                            return null;
                        });
    }

    private static Context context(CsvSession session)
    {
        Account account = resolveAccount(session.client, session.accountId, new ArrayList<>());
        Portfolio portfolio = resolvePortfolio(session.client, session.portfolioId, new ArrayList<>());
        return new SelectedContext(account, portfolio);
    }

    private CsvSession session(String documentId, String sessionId)
    {
        cleanupExpired();
        CsvSession session = sessions.get(sessionId);
        if (session == null || !session.expiresAt.isAfter(clock.instant()))
            throw error(HttpStatus.NOT_FOUND, "CSV import session was not found or has expired"); //$NON-NLS-1$
        if (!session.documentId.equals(documentId))
            throw error(HttpStatus.NOT_FOUND, "CSV import session was not found for this document"); //$NON-NLS-1$
        return session;
    }

    private void cleanupExpired()
    {
        cleanupExpired(new CleanupJobs.Progress());
    }

    synchronized void cleanupExpired(CleanupJobs.Progress progress)
    {
        Instant now = clock.instant();
        sessions.values().stream().filter(session -> !session.expiresAt.isAfter(now)).toList().forEach(session -> {
            try
            {
                deleteSessionFiles(session);
                progress.removed();
            }
            catch (IOException e)
            {
                progress.failed();
                LOG.warn("Unable to remove expired CSV import files"); //$NON-NLS-1$
            }
        });
    }

    @PreDestroy
    synchronized void cleanupAll()
    {
        sessions.values().forEach(session -> deleteFiles(session.file, session.originalFile));
        sessions.clear();
    }

    private static void stream(MultipartFile upload, Path target) throws IOException
    {
        long total = 0;
        byte[] buffer = new byte[64 * 1024];
        try (InputStream input = upload.getInputStream(); var output = Files.newOutputStream(target))
        {
            int read;
            while ((read = input.read(buffer)) >= 0)
            {
                total += read;
                if (total > MAX_CSV_BYTES)
                    throw error(HttpStatus.PAYLOAD_TOO_LARGE, "CSV file exceeds the 10 MB import limit"); //$NON-NLS-1$
                output.write(buffer, 0, read);
            }
        }
    }

    private static void deleteFiles(Path normalized, Path original)
    {
        delete(normalized);
        if (!Objects.equals(normalized, original))
            delete(original);
    }

    private static DecodedCsv decode(byte[] bytes)
    {
        boolean utf8Bom = bytes.length >= 3 && (bytes[0] & 0xff) == 0xef && (bytes[1] & 0xff) == 0xbb
                        && (bytes[2] & 0xff) == 0xbf;
        int offset = utf8Bom ? 3 : 0;

        String utf8 = decodeStrict(StandardCharsets.UTF_8, bytes, offset);
        if (utf8 != null)
            return new DecodedCsv(utf8, utf8Bom ? "UTF-8 (BOM)" : "UTF-8"); //$NON-NLS-1$ //$NON-NLS-2$

        String windows1252 = decodeStrict(Charset.forName("windows-1252"), bytes, 0); //$NON-NLS-1$
        if (windows1252 != null)
            return new DecodedCsv(windows1252, "Windows-1252"); //$NON-NLS-1$

        String latin1 = decodeStrict(StandardCharsets.ISO_8859_1, bytes, 0);
        return new DecodedCsv(latin1, "ISO-8859-1"); //$NON-NLS-1$
    }

    private static String decodeStrict(Charset charset, byte[] bytes, int offset)
    {
        try
        {
            return charset.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                            .onUnmappableCharacter(CodingErrorAction.REPORT)
                            .decode(ByteBuffer.wrap(bytes, offset, bytes.length - offset)).toString();
        }
        catch (CharacterCodingException e)
        {
            return null;
        }
    }

    private record DecodedCsv(String content, String encoding)
    {
    }

    private static int parseSkipRows(BigDecimal value)
    {
        try
        {
            return value.intValueExact();
        }
        catch (ArithmeticException e)
        {
            throw error(HttpStatus.BAD_REQUEST, "skipRows must be an integer"); //$NON-NLS-1$
        }
    }

    private static char detectDelimiter(String content, int skipRows)
    {
        if (skipRows < 0)
            throw error(HttpStatus.BAD_REQUEST, "skipRows must be zero or greater"); //$NON-NLS-1$
        String header = content.lines().skip(skipRows).filter(line -> !line.isBlank()).findFirst()
                        .orElseThrow(() -> error(HttpStatus.BAD_REQUEST,
                                        "skipRows skips the complete CSV file")); //$NON-NLS-1$
        int commas = 0;
        int semicolons = 0;
        boolean quoted = false;
        for (int index = 0; index < header.length(); index++)
        {
            char character = header.charAt(index);
            if (character == '"')
                quoted = !quoted;
            else if (!quoted && character == ',')
                commas++;
            else if (!quoted && character == ';')
                semicolons++;
        }
        if (quoted)
            throw error(HttpStatus.UNPROCESSABLE_ENTITY, "CSV header contains an unterminated quoted value"); //$NON-NLS-1$
        return semicolons > commas ? ';' : ',';
    }

    private static final Set<String> FOOTER_KEYWORDS = Set.of("summe", //$NON-NLS-1$
                    "gesamt", "total", "saldo", "kontostand", "endstand", "endbestand", "stand", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$ //$NON-NLS-7$
                    "seite", "page", "druck", "erstellt", "erzeugt", "zwischensumme", "anfangssaldo", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$ //$NON-NLS-7$
                    "endsaldo", "uebertrag", "übertrag", "neuer kontostand", "neuer saldo"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$ //$NON-NLS-7$

    private static final Pattern DATE_PATTERN = Pattern.compile("\\d{1,4}[-./]\\d{1,2}[-./]\\d{1,4}"); //$NON-NLS-1$

    private static int guessSkipRows(String content)
    {
        List<String> lines = content.lines().toList();
        int expectedColumns = expectedColumnCount(lines);
        if (expectedColumns < 2)
            return 0;
        for (int index = 0; index < lines.size(); index++)
            if (!lines.get(index).isBlank() && fieldCount(lines.get(index)) == expectedColumns)
                return index;
        return 0;
    }

    private static int guessSkipTrailingRows(String content, char delimiter, int skipRows)
    {
        List<String> lines = content.lines().toList();
        int expectedColumns = expectedColumnCount(lines);
        if (expectedColumns < 2)
            return 0;
        int trailing = 0;
        for (int index = lines.size() - 1; index > skipRows; index--)
        {
            String line = lines.get(index);
            if (line.isBlank() || fieldCount(line) != expectedColumns || isFooter(line, delimiter))
            {
                trailing++;
                continue;
            }
            break;
        }
        return trailing;
    }

    private static int automaticTrailingRows(AutomaticCsvAnalyzer.Result analysis)
    {
        int trailing = 0;
        for (int index = analysis.roles().size() - 1; index >= analysis.headerRecord(); index--)
        {
            var role = analysis.roles().get(index);
            if (role == AutomaticCsvAnalyzer.Role.FOOTER || role == AutomaticCsvAnalyzer.Role.BLANK)
                trailing++;
            else
                break;
        }
        return trailing;
    }

    private static int parserSkipRows(AutomaticCsvAnalyzer.Result analysis, int logicalRows)
    {
        int answer = 0;
        for (int index = 0; index < Math.min(logicalRows, analysis.records().size()); index++)
            if (!analysis.records().get(index).raw().isBlank())
                answer++;
        return answer;
    }

    private static int parserTrailingRows(AutomaticCsvAnalyzer.Result analysis, int logicalRows)
    {
        int answer = 0;
        int first = Math.max(0, analysis.records().size() - logicalRows);
        for (int index = first; index < analysis.records().size(); index++)
            if (!analysis.records().get(index).raw().isBlank())
                answer++;
        return answer;
    }

    private static int logicalRowForParserRecord(CsvSession session, int parserRecord)
    {
        return parserRecord > 0 && parserRecord <= session.parserRows.length
                        ? session.parserRows[parserRecord - 1] : parserRecord;
    }

    private static int expectedColumnCount(List<String> lines)
    {
        Map<Integer, Integer> counts = new HashMap<>();
        for (String line : lines)
        {
            if (line.isBlank())
                continue;
            int fields = fieldCount(line);
            if (fields >= 2)
                counts.merge(fields, 1, Integer::sum);
        }
        return counts.entrySet().stream().filter(entry -> entry.getValue() >= 2)
                        .max(Map.Entry.<Integer, Integer> comparingByValue()
                                        .thenComparing(Map.Entry.comparingByKey()))
                        .map(Map.Entry::getKey).orElse(0);
    }

    private static int fieldCount(String line)
    {
        return Math.max(splitRecord(line, ';').length, splitRecord(line, ',').length);
    }

    private static boolean isFooter(String line, char delimiter)
    {
        String[] fields = splitRecord(line, delimiter);
        String first = fields.length > 0 ? fields[0].trim().toLowerCase(Locale.ROOT) : ""; //$NON-NLS-1$
        if (looksLikeDate(first))
            return false;
        String lower = line.toLowerCase(Locale.ROOT);
        return FOOTER_KEYWORDS.stream().anyMatch(lower::contains);
    }

    private static boolean looksLikeDate(String value)
    {
        return value != null && DATE_PATTERN.matcher(value).find();
    }

    private static String[] splitRecord(String line, char delimiter)
    {
        List<String> fields = new ArrayList<>();
        StringBuilder current = new StringBuilder();
        boolean quoted = false;
        for (int index = 0; index < line.length(); index++)
        {
            char character = line.charAt(index);
            if (character == '"')
                quoted = !quoted;
            else if (!quoted && character == delimiter)
            {
                fields.add(current.toString());
                current.setLength(0);
            }
            else
                current.append(character);
        }
        fields.add(current.toString());
        return fields.toArray(new String[0]);
    }

    private static void validateSkippedContent(CSVImporter importer, int skipRows)
    {
        if (importer.getColumns() == null || importer.getColumns().length == 0)
            throw error(HttpStatus.BAD_REQUEST, "skipRows skips the complete CSV file"); //$NON-NLS-1$
        if (importer.getRawValues() == null || importer.getRawValues().isEmpty())
            throw error(HttpStatus.BAD_REQUEST,
                            "skipRows leaves no usable CSV data row after the header"); //$NON-NLS-1$
    }

    private static char parseDelimiter(String delimiter, char fallback)
    {
        if (delimiter == null || delimiter.isEmpty())
            return fallback;
        if ("TAB".equalsIgnoreCase(delimiter)) //$NON-NLS-1$
            return '\t';
        if (delimiter.length() == 1 && ",;\t".indexOf(delimiter.charAt(0)) >= 0) //$NON-NLS-1$
            return delimiter.charAt(0);
        throw error(HttpStatus.BAD_REQUEST, "CSV delimiter must be comma, semicolon, or TAB"); //$NON-NLS-1$
    }

    private static String printableDelimiter(char delimiter)
    {
        return delimiter == '\t' ? "TAB" : String.valueOf(delimiter); //$NON-NLS-1$
    }

    private static String safeFileName(String original)
    {
        if (original == null || original.isBlank())
            throw error(HttpStatus.BAD_REQUEST, "CSV filename is missing"); //$NON-NLS-1$
        String normalized = original.replace('\\', '/');
        normalized = normalized.substring(normalized.lastIndexOf('/') + 1);
        if (normalized.isBlank() || normalized.length() > 200 || normalized.chars().anyMatch(Character::isISOControl)
                        || !normalized.toLowerCase(Locale.ROOT).endsWith(".csv")) //$NON-NLS-1$
            throw error(HttpStatus.BAD_REQUEST, "Select a safely named .csv file"); //$NON-NLS-1$
        return normalized;
    }

    private static CsvImportException error(HttpStatus status, String message)
    {
        return new CsvImportException(status, message);
    }

    static Account addAccount(Client client, CsvCreateAccountRequest request, List<CsvOpeningBalance> openings)
    {
        if (request == null || request.name() == null || request.name().isBlank())
            throw error(HttpStatus.BAD_REQUEST, "Account name is required"); //$NON-NLS-1$
        String currency = request.currency() == null ? "" //$NON-NLS-1$
                        : request.currency().strip().toUpperCase(Locale.ROOT);
        if (!currency.matches("[A-Z]{3}")) //$NON-NLS-1$
            throw error(HttpStatus.BAD_REQUEST, "Account currency must be a three-letter ISO currency code"); //$NON-NLS-1$
        if (request.name().strip().length() > 200)
            throw error(HttpStatus.BAD_REQUEST, "Account name must not exceed 200 characters"); //$NON-NLS-1$

        var account = new Account(request.name().strip());
        account.setCurrencyCode(currency);
        client.addAccount(account);

        BigDecimal value = request.openingBalance();
        if (value != null && value.signum() != 0)
        {
            if (request.openingBalanceDate() == null)
                throw error(HttpStatus.BAD_REQUEST, "Opening balance date is required for a non-zero balance"); //$NON-NLS-1$
            long amount;
            try
            {
                amount = value.abs().movePointRight(Values.Amount.precision()).longValueExact();
            }
            catch (ArithmeticException e)
            {
                throw error(HttpStatus.BAD_REQUEST, "Opening balance has too many decimal places or is too large"); //$NON-NLS-1$
            }
            openings.add(new CsvOpeningBalance(account.getUUID(), account.getName(), request.openingBalanceDate(),
                            new MoneyValue(value, currency), OPENING_BALANCE_SOURCE));
        }
        return account;
    }

    static void applyOpeningBalances(Client client, List<CsvOpeningBalance> openings)
    {
        for (CsvOpeningBalance opening : openings)
        {
            Account account = client.getAccounts().stream()
                            .filter(candidate -> candidate.getUUID().equals(opening.accountId())).findFirst()
                            .orElseThrow(() -> error(HttpStatus.CONFLICT, "Opening-balance account no longer exists")); //$NON-NLS-1$
            BigDecimal value = opening.amount().amount();
            long amount = value.abs().movePointRight(Values.Amount.precision()).longValueExact();
            var transaction = new AccountTransaction(value.signum() > 0 ? AccountTransaction.Type.DEPOSIT
                            : AccountTransaction.Type.REMOVAL);
            transaction.setDateTime(opening.effectiveDate().atStartOfDay());
            transaction.setCurrencyCode(account.getCurrencyCode());
            transaction.setAmount(amount);
            transaction.setSource(OPENING_BALANCE_SOURCE);
            transaction.setNote("Opening balance as of " + opening.effectiveDate()); //$NON-NLS-1$
            account.addTransaction(transaction);
        }
    }

    private static void delete(Path file)
    {
        if (file == null)
            return;
        try
        {
            Files.deleteIfExists(file);
        }
        catch (IOException e)
        {
            LOG.warn("Unable to delete temporary CSV import file {}", file.getFileName(), e); //$NON-NLS-1$
        }
    }

    private static final class SelectedContext implements Context
    {
        private final Account account;
        private final Portfolio portfolio;

        private SelectedContext(Account account, Portfolio portfolio)
        {
            this.account = account;
            this.portfolio = portfolio;
        }

        @Override
        public Account getAccount(String currencyCode)
        {
            return account;
        }

        @Override
        public Portfolio getPortfolio()
        {
            return portfolio;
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
    }

    private static final class CsvSession
    {
        private final String id;
        private final String documentId;
        private final String fileName;
        private final Path file;
        private final Path originalFile;
        private final String content;
        private final Instant createdAt;
        private final Instant expiresAt;
        private final Client client;
        private final long dataVersion;
        private final String classificationToken;
        private final CSVImporter importer;
        private final List<CsvOpeningBalance> openingBalances = new ArrayList<>();
        private final Map<String, Security> inferredSecurities = new HashMap<>();
        private final Map<Integer, String> identifierSelections = new HashMap<>();
        private int skipRows;
        private int skipTrailingRows;
        private String sourceEncoding = "UTF-8"; //$NON-NLS-1$
        private AutomaticCsvAnalyzer.Result automatic;
        private String accountId;
        private String portfolioId;
        private List<String> profileErrors = List.of();
        private CsvProfileDetection profileDetection;
        private List<EvaluatedItem> evaluated = List.of();
        private List<CsvTransferMatcher.Match> transferMatches = List.of();
        private List<RowExtractionError> rowErrors = List.of();
        private CsvImportPreview preview;
        private String coreFormat;
        private int[] parserRows = new int[0];
        private final Map<Integer, List<ApiDtos.CsvExactTypeMapping>> exactTypes = new HashMap<>();
        private CsvAmountSemantics amountSemantics = CsvAmountSemantics.AMOUNT_IS_FINAL;
        private boolean amountSemanticsExplicit;
        private boolean statementReconciliation;
        private ApiDtos.CsvAmountDetection amountDetection;
        private ApiDtos.CsvTargetDetection targetDetection;

        private CsvSession(String id, String documentId, String fileName, Path file, Path originalFile, String content,
                        Instant createdAt, Instant expiresAt, Client client, long dataVersion,
                        String classificationToken, CSVImporter importer)
        {
            this.id = id;
            this.documentId = documentId;
            this.fileName = fileName;
            this.file = file;
            this.originalFile = originalFile;
            this.content = content;
            this.createdAt = createdAt;
            this.expiresAt = expiresAt;
            this.client = client;
            this.dataVersion = dataVersion;
            this.classificationToken = classificationToken;
            this.importer = importer;
        }
    }

    private record EvaluatedItem(Item item, boolean blocking, boolean warning, boolean duplicate,
                    List<String> messages)
    {
    }

    record ProfileConfiguration(String importType, CsvAmountSemantics amountSemantics, int skipRows,
                    int skipTrailingRows, String delimiter,
                    String accountId, String portfolioId, List<CsvProfileColumn> columns, List<String> expectedHeaders,
                    int expectedColumnCount, String fileName)
    {
    }

    record CsvStructure(List<String> headers, String detectedDelimiter)
    {
    }

    private record HeaderIdentity(String header, int occurrence)
    {
    }
}
