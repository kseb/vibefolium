package name.abuchen.portfolio.headless;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.nio.charset.Charset;
import java.time.Clock;
import java.time.LocalDate;
import java.util.List;
import java.util.Locale;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.junit.jupiter.api.parallel.Resources;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.mock.web.MockMultipartFile;

import name.abuchen.portfolio.headless.ApiDtos.CsvBatchAnalyzeRequest;
import name.abuchen.portfolio.headless.ApiDtos.CsvColumnMapping;
import name.abuchen.portfolio.headless.ApiDtos.CsvImportPreview;
import name.abuchen.portfolio.headless.ApiDtos.CsvMappingRequest;
import name.abuchen.portfolio.model.Account;
import name.abuchen.portfolio.model.AccountTransaction;
import name.abuchen.portfolio.model.Client;
import name.abuchen.portfolio.model.Portfolio;
import name.abuchen.portfolio.model.Security;
import name.abuchen.portfolio.model.Transaction.Unit;
import name.abuchen.portfolio.money.Money;
import name.abuchen.portfolio.money.Values;

/** Sanitized report shapes; file names and bank identity are deliberately irrelevant. */
class CsvReportImportTest
{
    private Client client;
    private Account cash;
    private Account savings;
    private Portfolio portfolio;
    private CsvImportService imports;
    private CsvImportBatchService batches;

    @BeforeEach
    void setUp()
    {
        var documents = mock(PortfolioDocumentService.class);
        client = new Client();
        client.setBaseCurrency("EUR");
        cash = account("Cash");
        savings = account("Savings");
        portfolio = new Portfolio("Depot");
        portfolio.setReferenceAccount(cash);
        client.addPortfolio(portfolio);
        when(documents.getClient("document")).thenReturn(client);
        when(documents.withClientLock(eq("document"), any())).thenAnswer(invocation -> invocation
                        .<java.util.function.Function<Client, ?>>getArgument(1).apply(client));
        imports = new CsvImportService(documents);
        batches = new CsvImportBatchService(documents, imports, Clock.systemUTC());
    }

    @ParameterizedTest
    @ValueSource(booleans = { false, true })
    @ResourceLock(Resources.LOCALE)
    void importsDottedDatesInBothOrdersWithAnEnglishLocale(boolean yearFirst)
    {
        Locale original = Locale.getDefault(Locale.Category.FORMAT);
        Locale originalDefault = Locale.getDefault();
        Locale originalDisplay = Locale.getDefault(Locale.Category.DISPLAY);
        try
        {
            Locale.setDefault(Locale.US);
            String first = yearFirst ? "2026.11.01" : "01.11.2026";
            String second = yearFirst ? "2.11.2026" : "2026.11.2";
            String content = "Buchungstag;Vorgang;Umsatz in EUR\n"
                            + first + ";Eingang;1000,00\n" + second + ";Ausgang;-15,90\n";
            var preview = configure(imports.upload("document", textUpload(content)), cash);
            assertThat(preview.errors()).isEmpty();
            assertThat(preview.items()).extracting(item -> item.dateTime().toLocalDate())
                            .containsExactly(LocalDate.of(2026, 11, 1), LocalDate.of(2026, 11, 2));
            assertThat(imports.confirm("document", preview.importSessionId()).imported()).isEqualTo(2);
            var repeated = configure(imports.upload("document", textUpload(content)), cash);
            assertThat(repeated.duplicateCount()).isEqualTo(2);
        }
        finally
        {
            Locale.setDefault(originalDefault);
            Locale.setDefault(Locale.Category.DISPLAY, originalDisplay);
            Locale.setDefault(Locale.Category.FORMAT, original);
        }
    }

    @Test
    void rejectsInvalidDottedDatesWithoutRollingIntoTheNextMonth()
    {
        String content = """
                        Buchungstag;Vorgang;Umsatz in EUR
                        28.02.2026;Eingang;10,00
                        31.02.2026;Eingang;11,00
                        2026.02.31;Eingang;12,00
                        """;
        var preview = configure(imports.upload("document", textUpload(content)), cash);
        assertThat(preview.automaticAnalysis().coverage().unresolved()).isEqualTo(2);
        assertThatThrownBy(() -> imports.confirm("document", preview.importSessionId()))
                        .isInstanceOf(CsvImportException.class);
        assertThat(cash.getTransactions()).isEmpty();
    }

