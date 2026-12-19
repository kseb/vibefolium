package name.abuchen.portfolio.headless;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

public final class ApiDtos
{
    private ApiDtos()
    {
    }

    public record Status(boolean running)
    {
    }

    public record PortfolioDocumentInfo(String id, String name, String fileName, String state, boolean loaded,
                    boolean passwordRequired, boolean dirty, Instant dirtySince, String dirtyReason,
                    Instant lastLoadedAt, Instant lastSavedAt, Instant lastModifiedOnDisk, String error)
    {
    }

    public record DocumentSaveResult(String documentId, String fileName, boolean saved, boolean backupCreated,
                    String backupFileName, Instant savedAt, boolean dirtyAfterSave, String error)
    {
    }

    public record DocumentUploadSummary(String baseCurrency, int accountCount, int portfolioCount,
                    int securityCount, int taxonomyCount)
    {
    }

    public record DocumentUploadResult(PortfolioDocumentInfo document, DocumentUploadSummary validation)
    {
    }

    public record AuthenticatedUser(UUID id, String email, String displayName, boolean accessGranted,
                    boolean canViewStatus)
    {
    }

    public record WorkspaceInfo(UUID id, String name, String baseCurrency, long dataVersion, long version,
                    Instant lastOpenedAt)
    {
    }

    public record CreateWorkspaceRequest(String name, String baseCurrency)
    {
    }

    public record PortfolioImportSummary(String baseCurrency, int accountCount, int portfolioCount,
                    int securityCount, int taxonomyCount)
    {
    }

    public record MigrationArea(String area, String status, int sourceItemCount)
    {
    }

    public record TransactionImportReport(int economicEvents, int transactionLegs, int transactionUnits,
                    int buySellEvents, int accountTransfers, int portfolioTransfers, int standaloneTransactions)
    {
    }

    public record TaxonomyImportReport(int taxonomies, int classifications, int assignments,
                    int auxiliaryPayloads)
    {
    }

    public record DatabaseImportReport(int accounts, int portfolios, int securities, int securityProperties,
                    int historicalPrices, int latestPrices, TransactionImportReport transactions,
                    TaxonomyImportReport taxonomies,
                    List<MigrationArea> areas)
    {
    }

    public record DatabaseImportResult(WorkspaceInfo workspace, DatabaseImportReport report,
                    PortfolioImportSummary validation)
    {
    }

    public record ExportValidation(int accounts, int portfolios, int securities, int historicalPrices,
                    int latestPrices, int transactions, int transactionUnits, int taxonomies,
                    int classifications, int assignments, boolean calculationsMatch)
    {
    }

    public record StoredSecurityPrice(String id, LocalDate date, String kind, PriceValue price, PriceValue high,
                    PriceValue low, Long volume, String provider)
    {
    }

    public record CsvImportTarget(String id, String name, String currency)
    {
    }

    public record CsvImportMode(String code, String label, boolean fixedMapping)
    {
    }

    public enum CsvAmountSemantics
    {
        AMOUNT_IS_FINAL, AMOUNT_EXCLUDES_CHARGES
    }

    public record CsvTypeMapping(String targetType, String label, String csvValue, String group, String description)
    {
        public CsvTypeMapping(String targetType, String label, String csvValue, String group)
        {
            this(targetType, label, csvValue, group, "");
        }

        public CsvTypeMapping(String targetType, String label, String csvValue)
        {
            this(targetType, label, csvValue, ""); //$NON-NLS-1$
        }
    }

    public record CsvTargetField(String code, String name, boolean required, String kind, List<String> formats,
                    List<CsvTypeMapping> defaultTypeMappings)
    {
    }

    public record CsvExactTypeMapping(String sourceValue, String targetType)
    {
    }

    public record CsvSourceTypeValue(String sourceValue, List<Integer> sourceRows, String selectedTargetType,
                    Map<String, Integer> resolvedTypeCounts)
    {
    }

    public record CsvSourceColumn(int columnIndex, String header, List<String> samples, String targetField,
                    String decimalSeparator, List<CsvTypeMapping> typeMappings,
                    List<CsvExactTypeMapping> exactTypeMappings, List<CsvSourceTypeValue> typeValues)
    {
        public CsvSourceColumn(int columnIndex, String header, List<String> samples, String targetField,
                        String decimalSeparator, List<CsvTypeMapping> typeMappings)
        {
            this(columnIndex, header, samples, targetField, decimalSeparator, typeMappings, List.of(), List.of());
        }
    }

    public record CsvColumnMapping(int columnIndex, String targetField, String decimalSeparator,
                    List<CsvTypeMapping> typeMappings, List<CsvExactTypeMapping> exactTypeMappings)
    {
        public CsvColumnMapping(int columnIndex, String targetField, String decimalSeparator,
                        List<CsvTypeMapping> typeMappings)
        {
            this(columnIndex, targetField, decimalSeparator, typeMappings, List.of());
        }
    }

    public record CsvIdentifierSelection(int sourceRow, String candidateId)
    {
    }

    public record CsvMappingRequest(String importType, String delimiter, BigDecimal skipRows,
                    BigDecimal skipTrailingRows, List<CsvColumnMapping> columns, String accountId, String portfolioId,
                    List<CsvIdentifierSelection> identifierSelections, CsvAmountSemantics amountSemantics)
    {
        public CsvMappingRequest(String importType, String delimiter, BigDecimal skipRows,
                        BigDecimal skipTrailingRows, List<CsvColumnMapping> columns, String accountId,
                        String portfolioId, List<CsvIdentifierSelection> identifierSelections)
        {
            this(importType, delimiter, skipRows, skipTrailingRows, columns, accountId, portfolioId,
                            identifierSelections, null);
        }

        public CsvMappingRequest(String importType, String delimiter, BigDecimal skipRows,
                        BigDecimal skipTrailingRows, List<CsvColumnMapping> columns, String accountId,
                        String portfolioId)
        {
            this(importType, delimiter, skipRows, skipTrailingRows, columns, accountId, portfolioId, null, null);
        }

        public CsvMappingRequest(String importType, String delimiter, BigDecimal skipRows,
                        List<CsvColumnMapping> columns, String accountId, String portfolioId)
        {
            this(importType, delimiter, skipRows, null, columns, accountId, portfolioId, null, null);
        }
    }

