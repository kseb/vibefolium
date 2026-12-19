package name.abuchen.portfolio.headless;

import static name.abuchen.portfolio.headless.ReconciliationModel.*;

import java.io.File;
import java.io.IOException;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import org.springframework.stereotype.Component;

import name.abuchen.portfolio.datatransfer.Extractor;
import name.abuchen.portfolio.datatransfer.ImportAction;
import name.abuchen.portfolio.datatransfer.actions.InsertAction;
import name.abuchen.portfolio.datatransfer.csv.CSVImporter;
import name.abuchen.portfolio.model.AccountTransferEntry;
import name.abuchen.portfolio.model.AccountTransaction;
import name.abuchen.portfolio.model.BuySellEntry;
import name.abuchen.portfolio.model.Client;
import name.abuchen.portfolio.model.PortfolioTransferEntry;
import name.abuchen.portfolio.model.PortfolioTransaction;
import name.abuchen.portfolio.model.Transaction;
import name.abuchen.portfolio.money.Values;
import name.abuchen.portfolio.money.Money;

@Component
class ReconciliationImports
{
    private static final java.util.regex.Pattern DOCUMENT_DOMAIN = java.util.regex.Pattern.compile(
                    "(?i)^(?:https?://)?(?:www\\.)?([a-z0-9-]+)\\.[a-z]{2,}(?:/)?$");
    record Income(String accountId, AccountTransaction transaction, Source source, boolean amountVerified)
    {
        Income(String accountId, AccountTransaction transaction, Source source)
        {
            this(accountId, transaction, source, true);
        }
    }
    record CsvReviewItem(Source source, ApiDtos.CsvImportItem item) {}
    record Prepared(Client client, List<FileStatus> status, Map<String, Source> evidence, List<String> issues,
                    List<Income> income, List<Action> corporateCorrections, List<SpinOff> spinOffs,
                    List<Control> statementControls, Map<String, Map<Integer, String>> csvRowIssues,
                    List<RowResolution> rowResolutions, List<CsvReviewItem> reviewItems) {}

    private final CsvImportBatchService batches;
    private final CsvImportService csv;

    ReconciliationImports(CsvImportBatchService batches, CsvImportService csv)
    {
        this.batches = batches;
        this.csv = csv;
    }