    @Test
    void importsSingleInterestRowWithShortFooterThroughMappingRefresh() throws Exception
    {
        var uploaded = imports.upload("document", fixture("interest"));
        assertThat(uploaded.skipRows()).isEqualTo(4);
        assertThat(uploaded.skipTrailingRows()).isEqualTo(3);
        var preview = configure(uploaded, savings);
        assertThat(preview.errors()).isEmpty();
        assertThat(preview.items()).hasSize(1);
        assertThat(preview.items()).filteredOn(item -> item.transactionType().equals("INTEREST"))
                        .singleElement().satisfies(item -> {
                            assertThat(item.sourceRow()).isEqualTo(6);
                            assertThat(item.amount().amount()).isEqualByComparingTo("5.89");
                            assertThat(item.taxes().amount()).isEqualByComparingTo("2.11");
                        });
        assertThat(preview.amountDetection().status()).isEqualTo("DETECTED");
        assertThat(preview.amountDetection().evidence()).singleElement().satisfies(evidence -> {
            assertThat(evidence.csvAmount().amount()).isEqualByComparingTo("5.89");
            assertThat(evidence.taxes().amount()).isEqualByComparingTo("2.11");
        });
        assertThat(preview.automaticAnalysis().coverage().unresolved()).isZero();
        assertThat(imports.confirm("document", preview.importSessionId()).imported()).isEqualTo(1);
        assertThat(savings.getTransactions()).hasSize(1);
        assertThat(savings.getTransactions()).filteredOn(t -> t.getType() == AccountTransaction.Type.INTEREST)
                        .singleElement().satisfies(t -> assertThat(t.getGrossValue()).isEqualTo(Money.of("EUR", 800)));
        assertThat(savings.getTransactions().getFirst().getUnitSum(name.abuchen.portfolio.model.Transaction.Unit.Type.TAX))
                        .isEqualTo(Money.of("EUR", 211));
        var repeated = configure(imports.upload("document", fixture("interest")), savings);
        assertThat(repeated.duplicateCount()).isEqualTo(1);
    }

    @Test
    void keepsUnidentifiedCouponsAsBlockedDividends() throws Exception
    {
        var text = new String(fixture("cash").getBytes(), Charset.forName("windows-1252"));
        var preview = configure(imports.upload("document", textUpload(text.replace("DEPOTBESTAND:", "Kommentar:"))), cash);
        assertThat(preview.items()).filteredOn(item -> (item.sourceRow() == 9 || item.sourceRow() == 10)
                                        && item.transactionType().equals("DIVIDEND"))
                        .hasSize(2).allSatisfy(item -> {
                            assertThat(item.transactionType()).isEqualTo("DIVIDEND");
                            assertThat(item.status()).isEqualTo("ERROR");
                        });
        assertThatThrownBy(() -> imports.confirm("document", preview.importSessionId()))
                        .isInstanceOf(CsvImportException.class);
    }

    @ParameterizedTest
    @ValueSource(booleans = { false, true })
    void importsDividendFromHoldingsNoteWithNativeGrossValueUnit(boolean existingSecurity)
    {
        if (existingSecurity)
        {
            var known = new Security("Existing issuer", "USD");
            known.setWkn("123456");
            client.addSecurity(known);
        }
        String content = """
                        Buchungstag;Wertstellung (Valuta);Vorgang;Buchungstext;Umsatz in EUR
                        16.11.2026;17.11.2026;Kupon;Ertragsgutschrift vom 16.11.26 Depotbestand: 40,000 Example Inc. 123456 USD 0,27 Abr.Betrag Brutto 8,32 EUR Steuerabzug 1,03- EUR Ref. SAMPLE;7,29
                        """;
        var preview = configure(imports.upload("document", textUpload(content)), cash);
        assertThat(preview.errors()).isEmpty();
        assertThat(preview.automaticAnalysis().coverage().unresolved()).isZero();
        assertThat(imports.confirm("document", preview.importSessionId()).imported()).isOne();

        assertThat(client.getSecurities()).singleElement().satisfies(security -> {
            assertThat(security.getWkn()).isEqualTo("123456");
            assertThat(security.getName()).isEqualTo(existingSecurity ? "Existing issuer" : "Example Inc.");
            assertThat(security.getCurrencyCode()).isEqualTo("USD");
            assertThat(cash.getTransactions()).singleElement().satisfies(transaction -> {
                assertThat(transaction.getType()).isEqualTo(AccountTransaction.Type.DIVIDENDS);
                assertThat(transaction.getSecurity()).isSameAs(security);
                assertThat(transaction.getShares()).isEqualTo(Values.Share.factorize(40));
                assertThat(transaction.getMonetaryAmount()).isEqualTo(Money.of("EUR", 729));
                assertThat(transaction.getGrossValue()).isEqualTo(Money.of("EUR", 832));
                assertThat(transaction.getUnitSum(Unit.Type.TAX)).isEqualTo(Money.of("EUR", 103));
                assertThat(transaction.getUnit(Unit.Type.GROSS_VALUE)).hasValueSatisfying(unit -> {
                    assertThat(unit.getForex()).isEqualTo(Money.of("USD", 1080));
                    assertThat(unit.getExchangeRate()).isEqualByComparingTo("0.7703703704");
                });
            });
        });
        var repeated = configure(imports.upload("document", textUpload(content)), cash);
        assertThat(repeated.duplicateCount()).isOne();
    }