    public record CsvCreateAccountRequest(String name, String currency, BigDecimal openingBalance,
                    LocalDate openingBalanceDate)
    {
    }

    public record CsvCreatePortfolioRequest(String name, String referenceAccountId)
    {
    }

    public record CsvOpeningBalance(String accountId, String accountName, LocalDate effectiveDate,
                    MoneyValue amount, String origin)
    {
    }

    public record CsvImportItem(int sourceRow, String status, String transactionType, LocalDateTime dateTime,
                    String securityName, String securityId, String securityAction, BigDecimal shares,
                    MoneyValue amount, MoneyValue fees, MoneyValue taxes, String accountId,
                    String accountName, String portfolioId, String portfolioName,
                    List<String> messages)
    {
    }

    public record CsvSecurityIdentifierCandidate(String candidateId, String isin, String wkn, int columnIndex,
                    String sourceHeader, String excerpt)
    {
    }

    public record CsvSecurityIdentifierFinding(int sourceRow, String status, String selectedCandidateId,
                    List<CsvSecurityIdentifierCandidate> candidates, boolean executionCorrelationRequired)
    {
    }

    public record CsvFieldInference(int columnIndex, String sourceHeader, String canonicalField, double confidence,
                    List<String> evidence, List<String> competingFields)
    {
    }

    public record CsvSourceRecord(String sourceFileId, long logicalRecordNumber, String contentHash,
                    String structuralRole, String terminalState, String eventId, List<String> diagnostics)
    {
    }

    public record CsvCoverage(int logicalRecords, int structuralRecords, int dataRecords, int imported,
                    int duplicates, int linkedAsTransfer, int ignoredWithReason, int unresolved)
    {
        public boolean reconciled()
        {
            return dataRecords == imported + duplicates + linkedAsTransfer + ignoredWithReason + unresolved;
        }
    }

    public record CsvAutomaticAnalysis(String lineEnding, String quoteCharacter, int headerRecord,
                    boolean encodingAmbiguous, List<String> encodingDiagnostics,
                    List<CsvFieldInference> fieldInferences, List<CsvSourceRecord> records, CsvCoverage coverage)
    {
    }

    public record CsvAmountEvidence(int sourceRow, CsvAmountSemantics semantics, MoneyValue csvAmount,
                    MoneyValue grossAmount, MoneyValue fees, MoneyValue taxes, boolean cashDebit)
    {
    }

    public record CsvAmountDetection(String status, CsvAmountSemantics detectedSemantics,
                    boolean explicitSelection, List<CsvAmountEvidence> evidence)
    {
    }

    public record CsvTargetDetection(String accountReason, String portfolioReason)
    {
    }