    Prepared prepare(UUID workspace, DatabaseCsvWorkspaceAccess.Snapshot snapshot, List<ReconciliationDocument> files,
                    Map<String, FileDecision> decisions, java.util.Set<String> aiFiles,
                    Map<String, ReconciliationPdfStatement> aiStatements) throws IOException
    {
        var status = new ArrayList<FileStatus>();
        var issues = new ArrayList<String>();
        var csvRowIssues = new HashMap<String, Map<Integer, String>>();
        var evidence = new HashMap<String, Source>();
        var income = new ArrayList<Income>();
        var reviewItems = new ArrayList<CsvReviewItem>();
        var corporateCorrections = new ArrayList<Action>();
        var spinOffs = new ArrayList<SpinOff>();
        var statementControls = new ArrayList<Control>();
        var rowResolutions = new ArrayList<RowResolution>();
        String document = workspace.toString();
        var csvFiles = files.stream().filter(file -> !file.pdf() && file.positions() == null
                        && !excluded(decisions.get(file.id()))).toList();
        Client client = snapshot.client();
        if (!csvFiles.isEmpty())
        {
            var batch = batches.create(document);
            boolean closed = false;
            var documents = new HashMap<String, ReconciliationDocument>();
            try
            {
                var preview = batch;
                for (var file : csvFiles)
                {
                    var decision = decisions.get(file.id());
                    try
                    {
                        preview = batches.addFile(document, batch.batchId(), file, account(decision), portfolio(decision));
                        var added = preview.files().getLast();
                        var corporate = ReconciliationEvidence.coveredSpinOffs(snapshot.client(), file, added.portfolioId());
                        var neutral = ReconciliationNeutralMovements.covered(snapshot.client(), file, added.portfolioId());
                        rowResolutions.addAll(neutral);
                        var covered = new java.util.HashSet<>(corporate.covered());
                        neutral.stream().flatMap(resolution -> resolution.sources().stream()).map(Source::line)
                                        .forEach(covered::add);
                        if (!covered.isEmpty())
                        {
                            preview = batches.removeFile(document, batch.batchId(), added.importSessionId());
                            corporateCorrections.addAll(corporate.corrections());
                            spinOffs.addAll(corporate.spinOffs());
                            boolean hasOrdinaryRows = file.csv().records().stream().anyMatch(record ->
                                            record.number() > file.csv().headerRecord() && !record.raw().isBlank()
                                                            && !covered.contains(Math.toIntExact(record.number())));
                            if (!hasOrdinaryRows)
                            {
                                status.add(new FileStatus(file.id(), added.accountId(), added.portfolioId(),
                                                added.preview().sourceColumns(), List.of(), aiFiles.contains(file.id())));
                                continue;
                            }
                            preview = batches.addFile(document, batch.batchId(), file.withoutCsvRows(covered),
                                            added.accountId(), added.portfolioId());
                            added = preview.files().getLast();
                        }
                        documents.put(added.importSessionId(), file);
                        if (decision != null && (decision.columns() != null || decision.amountSemantics() != null))
                        {
                            var mapping = added.preview();
                            preview = batches.updateFile(document, batch.batchId(), added.importSessionId(),
                                            new ApiDtos.CsvMappingRequest(mapping.importType(), mapping.delimiter(),
                                                            BigDecimal.valueOf(mapping.skipRows()),
                                                            BigDecimal.valueOf(mapping.skipTrailingRows()),
                                                            decision.columns() == null ? mappings(mapping) : decision.columns(),
                                                            added.accountId(), added.portfolioId(), null, decision.amountSemantics()));
                        }
                    }
                    catch (IllegalArgumentException | CsvImportException e)
                    {
                        issues.add(file.getOriginalFilename() + ": " + e.getMessage());
                    }
                }
                if (!preview.files().isEmpty())
                {
                    preview = batches.analyzeForReconciliation(document, batch.batchId());
                    issues.addAll(preview.errors());
                }
                for (var file : preview.files())
                {
                    var source = documents.get(file.importSessionId());
                    if (source == null)
                        continue;
                    file.preview().items().stream().filter(item -> item.sourceRow() > 0)
                                    .forEach(item -> reviewItems.add(new CsvReviewItem(new Source(source.id(), item.sourceRow()), item)));
                    var rowIssues = CsvImportBatchService.unresolvedRowIssues(file.preview(),
                                    Set.copyOf(file.correlationResolvedRows()));
                    if (!rowIssues.isEmpty())
                        csvRowIssues.put(source.id(), rowIssues);
                    boolean usesPortfolio = corporateCorrections.stream().anyMatch(row -> row.source().fileId().equals(source.id()))
                                    || spinOffs.stream().anyMatch(row -> row.source().fileId().equals(source.id()))
                                    || preview.securityCorrelations().stream().anyMatch(match -> file.importSessionId().equals(match.executionSessionId()))
                                    || file.preview().items().stream().anyMatch(item -> item.transactionType() != null
                                                    && Set.of("BUY", "SELL", "DELIVERY_INBOUND",
                                                    "DELIVERY_OUTBOUND", "PORTFOLIO_TRANSFER").contains(item.transactionType()))
                                    || file.effectiveErrors().stream().anyMatch(message -> message.contains("execution"));
                    status.add(new FileStatus(source.id(), file.accountId(), usesPortfolio ? file.portfolioId() : null, file.preview().sourceColumns(),
                                    file.effectiveErrors(), aiFiles.contains(source.id())));
                    for (var item : csv.batchData(document, file.importSessionId()).items())
                    {
                        int line = sourceRow(source, item.item());
                        if (line > 0)
                        {
                            var ref = new Source(source.id(), line);
                            remember(item.item(), ref, evidence, source.getOriginalFilename());
                            if (item.item().getSubject() instanceof name.abuchen.portfolio.model.AccountTransaction tx
                                            && (tx.getType() == name.abuchen.portfolio.model.AccountTransaction.Type.INTEREST
                                                            || tx.getType() == name.abuchen.portfolio.model.AccountTransaction.Type.DIVIDENDS)
                                            && !item.blocking() && file.accountId() != null)
                                income.add(new Income(file.accountId(), tx, ref,
                                                Boolean.TRUE.equals(item.item().getData("headless.csv.verifiedAmount"))));
                        }
                    }
                }
                if (!preview.files().isEmpty())
                {
                    var working = new java.util.concurrent.atomic.AtomicReference<Client>();
                    closed = true;
                    try
                    {
                        batches.prepareForReconciliation(document, batch.batchId(), (prepared, correlatedSources) -> {
                            working.set(prepared);
                            correlatedSources.forEach((id, ref) -> {
                                var source = documents.get(ref.sessionId());
                                if (source != null)
                                    evidence.put(id, new Source(source.id(), ref.row()));
                            });
                        });
                        client = working.get();
                    }
                    catch (CsvImportException e)
                    {
                        issues.add(e.getMessage());
                    }
                }
            }
            finally
            {
                if (!closed)
                    batches.cancel(document, batch.batchId());
            }
        }
        for (var file : files)
        {
            var decision = decisions.get(file.id());
            if (file.positions() != null)
            {
                var fileIssues = new ArrayList<>(file.positions().issues());
                var target = targets(client, file, decision);
                prepareCsvPositions(client, file, target.portfolioId(), statementControls, fileIssues);
                status.add(new FileStatus(file.id(), null, target.portfolioId(), List.of(), List.copyOf(fileIssues),
                                aiFiles.contains(file.id()), false, true));
                fileIssues.forEach(issue -> issues.add(file.getOriginalFilename() + ": " + issue));
                continue;
            }
            if (!file.pdf())
                continue;
            var fileIssues = new ArrayList<String>();
            var target = targets(client, file, decision);
            var statement = aiStatements.get(file.id());
            if (statement != null && target.accountId() != null
                            && statement.currency().equals(ImportedItemSupport.account(client, target.accountId()).getCurrencyCode()))
            {
                var closing = statement.closing();
                statementControls.add(new Control(target.accountId(), null, closing.date(), closing.amount().toPlainString(),
                                new Source(file.id(), closing.line())));
            }
            if (excluded(decision))
                continue;
            if (!isPositionStatement(file))
                preparePdf(client, file, target, evidence, fileIssues, statement);
            else if (target.portfolioId() == null && target.accountId() == null)
                fileIssues.add("Choose the account or portfolio for this statement");
            status.add(new FileStatus(file.id(), target.accountId(), target.portfolioId(), List.of(), List.copyOf(fileIssues),
                            aiFiles.contains(file.id())));
            fileIssues.forEach(issue -> issues.add(file.getOriginalFilename() + ": " + issue));
        }
        return new Prepared(client, List.copyOf(status), evidence, issues, List.copyOf(income),
                        List.copyOf(corporateCorrections), List.copyOf(spinOffs), List.copyOf(statementControls), Map.copyOf(csvRowIssues), List.copyOf(rowResolutions), List.copyOf(reviewItems));
    }