    @Test
    void mergesFourExecutionsAndImportsIncomeOnce() throws Exception
    {
        security("A1JX52", "IE00B3RBWM25");
        security("A14Y6F", "US02079K3059");
        var batch = batches.create("document");
        batch = batches.addFile("document", batch.batchId(), fixture("executions"), cash.getUUID(), portfolio.getUUID());
        batch = batches.addFile("document", batch.batchId(), fixture("cash"), cash.getUUID(), portfolio.getUUID());
        batch = batches.addFile("document", batch.batchId(), fixture("interest"), savings.getUUID(), null);
        assertThat(batch.files().get(1).preview().items()).filteredOn(item -> item.sourceRow() == 9 || item.sourceRow() == 10)
                        .allSatisfy(item -> assertThat(item.messages()).isEmpty());
        var analyzed = batches.analyze("document", batch.batchId(), new CsvBatchAnalyzeRequest(3));
        assertThat(analyzed.errors()).isEmpty();
        assertThat(analyzed.securityCorrelations()).hasSize(4);
        assertThat(analyzed.files()).allSatisfy(file -> assertThat(file.effectiveErrors()).isEmpty());
        var result = batches.confirm("document", batch.batchId());
        assertThat(result.failed()).isZero();
        assertThat(result.coverage().dataRecords()).isEqualTo(13);
        assertThat(result.coverage().unresolved()).isZero();
        assertThat(portfolio.getTransactions()).hasSize(4);
        assertThat(cash.getTransactions()).hasSize(8);
        assertThat(cash.getTransactions()).filteredOn(t -> t.getType() == AccountTransaction.Type.BUY).hasSize(4);
        assertThat(cash.getTransactions()).filteredOn(t -> t.getType() == AccountTransaction.Type.DIVIDENDS)
                        .extracting(AccountTransaction::getAmount).containsExactlyInAnyOrder(300L, 600L);
        assertThat(savings.getTransactions()).hasSize(1);
        assertThat(client.getSecurities()).filteredOn(security -> "ETF151".equals(security.getWkn()))
                        .singleElement().satisfies(security -> assertThat(security.getFeed()).isNull());

        var repeated = batches.create("document");
        repeated = batches.addFile("document", repeated.batchId(), fixture("executions"), cash.getUUID(), portfolio.getUUID());
        repeated = batches.addFile("document", repeated.batchId(), fixture("cash"), cash.getUUID(), portfolio.getUUID());
        repeated = batches.addFile("document", repeated.batchId(), fixture("interest"), savings.getUUID(), null);
        batches.analyze("document", repeated.batchId(), new CsvBatchAnalyzeRequest(3));
        var repeatedResult = batches.confirm("document", repeated.batchId());
        assertThat(repeatedResult.failed()).isZero();
        assertThat(portfolio.getTransactions()).hasSize(4);
        assertThat(cash.getTransactions()).hasSize(8);
        assertThat(savings.getTransactions()).hasSize(1);
    }

    @Test
    void explainsMissingDirectionAndSharesUsingOriginalReportRows() throws Exception
    {
        var executions = configure(imports.upload("document", fixture("executions")), cash);
        assertThat(executions.errors()).anySatisfy(message -> assertThat(message)
                        .contains("Row 5:").contains("direction").contains("cash booking"));
        var account = configure(imports.upload("document", fixture("cash")), cash);
        assertThat(account.errors()).anySatisfy(message -> assertThat(message)
                        .contains("Row 6:").contains("Shares are missing"));
        assertThat(account.errors()).noneSatisfy(message -> assertThat(message).contains("Zeile 5:"));
    }

    @Test
    void rejectsAmbiguousExecutionMatches() throws Exception
    {
        var batch = batches.create("document");
        batch = batches.addFile("document", batch.batchId(), fixture("executions"), cash.getUUID(), portfolio.getUUID());
        batch = batches.addFile("document", batch.batchId(), fixture("executions"), cash.getUUID(), portfolio.getUUID());
        batch = batches.addFile("document", batch.batchId(), fixture("cash"), cash.getUUID(), portfolio.getUUID());
        String id = batch.batchId();
        assertThatThrownBy(() -> batches.analyze("document", id, new CsvBatchAnalyzeRequest(3)))
                        .isInstanceOf(CsvImportException.class).hasMessageContaining("direction");
        assertThat(cash.getTransactions()).isEmpty();
        assertThat(portfolio.getTransactions()).isEmpty();
    }

    @Test
    void rejectsContradictoryOrUnreadableIncomeAmounts() throws Exception
    {
        String text = new String(fixture("interest").getBytes(), Charset.forName("Windows-1252"));
        for (String broken : new String[] { text.replace("8,00 EUR", "8,01 EUR"),
                        text.replace("2,00- EUR", "unknown EUR"), text.replace("2,00- EUR", "2,00- USD") })
        {
            var upload = new MockMultipartFile("file", "income.csv", "text/csv", broken.getBytes(Charset.forName("Windows-1252")));
            var preview = configure(imports.upload("document", upload), savings);
            assertThat(preview.items()).singleElement().satisfies(item -> {
                assertThat(item.status()).isEqualTo("ERROR");
                assertThat(item.messages()).isNotEmpty();
            });
            assertThatThrownBy(() -> imports.confirm("document", preview.importSessionId()))
                            .isInstanceOf(CsvImportException.class);
        }
        assertThat(savings.getTransactions()).isEmpty();
    }