    public record CsvImportPreview(String importSessionId, String documentId, String fileName, Instant createdAt,
                    Instant expiresAt, String delimiter, int skipRows, int skipTrailingRows, String sourceEncoding,
                    String importType, CsvAmountSemantics amountSemantics, boolean mappingRequired,
                    int rowCount,
                    int validItemCount, int warningCount, int errorCount, int duplicateCount,
                    List<CsvImportMode> modes, List<CsvTargetField> targetFields,
                    List<CsvSourceColumn> sourceColumns, List<CsvImportTarget> accounts,
                    List<CsvImportTarget> portfolios, String accountId, String portfolioId,
                    List<CsvImportItem> items, List<String> errors, CsvProfileDetection profileDetection,
                    List<CsvOpeningBalance> openingBalances, Map<String, Integer> typeCounts,
                    CsvAutomaticAnalysis automaticAnalysis,
                    List<CsvSecurityIdentifierFinding> identifierFindings,
                    List<CsvTransferCandidate> transferCandidates,
                    CsvAmountDetection amountDetection, CsvTargetDetection targetDetection)
    {
        public CsvImportPreview(String importSessionId, String documentId, String fileName, Instant createdAt,
                    Instant expiresAt, String delimiter, int skipRows, int skipTrailingRows, String sourceEncoding,
                    String importType, CsvAmountSemantics amountSemantics, boolean mappingRequired,
                    int rowCount,
                    int validItemCount, int warningCount, int errorCount, int duplicateCount,
                    List<CsvImportMode> modes, List<CsvTargetField> targetFields,
                    List<CsvSourceColumn> sourceColumns, List<CsvImportTarget> accounts,
                    List<CsvImportTarget> portfolios, String accountId, String portfolioId,
                    List<CsvImportItem> items, List<String> errors, CsvProfileDetection profileDetection,
                    List<CsvOpeningBalance> openingBalances, Map<String, Integer> typeCounts,
                    CsvAutomaticAnalysis automaticAnalysis,
                    List<CsvSecurityIdentifierFinding> identifierFindings,
                    List<CsvTransferCandidate> transferCandidates)
        {
            this(importSessionId, documentId, fileName, createdAt, expiresAt, delimiter, skipRows, skipTrailingRows,
                            sourceEncoding, importType, amountSemantics, mappingRequired, rowCount, validItemCount,
                            warningCount, errorCount, duplicateCount, modes, targetFields, sourceColumns, accounts,
                            portfolios, accountId, portfolioId, items, errors, profileDetection, openingBalances,
                            typeCounts, automaticAnalysis, identifierFindings, transferCandidates, null, null);
        }

        public CsvImportPreview(String importSessionId, String documentId, String fileName, Instant createdAt,
                        Instant expiresAt, String delimiter, int skipRows, int skipTrailingRows, String sourceEncoding,
                        String importType, boolean mappingRequired, int rowCount, int validItemCount, int warningCount,
                        int errorCount, int duplicateCount, List<CsvImportMode> modes,
                        List<CsvTargetField> targetFields, List<CsvSourceColumn> sourceColumns,
                        List<CsvImportTarget> accounts, List<CsvImportTarget> portfolios, String accountId,
                        String portfolioId, List<CsvImportItem> items, List<String> errors,
                        CsvProfileDetection profileDetection, List<CsvOpeningBalance> openingBalances,
                        Map<String, Integer> typeCounts, CsvAutomaticAnalysis automaticAnalysis,
                        List<CsvSecurityIdentifierFinding> identifierFindings,
                        List<CsvTransferCandidate> transferCandidates)
        {
            this(importSessionId, documentId, fileName, createdAt, expiresAt, delimiter, skipRows, skipTrailingRows,
                            sourceEncoding, importType, CsvAmountSemantics.AMOUNT_IS_FINAL, mappingRequired, rowCount,
                            validItemCount, warningCount, errorCount, duplicateCount, modes, targetFields, sourceColumns,
                            accounts, portfolios, accountId, portfolioId, items, errors, profileDetection,
                            openingBalances, typeCounts, automaticAnalysis, identifierFindings, transferCandidates);
        }

        public CsvImportPreview(String importSessionId, String documentId, String fileName, Instant createdAt,
                        Instant expiresAt, String delimiter, int skipRows, int skipTrailingRows, String sourceEncoding,
                        String importType, boolean mappingRequired,
                        int rowCount, int validItemCount, int warningCount, int errorCount, int duplicateCount,
                        List<CsvImportMode> modes, List<CsvTargetField> targetFields,
                        List<CsvSourceColumn> sourceColumns, List<CsvImportTarget> accounts,
                        List<CsvImportTarget> portfolios, String accountId, String portfolioId,
                        List<CsvImportItem> items, List<String> errors, CsvProfileDetection profileDetection,
                        List<CsvOpeningBalance> openingBalances)
        {
            this(importSessionId, documentId, fileName, createdAt, expiresAt, delimiter, skipRows, skipTrailingRows,
                            sourceEncoding, importType, CsvAmountSemantics.AMOUNT_IS_FINAL, mappingRequired, rowCount, validItemCount, warningCount,
                            errorCount, duplicateCount, modes, targetFields, sourceColumns, accounts, portfolios,
                            accountId, portfolioId, items, errors, profileDetection, openingBalances, Map.of(), null,
                            List.of(), List.of());
        }

        public CsvImportPreview(String importSessionId, String documentId, String fileName, Instant createdAt,
                        Instant expiresAt, String delimiter, int skipRows, int skipTrailingRows, String sourceEncoding,
                        String importType, boolean mappingRequired,
                        int rowCount, int validItemCount, int warningCount, int errorCount, int duplicateCount,
                        List<CsvImportMode> modes, List<CsvTargetField> targetFields,
                        List<CsvSourceColumn> sourceColumns, List<CsvImportTarget> accounts,
                        List<CsvImportTarget> portfolios, String accountId, String portfolioId,
                        List<CsvImportItem> items, List<String> errors, CsvProfileDetection profileDetection)
        {
            this(importSessionId, documentId, fileName, createdAt, expiresAt, delimiter, skipRows, skipTrailingRows,
                            sourceEncoding, importType, CsvAmountSemantics.AMOUNT_IS_FINAL, mappingRequired, rowCount, validItemCount, warningCount,
                            errorCount, duplicateCount, modes, targetFields, sourceColumns, accounts, portfolios,
                            accountId, portfolioId, items, errors, profileDetection, List.of(), Map.of(), null,
                            List.of(), List.of());
        }
    }

    public record CsvImportResult(String importSessionId, int imported, int skipped, int duplicates, int warnings,
                    int failed, int createdSecurities, PortfolioDocumentInfo document, WorkspaceInfo workspace,
                    CsvCoverage coverage)
    {
        public CsvImportResult(String importSessionId, int imported, int skipped, int duplicates, int warnings,
                        int failed, int createdSecurities, PortfolioDocumentInfo document, WorkspaceInfo workspace)
        {
            this(importSessionId, imported, skipped, duplicates, warnings, failed, createdSecurities, document,
                            workspace, null);
        }

        public CsvImportResult(String importSessionId, int imported, int skipped, int duplicates, int warnings,
                        int failed, int createdSecurities, PortfolioDocumentInfo document)
        {
            this(importSessionId, imported, skipped, duplicates, warnings, failed, createdSecurities, document, null,
                            null);
        }
    }

    public record CsvProfileColumn(String sourceHeader, int headerOccurrence, String targetField,
                    String decimalSeparator, List<CsvTypeMapping> typeMappings,
                    List<CsvExactTypeMapping> exactTypeMappings)
    {
        public CsvProfileColumn(String sourceHeader, int headerOccurrence, String targetField,
                        String decimalSeparator, List<CsvTypeMapping> typeMappings)
        {
            this(sourceHeader, headerOccurrence, targetField, decimalSeparator, typeMappings, List.of());
        }
    }