    private static void prepareCsvPositions(Client client, ReconciliationDocument file, String portfolioId,
                    List<Control> controls, List<String> issues)
    {
        if (portfolioId == null)
            issues.add("Choose the portfolio for this holdings statement.");
        var report = file.positions();
        if (portfolioId == null || report.date() == null)
            return;
        var holdings = new java.util.LinkedHashMap<String, Control>();
        var ambiguous = new java.util.HashSet<String>();
        var depotSecurities = ImportedItemSupport.portfolio(client, portfolioId).getTransactions().stream()
                        .map(PortfolioTransaction::getSecurity).filter(java.util.Objects::nonNull).distinct().toList();
        for (var position : report.positions())
        {
            try
            {
                var security = StatementSecurityResolver.resolve(client, position.isin(), position.wkn(), null,
                                portfolioId, report.date());
                if (security == null && position.isin().isEmpty() && !position.name().isBlank())
                {
                    String name = ReconciliationCsvPositions.comparableName(position.name());
                    var matches = depotSecurities.stream().filter(candidate ->
                                    ReconciliationCsvPositions.comparableName(candidate.getName()).equals(name)).toList();
                    if (matches.size() == 1 && ImportedItemSupport.blank(matches.getFirst().getWkn()))
                        security = matches.getFirst();
                }
                String key = security == null ? position.isin().isEmpty() ? position.wkn() : position.isin()
                                : security.getUUID();
                var control = new Control(portfolioId, key, report.date(), position.quantity().toPlainString(),
                                new Source(file.id(), position.line()));
                if (holdings.putIfAbsent(key, control) != null)
                {
                    ambiguous.add(key);
                    issues.add("A security occurs more than once in this holdings statement.");
                }
            }
            catch (IllegalArgumentException e)
            {
                issues.add("Row " + position.line() + ": " + e.getMessage());
            }
        }
        holdings.keySet().removeAll(ambiguous);
        controls.addAll(holdings.values());
    }

