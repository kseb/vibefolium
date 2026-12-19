package name.abuchen.portfolio.headless;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.util.ReflectionTestUtils;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;

import name.abuchen.portfolio.headless.ApiDtos.CsvBatchAnalyzeRequest;
import name.abuchen.portfolio.headless.ApiDtos.CsvBatchDecisionRequest;
import name.abuchen.portfolio.headless.ApiDtos.CsvBatchFile;
import name.abuchen.portfolio.headless.ApiDtos.CsvBatchPreview;
import name.abuchen.portfolio.headless.ApiDtos.CsvColumnMapping;
import name.abuchen.portfolio.headless.ApiDtos.CsvMappingRequest;
import name.abuchen.portfolio.model.Account;
import name.abuchen.portfolio.model.AccountTransaction;
import name.abuchen.portfolio.model.AccountTransferEntry;
import name.abuchen.portfolio.model.Client;
import name.abuchen.portfolio.model.Portfolio;
import name.abuchen.portfolio.money.Values;

class CsvImportBatchServiceTest
{
    private static final String DOCUMENT_ID = "document"; //$NON-NLS-1$

    private PortfolioDocumentService documents;
    private Client client;
    private Account source;
    private Account destination;
    private Account third;
    private Portfolio sourcePortfolio;
    private Portfolio destinationPortfolio;
    private CsvImportService csvImports;
    private CsvImportBatchService batches;

    @BeforeEach
    void setUp()
    {
        documents = mock(PortfolioDocumentService.class);
        client = new Client();
        client.setBaseCurrency("EUR"); //$NON-NLS-1$
        source = account("DKB", "EUR"); //$NON-NLS-1$ //$NON-NLS-2$
        destination = account("Trade Republic", "EUR"); //$NON-NLS-1$ //$NON-NLS-2$
        third = account("Sparda", "EUR"); //$NON-NLS-1$ //$NON-NLS-2$
        sourcePortfolio = portfolio("DKB Depot", source); //$NON-NLS-1$
        destinationPortfolio = portfolio("TR Depot", destination); //$NON-NLS-1$
        when(documents.getClient(DOCUMENT_ID)).thenReturn(client);
        when(documents.withClientLock(eq(DOCUMENT_ID), any())).thenAnswer(invocation -> invocation
                        .<java.util.function.Function<Client, ?>>getArgument(1).apply(client));
        csvImports = new CsvImportService(documents);
        batches = new CsvImportBatchService(documents, csvImports,
                        Clock.fixed(Instant.parse("2026-08-11T08:00:00Z"), ZoneOffset.UTC)); //$NON-NLS-1$
    }