    @Test
    void keepsMalformedFinalTransactionVisible() throws Exception
    {
        String text = new String(fixture("interest").getBytes(), Charset.forName("Windows-1252"))
                        .replace("\r\n", "\n");
        text = text.replace("\n\n\"Alter Kontostand\"", "\n\"01.10.2026\";\"Kontoabschluss\"\n\n\"Alter Kontostand\"");
        var preview = configure(imports.upload("document", new MockMultipartFile("file", "broken.csv", "text/csv",
                        text.getBytes(Charset.forName("Windows-1252")))), savings);
        assertThat(preview.automaticAnalysis().coverage().dataRecords()).isEqualTo(2);
        assertThat(preview.automaticAnalysis().records()).filteredOn(record -> record.logicalRecordNumber() == 7)
                        .singleElement().satisfies(record -> {
                            assertThat(record.structuralRole()).isEqualTo("MALFORMED_DATA");
                            assertThat(record.terminalState()).isEqualTo("UNRESOLVED");
                        });
        assertThat(preview.errors()).contains("CSV rows contain an inconsistent number of columns");
    }

    @Test
    void extractsCompleteTradesWithTextIdentifiersThroughTheOriginalImporter()
    {
        String csv = "Date;Type;Amount;Currency;Shares;Description\n"
                        + "2026-10-01;BUY;-100,00;EUR;2;WKN: ETF151 ISIN: IE0003XJA0J9\n";
        var preview = configure(imports.upload("document", new MockMultipartFile("file", "trade.csv", "text/csv",
                        csv.getBytes(java.nio.charset.StandardCharsets.UTF_8))), cash);
        assertThat(preview.errors()).isEmpty();
        assertThat(preview.items()).singleElement().satisfies(item -> {
            assertThat(item.transactionType()).isEqualTo("BUY");
            assertThat(item.shares()).isEqualByComparingTo("2");
            assertThat(item.sourceRow()).isEqualTo(2);
        });
        assertThat(client.getSecurities()).isEmpty();
        assertThat(imports.confirm("document", preview.importSessionId()).imported()).isOne();
        assertThat(client.getSecurities()).singleElement().satisfies(security -> {
            assertThat(security.getWkn()).isEqualTo("ETF151");
            assertThat(security.getIsin()).isEqualTo("IE0003XJA0J9");
        });
        assertThat(portfolio.getTransactions()).singleElement().satisfies(transaction ->
                        assertThat(transaction.getNote()).isEqualTo("WKN: ETF151 ISIN: IE0003XJA0J9"));
    }

    @Test
    void matchesBareIdentifiersOnlyAgainstKnownSecuritiesAndKeepsConflictsOpen()
    {
        var known = java.util.Set.of("A1JX52", "A14Y6F");
        assertThat(CsvSecurityIdentifierExtractor.extract(6, List.of("Income A1JX52 USD 0,54"),
                        List.of("Buchungstext"), null, null, known)).singleElement()
                        .satisfies(candidate -> assertThat(candidate.wkn()).isEqualTo("A1JX52"));
        assertThat(CsvSecurityIdentifierExtractor.extract(6, List.of("Income ABC123 USD 0,54"),
                        List.of("Buchungstext"), null, null, known)).isEmpty();
        assertThat(CsvSecurityIdentifierExtractor.extract(6, List.of("A1JX52"),
                        List.of("Reference"), null, null, known)).isEmpty();
        assertThat(CsvSecurityIdentifierExtractor.extract(6, List.of("Income A1JX52 A14Y6F"),
                        List.of("Buchungstext"), null, null, known)).hasSize(2);
    }

    @Test
    void correlatesIsinOnlyReportsAndRejectsCurrencyAndIdentifierConflicts()
    {
        String execution = "Date;Shares;Price;ISIN;Currency;Amount\n"
                        + "2026-10-01;2;50;IE0003XJA0J9;EUR;100\n";
        String cashText = "Date;Type;Description;Currency;Amount\n"
                        + "2026-10-01;BUY;ISIN: IE0003XJA0J9;EUR;-100\n";
        var batch = batches.create("document");
        batch = batches.addFile("document", batch.batchId(), textUpload(execution), cash.getUUID(), portfolio.getUUID());
        batch = batches.addFile("document", batch.batchId(), textUpload(cashText), cash.getUUID(), portfolio.getUUID());
        var analyzed = batches.analyze("document", batch.batchId(), new CsvBatchAnalyzeRequest(3));
        assertThat(analyzed.securityCorrelations()).singleElement()
                        .satisfies(match -> assertThat(match.securityIdentifier()).isEqualTo("IE0003XJA0J9"));
        assertThat(batches.confirm("document", batch.batchId()).failed()).isZero();
        assertThat(portfolio.getTransactions()).hasSize(1);

        for (String conflicting : List.of(cashText.replace(";EUR;", ";USD;"),
                        cashText.replace("IE0003XJA0J9", "LU0490618542")))
        {
            var rejected = batches.create("document");
            rejected = batches.addFile("document", rejected.batchId(), textUpload(execution), cash.getUUID(), portfolio.getUUID());
            rejected = batches.addFile("document", rejected.batchId(), textUpload(conflicting), cash.getUUID(), portfolio.getUUID());
            String id = rejected.batchId();
            assertThatThrownBy(() -> batches.analyze("document", id, new CsvBatchAnalyzeRequest(3)))
                            .isInstanceOf(CsvImportException.class);
        }
        assertThat(portfolio.getTransactions()).hasSize(1);
    }