    static boolean isPositionStatement(ReconciliationDocument file)
    {
        if (!file.pdf())
            return false;
        var text = file.lines().stream().map(Line::text).collect(java.util.stream.Collectors.joining(" "));
        return text.matches("(?is).*(vermögensübersicht|vermögensaufstellung|net worth statement|(?:kurswert|market value).*ISIN|ISIN.*(?:kurswert|market value)).*");
    }

    static CsvTargetMatcher.Result targets(Client client, ReconciliationDocument file, FileDecision decision)
    {
        var analysis = file.csv() == null ? AutomaticCsvAnalyzer.analyze(file.lines().stream().limit(12).map(Line::text)
                        .collect(java.util.stream.Collectors.joining("\n")), "UTF-8") : file.csv();
        var documentLabels = file.pdf() ? file.lines().stream().map(line -> DOCUMENT_DOMAIN.matcher(line.text().strip()))
                        .filter(java.util.regex.Matcher::matches).map(match -> match.group(1).toLowerCase(java.util.Locale.ROOT))
                        .collect(java.util.stream.Collectors.toSet()) : Set.<String>of();
        var detected = CsvTargetMatcher.detect(client, file.getOriginalFilename().replaceFirst("(?i)\\.pdf$", ""), analysis,
                        documentLabels);
        String account = ImportedItemSupport.blank(account(decision)) ? detected.accountId() : account(decision);
        String portfolio = ImportedItemSupport.blank(portfolio(decision)) ? detected.portfolioId() : portfolio(decision);
        if (ImportedItemSupport.blank(account) && portfolio != null)
        {
            var owner = ImportedItemSupport.portfolio(client, portfolio).getReferenceAccount();
            if (owner != null)
                account = owner.getUUID();
        }
        return new CsvTargetMatcher.Result(account, portfolio, detected.accountReason(), detected.portfolioReason());
    }

    private static void preparePdf(Client client, ReconciliationDocument file, CsvTargetMatcher.Result target,
                    Map<String, Source> evidence, List<String> issues, ReconciliationPdfStatement statement) throws IOException
    {
        if (!file.hasReadableText())
        {
            issues.add("This PDF has no readable text. Use a text-based PDF or mark it as reference only.");
            return;
        }
        var path = file.temporaryPdf();
        try
        {
            var errors = new HashMap<File, List<Exception>>();
            var items = HeadlessPdfExtraction.extract(client, List.of(path.toFile()), errors).values().stream()
                            .flatMap(List::stream).toList();
            if (errors.containsKey(path.toFile()))
            {
                if (items.isEmpty() && statement != null)
                    prepareVerifiedStatement(client, file, target, evidence, issues, statement);
                else if (items.isEmpty())
                    prepareCashTable(client, file, target, evidence, issues);
                else
                    issues.add("PDF extraction is incomplete. Review its evidence or mark it as reference only.");
                return;
            }
            var context = ImportedItemSupport.context(client, target.accountId(), target.portfolioId(), null, null);
            var insert = new InsertAction(client);
            for (var item : items)
            {
                if (!(item instanceof Extractor.TransactionItem || item instanceof Extractor.BuySellEntryItem
                                || item instanceof Extractor.SecurityItem || item instanceof Extractor.AccountTransferItem
                                || item instanceof Extractor.PortfolioTransferItem))
                {
                    issues.add("A PDF item requires manual review");
                    continue;
                }
                var validation = ImportedItemSupport.validate(client, item, context);
                if (validation.duplicate())
                    continue;
                if (validation.blocking())
                {
                    issues.addAll(validation.messages());
                    continue;
                }
                Source source = new Source(file.id(), findRow(file, item));
                remember(item, source, evidence, file.getOriginalFilename());
                if (item.apply(insert, context).getCode() != ImportAction.Status.Code.OK)
                    issues.add("A PDF booking could not be prepared");
            }
        }
        finally
        {
            Files.deleteIfExists(path);
        }
    }