    @Test
    void oneFileBatchAndSingleEntryPointSharePreviewDuplicateAndHistoricalTransferSemantics()
    {
        source.addTransaction(new AccountTransaction(LocalDateTime.of(2026, 8, 1, 9, 0), "EUR", //$NON-NLS-1$
                        Values.Amount.factorize(100), null, AccountTransaction.Type.REMOVAL));
        String content = csv("2026-08-01", "DEPOSIT", "100.00", "Transfer from DKB"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$

        var single = configure(csvImports.upload(DOCUMENT_ID, upload("single.csv", content)), destination); //$NON-NLS-1$
        CsvBatchPreview batch = batches.create(DOCUMENT_ID);
        batch = add(batch, "batch.csv", destination, null, content); //$NON-NLS-1$
        CsvBatchPreview analyzed = batches.analyze(DOCUMENT_ID, batch.batchId(), new CsvBatchAnalyzeRequest(3));

        assertThat(analyzed.files().getFirst().preview().items()).usingRecursiveComparison()
                        .isEqualTo(single.items());
        assertThat(analyzed.files().getFirst().preview().duplicateCount()).isEqualTo(single.duplicateCount());
        assertThat(single.transferCandidates()).singleElement().satisfies(candidate -> {
            assertThat(candidate.confidenceLevel()).isEqualTo("HIGH"); //$NON-NLS-1$
            assertThat(candidate.sourceFileName()).isEqualTo("Existing transaction"); //$NON-NLS-1$
        });
        assertThat(analyzed.transferCandidates()).singleElement().satisfies(candidate -> {
            assertThat(candidate.confidenceLevel()).isEqualTo("HIGH"); //$NON-NLS-1$
            assertThat(candidate.sourceFileName()).isEqualTo("Existing transaction"); //$NON-NLS-1$
        });

        csvImports.cancel(DOCUMENT_ID, single.importSessionId());
        batches.cancel(DOCUMENT_ID, batch.batchId());
    }

    @Test
    @SuppressWarnings("nls")
    void expiredBatchRetriesFilesThatCouldNotBeDeleted()
                    throws Exception
    {
        var clock = mock(Clock.class);
        var now = Instant.parse("2026-08-11T08:00:00Z");
        when(clock.instant()).thenReturn(now);
        batches = new CsvImportBatchService(documents, csvImports, clock);
        var batch = add(batches.create(DOCUMENT_ID), "batch.csv", source, null,
                        csv("2026-08-01", "DEPOSIT", "100.00", ""));
        var sessionId = batch.files().getFirst().importSessionId();
        var sessions = (Map<?, ?>) ReflectionTestUtils.getField(csvImports, "sessions");
        var path = (Path) ReflectionTestUtils.getField(sessions.get(sessionId), "file");
        Files.delete(path);
        Files.createDirectory(path);
        var blocker = Files.createFile(path.resolve("blocker"));
        var jobs = new CleanupJobs(new SimpleMeterRegistry());
        var job = CleanupJobs.Job.CSV_BATCHES;
        when(clock.instant()).thenReturn(batch.expiresAt());
        try
        {
            jobs.run(job, batches::cleanupExpired);
            assertThat(jobs.status()).filteredOn(status -> status.job() == job).singleElement().satisfies(status -> {
                assertThat(status.state()).isEqualTo(CleanupJobs.State.FAILED);
                assertThat(status.errors()).isEqualTo(1);
                assertThat(status.removed()).isZero();
            });
            assertThatThrownBy(() -> batches.cancel(DOCUMENT_ID, batch.batchId())).isInstanceOf(CsvImportException.class);

            Files.delete(blocker);
            jobs.run(job, batches::cleanupExpired);
            assertThat(jobs.status()).filteredOn(status -> status.job() == job).singleElement().satisfies(status -> {
                assertThat(status.state()).isEqualTo(CleanupJobs.State.SUCCESS);
                assertThat(status.removed()).isEqualTo(1);
            });
            assertThat(path).doesNotExist();
        }
        finally
        {
            Files.deleteIfExists(blocker);
            csvImports.cleanupAll();
        }
    }

    @Test
    void singleFileConfirmationLinksExistingLegWithoutDuplicateCashEffect()
    {
        var withdrawal = new AccountTransaction(LocalDateTime.of(2026, 8, 1, 9, 0), "EUR", //$NON-NLS-1$
                        Values.Amount.factorize(100), null, AccountTransaction.Type.REMOVAL);
        withdrawal.setSource("outgoing.csv"); //$NON-NLS-1$
        source.addTransaction(withdrawal);
        var preview = configure(csvImports.upload(DOCUMENT_ID, upload("incoming.csv", //$NON-NLS-1$
                        csv("2026-08-01", "DEPOSIT", "100.00", "Transfer from DKB"))), destination); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$

        var result = csvImports.confirm(DOCUMENT_ID, preview.importSessionId());

        assertThat(result.imported()).isOne();
        assertThat(result.coverage().linkedAsTransfer()).isOne();
        assertThat(source.getTransactions()).containsExactly(withdrawal);
        assertThat(destination.getTransactions()).singleElement().satisfies(deposit -> {
            assertThat(deposit.getType()).isEqualTo(AccountTransaction.Type.TRANSFER_IN);
            assertThat(deposit.getCrossEntry()).isInstanceOf(AccountTransferEntry.class);
            assertThat(deposit.getCrossEntry().getCrossTransaction(deposit)).isSameAs(withdrawal);
        });
        assertThat(withdrawal.getType()).isEqualTo(AccountTransaction.Type.TRANSFER_OUT);
        assertThat(withdrawal.getSource()).isEqualTo("outgoing.csv"); //$NON-NLS-1$
    }

    @Test
    void oneFileBatchConfirmationLinksExistingLegWithSameEconomicResult()
    {
        var withdrawal = new AccountTransaction(LocalDateTime.of(2026, 8, 1, 9, 0), "EUR", //$NON-NLS-1$
                        Values.Amount.factorize(100), null, AccountTransaction.Type.REMOVAL);
        source.addTransaction(withdrawal);
        CsvBatchPreview batch = batches.create(DOCUMENT_ID);
        batch = add(batch, "incoming.csv", destination, null, //$NON-NLS-1$
                        csv("2026-08-01", "DEPOSIT", "100.00", "Transfer from DKB")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        batches.analyze(DOCUMENT_ID, batch.batchId(), new CsvBatchAnalyzeRequest(3));

        var result = batches.confirm(DOCUMENT_ID, batch.batchId());

        assertThat(result.transfersImported()).isOne();
        assertThat(result.transactionsImported()).isZero();
        assertThat(result.coverage().linkedAsTransfer()).isOne();
        assertThat(source.getTransactions()).containsExactly(withdrawal);
        assertThat(destination.getTransactions()).singleElement()
                        .satisfies(deposit -> assertThat(deposit.getCrossEntry().getCrossTransaction(deposit))
                                        .isSameAs(withdrawal));
    }

    @Test
    void singleFileBatchConfirmationAnalyzesImplicitlyWithoutExplicitAnalyzeStep()
    {
        CsvBatchPreview batch = batches.create(DOCUMENT_ID);
        batch = add(batch, "incoming.csv", destination, null, //$NON-NLS-1$
                        csv("2026-08-01", "DEPOSIT", "100.00", "Transfer from DKB")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$

        var result = batches.confirm(DOCUMENT_ID, batch.batchId());

        assertThat(result.transactionsImported()).isOne();
        assertThat(result.failed()).isZero();
        assertThat(destination.getTransactions()).singleElement()
                        .satisfies(transaction -> assertThat(transaction.getType())
                                        .isEqualTo(AccountTransaction.Type.DEPOSIT));
    }

    @Test
    void exactOneDayTransferIsHighConfidenceAndConfirmationCreatesCanonicalCrossEntry()
    {
        CsvBatchPreview batch = batches.create(DOCUMENT_ID);
        batch = add(batch, "dkb.csv", source, null, //$NON-NLS-1$
                        csv("2026-08-01", "REMOVAL", "2000.00", "Transfer to Trade Republic")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        batch = add(batch, "tr.csv", destination, null, //$NON-NLS-1$
                        csv("2026-08-02", "DEPOSIT", "2000.00", "Transfer from DKB")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$

        assertThat(source.getTransactions()).isEmpty();
        assertThat(destination.getTransactions()).isEmpty();
        CsvBatchPreview analyzed = batches.analyze(DOCUMENT_ID, batch.batchId(), new CsvBatchAnalyzeRequest(3));

        assertThat(analyzed.transferCandidates()).singleElement().satisfies(candidate -> {
            assertThat(candidate.confidenceLevel()).isEqualTo("HIGH"); //$NON-NLS-1$
            assertThat(candidate.decision()).isEqualTo("TRANSFER"); //$NON-NLS-1$
            assertThat(candidate.confidence()).isGreaterThanOrEqualTo(0.90);
            assertThat(candidate.reasons()).contains("exact amount", "same currency", //$NON-NLS-1$ //$NON-NLS-2$
                            "date difference: 1 day(s)", "unique matching counterpart"); //$NON-NLS-1$ //$NON-NLS-2$
        });
        assertThat(source.getTransactions()).isEmpty();

        var result = batches.confirm(DOCUMENT_ID, batch.batchId());

        assertThat(result.transfersImported()).isOne();
        assertThat(result.transactionsImported()).isZero();
        assertThat(source.getTransactions()).singleElement().satisfies(transaction -> {
            assertThat(transaction.getType()).isEqualTo(AccountTransaction.Type.TRANSFER_OUT);
            assertThat(transaction.getCrossEntry()).isInstanceOf(AccountTransferEntry.class);
            assertThat(transaction.getCrossEntry().getCrossOwner(transaction)).isEqualTo(destination);
        });
        assertThat(destination.getTransactions()).singleElement()
                        .satisfies(transaction -> assertThat(transaction.getType())
                                        .isEqualTo(AccountTransaction.Type.TRANSFER_IN));
        verify(documents).markDirty(DOCUMENT_ID, "CSV_BATCH_IMPORT"); //$NON-NLS-1$
    }

    @Test
    void respectsSameDayAndDateToleranceBoundaryButRejectsUnrelatedDatesAndCurrencies()
    {
        CsvBatchPreview sameDay = transferBatch("2026-08-01", "2026-08-01", source, destination); //$NON-NLS-1$ //$NON-NLS-2$
        assertThat(batches.analyze(DOCUMENT_ID, sameDay.batchId(), new CsvBatchAnalyzeRequest(3))
                        .transferCandidates()).singleElement()
                                        .satisfies(candidate -> assertThat(candidate.confidenceLevel())
                                                        .isEqualTo("HIGH")); //$NON-NLS-1$
        batches.cancel(DOCUMENT_ID, sameDay.batchId());

        CsvBatchPreview boundary = transferBatch("2026-08-01", "2026-08-04", source, destination); //$NON-NLS-1$ //$NON-NLS-2$
        assertThat(batches.analyze(DOCUMENT_ID, boundary.batchId(), new CsvBatchAnalyzeRequest(3))
                        .transferCandidates()).singleElement()
                                        .satisfies(candidate -> assertThat(candidate.confidenceLevel())
                                                        .isEqualTo("MEDIUM")); //$NON-NLS-1$
        batches.cancel(DOCUMENT_ID, boundary.batchId());

        CsvBatchPreview unrelated = transferBatch("2026-08-01", "2026-08-05", source, destination); //$NON-NLS-1$ //$NON-NLS-2$
        assertThat(batches.analyze(DOCUMENT_ID, unrelated.batchId(), new CsvBatchAnalyzeRequest(3))
                        .transferCandidates()).isEmpty();
        batches.cancel(DOCUMENT_ID, unrelated.batchId());

        Account usd = account("USD account", "USD"); //$NON-NLS-1$ //$NON-NLS-2$
        CsvBatchPreview crossCurrency = batches.create(DOCUMENT_ID);
        crossCurrency = add(crossCurrency, "eur.csv", source, null, //$NON-NLS-1$
                        csv("2026-08-01", "REMOVAL", "100.00", "")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        crossCurrency = add(crossCurrency, "usd.csv", usd, null, //$NON-NLS-1$
                        csvCurrency("2026-08-01", "DEPOSIT", "100.00", "USD", "")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$
        assertThat(batches.analyze(DOCUMENT_ID, crossCurrency.batchId(), new CsvBatchAnalyzeRequest(3))
                        .transferCandidates()).isEmpty();
        batches.cancel(DOCUMENT_ID, crossCurrency.batchId());
    }

    @Test
    void identicalSimultaneousPaymentsAreAmbiguousAndCannotReuseOneTransaction()
    {
        CsvBatchPreview batch = batches.create(DOCUMENT_ID);
        batch = add(batch, "source.csv", source, null, csv("2026-08-01", "REMOVAL", "100.00", "")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$
        batch = add(batch, "destination.csv", destination, null, //$NON-NLS-1$
                        csv("2026-08-01", "DEPOSIT", "100.00", "")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        batch = add(batch, "third.csv", third, null, csv("2026-08-01", "DEPOSIT", "100.00", "")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$

        CsvBatchPreview analyzed = batches.analyze(DOCUMENT_ID, batch.batchId(), new CsvBatchAnalyzeRequest(3));
        assertThat(analyzed.transferCandidates()).hasSize(2).allSatisfy(candidate -> {
            assertThat(candidate.confidenceLevel()).isEqualTo("AMBIGUOUS"); //$NON-NLS-1$
            assertThat(candidate.decision()).isEqualTo("SEPARATE"); //$NON-NLS-1$
        });

        String selected = analyzed.transferCandidates().getFirst().id();
        String batchId = batch.batchId();
        batches.decide(DOCUMENT_ID, batchId, selected, new CsvBatchDecisionRequest("TRANSFER")); //$NON-NLS-1$
        assertThatThrownBy(() -> batches.decide(DOCUMENT_ID, batchId,
                        analyzed.transferCandidates().get(1).id(), new CsvBatchDecisionRequest("TRANSFER"))) //$NON-NLS-1$
                                        .isInstanceOf(CsvImportException.class)
                                        .hasMessageContaining("only one"); //$NON-NLS-1$

        var result = batches.confirm(DOCUMENT_ID, batchId);
        assertThat(result.transfersImported()).isOne();
        assertThat(result.transactionsImported()).isOne();
    }

    @Test
    void keepingSuggestionSeparateImportsOriginalTransactionsAndBuySellAreNeverCandidates()
    {
        CsvBatchPreview batch = transferBatch("2026-08-01", "2026-08-01", source, destination); //$NON-NLS-1$ //$NON-NLS-2$
        CsvBatchPreview analyzed = batches.analyze(DOCUMENT_ID, batch.batchId(), new CsvBatchAnalyzeRequest(3));
        batches.decide(DOCUMENT_ID, batch.batchId(), analyzed.transferCandidates().getFirst().id(),
                        new CsvBatchDecisionRequest("SEPARATE")); //$NON-NLS-1$
        var result = batches.confirm(DOCUMENT_ID, batch.batchId());
        assertThat(result.transfersImported()).isZero();
        assertThat(result.transactionsImported()).isEqualTo(2);
        assertThat(source.getTransactions()).singleElement()
                        .satisfies(transaction -> assertThat(transaction.getType())
                                        .isEqualTo(AccountTransaction.Type.REMOVAL));
        assertThat(destination.getTransactions()).singleElement()
                        .satisfies(transaction -> assertThat(transaction.getType())
                                        .isEqualTo(AccountTransaction.Type.DEPOSIT));

        setUp();
        CsvBatchPreview trades = batches.create(DOCUMENT_ID);
        trades = add(trades, "buy.csv", source, sourcePortfolio, tradeCsv("BUY")); //$NON-NLS-1$ //$NON-NLS-2$
        trades = add(trades, "sell.csv", destination, destinationPortfolio, tradeCsv("SELL")); //$NON-NLS-1$ //$NON-NLS-2$
        assertThat(batches.analyze(DOCUMENT_ID, trades.batchId(), new CsvBatchAnalyzeRequest(3))
                        .transferCandidates()).isEmpty();
        batches.cancel(DOCUMENT_ID, trades.batchId());
    }

    @Test
    void existingTransferIsNotSuggestedOrRecreatedAndBatchesAreDocumentIsolated()
    {
        var existing = new AccountTransferEntry(source, destination);
        existing.setDate(LocalDateTime.of(2026, 8, 1, 0, 0));
        existing.setCurrencyCode("EUR"); //$NON-NLS-1$
        existing.setAmount(100 * Values.Amount.factor());
        existing.setNote("Booking reference TX-1008273"); //$NON-NLS-1$
        existing.insert();

        CsvBatchPreview batch = batches.create(DOCUMENT_ID);
        batch = add(batch, "sent.csv", source, null, csv("2026-08-01", "REMOVAL", "100.00", "")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        batch = add(batch, "received.csv", destination, null,
                        csv("2026-08-02", "DEPOSIT", "100.00", "Ref TX-1008273")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        CsvBatchPreview analyzed = batches.analyze(DOCUMENT_ID, batch.batchId(), new CsvBatchAnalyzeRequest(3));
        assertThat(analyzed.transferCandidates()).isEmpty();
        assertThat(analyzed.normalizedItems()).hasSize(2)
                        .allSatisfy(item -> assertThat(item.status()).isEqualTo("DUPLICATE")); //$NON-NLS-1$
        var batchId = batch.batchId();
        assertThatThrownBy(() -> batches.analyze("other-document", batchId, //$NON-NLS-1$
                        new CsvBatchAnalyzeRequest(3))).isInstanceOf(CsvImportException.class);
        var result = batches.confirm(DOCUMENT_ID, batch.batchId());
        assertThat(result.transfersImported()).isZero();
        assertThat(result.transactionsImported()).isZero();
        assertThat(result.duplicates()).isEqualTo(2);
        assertThat(result.skipped()).isEqualTo(2);
        assertThat(source.getTransactions()).hasSize(1);
        assertThat(destination.getTransactions()).hasSize(1);
    }

    @Test
    @SuppressWarnings("nls")
    void requiresIndependentEvidenceForShiftedTransfersAndNeverUsesOneLegTwice()
    {
        var existing = new AccountTransferEntry(source, destination);
        existing.setDate(LocalDateTime.of(2026, 8, 1, 0, 0));
        existing.setCurrencyCode("EUR");
        existing.setAmount(100 * Values.Amount.factor());
        existing.setNote("Reference TX-1043490");
        existing.insert();

        var unproven = add(batches.create(DOCUMENT_ID), "unproven.csv", destination, null,
                        csv("2026-08-02", "DEPOSIT", "100.00", "Ordinary payment"));
        var analyzed = batches.analyze(DOCUMENT_ID, unproven.batchId(), new CsvBatchAnalyzeRequest(3));
        assertThat(analyzed.normalizedItems()).singleElement().satisfies(item -> assertThat(item.status()).isEqualTo("VALID"));
        batches.cancel(DOCUMENT_ID, unproven.batchId());

        var competing = add(batches.create(DOCUMENT_ID), "first.csv", destination, null,
                        csv("2026-08-02", "DEPOSIT", "100.00", "Ref TX-1043490"));
        competing = add(competing, "second.csv", destination, null,
                        csv("2026-08-03", "DEPOSIT", "100.00", "Ref TX-1043490"));
        var id = competing.batchId();
        var disputed = batches.analyzeForReconciliation(DOCUMENT_ID, id);
        assertThat(disputed.errors()).hasSize(2).allSatisfy(error -> assertThat(error).contains("Row 2", "existing transfer"));
        assertThatThrownBy(() -> batches.confirm(DOCUMENT_ID, id)).isInstanceOf(CsvImportException.class);
        batches.cancel(DOCUMENT_ID, id);
    }

    @Test
    void correlatesFiveComplementarySecurityAndCashRowsIntoFiveBuys()
    {
        String executions = String.join("\r\n", //$NON-NLS-1$
                        ";", //$NON-NLS-1$
                        "Sanitized depot report", //$NON-NLS-1$
                        "", //$NON-NLS-1$
                        "Buchungstag;Geschäftstag;Stück / Nom.;Bezeichnung;WKN;Währung;Ausführungskurs;Umsatz in EUR;", //$NON-NLS-1$
                        "08.09.2026;07.09.2026;2,250;Security DBX;DBX0F2;EUR;100,00;225,00;", //$NON-NLS-1$
                        "08.09.2026;07.09.2026;52,500;Security ETF;ETF151;EUR;10,00;525,00;", //$NON-NLS-1$
                        "13.08.2026;12.08.2026;6;Security A1J;A1JX52;EUR;150,00;900,00;", //$NON-NLS-1$
                        "08.07.2026;07.07.2026;0,750;Security A2H;A2H59Q;EUR;600,00;450,00;", //$NON-NLS-1$
                        "08.07.2026;07.07.2026;3,250;Security DBX;DBX0F2;EUR;100,00;325,00;", //$NON-NLS-1$
                        ""); //$NON-NLS-1$
        String cashCsv = String.join("\r\n", //$NON-NLS-1$
                        ";", //$NON-NLS-1$
                        "Sanitized account report", //$NON-NLS-1$
                        "Current balance;0,00;;;;", //$NON-NLS-1$
                        "", //$NON-NLS-1$
                        "Buchungstag;Wertstellung (Valuta);Vorgang;Buchungstext;Umsatz in EUR;", //$NON-NLS-1$
                        "07.09.2026;07.09.2026;Wertpapiere;WPKNR: ETF151 ISIN: IE0003XJA0J9;-525,00;", //$NON-NLS-1$
                        "07.09.2026;07.09.2026;Wertpapiere;WPKNR: DBX0F2 ISIN: LU0490618542;-225,00;", //$NON-NLS-1$
                        "01.09.2026;01.09.2026;Übertrag / Überweisung - Echtzeit;Transfer;1.000,00;", //$NON-NLS-1$
                        "19.08.2026;19.08.2026;Kupon;WKN: A1JX52 Income;12,00;", //$NON-NLS-1$
                        "14.08.2026;14.08.2026;Kupon;WKN: A1JX52 Income;8,00;", //$NON-NLS-1$
                        "12.08.2026;12.08.2026;Wertpapiere;WPKNR: A1JX52 ISIN: IE00B3RBWM25;-900,00;", //$NON-NLS-1$
                        "03.08.2026;03.08.2026;Übertrag / Überweisung - Echtzeit;Transfer;-1.000,00;", //$NON-NLS-1$
                        "03.08.2026;03.08.2026;Übertrag / Überweisung - Echtzeit;Transfer;1.000,00;", //$NON-NLS-1$
                        "03.08.2026;03.08.2026;Übertrag / Überweisung - Echtzeit;Transfer;-100,00;", //$NON-NLS-1$
                        "03.08.2026;03.08.2026;Übertrag / Überweisung - Echtzeit;Transfer;1.000,00;", //$NON-NLS-1$
                        "07.07.2026;07.07.2026;Wertpapiere;WPKNR: A2H59Q ISIN: LU1681043599;-450,00;", //$NON-NLS-1$
                        "07.07.2026;07.07.2026;Wertpapiere;WPKNR: DBX0F2 ISIN: LU0490618542;-325,00;", //$NON-NLS-1$
                        "02.07.2026;02.07.2026;Kupon;WKN: A1JX52 Income;2,00;", //$NON-NLS-1$
                        "01.07.2026;01.07.2026;Übertrag / Überweisung - Echtzeit;Transfer;1.000,00;", //$NON-NLS-1$
                        "", //$NON-NLS-1$
                        "Alter Kontostand;;;;;", //$NON-NLS-1$
                        ""); //$NON-NLS-1$
        CsvBatchPreview batch = batches.create(DOCUMENT_ID);
        batch = batches.addFile(DOCUMENT_ID, batch.batchId(), upload("executions.csv", executions), //$NON-NLS-1$
                        source.getUUID(), sourcePortfolio.getUUID());
        batch = batches.addFile(DOCUMENT_ID, batch.batchId(), upload("cash.csv", cashCsv), source.getUUID(), //$NON-NLS-1$
                        sourcePortfolio.getUUID());

        CsvBatchPreview analyzed = batches.analyze(DOCUMENT_ID, batch.batchId(), new CsvBatchAnalyzeRequest(3));
        assertThat(analyzed.securityCorrelations()).hasSize(5)
                        .allSatisfy(value -> {
                            assertThat(value.confidence()).isEqualTo(1d);
                            assertThat(value.shares()).isPositive();
                            assertThat(value.sharesSourceHeader()).isEqualTo("Stück / Nom."); //$NON-NLS-1$
                            assertThat(value.executionSessionId()).isNotBlank();
                            assertThat(value.cashSessionId()).isNotBlank();
                        });
        var cashFile = analyzed.files().stream().filter(value -> "cash.csv".equals(value.fileName())).findFirst() //$NON-NLS-1$
                        .orElseThrow();
        assertThat(cashFile.preview().identifierFindings())
                        .filteredOn(value -> value.executionCorrelationRequired()).hasSize(5);
        assertThat(cashFile.correlationResolvedRows()).containsExactly(6, 7, 11, 16, 17);
        assertThat(cashFile.effectiveErrors()).isEmpty();
        assertThat(analyzed.errors()).isEmpty();
        assertThat(analyzed.normalizedItems()).filteredOn(value -> "MERGED".equals(value.status())).hasSize(5) //$NON-NLS-1$
                        .allSatisfy(value -> {
            assertThat(value.shares()).isPositive();
            assertThat(value.transactionType()).isEqualTo("BUY"); //$NON-NLS-1$
            assertThat(value.securityName()).startsWith("Security "); //$NON-NLS-1$
        });
        assertThat(analyzed.securityCorrelations()).extracting(value -> value.cashRow())
                        .containsExactlyInAnyOrder(6, 7, 11, 16, 17);
        assertThat(analyzed.securityCorrelations()).filteredOn(value -> value.cashRow() == 7 || value.cashRow() == 17)
                        .extracting(value -> value.shares()).containsExactlyInAnyOrder(new BigDecimal("2.250"), //$NON-NLS-1$
                                        new BigDecimal("3.250")); //$NON-NLS-1$

        var result = batches.confirm(DOCUMENT_ID, batch.batchId());
        assertThat(result.transactionsImported()).isEqualTo(14);
        assertThat(result.failed()).isZero();
        assertThat(result.coverage().dataRecords()).isEqualTo(19);
        assertThat(result.coverage().imported()).isEqualTo(19);
        assertThat(sourcePortfolio.getTransactions()).hasSize(5)
                        .extracting(value -> value.getShares()).containsExactlyInAnyOrder(
                                        Values.Share.factorize(2.250), Values.Share.factorize(52.500),
                                        Values.Share.factorize(6), Values.Share.factorize(0.750),
                                        Values.Share.factorize(3.250));
    }

    @Test
    void importsOptionalLocalFiveFileCorpus() throws Exception
    {
        String configured = System.getProperty("portfolio.csv-corpus-dir"); //$NON-NLS-1$
        Assumptions.assumeTrue(configured != null && Files.isDirectory(Path.of(configured)),
                        "Set -Dportfolio.csv-corpus-dir to run the private local corpus smoke test"); //$NON-NLS-1$
        Path directory = Path.of(configured);

        CsvBatchPreview batch = batches.create(DOCUMENT_ID);
        batch = batches.addFile(DOCUMENT_ID, batch.batchId(), upload(directory, "comdirect-depot-2026-07-01.csv"), //$NON-NLS-1$
                        source.getUUID(), sourcePortfolio.getUUID());
        batch = batches.addFile(DOCUMENT_ID, batch.batchId(), upload(directory, "comdirect-giro.csv"), //$NON-NLS-1$
                        source.getUUID(), sourcePortfolio.getUUID());
        batch = batches.addFile(DOCUMENT_ID, batch.batchId(), upload(directory, "comdirect-tagesgeld.csv"), //$NON-NLS-1$
                        source.getUUID(), null);
        batch = batches.addFile(DOCUMENT_ID, batch.batchId(), upload(directory, "sparda-2026-07-01.csv"), //$NON-NLS-1$
                        third.getUUID(), null);
        batch = batches.addFile(DOCUMENT_ID, batch.batchId(), upload(directory, "traderepublic-2026-07-01.csv"), //$NON-NLS-1$
                        destination.getUUID(), destinationPortfolio.getUUID());

        var tradePreview = batch.files().getLast().preview();
        assertThat(tradePreview.automaticAnalysis().records())
                        .filteredOn(record -> "UNRESOLVED".equals(record.terminalState())).isEmpty(); //$NON-NLS-1$

        CsvBatchPreview analyzed = batches.analyze(DOCUMENT_ID, batch.batchId(), new CsvBatchAnalyzeRequest(3));
        assertThat(analyzed.files()).allSatisfy(file -> assertThat(file.effectiveErrors()).isEmpty());
        assertThat(analyzed.files().stream().mapToInt(file -> file.preview().automaticAnalysis().coverage().dataRecords())
                        .sum()).isEqualTo(108);
        assertThat(analyzed.securityCorrelations()).hasSize(5);
        var result = batches.confirm(DOCUMENT_ID, batch.batchId());
        assertThat(result.failed()).isZero();
        assertThat(result.coverage().dataRecords()).isEqualTo(108);
        assertThat(result.coverage().reconciled()).isTrue();
    }

    @Test
    void keepsUnmatchedSecurityCashRowBlocked()
    {
        String cash = "Buchungstag;Vorgang;Buchungstext;Umsatz in EUR\n" //$NON-NLS-1$
                        + "01.08.2026;Wertpapiere;WPKNR: ETF151 ISIN: IE0003XJA0J9;-101,00\n"; //$NON-NLS-1$
        String execution = "Buchungstag;Geschäftstag;Stück / Nom.;Bezeichnung;WKN;Währung;Ausführungskurs;Umsatz in EUR\n" //$NON-NLS-1$
                        + "01.08.2026;01.08.2026;1,5;Security;ETF151;EUR;67,00;100,00\n"; //$NON-NLS-1$
        CsvBatchPreview batch = batches.create(DOCUMENT_ID);
        batch = batches.addFile(DOCUMENT_ID, batch.batchId(), upload("cash.csv", cash), source.getUUID(), //$NON-NLS-1$
                        sourcePortfolio.getUUID());
        batch = batches.addFile(DOCUMENT_ID, batch.batchId(), upload("execution.csv", execution), source.getUUID(), //$NON-NLS-1$
                        sourcePortfolio.getUUID());

        CsvBatchFile cashFile = batch.files().stream().filter(file -> "cash.csv".equals(file.fileName())).findFirst() //$NON-NLS-1$
                        .orElseThrow();
        assertThat(cashFile.correlationResolvedRows()).isEmpty();
        assertThat(cashFile.effectiveErrors()).isNotEmpty();
        CsvBatchPreview finalBatch = batch;
        assertThatThrownBy(() -> batches.analyze(DOCUMENT_ID, finalBatch.batchId(), new CsvBatchAnalyzeRequest(3)))
                        .isInstanceOf(CsvImportException.class).hasMessageContaining("cash.csv") //$NON-NLS-1$
                        .hasMessageContaining("unresolved"); //$NON-NLS-1$
    }

    @Test
    @SuppressWarnings("nls")
    void reportsOnlyTheDividendAfterCorrelatingTheSecurityTrade()
    {
        String cash = """
                        Buchungstag;Vorgang;Buchungstext;Umsatz in EUR
                        01.08.2026;Wertpapiere;WPKNR: ETF151 ISIN: IE0003XJA0J9;-100,00
                        02.08.2026;Kupon;Ertragsgutschrift 123456 Example Inc.;1,95
                        """;
        String execution = """
                        Buchungstag;Geschäftstag;Stück / Nom.;Bezeichnung;WKN;Währung;Ausführungskurs;Umsatz in EUR
                        01.08.2026;01.08.2026;2;Example ETF;ETF151;EUR;50,00;100,00
                        """;
        var batch = batches.create(DOCUMENT_ID);
        batches.addFile(DOCUMENT_ID, batch.batchId(), upload("cash.csv", cash),
                        source.getUUID(), sourcePortfolio.getUUID());
        batches.addFile(DOCUMENT_ID, batch.batchId(), upload("execution.csv", execution),
                        source.getUUID(), sourcePortfolio.getUUID());

        var preview = batches.analyzeForReconciliation(DOCUMENT_ID, batch.batchId());
        assertThat(preview.errors()).singleElement()
                        .satisfies(error -> assertThat(error).contains("Row 3: Dividend booking requires a security identifier"));
        assertThat(preview.files().getFirst().correlationResolvedRows()).containsExactly(2);
        assertThat(preview.files().getLast().effectiveErrors()).isEmpty();
        assertThatThrownBy(() -> batches.confirm(DOCUMENT_ID, batch.batchId()))
                        .isInstanceOf(CsvImportException.class).hasMessageContaining("Row 3");
        assertThat(source.getTransactions()).isEmpty();
    }

    private CsvBatchPreview transferBatch(String sourceDate, String destinationDate, Account accountFrom,
                    Account accountTo)
    {
        CsvBatchPreview batch = batches.create(DOCUMENT_ID);
        batch = add(batch, "from.csv", accountFrom, null, csv(sourceDate, "REMOVAL", "100.00", "")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        return add(batch, "to.csv", accountTo, null, csv(destinationDate, "DEPOSIT", "100.00", "")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
    }

    private CsvBatchPreview add(CsvBatchPreview batch, String fileName, Account account, Portfolio portfolio,
                    String csv)
    {
        CsvBatchPreview added = batches.addFile(DOCUMENT_ID, batch.batchId(), upload(fileName, csv),
                        account.getUUID(), portfolio != null ? portfolio.getUUID() : null);
        CsvBatchFile file = added.files().getLast();
        Map<String, String> fields = Map.ofEntries(Map.entry("Date", "date"), Map.entry("Type", "type"), //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
                        Map.entry("Value", "value"), Map.entry("Currency", "currency"), //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
                        Map.entry("Note", "note"), Map.entry("Shares", "shares"), //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
                        Map.entry("Name", "name"), Map.entry("ISIN", "isin")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        List<CsvColumnMapping> mappings = file.preview().sourceColumns().stream()
                        .map(column -> new CsvColumnMapping(column.columnIndex(), fields.get(column.header()),
                                        "Value".equals(column.header()) || "Shares".equals(column.header()) //$NON-NLS-1$ //$NON-NLS-2$
                                                        ? "." : null, //$NON-NLS-1$
                                        List.of()))
                        .toList();
        return batches.updateFile(DOCUMENT_ID, batch.batchId(), file.importSessionId(),
                        new CsvMappingRequest("account-transaction", file.preview().delimiter(), BigDecimal.ZERO, //$NON-NLS-1$
                                        mappings, account.getUUID(), portfolio != null ? portfolio.getUUID() : null));
    }

    private ApiDtos.CsvImportPreview configure(ApiDtos.CsvImportPreview preview, Account account)
    {
        Map<String, String> fields = Map.ofEntries(Map.entry("Date", "date"), Map.entry("Type", "type"), //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
                        Map.entry("Value", "value"), Map.entry("Currency", "currency"), //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
                        Map.entry("Note", "note")); //$NON-NLS-1$ //$NON-NLS-2$
        List<CsvColumnMapping> mappings = preview.sourceColumns().stream()
                        .map(column -> new CsvColumnMapping(column.columnIndex(), fields.get(column.header()),
                                        "Value".equals(column.header()) ? "." : null, List.of())) //$NON-NLS-1$ //$NON-NLS-2$
                        .toList();
        return csvImports.updateMapping(DOCUMENT_ID, preview.importSessionId(),
                        new CsvMappingRequest("account-transaction", preview.delimiter(), BigDecimal.ZERO, mappings, //$NON-NLS-1$
                                        account.getUUID(), null));
    }

    private Account account(String name, String currency)
    {
        var account = new Account(name);
        account.setCurrencyCode(currency);
        client.addAccount(account);
        return account;
    }

    private Portfolio portfolio(String name, Account account)
    {
        var portfolio = new Portfolio(name);
        portfolio.setReferenceAccount(account);
        client.addPortfolio(portfolio);
        return portfolio;
    }

    private static String csv(String date, String type, String value, String note)
    {
        return csvCurrency(date, type, value, "EUR", note); //$NON-NLS-1$
    }

    private static String csvCurrency(String date, String type, String value, String currency, String note)
    {
        return "Date;Type;Value;Currency;Note\n" + date + ";" + type + ";" + value + ";" + currency + ";" //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$
                        + note + "\n"; //$NON-NLS-1$
    }

    private static String tradeCsv(String type)
    {
        return "Date;Type;Value;Currency;Shares;Name;ISIN\n2026-08-01;" + type //$NON-NLS-1$
                        + ";100.00;EUR;1;Example;US0378331005\n"; //$NON-NLS-1$
    }

    private static MockMultipartFile upload(String name, String content)
    {
        return new MockMultipartFile("file", name, "text/csv", content.getBytes(StandardCharsets.UTF_8)); //$NON-NLS-1$ //$NON-NLS-2$
    }

    private static MockMultipartFile upload(Path directory, String name) throws Exception
    {
        return new MockMultipartFile("file", name, "text/csv", Files.readAllBytes(directory.resolve(name))); //$NON-NLS-1$ //$NON-NLS-2$
    }
}