    @Test
    void doesNotSilentlyAttachANewIsinToAKnownConflictingWkn()
    {
        security("ETF151", "IE0003XJA0J9");
        var preview = configure(imports.upload("document", textUpload("Date;Type;Amount;Description\n"
                        + "2026-10-01;DIVIDENDS;3,50;WKN: ETF151 ISIN: LU0490618542\n")), cash);
        assertThat(preview.identifierFindings()).singleElement().satisfies(finding -> {
            assertThat(finding.status()).isEqualTo("AMBIGUOUS");
            assertThat(finding.candidates()).hasSize(2);
        });
        assertThatThrownBy(() -> imports.confirm("document", preview.importSessionId()))
                        .isInstanceOf(CsvImportException.class);
        assertThat(client.getSecurities()).singleElement()
                        .satisfies(security -> assertThat(security.getIsin()).isEqualTo("IE0003XJA0J9"));
    }

    @Test
    void importsAllStatementInterestRowsAndRetainsTheCashBalance() throws Exception
    {
        long[][] samples = {{2000,500,25,1475}, {1600,400,20,1180}, {1200,300,15,885}, {800,200,10,590}, {400,100,5,295}};
        var csv = new StringBuilder("Buchungsdatum;Umsatztyp;Betrag (EUR);Verwendungszweck\n");
        for (int i = 0; i < samples.length; i++)
        {
            long[] row = samples[i];
            csv.append(String.format(java.util.Locale.GERMANY,
                            "\"%02d.10.26\";\"Eingang\";\"%.2f\";\"Zinsen für Guthaben %.2f+ Kapitalertragsteuer %.2f- Solidaritätszuschlag %.2f- 2,64- 2,64-\"\n",
                            i + 1, row[3] / 100.0, row[0] / 100.0, row[1] / 100.0, row[2] / 100.0));
        }
        var analysis = AutomaticCsvAnalyzer.analyze(csv.toString(), "UTF-8");
        assertThat(analysis.headerRecord()).as("%s", analysis.fields()).isEqualTo(1);
        assertThat(analysis.fields()).anySatisfy(field -> assertThat(field.canonicalField()).isEqualTo("bookingDate"));
        var preview = configure(imports.upload("document", textUpload(csv.toString())), savings);
        assertThat(preview.errors()).as("%s", preview.sourceColumns()).isEmpty();
        assertThat(preview.amountDetection().evidence()).hasSize(5);
        assertThat(preview.items()).hasSize(5).allSatisfy(item -> assertThat(item.status()).isEqualTo("VALID"));
        var again = configure(preview, savings);
        assertThat(again.items()).hasSize(5);
        assertThat(again.amountDetection().evidence()).hasSize(5);
        assertThat(imports.confirm("document", preview.importSessionId()).imported()).isEqualTo(5);
        assertThat(savings.getTransactions().stream().mapToLong(t -> t.getType().isDebit() ? -t.getAmount() : t.getAmount()).sum())
                        .isEqualTo(4425);
    }

    @Test
    void importsQuotedStatementLayoutWithTwoDigitDatesAndRepeatedTaxTotals() throws Exception
    {
        var preview = configure(imports.upload("document", fixture("statement-interest")), savings);
        assertThat(preview.errors()).isEmpty();
        assertThat(preview.amountDetection().status()).isEqualTo("DETECTED");
        assertThat(preview.amountDetection().evidence()).hasSize(5);
        assertThat(preview.items()).hasSize(5).allSatisfy(item -> assertThat(item.status()).isEqualTo("VALID"));
        assertThat(imports.confirm("document", preview.importSessionId()).imported()).isEqualTo(5);
        assertThat(savings.getTransactions().stream().mapToLong(t -> t.getType().isDebit() ? -t.getAmount() : t.getAmount()).sum())
                        .isEqualTo(4425);
    }