    private static void prepareVerifiedStatement(Client client, ReconciliationDocument file, CsvTargetMatcher.Result target,
                    Map<String, Source> evidence, List<String> issues, ReconciliationPdfStatement statement)
    {
        if (target.accountId() == null || !statement.currency().equals(
                        ImportedItemSupport.account(client, target.accountId()).getCurrencyCode()))
        {
            issues.add("Choose the cash account in the statement currency.");
            return;
        }
        var account = ImportedItemSupport.account(client, target.accountId());
        var context = ImportedItemSupport.context(client, target.accountId(), null, null, null);
        for (var booking : statement.bookings())
        {
            var security = ReconciliationChanges.findSecurity(client, booking.isin());
            if (!booking.isin().isBlank() && security == null)
            {
                issues.add("Add the security identified in the statement before importing its booking.");
                continue;
            }
            var tx = new AccountTransaction();
            tx.setType(booking.type());
            tx.setDateTime(booking.date().atStartOfDay());
            tx.setSecurity(security);
            boolean dividend = booking.type() == AccountTransaction.Type.DIVIDENDS;
            if (dividend)
                tx.setShares(booking.shares());
            tx.setNote(dividend ? "Net dividend per account statement (gross amount, FX and withholding not shown)" : "Statement booking");
            tx.setMonetaryAmount(Money.of(statement.currency(),
                            booking.amount().abs().movePointRight(Values.Amount.precision()).longValueExact()));
            if (dividend)
            {
                var matching = account.getTransactions().stream().filter(existing -> existing.getType() == tx.getType()
                                && security.equals(existing.getSecurity()) && booking.date().equals(existing.getDateTime().toLocalDate())
                                && tx.getMonetaryAmount().equals(existing.getMonetaryAmount())).toList();
                if (!matching.isEmpty())
                {
                    if (matching.size() > 1 || tx.getShares() != 0 && matching.getFirst().getShares() != 0
                                    && tx.getShares() != matching.getFirst().getShares())
                        issues.add("Several existing bookings may match this statement dividend.");
                    continue;
                }
            }
            var item = new Extractor.TransactionItem(tx);
            var validation = dividend ? ImportedItemSupport.validateStatementNetDividend(client, item, context)
                            : ImportedItemSupport.validate(client, item, context);
            if (validation.blocking())
                issues.addAll(validation.messages());
            else if (!validation.duplicate())
            {
                remember(tx, new Source(file.id(), booking.line()), evidence, file.getOriginalFilename());
                if (item.apply(new InsertAction(client), context).getCode() != ImportAction.Status.Code.OK)
                    issues.add("A PDF booking could not be prepared");
            }
        }
    }

    private static void prepareCashTable(Client client, ReconciliationDocument file, CsvTargetMatcher.Result target,
                    Map<String, Source> evidence, List<String> issues)
    {
        // PP has no extractor for some cash activity listings. Only use an explicit date and
        // signed amount from a recognized table, with a single known account currency.
        if (ImportedItemSupport.blank(target.accountId()))
        {
            issues.add("PDF extraction is incomplete. Review its evidence or mark it as reference only.");
            return;
        }
        var account = ImportedItemSupport.account(client, target.accountId());
        boolean cashTable = file.lines().stream().anyMatch(line -> line.text().matches(
                        "(?iu).*(?:Betrag|amount)\\s*(?:\\|\\s*)?" + java.util.regex.Pattern.quote(account.getCurrencyCode()) + ".*"));
        if (!cashTable || file.lines().stream().anyMatch(line -> line.text().matches("(?iu).*(?:\\bISIN\\b|Kurswert|price per share).*")))
        {
            issues.add("PDF extraction is incomplete. Review its evidence or mark it as reference only.");
            return;
        }
        var rows = ReconciliationEvidence.cashRows(file);
        if (rows.isEmpty())
        {
            issues.add("No complete cash booking rows could be read");
            return;
        }
        for (var row : rows)
        {
            var source = new Source(file.id(), row.line());
            var matching = account.getTransactions().stream().filter(tx -> tx.getDateTime().toLocalDate().equals(row.date())
                            && tx.getType().isDebit() == (row.amount().signum() < 0)
                            && tx.getAmount() == row.amount().abs().movePointRight(Values.Amount.precision()).longValueExact())
                            .toList();
            if (!matching.isEmpty())
            {
                if (matching.size() > 1)
                    issues.add("Several existing bookings match source line " + row.line());
                continue;
            }
            var type = row.type();
            if (type == null)
            {
                issues.add("Review the booking type on source line " + row.line());
                continue;
            }
            var tx = new name.abuchen.portfolio.model.AccountTransaction();
            tx.setType(type);
            tx.setDateTime(row.date().atStartOfDay());
            tx.setMonetaryAmount(name.abuchen.portfolio.money.Money.of(account.getCurrencyCode(),
                            row.amount().abs().movePointRight(Values.Amount.precision()).longValueExact()));
            tx.setNote(row.note());
            var item = new Extractor.TransactionItem(tx);
            var context = ImportedItemSupport.context(client, account.getUUID(), null, null, null);
            var validation = ImportedItemSupport.validate(client, item, context);
            if (validation.blocking())
            {
                issues.addAll(validation.messages());
                continue;
            }
            if (validation.duplicate())
                continue;
            remember(tx, source, evidence, file.getOriginalFilename());
            if (item.apply(new InsertAction(client), context).getCode() != ImportAction.Status.Code.OK)
                issues.add("A cash booking could not be prepared");
        }
    }