    public record CsvImportProfile(String id, String documentId, String name, String importType,
                    CsvAmountSemantics amountSemantics, int skipRows,
                    int skipTrailingRows, String delimiter, String targetAccountId, String targetAccountName,
                    String targetAccountCurrency, String targetPortfolioId, String targetPortfolioName,
                    List<CsvProfileColumn> columns, List<String> expectedHeaders, int expectedColumnCount,
                    String fileNamePattern, String status, Instant createdAt, Instant updatedAt)
    {
        public CsvImportProfile(String id, String documentId, String name, String importType, int skipRows,
                        int skipTrailingRows, String delimiter, String targetAccountId, String targetAccountName,
                        String targetAccountCurrency, String targetPortfolioId, String targetPortfolioName,
                        List<CsvProfileColumn> columns, List<String> expectedHeaders, int expectedColumnCount,
                        String fileNamePattern, String status, Instant createdAt, Instant updatedAt)
        {
            this(id, documentId, name, importType, CsvAmountSemantics.AMOUNT_IS_FINAL, skipRows, skipTrailingRows,
                            delimiter, targetAccountId, targetAccountName, targetAccountCurrency, targetPortfolioId,
                            targetPortfolioName, columns, expectedHeaders, expectedColumnCount, fileNamePattern, status,
                            createdAt, updatedAt);
        }
    }

    public record CsvProfileCreateRequest(String name, String importSessionId)
    {
    }

    public record CsvProfileUpdateRequest(String name, String importType, CsvAmountSemantics amountSemantics,
                    BigDecimal skipRows,
                    BigDecimal skipTrailingRows, String delimiter, String targetAccountId, String targetPortfolioId,
                    List<CsvProfileColumn> columns, String fileNamePattern)
    {
        public CsvProfileUpdateRequest(String name, String importType, BigDecimal skipRows,
                        BigDecimal skipTrailingRows, String delimiter, String targetAccountId,
                        String targetPortfolioId, List<CsvProfileColumn> columns, String fileNamePattern)
        {
            this(name, importType, null, skipRows, skipTrailingRows, delimiter, targetAccountId, targetPortfolioId,
                            columns, fileNamePattern);
        }

        public CsvProfileUpdateRequest(String name, String importType, BigDecimal skipRows, String delimiter,
                        String targetAccountId, String targetPortfolioId, List<CsvProfileColumn> columns,
                        String fileNamePattern)
        {
            this(name, importType, null, skipRows, null, delimiter, targetAccountId, targetPortfolioId, columns,
                            fileNamePattern);
        }
    }

    public record CsvProfileCandidate(String profileId, String profileName, double confidence, String compatibility,
                    List<String> matched, List<String> missing, boolean fileNameMatched)
    {
    }

    public record CsvProfileDetection(String status, String selectedProfileId, Double confidence,
                    List<CsvProfileCandidate> candidates)
    {
    }

    public record CsvBatchFile(String importSessionId, String fileName, String accountId, String accountName,
                    String accountCurrency, String portfolioId, String portfolioName, CsvImportPreview preview,
                    List<String> effectiveErrors, List<Integer> correlationResolvedRows)
    {
    }

    public record CsvNormalizedItem(String id, String importSessionId, String fileName, int sourceRow,
                    String accountId, String accountName, LocalDateTime dateTime, String transactionType,
                    BigDecimal shares, MoneyValue amount, String securityId, String securityName, String note, MoneyValue fees,
                    MoneyValue taxes, boolean transferEligible, String status)
    {
    }

    public record CsvTransferCandidate(String id, String withdrawalItemId, String depositItemId,
                    String sourceAccountId, String sourceAccountName, String destinationAccountId,
                    String destinationAccountName, LocalDateTime sourceDateTime, LocalDateTime destinationDateTime,
                    MoneyValue amount, double confidence, String confidenceLevel, List<String> reasons,
                    String sourceFileName, int sourceRow, String destinationFileName, int destinationRow,
                    String decision, boolean existingDuplicate)
    {
    }

    public record CsvSecurityCorrelation(String eventId, String executionSessionId, String executionFileName,
                    int executionRow, String cashSessionId, String cashFileName, int cashRow,
                    String securityIdentifier, BigDecimal shares, String sharesSourceHeader, double confidence,
                    List<String> reasons)
    {
    }

    public record CsvBatchPreview(String batchId, String documentId, Instant createdAt, Instant expiresAt,
                    int dateToleranceDays, boolean analyzed, List<CsvBatchFile> files,
                    List<CsvNormalizedItem> normalizedItems, List<CsvTransferCandidate> transferCandidates,
                    List<CsvSecurityCorrelation> securityCorrelations,
                    List<CsvImportTarget> accounts, List<CsvImportTarget> portfolios,
                    List<CsvOpeningBalance> openingBalances, List<String> errors)
    {
        public CsvBatchPreview(String batchId, String documentId, Instant createdAt, Instant expiresAt,
                        int dateToleranceDays, boolean analyzed, List<CsvBatchFile> files,
                        List<CsvNormalizedItem> normalizedItems, List<CsvTransferCandidate> transferCandidates,
                        List<CsvImportTarget> accounts, List<CsvImportTarget> portfolios, List<String> errors)
        {
            this(batchId, documentId, createdAt, expiresAt, dateToleranceDays, analyzed, files, normalizedItems,
                            transferCandidates, List.of(), accounts, portfolios, List.of(), errors);
        }
    }

    public record CsvBatchAnalyzeRequest(Integer dateToleranceDays)
    {
    }

    public record CsvBatchDecisionRequest(String decision)
    {
    }

    public record CsvBatchResult(String batchId, int transfersImported, int transactionsImported, int skipped,
                    int duplicates, int warnings, int failed, int createdSecurities,
                    PortfolioDocumentInfo document, WorkspaceInfo workspace, CsvCoverage coverage)
    {
        public CsvBatchResult(String batchId, int transfersImported, int transactionsImported, int skipped,
                        int duplicates, int warnings, int failed, int createdSecurities,
                        PortfolioDocumentInfo document, WorkspaceInfo workspace)
        {
            this(batchId, transfersImported, transactionsImported, skipped, duplicates, warnings, failed,
                            createdSecurities, document, workspace, null);
        }

        public CsvBatchResult(String batchId, int transfersImported, int transactionsImported, int skipped,
                        int duplicates, int warnings, int failed, int createdSecurities,
                        PortfolioDocumentInfo document)
        {
            this(batchId, transfersImported, transactionsImported, skipped, duplicates, warnings, failed,
                            createdSecurities, document, null, null);
        }
    }