    @Test
    void selectsAmountsAutomaticallyButPreservesExplicitSelectionsAndBlocksMixedFiles() throws Exception
    {
        String header = "Date;Type;Amount;Description\n";
        String net = "2026-10-01;INTEREST;9.00;Gross amount 10.00 EUR Tax 1.00 EUR\n";
        String gross = "2026-10-02;INTEREST;10.00;Gross amount 10.00 EUR Tax 1.00 EUR\n";
        var uploaded = configure(imports.upload("document", textUpload(header + gross)), savings);
        assertThat(uploaded.amountSemantics()).isEqualTo(ApiDtos.CsvAmountSemantics.AMOUNT_EXCLUDES_CHARGES);
        assertThat(uploaded.amountDetection().explicitSelection()).isFalse();
        var explicit = imports.updateMapping("document", uploaded.importSessionId(),
                        new CsvMappingRequest(uploaded.importType(), uploaded.delimiter(), BigDecimal.valueOf(uploaded.skipRows()),
                                        BigDecimal.valueOf(uploaded.skipTrailingRows()), uploaded.sourceColumns().stream()
                                                        .map(c -> new CsvColumnMapping(c.columnIndex(), c.targetField(), c.decimalSeparator(), c.typeMappings())).toList(),
                                        savings.getUUID(), null, null, ApiDtos.CsvAmountSemantics.AMOUNT_IS_FINAL));
        assertThat(explicit.amountSemantics()).isEqualTo(ApiDtos.CsvAmountSemantics.AMOUNT_IS_FINAL);
        assertThat(explicit.amountDetection().status()).isEqualTo("CONFLICT");
        assertThatThrownBy(() -> imports.confirm("document", explicit.importSessionId())).isInstanceOf(CsvImportException.class);
        var mixed = configure(imports.upload("document", textUpload(header + net + gross)), savings);
        assertThat(mixed.amountDetection().status()).isEqualTo("MIXED");
        assertThatThrownBy(() -> imports.confirm("document", mixed.importSessionId())).isInstanceOf(CsvImportException.class);
    }

    @Test
    @SuppressWarnings("nls")
    void importsWithholdingFromTheTaxColumnOnAnInterestCredit()
    {
        String csv = """
                        "datetime","date","account_type","category","type","asset_class","name","symbol","shares","price","amount","fee","tax","currency","original_amount","original_currency","fx_rate","description","transaction_id","counterparty_name","counterparty_iban","payment_reference","mcc_code"
                        "2026-12-01T03:46:46.059411Z","2026-12-01","DEFAULT","CASH","INTEREST_PAYMENT","","","","","","0.870000","","-0.23","EUR","","","","Interest payment","example-ref","","","",""
                        """;
        var preview = configure(imports.upload("document", textUpload(csv)), savings);
        assertThat(preview.errors()).isEmpty();
        assertThat(preview.items()).singleElement().satisfies(item -> {
            assertThat(item.transactionType()).isEqualTo("INTEREST");
            assertThat(item.amount().amount()).isEqualByComparingTo("0.87");
            assertThat(item.taxes().amount()).isEqualByComparingTo("0.23");
        });

        assertThat(imports.confirm("document", preview.importSessionId()).imported()).isEqualTo(1);
        assertThat(savings.getTransactions()).singleElement().satisfies(transaction -> {
            assertThat(transaction.getMonetaryAmount()).isEqualTo(Money.of("EUR", 87));
            assertThat(transaction.getUnitSum(Unit.Type.TAX)).isEqualTo(Money.of("EUR", 23));
            assertThat(transaction.getGrossValue()).isEqualTo(Money.of("EUR", 110));
        });
    }

    @Test
    void mergesMappedChargesWithTextAndBlocksConflictingExplicitZero() throws Exception
    {
        for (String mapped : List.of("1.00", "0.00", ""))
        {
            var preview = configure(imports.upload("document", textUpload("Date;Type;Amount;Tax;Description\n"
                            + "2026-10-01;INTEREST;9.00;" + mapped + ";Gross amount 10.00 EUR Tax 1.00 EUR\n")), savings);
            if (mapped.equals("0.00"))
            {
                assertThat(preview.amountDetection().status()).isEqualTo("CONFLICT");
                assertThatThrownBy(() -> imports.confirm("document", preview.importSessionId())).isInstanceOf(CsvImportException.class);
            }
            else
            {
                assertThat(preview.items()).hasSize(1).allSatisfy(item -> assertThat(item.status()).isEqualTo("VALID"));
                assertThat(configure(preview, savings).items()).hasSize(1);
            }
        }
    }

    @Test
    void keepsAnIncomeTaxRefundAsItsOwnCashBooking() throws Exception
    {
        var preview = configure(imports.upload("document", textUpload("Date;Type;Amount;Description\n"
                        + "2026-10-01;DEPOSIT;94.00;ERSTATT. EINK.ST 84,00 EUR SOL.EST 10,00 EUR\n")), savings);
        assertThat(preview.items()).singleElement().satisfies(item -> {
            assertThat(item.transactionType()).isEqualTo("DEPOSIT");
            assertThat(item.amount().amount()).isEqualByComparingTo("94.00");
        });
        assertThat(preview.amountDetection().status()).isEqualTo("UNVERIFIED");
    }