    private static int findRow(ReconciliationDocument file, Extractor.Item item)
    {
        if (item.getDate() == null || item.getAmount() == null)
            return 0;
        var expected = BigDecimal.valueOf(item.getAmount().getAmount(), Values.Amount.precision());
        var matches = file.lines().stream().filter(line -> ReconciliationDocument.dates(line.text()).contains(item.getDate().toLocalDate())
                        && ReconciliationDocument.amounts(line.text(), line.text().contains(",")).stream()
                                        .anyMatch(amount -> amount.abs().compareTo(expected.abs()) == 0)).toList();
        return matches.size() == 1 ? matches.getFirst().number() : 0;
    }

    private static int sourceRow(ReconciliationDocument file, Extractor.Item item)
    {
        if (item.getData(CSVImporter.SOURCE_ROW_DATA_KEY) instanceof Integer row && file.line(row) != null)
            return row;
        if (item.getSubject() instanceof Transaction transaction && !ImportedItemSupport.blank(transaction.getNote()))
        {
            var exact = file.lines().stream().filter(line -> line.text().contains(transaction.getNote())
                            && ReconciliationDocument.dates(line.text()).contains(transaction.getDateTime().toLocalDate())).toList();
            if (exact.size() == 1)
                return exact.getFirst().number();
        }
        return findRow(file, item);
    }

    private static void remember(Extractor.Item item, Source source, Map<String, Source> evidence, String fileName)
    {
        switch (item.getSubject())
        {
            case Transaction tx -> remember(tx, source, evidence, fileName);
            case BuySellEntry entry -> {
                remember(entry.getAccountTransaction(), source, evidence, fileName);
                remember(entry.getPortfolioTransaction(), source, evidence, fileName);
            }
            case AccountTransferEntry entry -> {
                remember(entry.getSourceTransaction(), source, evidence, fileName);
                remember(entry.getTargetTransaction(), source, evidence, fileName);
            }
            case PortfolioTransferEntry entry -> {
                remember(entry.getSourceTransaction(), source, evidence, fileName);
                remember(entry.getTargetTransaction(), source, evidence, fileName);
            }
            case null, default -> { }
        }
    }

    private static void remember(Transaction tx, Source source, Map<String, Source> evidence, String fileName)
    {
        if (ImportedItemSupport.blank(tx.getSource()))
            tx.setSource(fileName);
        evidence.put(tx.getUUID(), source);
    }

    static List<ApiDtos.CsvColumnMapping> mappings(ApiDtos.CsvImportPreview preview)
    {
        return preview.sourceColumns().stream().map(c -> new ApiDtos.CsvColumnMapping(c.columnIndex(),
                        c.targetField(), c.decimalSeparator(), c.typeMappings(), c.exactTypeMappings())).toList();
    }

    private static String account(FileDecision decision) { return decision == null ? null : decision.accountId(); }
    private static String portfolio(FileDecision decision) { return decision == null ? null : decision.portfolioId(); }
    private static boolean excluded(FileDecision decision) { return decision != null && decision.exclude(); }

}