    public record ClientInfo(String baseCurrency, int fileVersion, int accountCount, int portfolioCount,
                    int securityCount)
    {
    }

    public record AccountInfo(String id, String name, String currency, BigDecimal currentBalance)
    {
    }

    public record PortfolioInfo(String id, String name, String referenceAccountId, String referenceAccountName)
    {
    }

    public record SecurityInfo(String id, String name, String isin, String wkn, String tickerSymbol, String currency)
    {
    }

    public record SecurityDetail(String id, String name, String isin, String wkn, String tickerSymbol, String currency,
                    String note, String historicalFeed, String latestFeed, String calendar, boolean retired,
                    String baseCurrency, PriceValue latestPrice, LocalDate latestPriceDate, BigDecimal totalShares,
                    MoneyValue currentMarketValue, MoneyValue valueInBaseCurrency, List<SecurityHolding> holdings,
                    SecurityPerformanceSummary performance, List<SecurityPricePoint> priceHistory)
    {
    }

    public record SecurityPricePoint(LocalDate date, PriceValue value)
    {
    }

    public record SecurityHolding(String portfolioId, String portfolioName, BigDecimal shares,
                    MoneyValue currentValue, MoneyValue valueInBaseCurrency)
    {
    }

    public record SecurityPerformanceSummary(LocalDate from, LocalDate to, String costMethod, MoneyValue currentValue,
                    MoneyValue costBasis, MoneyValue realizedGains, MoneyValue unrealizedGains, MoneyValue dividends,
                    MoneyValue fees, MoneyValue taxes, BigDecimal irr, BigDecimal ttwror)
    {
    }

    public record SecurityTransaction(String id, LocalDateTime dateTime, String type, String securityId,
                    String securityName, String portfolioId, String portfolioName, String relatedPortfolioId,
                    String relatedPortfolioName, String accountId, String accountName, BigDecimal shares,
                    PriceValue price, MoneyValue amount, MoneyValue grossAmount, MoneyValue fees, MoneyValue taxes,
                    String note)
    {
    }

    public enum TransactionType
    {
        BUY, SELL, DIVIDEND, DEPOSIT, WITHDRAWAL, INTEREST, INTEREST_CHARGE, FEES, FEES_REFUND, TAXES, TAX_REFUND,
        TRANSFER, DELIVERY_INBOUND, DELIVERY_OUTBOUND
    }

    public record TransactionOwnerInfo(String id, String name)
    {
    }

    public record TransactionEvent(String id, LocalDateTime dateTime, TransactionType type, String securityId,
                    String securityName, String accountId, String accountName, String portfolioId,
                    String portfolioName, TransactionOwnerInfo sourceAccount, TransactionOwnerInfo destinationAccount,
                    TransactionOwnerInfo sourcePortfolio, TransactionOwnerInfo destinationPortfolio, BigDecimal shares,
                    PriceValue price, MoneyValue amount, MoneyValue grossAmount, MoneyValue fees, MoneyValue taxes,
                    MoneyValue sourceAmount, MoneyValue destinationAmount, String currency, String note,
                    Instant importedAt)
    {
    }

    public record TransactionTotals(BigDecimal shares, List<MoneyValue> amounts, List<MoneyValue> fees,
                    List<MoneyValue> taxes)
    {
    }

    public record TransactionPage(List<TransactionEvent> transactions, int page, int size, long totalElements,
                    int totalPages, TransactionTotals totals)
    {
    }

    public enum QuoteUpdateResultStatus
    {
        UPDATED, UNCHANGED, SKIPPED, FAILED
    }

    public enum QuoteUpdatePhaseStatus
    {
        UPDATED, UNCHANGED, UNAVAILABLE, FAILED, SKIPPED
    }

    public enum QuoteSkipReason
    {
        NO_PROVIDER, NO_TICKER, MANUAL_SECURITY, UNSUPPORTED_PROVIDER, INACTIVE_SECURITY
    }

    public record SecurityQuoteStatus(String securityId, String securityName, String providerId, String providerName,
                    String configurationStatus, String tickerSymbol, PriceValue latestPrice, LocalDate latestPriceDate)
    {
    }

    public record QuoteStatus(int totalSecurities, int configuredProviders, int withoutConfiguredProvider,
                    boolean updateInProgress, List<SecurityQuoteStatus> securities)
    {
    }

    public record QuoteUpdatePhase(QuoteUpdatePhaseStatus status, String reason, String technicalDetails)
    {
    }

    public record QuoteUpdateResult(String securityId, String securityName, String configuredProvider,
                    String effectiveProvider, boolean fallbackUsed, boolean fallbackSucceeded,
                    QuoteUpdateResultStatus status, QuoteSkipReason skipReason, QuoteUpdatePhase historical,
                    QuoteUpdatePhase latest, PriceValue previousPrice, PriceValue newPrice, LocalDate priceDate,
                    String message)
    {
    }

    public record QuoteUpdateSummary(Instant startedAt, Instant finishedAt, int totalSecurities, int attempted,
                    int updated, int unchanged, int skipped, int failed, int fallbackSucceeded, int fallbackFailed,
                    List<QuoteUpdateResult> results)
    {
    }

    public record MoneyValue(BigDecimal amount, String currency)
    {
    }

    public record PriceValue(BigDecimal amount, String currency)
    {
    }

    public enum MarketDataFreshness
    {
        FRESH, STALE_REFRESHING, STALE_PROVIDER_UNAVAILABLE, MISSING
    }