    @Test
    void choosesFilenameTargetsAndKeepsAManualOverride() throws Exception
    {
        cash.setName("Example Giro");
        savings.setName("Example Tagesgeld");
        portfolio.setName("Example Depot");
        String csv = "Date;Type;Amount;Description\n2026-10-01;DEPOSIT;10;Transfer\n";
        var upload = new MockMultipartFile("file", "example-giro.csv", "text/csv", csv.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        var preview = imports.upload("document", upload);
        assertThat(preview.accountId()).isEqualTo(cash.getUUID());
        assertThat(preview.portfolioId()).isEqualTo(portfolio.getUUID());
        assertThat(preview.targetDetection().accountReason()).isNotBlank();
        var manual = configure(preview, savings);
        assertThat(manual.accountId()).isEqualTo(savings.getUUID());
        assertThat(manual.targetDetection()).isNull();
    }

    @Test
    void distinguishesOrdinaryCashRowsFromInterestWithTheSameSourceType() throws Exception
    {
        String csv = "Buchungsdatum;Umsatztyp;Betrag;Verwendungszweck\n"
                        + "01.10.2026;Eingang;10;Transfer\n"
                        + "02.10.2026;Eingang;9;Zinsen für Guthaben 10 EUR Kapitalertragsteuer 1 EUR\n"
                        + "03.10.2026;Ausgang;-5;Payment\n";
        var preview = configure(imports.upload("document", textUpload(csv)), cash);
        assertThat(preview.errors()).isEmpty();
        assertThat(preview.items()).extracting(ApiDtos.CsvImportItem::transactionType)
                        .containsExactly("DEPOSIT", "INTEREST", "WITHDRAWAL");
        var type = preview.sourceColumns().stream().filter(c -> "type".equals(c.targetField())).findFirst().orElseThrow();
        assertThat(type.typeValues()).filteredOn(value -> value.sourceValue().equals("Eingang"))
                        .singleElement().satisfies(value -> {
                            assertThat(value.sourceRows()).containsExactly(2, 3);
                            assertThat(value.resolvedTypeCounts()).containsEntry("DEPOSIT", 1).containsEntry("INTEREST", 1);
                            assertThat(value.selectedTargetType()).isNull();
                        });
        assertThat(configure(preview, cash).sourceColumns().get(type.columnIndex()).typeValues()).isEqualTo(type.typeValues());
        assertThat(imports.confirm("document", preview.importSessionId()).imported()).isEqualTo(3);
        assertThat(cash.getTransactions()).extracting(AccountTransaction::getType)
                        .contains(AccountTransaction.Type.DEPOSIT, AccountTransaction.Type.INTEREST, AccountTransaction.Type.REMOVAL);
    }

    @Test
    void exactSourceSelectionsOverridePatternsAndAutomaticRemovalRestoresRecognition() throws Exception
    {
        var preview = configure(imports.upload("document", textUpload("Date;Type;Amount;Description\n"
                        + "2026-10-01;Eingang;10;Transfer\n")), cash);
        var columns = preview.sourceColumns().stream().map(c -> new CsvColumnMapping(c.columnIndex(), c.targetField(),
                        c.decimalSeparator(), "type".equals(c.targetField())
                                        ? List.of(new ApiDtos.CsvTypeMapping("REMOVAL", "Withdrawal", "Eingang")) : c.typeMappings(),
                        "type".equals(c.targetField()) ? List.of(new ApiDtos.CsvExactTypeMapping("Eingang", "DEPOSIT")) : List.of())).toList();
        var exact = imports.updateMapping("document", preview.importSessionId(), new CsvMappingRequest(preview.importType(),
                        preview.delimiter(), BigDecimal.ZERO, BigDecimal.ZERO, columns, cash.getUUID(), null));
        assertThat(exact.items()).singleElement().satisfies(item -> assertThat(item.transactionType()).isEqualTo("DEPOSIT"));
        var patternColumns = columns.stream().map(c -> new CsvColumnMapping(c.columnIndex(), c.targetField(), c.decimalSeparator(), c.typeMappings())).toList();
        var patterned = imports.updateMapping("document", preview.importSessionId(), new CsvMappingRequest(preview.importType(),
                        preview.delimiter(), BigDecimal.ZERO, BigDecimal.ZERO, patternColumns, cash.getUUID(), null));
        assertThat(patterned.items()).singleElement().satisfies(item -> assertThat(item.transactionType()).isEqualTo("WITHDRAWAL"));
        var automatic = configure(preview, cash);
        assertThat(automatic.items()).singleElement().satisfies(item -> assertThat(item.transactionType()).isEqualTo("DEPOSIT"));
    }

    @Test
    void exposesEveryOriginalTypeAndKeepsUnknownTypesBlocking() throws Exception
    {
        var preview = configure(imports.upload("document", textUpload("Date;Type;Amount;Description\n"
                        + "2026-10-01;Eingang;10;Transfer\n2026-10-02;Ausgang;-1;Payment\n"
                        + "2026-10-03;Gebühren;-1;Fee\n2026-10-04;Zinsen;1;Interest\n"
                        + "2026-10-05;Not a known type;1;Unknown\n")), cash);
        var values = preview.sourceColumns().stream().filter(c -> "type".equals(c.targetField())).findFirst().orElseThrow().typeValues();
        assertThat(values).hasSize(5);
        assertThat(values).filteredOn(value -> value.sourceValue().equals("Not a known type"))
                        .singleElement().satisfies(value -> assertThat(value.resolvedTypeCounts()).containsEntry("UNRESOLVED", 1));
        assertThat(preview.errors()).isNotEmpty();
        assertThatThrownBy(() -> imports.confirm("document", preview.importSessionId())).isInstanceOf(CsvImportException.class);
    }

    @Test
    void infersCommaForStatementAmountsEvenWhenTheFirstAmountIsAnInteger() throws Exception
    {
        String[] amounts = {"-450", "-8,33", "700", "-5,47", "0", "-450", "-8,33", "700", "-5,36"};
        var csv = new StringBuilder("Buchungsdatum;Umsatztyp;Betrag (€);Verwendungszweck\n");
        for (int index = 0; index < amounts.length; index++)
            csv.append(String.format(java.util.Locale.ROOT, "\"%02d.10.26\";\"%s\";\"%s\";\"Payment\"\n", index + 1,
                            amounts[index].startsWith("-") ? "Ausgang" : "Eingang", amounts[index]));
        var uploaded = imports.upload("document", textUpload(csv.toString()));
        assertThat(uploaded.sourceColumns()).filteredOn(column -> "value".equals(column.targetField()))
                        .singleElement().satisfies(column -> assertThat(column.decimalSeparator()).isEqualTo(","));
        var preview = configure(uploaded, cash);
        assertThat(preview.items()).extracting(item -> item.amount().amount())
                        .containsExactly(new BigDecimal("450.00"), new BigDecimal("8.33"), new BigDecimal("700.00"),
                                        new BigDecimal("5.47"), new BigDecimal("0.00"), new BigDecimal("450.00"),
                                        new BigDecimal("8.33"), new BigDecimal("700.00"), new BigDecimal("5.36"));
    }

    @Test
    void fractionalEvidenceOutweighsAmbiguousGroupingAndWorksInBothNotations() throws Exception
    {
        for (boolean comma : List.of(true, false))
        {
            String grouped = comma ? "1.000" : "1,000";
            String fraction = comma ? "8,33" : "8.33";
            var uploaded = imports.upload("document", textUpload("Date;Type;Amount;Description\n"
                            + "2026-10-01;DEPOSIT;\"" + grouped + "\";Transfer\n"
                            + "2026-10-02;DEPOSIT;\"" + fraction + "\";Transfer\n"));
            assertThat(uploaded.sourceColumns()).filteredOn(column -> "value".equals(column.targetField()))
                            .singleElement().satisfies(column -> assertThat(column.decimalSeparator()).isEqualTo(comma ? "," : "."));
            var preview = configure(uploaded, cash);
            assertThat(preview.items()).extracting(item -> item.amount().amount())
                            .containsExactly(new BigDecimal("1000.00"), new BigDecimal("8.33"));
            var inferredColumns = preview.sourceColumns().stream().map(column -> new CsvColumnMapping(column.columnIndex(),
                            column.targetField(), null, column.typeMappings(), column.exactTypeMappings())).toList();
            var inferred = imports.updateMapping("document", preview.importSessionId(), new CsvMappingRequest(preview.importType(),
                            preview.delimiter(), BigDecimal.ZERO, BigDecimal.ZERO, inferredColumns, cash.getUUID(), null));
            assertThat(inferred.items()).extracting(item -> item.amount().amount())
                            .containsExactly(new BigDecimal("1000.00"), new BigDecimal("8.33"));
        }
    }

    private static MockMultipartFile textUpload(String csv)
    {
        return new MockMultipartFile("file", "report.csv", "text/csv", csv.getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }

    private CsvImportPreview configure(CsvImportPreview preview, Account account)
    {
        var columns = preview.sourceColumns().stream().map(column -> new CsvColumnMapping(column.columnIndex(),
                        column.targetField(), column.decimalSeparator(), column.typeMappings())).toList();
        return imports.updateMapping("document", preview.importSessionId(), new CsvMappingRequest(preview.importType(),
                        preview.delimiter(), BigDecimal.valueOf(preview.skipRows()),
                        BigDecimal.valueOf(preview.skipTrailingRows()), columns, account.getUUID(), portfolio.getUUID()));
    }

    private Account account(String name)
    {
        var account = new Account(name);
        account.setCurrencyCode("EUR");
        client.addAccount(account);
        return account;
    }

    private void security(String wkn, String isin)
    {
        var security = new Security("Known " + wkn, isin, null, null);
        security.setWkn(wkn);
        security.setCurrencyCode("EUR");
        client.addSecurity(security);
    }

    private static MockMultipartFile fixture(String name) throws Exception
    {
        try (var stream = CsvReportImportTest.class.getResourceAsStream("/csv/reports/" + name + ".csv"))
        {
            return new MockMultipartFile("file", name + ".csv", "text/csv", stream.readAllBytes());
        }
    }
}