    public record SecurityMarketDataStatus(String securityId, MarketDataFreshness status, LocalDate priceDate,
                    Instant observedAt, String provider, String message, String securityName)
    {
        SecurityMarketDataStatus(String securityId, MarketDataFreshness status, LocalDate priceDate,
                        Instant observedAt, String provider, String message)
        {
            this(securityId, status, priceDate, observedAt, provider, message, null);
        }
    }

    public record SecurityTablePage<T>(List<T> rows, int page, int size, int totalElements, int totalPages)
    {
    }

    public record MarketDataSummary(MarketDataFreshness status, int relevantSecurities, int freshSecurities,
                    int refreshingSecurities, int missingSecurities, List<SecurityMarketDataStatus> securities)
    {
        public MarketDataSummary
        {
            securities = List.copyOf(securities);
        }
    }

    public record Overview(LocalDate valuationDate, String baseCurrency, MoneyValue totalCurrentValue,
                    MoneyValue totalCashValue, MoneyValue totalSecuritiesValue, List<OverviewAccount> accounts,
                    List<OverviewPortfolio> portfolios, List<Holding> holdings, MarketDataSummary marketData,
                    Long dataVersion)
    {
    }

    public record OverviewAccount(String id, String name, String currency, MoneyValue currentBalance,
                    MoneyValue valueInBaseCurrency)
    {
    }

    public record OverviewPortfolio(String id, String name, MoneyValue currentValue, String referenceAccountId,
                    String referenceAccountName)
    {
    }

    public record Holding(String securityId, String name, String isin, String tickerSymbol, String currency,
                    BigDecimal totalShares, PriceValue latestPrice, LocalDate priceDate, MoneyValue currentMarketValue,
                    MoneyValue valueInBaseCurrency)
    {
    }

    public record Performance(LocalDate from, LocalDate to, LocalDate availableFrom, String baseCurrency,
                    MoneyValue startValue, MoneyValue endValue, MoneyValue absoluteChange, BigDecimal ttwror,
                    BigDecimal irr, boolean hasData, List<PerformancePoint> timeSeries, List<String> warnings,
                    List<AnnualReturn> annualReturns, SinceInceptionPerformance sinceInception,
                    PerformanceAnalysis.Risk risk, PerformanceAnalysis.Benchmark benchmark, Long dataVersion,
                    boolean marketDataRefreshing)
    {
        public Performance(LocalDate from, LocalDate to, LocalDate availableFrom, String baseCurrency,
                        MoneyValue startValue, MoneyValue endValue, MoneyValue absoluteChange, BigDecimal ttwror,
                        BigDecimal irr, boolean hasData, List<PerformancePoint> timeSeries, List<String> warnings,
                        List<AnnualReturn> annualReturns, SinceInceptionPerformance sinceInception,
                        PerformanceAnalysis.Risk risk, PerformanceAnalysis.Benchmark benchmark, Long dataVersion)
        {
            this(from, to, availableFrom, baseCurrency, startValue, endValue, absoluteChange, ttwror, irr,
                            hasData, timeSeries, warnings, annualReturns, sinceInception, risk, benchmark, dataVersion, false);
        }

        public Performance withMarketDataRefreshing(boolean refreshing)
        {
            if (refreshing == marketDataRefreshing) return this;
            return new Performance(from, to, availableFrom, baseCurrency, startValue, endValue, absoluteChange,
                            ttwror, irr, hasData, timeSeries, warnings, annualReturns, sinceInception, risk, benchmark,
                            dataVersion, refreshing);
        }

        Performance withBenchmarkMarketData(ExternalBenchmarkService.MarketData marketData)
        {
            return new Performance(from, to, availableFrom, baseCurrency, startValue, endValue, absoluteChange,
                            ttwror, irr, hasData, timeSeries, warnings, annualReturns, sinceInception, risk,
                            benchmark.withMarketData(marketData), dataVersion, marketDataRefreshing);
        }

        public Performance(LocalDate from, LocalDate to, LocalDate availableFrom, String baseCurrency,
                        MoneyValue startValue, MoneyValue endValue, MoneyValue absoluteChange, BigDecimal ttwror,
                        BigDecimal irr, boolean hasData, List<PerformancePoint> timeSeries, List<String> warnings,
                        List<AnnualReturn> annualReturns, SinceInceptionPerformance sinceInception)
        {
            this(from, to, availableFrom, baseCurrency, startValue, endValue, absoluteChange, ttwror, irr,
                            hasData, timeSeries, warnings, annualReturns, sinceInception, null, null, null);
        }

        public Performance(LocalDate from, LocalDate to, LocalDate availableFrom, String baseCurrency,
                        MoneyValue startValue, MoneyValue endValue, MoneyValue absoluteChange, BigDecimal ttwror,
                        BigDecimal irr, boolean hasData, List<PerformancePoint> timeSeries, List<String> warnings,
                        List<AnnualReturn> annualReturns, SinceInceptionPerformance sinceInception,
                        PerformanceAnalysis.Risk risk, PerformanceAnalysis.Benchmark benchmark)
        {
            this(from, to, availableFrom, baseCurrency, startValue, endValue, absoluteChange, ttwror, irr,
                            hasData, timeSeries, warnings, annualReturns, sinceInception, risk, benchmark, null);
        }

        public Performance withDataVersion(long version)
        {
            return new Performance(from, to, availableFrom, baseCurrency, startValue, endValue, absoluteChange,
                            ttwror, irr, hasData, timeSeries, warnings, annualReturns, sinceInception, risk, benchmark, version, marketDataRefreshing);
        }

        public Performance withHistory(PerformanceHistory history)
        {
            return new Performance(from, to, availableFrom, baseCurrency, startValue, endValue, absoluteChange,
                            ttwror, irr, hasData, timeSeries, warnings, history.annualReturns(), history.sinceInception(),
                            risk, benchmark, dataVersion, marketDataRefreshing || history.marketDataRefreshing());
        }
    }

    public record PerformanceHistory(LocalDate to, LocalDate availableFrom, List<AnnualReturn> annualReturns,
                    SinceInceptionPerformance sinceInception, Long dataVersion, boolean marketDataRefreshing)
    {
        public PerformanceHistory(LocalDate to, LocalDate availableFrom, List<AnnualReturn> annualReturns,
                        SinceInceptionPerformance sinceInception, Long dataVersion)
        {
            this(to, availableFrom, annualReturns, sinceInception, dataVersion, false);
        }

        public PerformanceHistory withMarketDataRefreshing(boolean refreshing)
        {
            return refreshing == marketDataRefreshing ? this
                            : new PerformanceHistory(to, availableFrom, annualReturns, sinceInception, dataVersion, refreshing);
        }

        public PerformanceHistory withDataVersion(long version)
        {
            return new PerformanceHistory(to, availableFrom, annualReturns, sinceInception, version, marketDataRefreshing);
        }
    }

    public record PerformancePoint(LocalDate date, MoneyValue value, BigDecimal performance)
    {
    }

    /**
     * {@code referenceDate} is excluded and {@code from}/{@code to} are included,
     * matching Portfolio Performance's (start, end] interval semantics.
     */
    public record AnnualReturn(int year, LocalDate referenceDate, LocalDate from, LocalDate to, boolean partial,
                    boolean ytd, MoneyValue startValue, MoneyValue endValue, MoneyValue deposits,
                    MoneyValue withdrawals, MoneyValue netCashFlow, MoneyValue absolutePerformance,
                    BigDecimal ttwror, BigDecimal irr, List<String> warnings)
    {
    }

    public record SinceInceptionPerformance(LocalDate referenceDate, LocalDate from, LocalDate to,
                    BigDecimal cumulativeTtwror, BigDecimal annualizedTtwror, BigDecimal annualizedIrr,
                    boolean annualizationAvailable)
    {
    }

    public record TaxonomyInfo(String id, String name, String rootClassificationId, String rootClassificationName,
                    int classificationCount, boolean hasAssignments, boolean managed, boolean derived)
    {
        public TaxonomyInfo withManaged(boolean value)
        {
            return new TaxonomyInfo(id, name, rootClassificationId, rootClassificationName, classificationCount,
                            hasAssignments, value || derived, derived);
        }
    }

    public record TaxonomyDetail(TaxonomyInfo taxonomy, LocalDate valuationDate, MoneyValue totalValue,
                    MoneyValue classifiedValue, MoneyValue unassignedValue, TaxonomyNode root, List<String> warnings, Long dataVersion)
    {
        public TaxonomyDetail withDatabaseMetadata(long version, boolean managed)
        {
            return new TaxonomyDetail(taxonomy.withManaged(managed), valuationDate, totalValue, classifiedValue,
                            unassignedValue, root, warnings, version);
        }
    }

    /**
     * configuredWeight is the stored classification weight / 10000, relative to
     * its parent's distributable target. percentage, targetPercentage and
     * deviationPercentage all use TaxonomyDetail.totalValue (snapshot assets)
     * as denominator and are null when it is zero. Deviation is actual - target:
     * positive means overweight, negative underweight. These are total-relative
     * API ratios, not the desktop's parent-relative percentage columns.
     */
    public record TaxonomyNode(String id, String name, String parentId, BigDecimal configuredWeight,
                    MoneyValue currentValue, BigDecimal percentage, MoneyValue targetValue, BigDecimal targetPercentage,
                    BigDecimal deviationPercentage, MoneyValue deviationValue, String color, boolean hasAssignments,
                    List<TaxonomyNode> children)
    {
    }

    public enum RebalanceMode { FULL_REBALANCE, INVEST_NEW_MONEY }

    public enum CandidatePolicy { BROAD_ETFS, ETFS, ALL_SECURITIES }

    public enum TaxonomyPriority
    {
        HIGH(3), MEDIUM(2), LOW(1);
        final int weight;
        TaxonomyPriority(int weight) { this.weight = weight; }
    }

    public record TaxonomySelection(AutomaticTaxonomy taxonomy, boolean enabled, TaxonomyPriority priority)
    {
        public TaxonomySelection
        {
            if (taxonomy == null || priority == null)
                throw new IllegalArgumentException("Taxonomy and priority are required");
        }
    }

    public record RebalancePreviewRequest(MoneyValue amount, RebalanceMode mode, List<TaxonomySelection> taxonomies,
                    CandidatePolicy candidatePolicy)
    {
        // The original amount-only API remains FULL_REBALANCE. New-money requests default to BROAD_ETFS.
        public RebalancePreviewRequest(MoneyValue amount) { this(amount, RebalanceMode.FULL_REBALANCE); }
        public RebalancePreviewRequest(MoneyValue amount, RebalanceMode mode) { this(amount, mode, null); }
        public RebalancePreviewRequest(MoneyValue amount, RebalanceMode mode, List<TaxonomySelection> taxonomies)
        { this(amount, mode, taxonomies, CandidatePolicy.BROAD_ETFS); }
        public RebalancePreviewRequest
        {
            if (mode == null) mode = RebalanceMode.FULL_REBALANCE;
            if (candidatePolicy == null) candidatePolicy = CandidatePolicy.BROAD_ETFS;
        }
    }

    public enum RebalanceSolverStatus { EXACT, AMBIGUOUS, INEXACT, INEXACT_AMBIGUOUS, NO_ADJUSTMENTS, OPTIMIZED, UNSUPPORTED }
    public enum RebalanceCompatibility { BUY_ONLY_COMPATIBLE, REQUIRES_REDUCTIONS }

    /** Signed monetary adjustment, not a final holding or executable order. */
    public record RebalanceAdjustment(String investmentVehicleId, String type, String name,
                    MoneyValue adjustment, Boolean exact, Boolean ambiguous) {}

    /**
     * Negative total is signed; net = positive + negative; residual = requested - net.
     * Compatibility only describes the signs, independently of residual and solver status.
     */
    public record RebalancePreview(String taxonomyId, String taxonomyName, LocalDate valuationDate,
                    MoneyValue requestedAmount, MoneyValue currentTotalValue, MoneyValue classifiedValue,
                    MoneyValue unassignedValue, RebalanceSolverStatus solverStatus,
                    List<RebalanceAdjustment> adjustments, MoneyValue totalPositiveAdjustments,
                    MoneyValue totalNegativeAdjustments, MoneyValue netAdjustment, MoneyValue residual,
                    boolean containsNegativeAdjustments, boolean anyAmbiguous, boolean anyInexact,
                    RebalanceCompatibility compatibility, List<String> warnings, RebalanceMode mode,
                    NewMoneySummary optimization) {}

    public enum NewMoneyStatus { OPTIMIZED, NO_ELIGIBLE_VEHICLES, INVALID_ALLOCATION, NUMERICAL_FAILURE, NO_IMPROVEMENT }

    public enum TargetImpact { IMPROVED, UNCHANGED, WORSENED, EXCLUDED, UNAVAILABLE }

    public record TaxonomyImpact(AutomaticTaxonomy taxonomy, String taxonomyId, String name,
                    TaxonomyPriority priority, double normalizedWeight, int relevantClassificationCount,
                    BigDecimal errorBefore, BigDecimal errorAfter, BigDecimal improvement, BigDecimal relativeImprovement,
                    TargetImpact impact, String exclusionReason, List<ClassificationProjection> classifications) {}

    public record CombinedTargetImpact(BigDecimal objectiveBefore, BigDecimal objectiveAfter,
                    BigDecimal improvement, BigDecimal relativeImprovement) {}

    /** RMS monetary deviation / snapshot assets; ratios are null when total assets are zero. */
    public record NewMoneySummary(NewMoneyStatus status, String objective, MoneyValue totalAllocated,
                    MoneyValue projectedPortfolioValue, MoneyValue projectedUnassignedValue,
                    BigDecimal errorBefore, BigDecimal errorAfter, BigDecimal improvement,
                    boolean exactTargetReachable, int purchaseCount, Double continuousOptimalityGap,
                    List<ClassificationProjection> classifications, List<TaxonomyImpact> taxonomies,
                    CombinedTargetImpact combined, CandidateUniverseSummary candidateUniverse,
                    List<MissingEligibleInstrument> missingEligibleInstruments) {
        public NewMoneySummary withCandidates(CandidateUniverseSummary universe, List<MissingEligibleInstrument> missing)
        {
            return new NewMoneySummary(status, objective, totalAllocated, projectedPortfolioValue, projectedUnassignedValue,
                            errorBefore, errorAfter, improvement, exactTargetReachable, purchaseCount,
                            continuousOptimalityGap, classifications, taxonomies, combined, universe, missing);
        }
        public NewMoneySummary(NewMoneyStatus status, String objective, MoneyValue totalAllocated,
                        MoneyValue projectedPortfolioValue, MoneyValue projectedUnassignedValue,
                        BigDecimal errorBefore, BigDecimal errorAfter, BigDecimal improvement,
                        boolean exactTargetReachable, int purchaseCount, Double continuousOptimalityGap,
                        List<ClassificationProjection> classifications, List<TaxonomyImpact> taxonomies,
                        CombinedTargetImpact combined)
        {
            this(status, objective, totalAllocated, projectedPortfolioValue, projectedUnassignedValue,
                            errorBefore, errorAfter, improvement, exactTargetReachable, purchaseCount,
                            continuousOptimalityGap, classifications, taxonomies, combined, null, List.of());
        }
        public NewMoneySummary(NewMoneyStatus status, String objective, MoneyValue totalAllocated,
                        MoneyValue projectedPortfolioValue, MoneyValue projectedUnassignedValue,
                        BigDecimal errorBefore, BigDecimal errorAfter, BigDecimal improvement,
                        boolean exactTargetReachable, int purchaseCount, Double continuousOptimalityGap,
                        List<ClassificationProjection> classifications)
        {
            this(status, objective, totalAllocated, projectedPortfolioValue, projectedUnassignedValue,
                            errorBefore, errorAfter, improvement, exactTargetReachable, purchaseCount,
                            continuousOptimalityGap, classifications, List.of(), null);
        }
    }

    public record CandidateExclusion(String investmentVehicleId, String name, String instrumentType, String reason) {}
    public record CandidateUniverseSummary(CandidatePolicy policy, int evaluatedCount, int eligibleCount,
                    Map<String, Long> exclusionCounts, List<CandidateExclusion> exclusions) {}
    public record MissingEligibleInstrument(String taxonomy, String taxonomyId, String classificationId,
                    String classification, BigDecimal targetWeight, BigDecimal currentWeight, String reason) {}

    public record ClassificationProjection(String id, String name, String parentId,
                    MoneyValue actualBefore, MoneyValue targetBefore, MoneyValue actualAfter, MoneyValue targetAfter,
                    BigDecimal percentageBefore, BigDecimal targetPercentageBefore, BigDecimal percentageAfter,
                    BigDecimal targetPercentageAfter, BigDecimal deviationBefore, BigDecimal deviationAfter) {}

    public record ClassificationDetail(String id, String name, String parentId, boolean unassigned,
                    MoneyValue currentValue, BigDecimal percentage, BigDecimal targetPercentage,
                    List<ClassificationContribution> contributions)
    {
    }

    public record ClassificationContribution(String investmentVehicleId, String type, String name,
                    String assignedClassificationId, String assignedClassificationName, boolean nested,
                    BigDecimal assignmentWeight, MoneyValue contributionValue)
    {
    }

    public record ApiError(String code, String message, Object details, Map<String, List<String>> fieldErrors)
    {
    }
}
