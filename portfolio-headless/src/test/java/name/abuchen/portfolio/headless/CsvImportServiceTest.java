package name.abuchen.portfolio.headless;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;

import java.math.BigDecimal;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.mock.web.MockMultipartFile;

import name.abuchen.portfolio.headless.ApiDtos.CsvColumnMapping;
import name.abuchen.portfolio.headless.ApiDtos.CsvAmountSemantics;
import name.abuchen.portfolio.headless.ApiDtos.CsvImportPreview;
import name.abuchen.portfolio.headless.ApiDtos.CsvIdentifierSelection;
import name.abuchen.portfolio.headless.ApiDtos.CsvMappingRequest;
import name.abuchen.portfolio.headless.ApiDtos.CsvTypeMapping;
import name.abuchen.portfolio.model.Account;
import name.abuchen.portfolio.model.AccountTransaction;
import name.abuchen.portfolio.model.Client;
import name.abuchen.portfolio.model.Portfolio;
import name.abuchen.portfolio.model.PortfolioTransaction;
import name.abuchen.portfolio.model.Security;
import name.abuchen.portfolio.money.Money;

class CsvImportServiceTest
{
    private static final String DOCUMENT_ID = "document"; //$NON-NLS-1$

    private PortfolioDocumentService documents;
    private Client client;
    private Account account;
    private Portfolio portfolio;
    private CsvImportService service;

    @BeforeEach
    void setUp()
    {
        documents = mock(PortfolioDocumentService.class);
        client = new Client();
        client.setBaseCurrency("EUR"); //$NON-NLS-1$
        account = new Account("Cash"); //$NON-NLS-1$
        account.setCurrencyCode("EUR"); //$NON-NLS-1$
        client.addAccount(account);
        portfolio = new Portfolio("Broker"); //$NON-NLS-1$
        portfolio.setReferenceAccount(account);
        client.addPortfolio(portfolio);
        when(documents.getClient(DOCUMENT_ID)).thenReturn(client);
        when(documents.withClientLock(eq(DOCUMENT_ID), any())).thenAnswer(invocation -> invocation
                        .<java.util.function.Function<Client, ?>>getArgument(1).apply(client));
        service = new CsvImportService(documents);
    }

    @Test
    void previewsBomSemicolonAndQuotedTextWithoutMutationThenConfirmsWithoutSaving()
    {
        String csv = "\ufeffDate;Type;Value;Currency;Note\n2026-08-09;Deposit;12,34;EUR;\"quoted; note\"\n"; //$NON-NLS-1$
        int before = account.getTransactions().size();

        CsvImportPreview uploaded = service.upload(DOCUMENT_ID, upload("deposit.csv", csv)); //$NON-NLS-1$
        assertThat(account.getTransactions()).hasSize(before);
        assertThat(uploaded.delimiter()).isEqualTo(";"); //$NON-NLS-1$
        assertThat(uploaded.skipRows()).isZero();

        CsvImportPreview preview = map(uploaded, "account-transaction", //$NON-NLS-1$
                        Map.of("Date", "date", "Type", "type", "Value", "value", "Currency", "currency", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$ //$NON-NLS-7$ //$NON-NLS-8$
                                        "Note", "note"), //$NON-NLS-1$ //$NON-NLS-2$
                        account.getUUID(), null);

        assertThat(preview.errors()).isEmpty();
        assertThat(preview.errorCount()).isZero();
        assertThat(preview.validItemCount()).isOne();
        assertThat(preview.items().getFirst().sourceRow()).isEqualTo(2);
        assertThat(preview.items().getFirst().amount().amount()).isEqualByComparingTo("12.34"); //$NON-NLS-1$
        assertThat(account.getTransactions()).hasSize(before);

        var result = service.confirm(DOCUMENT_ID, preview.importSessionId());

        assertThat(result.imported()).isOne();
        assertThat(account.getTransactions()).hasSize(before + 1);
        verify(documents).markDirty(DOCUMENT_ID, "CSV_IMPORT"); //$NON-NLS-1$
        verify(documents, never()).save(DOCUMENT_ID);
    }

    @Test
    void joinsMultipleMappedNoteColumnsWithNewlinesAndOmitsEmptyValues()
    {
        String csv = "Date;Type;Value;Currency;Purpose;Reference;Details\n" //$NON-NLS-1$
                        + "2026-08-09;Deposit;12,34;EUR;Salary;;August payment\n"; //$NON-NLS-1$
        CsvImportPreview preview = map(service.upload(DOCUMENT_ID, upload("multiple-notes.csv", csv)), //$NON-NLS-1$
                        "account-transaction", //$NON-NLS-1$
                        Map.of("Date", "date", "Type", "type", "Value", "value", "Currency", "currency", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$ //$NON-NLS-7$ //$NON-NLS-8$
                                        "Purpose", "note", "Reference", "note", "Details", "note"), //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$
                        account.getUUID(), null);

        assertThat(preview.errors()).isEmpty();
        assertThat(preview.sourceColumns()).filteredOn(column -> "note".equals(column.targetField())).hasSize(3); //$NON-NLS-1$

        assertThat(service.confirm(DOCUMENT_ID, preview.importSessionId()).imported()).isOne();
        assertThat(account.getTransactions().getFirst().getNote()).isEqualTo("Salary\nAugust payment"); //$NON-NLS-1$
    }

    @Test
    void guessesMultipleMetadataRowsBeforeBomCrLfSemicolonCsvAndConfirmsOriginalRowNumber()
    {
        String csv = "\ufeff\"Report; generated at 2026-08-10\"\r\nAccount: Trading\r\nCurrency: EUR\r\n" //$NON-NLS-1$
                        + "Date;Type;Value;Currency;Note\r\n" //$NON-NLS-1$
                        + "2026-08-01;DEPOSIT;12,34;EUR;Imported after preamble\r\n"; //$NON-NLS-1$
        int before = account.getTransactions().size();
        CsvImportPreview uploaded = service.upload(DOCUMENT_ID, upload("preamble.csv", csv)); //$NON-NLS-1$
        assertThat(uploaded.skipRows()).isEqualTo(3);
        assertThat(uploaded.skipTrailingRows()).isZero();
        assertThat(uploaded.sourceColumns()).extracting(column -> column.header())
                        .containsExactly("Date", "Type", "Value", "Currency", "Note"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$

        CsvImportPreview preview = map(uploaded, "account-transaction", //$NON-NLS-1$
                        Map.of("Date", "date", "Type", "type", "Value", "value", "Currency", "currency", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$ //$NON-NLS-7$ //$NON-NLS-8$
                                        "Note", "note"), //$NON-NLS-1$ //$NON-NLS-2$
                        account.getUUID(), null);

        assertThat(preview.skipRows()).isEqualTo(3);
        assertThat(preview.delimiter()).isEqualTo(";"); //$NON-NLS-1$
        assertThat(preview.sourceColumns().getFirst().samples()).containsExactly("2026-08-01"); //$NON-NLS-1$
        assertThat(preview.items()).singleElement().satisfies(item -> {
            assertThat(item.sourceRow()).isEqualTo(5);
            assertThat(item.amount().amount()).isEqualByComparingTo("12.34"); //$NON-NLS-1$
        });
        assertThat(account.getTransactions()).hasSize(before);
        assertThat(service.confirm(DOCUMENT_ID, preview.importSessionId()).imported()).isOne();
        assertThat(account.getTransactions()).hasSize(before + 1);
    }

    @Test
    void guessesTrailingFooterRowsAndConfirmsOnlyDataRows()
    {
        String csv = "Date;Type;Value;Currency;Note\n" //$NON-NLS-1$
                        + "2026-08-01;DEPOSIT;12,34;EUR;Salary\n" //$NON-NLS-1$
                        + "2026-08-02;REMOVAL;5,00;EUR;Groceries\n" //$NON-NLS-1$
                        + "Gesamtsumme: 1.234,56 EUR\n" //$NON-NLS-1$
                        + "Seite 1 von 1\n"; //$NON-NLS-1$
        int before = account.getTransactions().size();
        CsvImportPreview uploaded = service.upload(DOCUMENT_ID, upload("footer.csv", csv)); //$NON-NLS-1$
        assertThat(uploaded.skipRows()).isZero();
        assertThat(uploaded.skipTrailingRows()).isEqualTo(2);

        CsvImportPreview preview = map(uploaded, "account-transaction", //$NON-NLS-1$
                        Map.of("Date", "date", "Type", "type", "Value", "value", "Currency", "currency", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$ //$NON-NLS-7$ //$NON-NLS-8$
                                        "Note", "note"), //$NON-NLS-1$ //$NON-NLS-2$
                        account.getUUID(), null);

        assertThat(preview.skipTrailingRows()).isEqualTo(2);
        assertThat(preview.errors()).isEmpty();
        assertThat(preview.items()).hasSize(2);
        assertThat(preview.items()).extracting(item -> item.sourceRow()).containsExactly(2, 3);
        assertThat(account.getTransactions()).hasSize(before);
        assertThat(service.confirm(DOCUMENT_ID, preview.importSessionId()).imported()).isEqualTo(2);
        assertThat(account.getTransactions()).hasSize(before + 2);
    }

    @Test
    void appliesExplicitSkipTrailingRowsAndRejectsNegativeValues()
    {
        String csv = "Date;Type;Value;Currency\n" //$NON-NLS-1$
                        + "2026-08-01;DEPOSIT;12,34;EUR\n" //$NON-NLS-1$
                        + "2026-08-02;REMOVAL;5,00;EUR\n" //$NON-NLS-1$
                        + "Totals;ignored;row\n"; //$NON-NLS-1$
        CsvImportPreview uploaded = service.upload(DOCUMENT_ID, upload("trailing.csv", csv)); //$NON-NLS-1$
        assertThat(uploaded.skipTrailingRows()).isEqualTo(1);

        CsvImportPreview preview = service.updateMapping(DOCUMENT_ID, uploaded.importSessionId(),
                        new CsvMappingRequest("account-transaction", uploaded.delimiter(), //$NON-NLS-1$
                                        BigDecimal.valueOf(uploaded.skipRows()), BigDecimal.valueOf(2),
                                        List.of(new CsvColumnMapping(0, "date", null, List.of()), //$NON-NLS-1$
                                                        new CsvColumnMapping(1, "type", null, List.of()), //$NON-NLS-1$
                                                        new CsvColumnMapping(2, "value", ",", List.of()), //$NON-NLS-1$ //$NON-NLS-2$
                                                        new CsvColumnMapping(3, "currency", null, List.of())),
                                        account.getUUID(), null));

        assertThat(preview.skipTrailingRows()).isEqualTo(2);
        assertThat(preview.errors()).isEmpty();
        assertThat(preview.items()).singleElement().satisfies(item -> assertThat(item.sourceRow()).isEqualTo(2));
        service.cancel(DOCUMENT_ID, preview.importSessionId());

        CsvImportPreview negative = service.upload(DOCUMENT_ID, upload("negative-trailing.csv", csv)); //$NON-NLS-1$
        assertThatThrownBy(() -> service.updateMapping(DOCUMENT_ID, negative.importSessionId(),
                        new CsvMappingRequest("account-transaction", negative.delimiter(), //$NON-NLS-1$
                                        BigDecimal.valueOf(negative.skipRows()), BigDecimal.valueOf(-1), List.of(),
                                        account.getUUID(), null)))
                                                        .isInstanceOf(CsvImportException.class)
                                                        .hasMessageContaining("zero or greater"); //$NON-NLS-1$
        service.cancel(DOCUMENT_ID, negative.importSessionId());
    }

    @Test
    void skipsOneMetadataRowBeforeCommaCsvAndRegeneratesHeaderAndSamples()
    {
        String csv = "Monthly transaction report\nDate,Type,Value,Currency\n2026-08-02,DEPOSIT,7.50,EUR\n"; //$NON-NLS-1$
        CsvImportPreview uploaded = service.upload(DOCUMENT_ID, upload("comma-preamble.csv", csv)); //$NON-NLS-1$

        CsvImportPreview refreshed = map(uploaded, 1, "account-transaction", Map.of(), //$NON-NLS-1$
                        account.getUUID(), null);
        CsvImportPreview preview = map(refreshed, "account-transaction", //$NON-NLS-1$
                        Map.of("Date", "date", "Type", "type", "Value", "value", "Currency", "currency"), //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$ //$NON-NLS-7$ //$NON-NLS-8$
                        account.getUUID(), null);

        assertThat(preview.delimiter()).isEqualTo(","); //$NON-NLS-1$
        assertThat(preview.sourceColumns()).extracting(column -> column.header())
                        .containsExactly("Date", "Type", "Value", "Currency"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        assertThat(preview.sourceColumns().get(2).samples()).containsExactly("7.50"); //$NON-NLS-1$
        assertThat(preview.items()).singleElement()
                        .satisfies(item -> assertThat(item.sourceRow()).isEqualTo(3));
        service.cancel(DOCUMENT_ID, preview.importSessionId());
    }

    @Test
    void rejectsInvalidSkipRowsWithoutClamping()
    {
        String csv = "Metadata\nDate,Type,Value,Currency\n2026-08-02,DEPOSIT,7.50,EUR\n"; //$NON-NLS-1$

        CsvImportPreview negative = service.upload(DOCUMENT_ID, upload("negative.csv", csv)); //$NON-NLS-1$
        assertThatThrownBy(() -> map(negative, -1, "account-transaction", Map.of(), account.getUUID(), null)) //$NON-NLS-1$
                        .isInstanceOf(CsvImportException.class).hasMessageContaining("zero or greater"); //$NON-NLS-1$
        service.cancel(DOCUMENT_ID, negative.importSessionId());

        CsvImportPreview fractional = service.upload(DOCUMENT_ID, upload("fractional.csv", csv)); //$NON-NLS-1$
        assertThatThrownBy(() -> service.updateMapping(DOCUMENT_ID, fractional.importSessionId(),
                        new CsvMappingRequest("account-transaction", fractional.delimiter(), //$NON-NLS-1$
                                        new BigDecimal("1.5"), List.of(), account.getUUID(), null))) //$NON-NLS-1$
                                                        .isInstanceOf(CsvImportException.class)
                                                        .hasMessageContaining("integer"); //$NON-NLS-1$
        service.cancel(DOCUMENT_ID, fractional.importSessionId());

        CsvImportPreview complete = service.upload(DOCUMENT_ID, upload("complete.csv", csv)); //$NON-NLS-1$
        assertThatThrownBy(() -> map(complete, 3, "account-transaction", Map.of(), account.getUUID(), null)) //$NON-NLS-1$
                        .isInstanceOf(CsvImportException.class).hasMessageContaining("complete CSV file"); //$NON-NLS-1$
        service.cancel(DOCUMENT_ID, complete.importSessionId());

        CsvImportPreview headerOnly = service.upload(DOCUMENT_ID, upload("header-only.csv", csv)); //$NON-NLS-1$
        assertThatThrownBy(() -> map(headerOnly, 2, "account-transaction", Map.of(), account.getUUID(), null)) //$NON-NLS-1$
                        .isInstanceOf(CsvImportException.class).hasMessageContaining("no usable CSV data row"); //$NON-NLS-1$
        service.cancel(DOCUMENT_ID, headerOnly.importSessionId());
    }

    @Test
    void mapsCustomCsvTransactionTypesWithPortfolioPerformanceEnumFormat()
    {
        String csv = "Date;Booking kind;Value;Currency\n2026-08-02;Cash credit;17,25;EUR\n"; //$NON-NLS-1$
        CsvImportPreview uploaded = service.upload(DOCUMENT_ID, upload("custom-type.csv", csv)); //$NON-NLS-1$
        List<CsvColumnMapping> mappings = List.of( //
                        new CsvColumnMapping(0, "date", null, List.of()), //$NON-NLS-1$
                        new CsvColumnMapping(1, "type", null, //$NON-NLS-1$
                                        List.of(new CsvTypeMapping("DEPOSIT", "Deposit", "Cash credit"))), //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                        new CsvColumnMapping(2, "value", ",", List.of()), //$NON-NLS-1$ //$NON-NLS-2$
                        new CsvColumnMapping(3, "currency", null, List.of())); //$NON-NLS-1$

        CsvImportPreview preview = service.updateMapping(DOCUMENT_ID, uploaded.importSessionId(),
                        new CsvMappingRequest("account-transaction", ";", BigDecimal.ZERO, mappings, //$NON-NLS-1$ //$NON-NLS-2$
                                        account.getUUID(), null));

        assertThat(preview.errorCount()).isZero();
        assertThat(preview.items()).singleElement().satisfies(item -> {
            assertThat(item.transactionType()).isEqualTo("DEPOSIT"); //$NON-NLS-1$
            assertThat(item.amount().amount()).isEqualByComparingTo("17.25"); //$NON-NLS-1$
        });
        assertThat(preview.sourceColumns().get(1).typeMappings()).anySatisfy(mapping -> {
            assertThat(mapping.targetType()).isEqualTo("DEPOSIT"); //$NON-NLS-1$
            assertThat(mapping.csvValue()).isEqualTo("Cash credit"); //$NON-NLS-1$
        });
        service.cancel(DOCUMENT_ID, preview.importSessionId());
    }

    @Test
    void mapsAllConfiguredBuyAliasesIncludingWertpapier()
    {
        StringBuilder csv = new StringBuilder("Date;Type;Value;Currency;Shares;ISIN\n"); //$NON-NLS-1$
        for (String type : List.of("Wertpapier", "Wertpapiere", "Kauf", "BUY", "Sparplan", "Purchase")) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$
            csv.append("2026-08-02;").append(type).append(";-10;EUR;1;US0378331005\n"); //$NON-NLS-1$ //$NON-NLS-2$

        CsvImportPreview uploaded = service.upload(DOCUMENT_ID,
                        upload("automatic-buy-aliases.csv", csv.toString())); //$NON-NLS-1$
        List<CsvColumnMapping> columns = uploaded.sourceColumns().stream()
                        .map(column -> new CsvColumnMapping(column.columnIndex(), column.targetField(),
                                        column.decimalSeparator(), column.typeMappings()))
                        .toList();
        CsvImportPreview preview = service.updateMapping(DOCUMENT_ID, uploaded.importSessionId(),
                        new CsvMappingRequest(uploaded.importType(), uploaded.delimiter(),
                                        BigDecimal.valueOf(uploaded.skipRows()),
                                        BigDecimal.valueOf(uploaded.skipTrailingRows()), columns, account.getUUID(),
                                        portfolio.getUUID()));

        assertThat(preview.sourceColumns()).filteredOn(column -> "type".equals(column.targetField())) //$NON-NLS-1$
                        .singleElement().satisfies(column -> assertThat(column.typeMappings())
                                        .filteredOn(mapping -> "BUY".equals(mapping.targetType())) //$NON-NLS-1$
                                        .singleElement().satisfies(mapping -> assertThat(mapping.csvValue())
                                                        .isEqualTo(PortfolioTransaction.Type.BUY.toString()))); //$NON-NLS-1$
        assertThat(preview.items()).hasSize(6)
                        .allSatisfy(item -> assertThat(item.transactionType()).isEqualTo("BUY")); //$NON-NLS-1$
        assertThat(preview.errorCount()).as("errors=%s items=%s", preview.errors(), preview.items()).isZero();
        service.cancel(DOCUMENT_ID, preview.importSessionId());
    }

    @Test
    void mapsPortfolioCsvCompensationAndTilgToSingleCashDeposits()
    {
        var security = new Security("Redeemed security", "DE0000000001", null, null); //$NON-NLS-1$ //$NON-NLS-2$
        security.setCurrencyCode("EUR"); //$NON-NLS-1$
        client.addSecurity(security);
        String csv = "Date;Type;Value;Currency;Shares;ISIN\n" //$NON-NLS-1$
                        + "2026-08-02;COMPENSATION;7,74;EUR;;DE0000000001\n" //$NON-NLS-1$
                        + "2026-08-03;TILG;8,60;EUR;;DE0000000001\n"; //$NON-NLS-1$
        CsvImportPreview uploaded = service.upload(DOCUMENT_ID, upload("redemptions.csv", csv)); //$NON-NLS-1$
        CsvImportPreview switched = service.updateMapping(DOCUMENT_ID, uploaded.importSessionId(),
                        new CsvMappingRequest("portfolio-transaction", ";", BigDecimal.ZERO, List.of(), //$NON-NLS-1$ //$NON-NLS-2$
                                        account.getUUID(), portfolio.getUUID()));
        List<CsvColumnMapping> mappings = switched.sourceColumns().stream().map(column -> {
            String target = switch (column.header())
            {
                case "Date" -> "date"; //$NON-NLS-1$ //$NON-NLS-2$
                case "Type" -> "type"; //$NON-NLS-1$ //$NON-NLS-2$
                case "Value" -> "value"; //$NON-NLS-1$ //$NON-NLS-2$
                case "Currency" -> "currency"; //$NON-NLS-1$ //$NON-NLS-2$
                case "Shares" -> "shares"; //$NON-NLS-1$ //$NON-NLS-2$
                case "ISIN" -> "isin"; //$NON-NLS-1$ //$NON-NLS-2$
                default -> null;
            };
            List<CsvTypeMapping> typeMappings = "type".equals(target) //$NON-NLS-1$
                            ? List.of(new CsvTypeMapping("DEPOSIT", "Deposit", "COMPENSATION|TILG")) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                            : List.of();
            return new CsvColumnMapping(column.columnIndex(), target, "value".equals(target) ? "," : null, //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                            typeMappings);
        }).toList();

        CsvImportPreview preview = service.updateMapping(DOCUMENT_ID, switched.importSessionId(),
                        new CsvMappingRequest("portfolio-transaction", ";", BigDecimal.ZERO, mappings, //$NON-NLS-1$ //$NON-NLS-2$
                                        account.getUUID(), portfolio.getUUID()));

        assertThat(preview.errors()).isEmpty();
        assertThat(preview.items()).hasSize(2).allSatisfy(item -> {
            assertThat(item.transactionType()).isEqualTo("DEPOSIT"); //$NON-NLS-1$
            assertThat(item.shares()).isNull();
            assertThat(item.securityAction()).isEqualTo("NONE"); //$NON-NLS-1$
        });
        assertThat(preview.items()).extracting(item -> item.amount().amount())
                        .containsExactly(new BigDecimal("7.74"), new BigDecimal("8.60")); //$NON-NLS-1$ //$NON-NLS-2$

        var result = service.confirm(DOCUMENT_ID, preview.importSessionId());

        assertThat(result.imported()).isEqualTo(2);
        assertThat(account.getTransactions()).hasSize(2).allSatisfy(transaction -> {
            assertThat(transaction.getType()).isEqualTo(AccountTransaction.Type.DEPOSIT);
            assertThat(transaction.getShares()).isZero();
            assertThat(transaction.getSecurity()).isNull();
        });
        assertThat(account.getTransactions()).extracting(AccountTransaction::getMonetaryAmount)
                        .containsExactly(Money.of("EUR", 774), Money.of("EUR", 860)); //$NON-NLS-1$ //$NON-NLS-2$
        assertThat(account.getTransactions()).extracting(AccountTransaction::getAmount)
                        .containsExactly(774L, 860L);
        assertThat(portfolio.getTransactions()).isEmpty();
    }

    @Test
    void addsDepositWithoutChangingExistingPortfolioCsvTypeMappings()
    {
        String csv = "Date;Type;Value;Currency;Shares;ISIN\n" //$NON-NLS-1$
                        + "2026-08-02;BUY;7,74;EUR;1;DE0000000001\n"; //$NON-NLS-1$
        CsvImportPreview uploaded = service.upload(DOCUMENT_ID, upload("portfolio-types.csv", csv)); //$NON-NLS-1$
        CsvImportPreview switched = service.updateMapping(DOCUMENT_ID, uploaded.importSessionId(),
                        new CsvMappingRequest("portfolio-transaction", ";", BigDecimal.ZERO, List.of(), //$NON-NLS-1$ //$NON-NLS-2$
                                        account.getUUID(), portfolio.getUUID()));
        CsvImportPreview preview = map(switched, "portfolio-transaction", //$NON-NLS-1$
                        Map.of("Date", "date", "Type", "type", "Value", "value", "Currency", "currency", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$ //$NON-NLS-7$ //$NON-NLS-8$
                                        "Shares", "shares", "ISIN", "isin"), //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
                        account.getUUID(), portfolio.getUUID());

        assertThat(preview.errors()).isEmpty();
        assertThat(preview.items()).singleElement().satisfies(item -> {
            assertThat(item.transactionType()).isEqualTo("BUY"); //$NON-NLS-1$
            assertThat(item.shares()).isEqualByComparingTo("1"); //$NON-NLS-1$
        });
        Map<String, CsvTypeMapping> typeMappings = preview.targetFields().stream()
                        .filter(field -> "type".equals(field.code())).findFirst().orElseThrow() //$NON-NLS-1$
                        .defaultTypeMappings().stream()
                        .collect(Collectors.toMap(CsvTypeMapping::targetType, Function.identity()));
        for (PortfolioTransaction.Type type : PortfolioTransaction.Type.values())
        {
            assertThat(typeMappings.get(type.name()).csvValue()).isEqualTo(type.toString());
            assertThat(typeMappings.get(type.name()).label()).isEqualTo(CsvTypeResolver.label(type.name(), type.toString()));
        }
        assertThat(typeMappings.get("DEPOSIT").csvValue()).isEqualTo(AccountTransaction.Type.DEPOSIT.toString()); //$NON-NLS-1$
        assertThat(typeMappings).hasSize(PortfolioTransaction.Type.values().length + 1);
        service.cancel(DOCUMENT_ID, preview.importSessionId());
    }

    @Test
    void importsWriteOffAsZeroValueOutboundDelivery()
    {
        String csv = "datetime;type;name;symbol;shares;price\n" //$NON-NLS-1$
                        + "2023-10-23T22:04:03.252Z;WRITE_OFF;Bed Bath & Beyond;US0758961009;-4.0000000000;\n"; //$NON-NLS-1$
        CsvImportPreview uploaded = service.upload(DOCUMENT_ID, upload("write-off.csv", csv)); //$NON-NLS-1$

        CsvImportPreview switched = service.updateMapping(DOCUMENT_ID, uploaded.importSessionId(),
                        new CsvMappingRequest("portfolio-transaction", ";", BigDecimal.ZERO, List.of(), //$NON-NLS-1$ //$NON-NLS-2$
                                        account.getUUID(), portfolio.getUUID()));
        List<CsvColumnMapping> mappings = switched.sourceColumns().stream().map(column -> {
            String target = switch (column.header())
            {
                case "datetime" -> "date"; //$NON-NLS-1$ //$NON-NLS-2$
                case "type" -> "type"; //$NON-NLS-1$ //$NON-NLS-2$
                case "name" -> "name"; //$NON-NLS-1$ //$NON-NLS-2$
                case "symbol" -> "isin"; //$NON-NLS-1$ //$NON-NLS-2$
                case "shares" -> "shares"; //$NON-NLS-1$ //$NON-NLS-2$
                case "price" -> "value"; //$NON-NLS-1$ //$NON-NLS-2$
                default -> null;
            };
            List<CsvTypeMapping> typeMappings = "type".equals(target) //$NON-NLS-1$
                            ? List.of(new CsvTypeMapping("DELIVERY_OUTBOUND", "Delivery (Outbound)", "WRITE_OFF")) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                            : List.of();
            return new CsvColumnMapping(column.columnIndex(), target, "value".equals(target) ? "." : null, //$NON-NLS-1$ //$NON-NLS-2$
                            typeMappings);
        }).toList();

        CsvImportPreview preview = service.updateMapping(DOCUMENT_ID, switched.importSessionId(),
                        new CsvMappingRequest("portfolio-transaction", ";", BigDecimal.ZERO, mappings, //$NON-NLS-1$ //$NON-NLS-2$
                                        account.getUUID(), portfolio.getUUID()));

        assertThat(preview.errors()).isEmpty();
        assertThat(preview.items()).singleElement().satisfies(item -> {
            assertThat(item.transactionType()).isEqualTo("DELIVERY_OUTBOUND"); //$NON-NLS-1$
            assertThat(item.amount().amount()).isZero();
            assertThat(item.shares()).isEqualByComparingTo("4"); //$NON-NLS-1$
        });
        service.cancel(DOCUMENT_ID, preview.importSessionId());
    }

    @Test
    void appliesExplicitCommaOrPointDecimalSeparatorToAmountColumns()
    {
        String csv = "Date;Type;Value;Currency\n2026-08-02;DEPOSIT;1.234;EUR\n"; //$NON-NLS-1$

        CsvImportPreview comma = mapWithDecimal(service.upload(DOCUMENT_ID, upload("comma-decimal.csv", csv)), //$NON-NLS-1$
                        ","); //$NON-NLS-1$
        assertThat(comma.items()).singleElement()
                        .satisfies(item -> assertThat(item.amount().amount()).isEqualByComparingTo("1234.00")); //$NON-NLS-1$
        service.cancel(DOCUMENT_ID, comma.importSessionId());

        CsvImportPreview point = mapWithDecimal(service.upload(DOCUMENT_ID, upload("point-decimal.csv", csv)), //$NON-NLS-1$
                        "."); //$NON-NLS-1$
        assertThat(point.items()).singleElement()
                        .satisfies(item -> assertThat(item.amount().amount()).isEqualByComparingTo("1.23")); //$NON-NLS-1$
        service.cancel(DOCUMENT_ID, point.importSessionId());
    }

    @Test
    void handlesCommaCsvMatchesExistingSecurityAndSkipsDuplicate()
    {
        var security = new Security("Example", "US0378331005", "EXM", null); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        security.setCurrencyCode("EUR"); //$NON-NLS-1$
        client.addSecurity(security);
        String csv = "Date,Type,Value,Currency,Shares,ISIN\n2026-08-08,Buy,100,EUR,2,US0378331005\n"; //$NON-NLS-1$

        CsvImportPreview first = map(service.upload(DOCUMENT_ID, upload("buy.csv", csv)), //$NON-NLS-1$
                        "account-transaction", //$NON-NLS-1$
                        Map.of("Date", "date", "Type", "type", "Value", "value", "Currency", "currency", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$ //$NON-NLS-7$ //$NON-NLS-8$
                                        "Shares", "shares", "ISIN", "isin"), //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
                        account.getUUID(), portfolio.getUUID());

        assertThat(first.errors()).isEmpty();
        assertThat(first.items()).singleElement().satisfies(item -> {
            assertThat(item.securityAction()).isEqualTo("REUSE"); //$NON-NLS-1$
            assertThat(item.securityId()).isEqualTo(security.getUUID());
        });
        assertThat(service.confirm(DOCUMENT_ID, first.importSessionId()).imported()).isOne();

        CsvImportPreview duplicate = map(service.upload(DOCUMENT_ID, upload("buy-again.csv", csv)), //$NON-NLS-1$
                        "account-transaction", //$NON-NLS-1$
                        Map.of("Date", "date", "Type", "type", "Value", "value", "Currency", "currency", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$ //$NON-NLS-7$ //$NON-NLS-8$
                                        "Shares", "shares", "ISIN", "isin"), //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
                        account.getUUID(), portfolio.getUUID());
        assertThat(duplicate.duplicateCount()).isOne();
        assertThat(service.confirm(DOCUMENT_ID, duplicate.importSessionId()).duplicates()).isOne();
    }

    @Test
    void previewsAndCreatesNewSecurityOnlyOnConfirmation()
    {
        String csv = "Date,Type,Value,Currency,Shares,Name,ISIN\n2026-08-07,Buy,50,EUR,1,New Corp,US5949181045\n"; //$NON-NLS-1$
        int securitiesBefore = client.getSecurities().size();
        CsvImportPreview preview = map(service.upload(DOCUMENT_ID, upload("new-security.csv", csv)), //$NON-NLS-1$
                        "account-transaction", //$NON-NLS-1$
                        Map.of("Date", "date", "Type", "type", "Value", "value", "Currency", "currency", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$ //$NON-NLS-7$ //$NON-NLS-8$
                                        "Shares", "shares", "Name", "name", "ISIN", "isin"), //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$
                        account.getUUID(), portfolio.getUUID());

        assertThat(preview.errors()).isEmpty();
        assertThat(preview.items()).singleElement()
                        .satisfies(item -> assertThat(item.securityAction()).isEqualTo("CREATE")); //$NON-NLS-1$
        assertThat(client.getSecurities()).hasSize(securitiesBefore);
        assertThat(service.confirm(DOCUMENT_ID, preview.importSessionId()).createdSecurities()).isOne();
        assertThat(client.getSecurities()).hasSize(securitiesBefore + 1);
    }

    @Test
    void resolvesSecurityIdentifiersFromLongTextAndExposesTheFinding()
    {
        var existing = new Security("Amundi ETF", "IE0003XJA0J9", null, "ETF151"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        existing.setCurrencyCode("EUR"); //$NON-NLS-1$
        client.addSecurity(existing);
        String csv = "Date;Type;Value;Currency;Buchungstext\n" //$NON-NLS-1$
                        + "2026-08-04;DIVIDEND;5;EUR;AM AL CT.WL.ETF DLA WPKNR: ETF151 ISIN: IE0003XJA0J9 Ref. EXAMPLE000000001/2\n"; //$NON-NLS-1$
        CsvImportPreview preview = map(service.upload(DOCUMENT_ID, upload("text-identifier.csv", csv)), //$NON-NLS-1$
                        "account-transaction", //$NON-NLS-1$
                        Map.of("Date", "date", "Type", "type", "Value", "value", "Currency", "currency", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$ //$NON-NLS-7$ //$NON-NLS-8$
                                        "Buchungstext", "note"), //$NON-NLS-1$ //$NON-NLS-2$
                        account.getUUID(), null);

        assertThat(preview.identifierFindings()).singleElement().satisfies(finding -> {
            assertThat(finding.sourceRow()).isEqualTo(2);
            assertThat(finding.status()).isEqualTo("AUTO_SELECTED"); //$NON-NLS-1$
            assertThat(finding.candidates()).singleElement().satisfies(candidate -> {
                assertThat(candidate.wkn()).isEqualTo("ETF151"); //$NON-NLS-1$
                assertThat(candidate.isin()).isEqualTo("IE0003XJA0J9"); //$NON-NLS-1$
                assertThat(candidate.sourceHeader()).isEqualTo("Buchungstext"); //$NON-NLS-1$
            });
        });
        assertThat(preview.items()).singleElement().satisfies(item -> {
            assertThat(item.securityAction()).isEqualTo("REUSE"); //$NON-NLS-1$
            assertThat(item.securityId()).isEqualTo(existing.getUUID());
            assertThat(item.securityName()).isEqualTo("Amundi ETF"); //$NON-NLS-1$
        });
        service.cancel(DOCUMENT_ID, preview.importSessionId());
    }

    @Test
    void blocksMultipleTextIdentifiersUntilOneCandidateIsSelected()
    {
        String csv = "Date;Type;Value;Currency;Buchungstext\n" //$NON-NLS-1$
                        + "2026-08-04;DIVIDEND;5;EUR;WPKNR: ETF151 ISIN: IE0003XJA0J9 / WKN: DBX0F2 ISIN: LU0490618542\n"; //$NON-NLS-1$
        CsvImportPreview ambiguous = map(service.upload(DOCUMENT_ID, upload("ambiguous-identifier.csv", csv)), //$NON-NLS-1$
                        "account-transaction", //$NON-NLS-1$
                        Map.of("Date", "date", "Type", "type", "Value", "value", "Currency", "currency", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$ //$NON-NLS-7$ //$NON-NLS-8$
                                        "Buchungstext", "note"), //$NON-NLS-1$ //$NON-NLS-2$
                        account.getUUID(), null);

        var finding = ambiguous.identifierFindings().getFirst();
        assertThat(finding.status()).isEqualTo("AMBIGUOUS"); //$NON-NLS-1$
        assertThat(finding.candidates()).hasSize(2);
        assertThat(ambiguous.errorCount()).isGreaterThan(0);
        String selectedId = finding.candidates().stream().filter(value -> "DBX0F2".equals(value.wkn())).findFirst() //$NON-NLS-1$
                        .orElseThrow().candidateId();
        List<CsvColumnMapping> mappings = ambiguous.sourceColumns().stream()
                        .map(column -> new CsvColumnMapping(column.columnIndex(), column.targetField(),
                                        column.decimalSeparator(), column.typeMappings()))
                        .toList();
        CsvImportPreview selected = service.updateMapping(DOCUMENT_ID, ambiguous.importSessionId(),
                        new CsvMappingRequest(ambiguous.importType(), ambiguous.delimiter(),
                                        BigDecimal.valueOf(ambiguous.skipRows()),
                                        BigDecimal.valueOf(ambiguous.skipTrailingRows()), mappings,
                                        ambiguous.accountId(), ambiguous.portfolioId(),
                                        List.of(new CsvIdentifierSelection(2, selectedId))));

        assertThat(selected.identifierFindings()).singleElement()
                        .satisfies(value -> assertThat(value.status()).isEqualTo("SELECTED")); //$NON-NLS-1$
        assertThat(selected.errors()).as("global preview errors").isEmpty();
        assertThat(selected.items()).allSatisfy(item -> assertThat(item.messages()).isEmpty());
        assertThat(selected.errorCount()).isZero();
        assertThat(selected.items()).singleElement()
                        .satisfies(item -> assertThat(item.securityName()).contains("LU0490618542")); //$NON-NLS-1$
        service.cancel(DOCUMENT_ID, selected.importSessionId());
    }

    @Test
    void keepsTextIdentifiersOnOrdinaryCashBookingsAsCorrelationEvidenceOnly()
    {
        String csv = "Date;Type;Value;Currency;Note\n" //$NON-NLS-1$
                        + "2026-08-04;DEPOSIT;5;EUR;Sparplan WPKNR: ETF151 ISIN: IE0003XJA0J9\n"; //$NON-NLS-1$
        CsvImportPreview preview = map(service.upload(DOCUMENT_ID, upload("cash-reference.csv", csv)), //$NON-NLS-1$
                        "account-transaction", //$NON-NLS-1$
                        Map.of("Date", "date", "Type", "type", "Value", "value", "Currency", "currency", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$ //$NON-NLS-7$ //$NON-NLS-8$
                                        "Note", "note"), //$NON-NLS-1$ //$NON-NLS-2$
                        account.getUUID(), null);

        assertThat(preview.identifierFindings()).singleElement();
        assertThat(preview.items()).singleElement().satisfies(item -> {
            assertThat(item.securityAction()).isEqualTo("NONE"); //$NON-NLS-1$
            assertThat(item.securityName()).isNull();
        });
        service.cancel(DOCUMENT_ID, preview.importSessionId());
    }

    @Test
    void requiresBatchCorrelationForNegativeSecurityCashBookingWithoutShares()
    {
        String csv = "Date;Type;Value;Currency;Note\n" //$NON-NLS-1$
                        + "2026-08-04;REMOVAL;-100;EUR;WPKNR: ETF151 ISIN: IE0003XJA0J9\n"; //$NON-NLS-1$
        CsvImportPreview preview = map(service.upload(DOCUMENT_ID, upload("cash-security-booking.csv", csv)), //$NON-NLS-1$
                        "account-transaction", //$NON-NLS-1$
                        Map.of("Date", "date", "Type", "type", "Value", "value", "Currency", "currency", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$ //$NON-NLS-7$ //$NON-NLS-8$
                                        "Note", "note"), //$NON-NLS-1$ //$NON-NLS-2$
                        account.getUUID(), null);

        assertThat(preview.identifierFindings()).singleElement()
                        .satisfies(value -> assertThat(value.executionCorrelationRequired()).isTrue());
        assertThat(preview.items()).singleElement().satisfies(item -> {
            assertThat(item.status()).isEqualTo("ERROR"); //$NON-NLS-1$
            assertThat(item.messages()).anyMatch(message -> message.contains("Shares are missing")); //$NON-NLS-1$
        });
        assertThat(preview.errorCount()).isGreaterThan(0);
        assertThat(preview.automaticAnalysis().coverage().unresolved()).isOne();
        service.cancel(DOCUMENT_ID, preview.importSessionId());
    }

    @Test
    void treatsDifferentStructuredAndEmbeddedIdentifiersAsAmbiguous()
    {
        String csv = "Date;Type;Value;Currency;ISIN;Note\n" //$NON-NLS-1$
                        + "2026-08-04;DIVIDEND;5;EUR;US0378331005;WKN: DBX0F2 ISIN: LU0490618542\n"; //$NON-NLS-1$
        CsvImportPreview preview = map(service.upload(DOCUMENT_ID, upload("identifier-conflict.csv", csv)), //$NON-NLS-1$
                        "account-transaction", //$NON-NLS-1$
                        Map.of("Date", "date", "Type", "type", "Value", "value", "Currency", "currency", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$ //$NON-NLS-7$ //$NON-NLS-8$
                                        "ISIN", "isin", "Note", "note"), //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
                        account.getUUID(), null);

        assertThat(preview.identifierFindings()).singleElement().satisfies(finding -> {
            assertThat(finding.status()).isEqualTo("AMBIGUOUS"); //$NON-NLS-1$
            assertThat(finding.candidates()).hasSize(2);
        });
        assertThat(preview.errorCount()).isGreaterThan(0);
        service.cancel(DOCUMENT_ID, preview.importSessionId());
    }

    @Test
    void supportsRepresentativeSellDividendAndWithdrawalNames()
    {
        var security = new Security("Example", "US0378331005", "EXM", null); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        security.setCurrencyCode("EUR"); //$NON-NLS-1$
        client.addSecurity(security);

        CsvImportPreview sell = map(service.upload(DOCUMENT_ID,
                        upload("sell.csv", "Date,Type,Value,Currency,Shares,ISIN\n2026-08-05,SELL,40,EUR,1,US0378331005\n")), //$NON-NLS-1$ //$NON-NLS-2$
                        "account-transaction", //$NON-NLS-1$
                        Map.of("Date", "date", "Type", "type", "Value", "value", "Currency", "currency", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$ //$NON-NLS-7$ //$NON-NLS-8$
                                        "Shares", "shares", "ISIN", "isin"), //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
                        account.getUUID(), portfolio.getUUID());
        assertThat(sell.errorCount()).isZero();
        assertThat(service.confirm(DOCUMENT_ID, sell.importSessionId()).imported()).isOne();

        CsvImportPreview dividend = map(service.upload(DOCUMENT_ID,
                        upload("dividend.csv", "Date,Type,Value,Currency,ISIN\n2026-08-04,DIVIDEND,5,EUR,US0378331005\n")), //$NON-NLS-1$ //$NON-NLS-2$
                        "account-transaction", //$NON-NLS-1$
                        Map.of("Date", "date", "Type", "type", "Value", "value", "Currency", "currency", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$ //$NON-NLS-7$ //$NON-NLS-8$
                                        "ISIN", "isin"), //$NON-NLS-1$ //$NON-NLS-2$
                        account.getUUID(), null);
        assertThat(dividend.errorCount()).isZero();
        assertThat(service.confirm(DOCUMENT_ID, dividend.importSessionId()).imported()).isOne();

        CsvImportPreview withdrawal = map(service.upload(DOCUMENT_ID,
                        upload("withdrawal.csv", "Date,Type,Value,Currency\n2026-08-03,WITHDRAWAL,3,EUR\n")), //$NON-NLS-1$ //$NON-NLS-2$
                        "account-transaction", //$NON-NLS-1$
                        Map.of("Date", "date", "Type", "type", "Value", "value", "Currency", "currency"), //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$ //$NON-NLS-7$ //$NON-NLS-8$
                        account.getUUID(), null);
        assertThat(withdrawal.errorCount()).isZero();
        assertThat(service.confirm(DOCUMENT_ID, withdrawal.importSessionId()).imported()).isOne();
    }

    @Test
    void cancellationIsolationExpiryAndBlockingErrorsAreSafe()
    {
        String csv = "Date;Type;Value;Currency\n2026-08-06;Withdrawal;10;EUR\n"; //$NON-NLS-1$
        CsvImportPreview cancelled = service.upload(DOCUMENT_ID, upload("cancel.csv", csv)); //$NON-NLS-1$
        service.cancel(DOCUMENT_ID, cancelled.importSessionId());
        assertThatThrownBy(() -> service.confirm(DOCUMENT_ID, cancelled.importSessionId()))
                        .isInstanceOf(CsvImportException.class);
        assertThat(account.getTransactions()).isEmpty();

        CsvImportPreview session = service.upload(DOCUMENT_ID, upload("isolation.csv", csv)); //$NON-NLS-1$
        assertThatThrownBy(() -> service.cancel("other-document", session.importSessionId())) //$NON-NLS-1$
                        .isInstanceOf(CsvImportException.class);
        service.cancel(DOCUMENT_ID, session.importSessionId());

        CsvImportPreview blocked = service.upload(DOCUMENT_ID, upload("blocked.csv", csv)); //$NON-NLS-1$
        assertThat(blocked.errorCount()).isPositive();
        assertThatThrownBy(() -> service.confirm(DOCUMENT_ID, blocked.importSessionId()))
                        .isInstanceOf(CsvImportException.class);
        service.cancel(DOCUMENT_ID, blocked.importSessionId());

        var expiring = new CsvImportService(documents, Clock.fixed(Instant.parse("2026-08-10T12:00:00Z"), //$NON-NLS-1$
                        ZoneOffset.UTC), Duration.ZERO);
        CsvImportPreview expired = expiring.upload(DOCUMENT_ID, upload("expired.csv", csv)); //$NON-NLS-1$
        assertThatThrownBy(() -> expiring.cancel(DOCUMENT_ID, expired.importSessionId()))
                        .isInstanceOf(CsvImportException.class);
    }

    @Test
    void rejectsNullByteInputAndInconsistentRows()
    {
        assertThatThrownBy(() -> service.upload(DOCUMENT_ID,
                        new MockMultipartFile("file", "bad.csv", "text/csv", new byte[] { 'D', 'a', 0, 't', 'e' }))) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
                                        .isInstanceOf(CsvImportException.class)
                                        .hasMessageContaining("control characters"); //$NON-NLS-1$

        CsvImportPreview preview = service.upload(DOCUMENT_ID,
                        upload("uneven.csv", "Date,Type,Value\n2026-08-09,Deposit\n")); //$NON-NLS-1$ //$NON-NLS-2$
        assertThat(preview.errors()).anyMatch(message -> message.contains("inconsistent")); //$NON-NLS-1$
        service.cancel(DOCUMENT_ID, preview.importSessionId());
    }

    @Test
    void detectsUtf8AndBomWithoutDoubleDecoding()
    {
        String plain = "Buchungstag;Empfänger;Umsatz\n2026-08-09;Müller;12,34\n"; //$NON-NLS-1$
        CsvImportPreview utf8 = service.upload(DOCUMENT_ID, upload("utf8.csv", plain)); //$NON-NLS-1$
        assertThat(utf8.sourceEncoding()).isEqualTo("UTF-8"); //$NON-NLS-1$
        assertThat(utf8.sourceColumns()).extracting(column -> column.header())
                        .containsExactly("Buchungstag", "Empfänger", "Umsatz"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertThat(utf8.sourceColumns().get(1).samples()).containsExactly("Müller"); //$NON-NLS-1$
        service.cancel(DOCUMENT_ID, utf8.importSessionId());

        byte[] bom = new byte[] { (byte) 0xef, (byte) 0xbb, (byte) 0xbf };
        byte[] withBom = new byte[bom.length + plain.getBytes(StandardCharsets.UTF_8).length];
        System.arraycopy(bom, 0, withBom, 0, bom.length);
        System.arraycopy(plain.getBytes(StandardCharsets.UTF_8), 0, withBom, bom.length,
                        plain.getBytes(StandardCharsets.UTF_8).length);
        CsvImportPreview bomPreview = service.upload(DOCUMENT_ID, upload("bom.csv", withBom)); //$NON-NLS-1$
        assertThat(bomPreview.sourceEncoding()).isEqualTo("UTF-8 (BOM)"); //$NON-NLS-1$
        assertThat(bomPreview.sourceColumns()).extracting(column -> column.header())
                        .containsExactly("Buchungstag", "Empfänger", "Umsatz"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        service.cancel(DOCUMENT_ID, bomPreview.importSessionId());
    }

    @Test
    void decodesWindows1252PreservingSemicolonsAndQuotedFields()
    {
        String csv = "Buchungstag;Empfänger;Umsatz\n" //$NON-NLS-1$
                        + "06.08.2026;\"Übertrag / Überweisung; Müller\";12,34\n"; //$NON-NLS-1$
        byte[] bytes = csv.getBytes(Charset.forName("windows-1252")); //$NON-NLS-1$
        CsvImportPreview preview = service.upload(DOCUMENT_ID, upload("cp1252.csv", bytes)); //$NON-NLS-1$

        assertThat(preview.sourceEncoding()).isEqualTo("Windows-1252"); //$NON-NLS-1$
        assertThat(preview.delimiter()).isEqualTo(";"); //$NON-NLS-1$
        assertThat(preview.sourceColumns()).extracting(column -> column.header())
                        .containsExactly("Buchungstag", "Empfänger", "Umsatz"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertThat(preview.sourceColumns().get(1).samples()).containsExactly("Übertrag / Überweisung; Müller"); //$NON-NLS-1$
        service.cancel(DOCUMENT_ID, preview.importSessionId());
    }

    @Test
    void fallsBackToIso8859ForBytesUndefinedInWindows1252()
    {
        String csv = "Buchungstag;Betrag;Notiz\n06.08.2026;12,34;n" //$NON-NLS-1$
                        + (char) 0x81 + "ote\n"; //$NON-NLS-1$
        byte[] bytes = csv.getBytes(Charset.forName("ISO-8859-1")); //$NON-NLS-1$
        CsvImportPreview preview = service.upload(DOCUMENT_ID, upload("latin1.csv", bytes)); //$NON-NLS-1$

        assertThat(preview.sourceEncoding()).isEqualTo("ISO-8859-1"); //$NON-NLS-1$
        assertThat(preview.sourceColumns()).extracting(column -> column.header())
                        .containsExactly("Buchungstag", "Betrag", "Notiz"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        service.cancel(DOCUMENT_ID, preview.importSessionId());
    }

    @Test
    void openingBalancesAreCanonicalOptionalAndRespectEffectiveDate()
    {
        Client working = new Client();
        var openings = new java.util.ArrayList<ApiDtos.CsvOpeningBalance>();
        Account positive = CsvImportService.addAccount(working,
                        new ApiDtos.CsvCreateAccountRequest("Positive", "EUR", new BigDecimal("1000.00"), //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                                        java.time.LocalDate.of(2025, 3, 14)), openings);
        Account negative = CsvImportService.addAccount(working,
                        new ApiDtos.CsvCreateAccountRequest("Overdraft", "EUR", new BigDecimal("-250.00"), //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                                        java.time.LocalDate.of(2025, 3, 14)), openings);
        Account zero = CsvImportService.addAccount(working,
                        new ApiDtos.CsvCreateAccountRequest("Zero", "EUR", BigDecimal.ZERO, null), openings); //$NON-NLS-1$ //$NON-NLS-2$

        assertThat(positive.getTransactions()).isEmpty();
        assertThat(openings).hasSize(2); // preview-only proposals are not duplicate/transfer candidates
        CsvImportService.applyOpeningBalances(working, openings);
        assertThat(positive.getCurrentAmount(java.time.LocalDate.of(2025, 3, 13).atTime(23, 59))).isZero();
        assertThat(positive.getCurrentAmount(java.time.LocalDate.of(2025, 3, 14).atTime(23, 59)))
                        .isEqualTo(100_000L);
        assertThat(positive.getTransactions().getFirst().getType()).isEqualTo(AccountTransaction.Type.DEPOSIT);
        assertThat(negative.getTransactions().getFirst().getType()).isEqualTo(AccountTransaction.Type.REMOVAL);
        assertThat(negative.getTransactions().getFirst().getAmount()).isEqualTo(25_000L);
        assertThat(zero.getTransactions()).isEmpty();
        assertThat(positive.getTransactions().getFirst().getSource())
                        .isEqualTo(CsvImportService.OPENING_BALANCE_SOURCE);
    }

    @ParameterizedTest
    @EnumSource(CsvAmountSemantics.class)
    void preservesPurchaseCostAndAttachedChargesForBothAmountConventions(CsvAmountSemantics semantics)
    {
        boolean booked = semantics == CsvAmountSemantics.AMOUNT_IS_FINAL;
        String csv = "Date;Type;Value;Currency;Shares;ISIN;Fees;Taxes\n"
                        + "2026-08-01;BUY;" + (booked ? "-103.00" : "-100.00") + ";EUR;1;US0378331005;-1.00;-2.00\n"
                        + "2026-08-02;SELL;" + (booked ? "97.00" : "100.00") + ";EUR;1;US0378331005;1.00;2.00\n"
                        + "2026-08-03;DIVIDEND;" + (booked ? "8.00" : "10.00") + ";EUR;1;US0378331005;;-2.00\n";
        CsvImportPreview uploaded = service.upload(DOCUMENT_ID, upload("gross.csv", csv)); //$NON-NLS-1$
        List<CsvColumnMapping> mappings = uploaded.sourceColumns().stream().map(column -> {
            String target = switch (column.header())
            {
                case "Date" -> "date"; //$NON-NLS-1$ //$NON-NLS-2$
                case "Type" -> "type"; //$NON-NLS-1$ //$NON-NLS-2$
                case "Value" -> "value"; //$NON-NLS-1$ //$NON-NLS-2$
                case "Currency" -> "currency"; //$NON-NLS-1$ //$NON-NLS-2$
                case "Shares" -> "shares"; //$NON-NLS-1$ //$NON-NLS-2$
                case "ISIN" -> "isin"; //$NON-NLS-1$ //$NON-NLS-2$
                case "Fees" -> "fees"; //$NON-NLS-1$ //$NON-NLS-2$
                case "Taxes" -> "taxes"; //$NON-NLS-1$ //$NON-NLS-2$
                default -> null;
            };
            return new CsvColumnMapping(column.columnIndex(), target,
                            List.of("value", "shares", "fees", "taxes").contains(target) ? "." : null, //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$
                            List.of());
        }).toList();

        CsvImportPreview preview = service.updateMapping(DOCUMENT_ID, uploaded.importSessionId(),
                        new CsvMappingRequest("transaction", ";", BigDecimal.ZERO, BigDecimal.ZERO, mappings, //$NON-NLS-1$ //$NON-NLS-2$
                                        account.getUUID(), portfolio.getUUID(), null,
                                        semantics));

        assertThat(preview.errorCount()).as("errors=%s", preview.errors()).isZero();
        assertThat(preview.items()).extracting(item -> item.transactionType()).containsExactly("BUY", "SELL", "DIVIDEND");
        assertThat(preview.items()).extracting(item -> item.amount().amount())
                        .containsExactly(new BigDecimal("103.00"), new BigDecimal("97.00"), new BigDecimal("8.00"));
        assertThat(service.confirm(DOCUMENT_ID, preview.importSessionId()).imported()).isEqualTo(3);
        assertThat(portfolio.getTransactions()).hasSize(2);
        var purchase = portfolio.getTransactions().getFirst();
        assertThat(purchase.getMonetaryAmount()).isEqualTo(Money.of("EUR", 10300));
        assertThat(purchase.getGrossValue()).isEqualTo(Money.of("EUR", 10000));
        assertThat(purchase.getUnitSum(name.abuchen.portfolio.model.Transaction.Unit.Type.FEE))
                        .isEqualTo(Money.of("EUR", 100));
        assertThat(purchase.getUnitSum(name.abuchen.portfolio.model.Transaction.Unit.Type.TAX))
                        .isEqualTo(Money.of("EUR", 200));
        assertThat(account.getTransactions()).hasSize(3);
    }

    @ParameterizedTest
    @EnumSource(CsvAmountSemantics.class)
    void importsDividendWithEmbeddedChargesAsOneNativeTransaction(CsvAmountSemantics semantics)
    {
        String amount = semantics == CsvAmountSemantics.AMOUNT_IS_FINAL ? "7.00" : "10.00";
        String csv = "Date;Type;Value;Currency;ISIN;Fees;Taxes\n"
                        + "2026-08-03;DIVIDEND;" + amount + ";EUR;US0378331005;-1.00;-2.00\n";
        var uploaded = service.upload(DOCUMENT_ID, upload("dividend-tax.csv", csv));
        var fields = Map.of("Date", "date", "Type", "type", "Value", "value", "Currency", "currency",
                        "ISIN", "isin", "Fees", "fees", "Taxes", "taxes");
        var mappings = uploaded.sourceColumns().stream().map(column -> new CsvColumnMapping(column.columnIndex(),
                        fields.get(column.header()), List.of("Value", "Fees", "Taxes").contains(column.header()) ? "." : null,
                        List.of())).toList();
        var preview = service.updateMapping(DOCUMENT_ID, uploaded.importSessionId(),
                        new CsvMappingRequest("transaction", ";", BigDecimal.ZERO, BigDecimal.ZERO, mappings,
                                        account.getUUID(), portfolio.getUUID(), null, semantics));

        assertThat(preview.errors()).isEmpty();
        assertThat(preview.items()).singleElement().satisfies(item -> {
            assertThat(item.transactionType()).isEqualTo("DIVIDEND");
            assertThat(item.sourceRow()).isEqualTo(2);
            assertThat(item.amount().amount()).isEqualByComparingTo("7.00");
            assertThat(item.taxes().amount()).isEqualByComparingTo("2.00");
            assertThat(item.fees().amount()).isEqualByComparingTo("1.00");
        });
        assertThat(service.confirm(DOCUMENT_ID, preview.importSessionId()).imported()).isOne();
        assertThat(account.getTransactions()).singleElement().satisfies(transaction -> {
            assertThat(transaction.getType()).isEqualTo(AccountTransaction.Type.DIVIDENDS);
            assertThat(transaction.getAmount()).isEqualTo(700);
            assertThat(transaction.getGrossValue()).isEqualTo(Money.of("EUR", 1000));
            assertThat(transaction.getUnitSum(name.abuchen.portfolio.model.Transaction.Unit.Type.TAX))
                            .isEqualTo(Money.of("EUR", 200));
            assertThat(transaction.getUnitSum(name.abuchen.portfolio.model.Transaction.Unit.Type.FEE))
                            .isEqualTo(Money.of("EUR", 100));
        });
        var repeated = service.upload(DOCUMENT_ID, upload("dividend-tax.csv", csv));
        var duplicate = service.updateMapping(DOCUMENT_ID, repeated.importSessionId(),
                        new CsvMappingRequest("transaction", ";", BigDecimal.ZERO, BigDecimal.ZERO, mappings,
                                        account.getUUID(), portfolio.getUUID(), null, semantics));
        assertThat(duplicate.duplicateCount()).isOne();
    }

    @Test
    void reportsGrossSaleWithChargesExceedingProceeds()
    {
        String csv = "Date;Type;Value;Currency;Shares;ISIN;Fees\n" //$NON-NLS-1$
                        + "2026-08-21;SELL;0.01;EUR;1;US0378331005;-1.00\n"; //$NON-NLS-1$
        CsvImportPreview uploaded = service.upload(DOCUMENT_ID, upload("oversize-fee.csv", csv)); //$NON-NLS-1$
        List<CsvColumnMapping> mappings = uploaded.sourceColumns().stream().map(column -> {
            String target = Map.of("Date", "date", "Type", "type", "Value", "value", "Currency", "currency", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$ //$NON-NLS-7$ //$NON-NLS-8$
                            "Shares", "shares", "ISIN", "isin", "Fees", "fees").get(column.header()); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$
            return new CsvColumnMapping(column.columnIndex(), target,
                            List.of("value", "shares", "fees").contains(target) ? "." : null, List.of()); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        }).toList();
        CsvImportPreview preview = service.updateMapping(DOCUMENT_ID, uploaded.importSessionId(),
                        new CsvMappingRequest("transaction", ";", BigDecimal.ZERO, BigDecimal.ZERO, mappings, //$NON-NLS-1$ //$NON-NLS-2$
                                        account.getUUID(), portfolio.getUUID(), null,
                                        CsvAmountSemantics.AMOUNT_EXCLUDES_CHARGES));

        assertThat(preview.errorCount()).isPositive();
        assertThat(preview.items()).singleElement().satisfies(item ->
                        assertThat(item.messages()).contains("Charges exceed the gross credit amount"));
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource(delimiter = '|', value = {"-0.42 | 1.28", "0,42- | 1,28"})
    @SuppressWarnings("nls")
    void consumesSignedTaxComponentAsTheStandaloneBooking(String debit, String credit)
    {
        String content = """
                        Currency;Tax;Booking date;Transaction type;Amount
                        EUR;%s;2026-08-20;Tax adjustment;0
                        EUR;%s;2026-08-21;Tax adjustment;0
                        """.formatted(debit, credit);
        var preview = service.upload(DOCUMENT_ID, upload("cash-export.csv", content));
        assertThat(preview.errors()).isEmpty();
        assertThat(preview.items()).extracting(item -> item.transactionType()).containsExactly("TAXES", "TAX_REFUND");
        assertThat(preview.items()).extracting(item -> item.amount().amount())
                        .containsExactly(new BigDecimal("0.42"), new BigDecimal("1.28"));
        assertThat(preview.items()).allSatisfy(item -> assertThat(item.taxes().amount()).isZero());
        service.confirm(DOCUMENT_ID, preview.importSessionId());
        assertThat(account.getTransactions()).extracting(AccountTransaction::getAmount).containsExactly(42L, 128L);
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {
                    "instrument_type;instrument_name;instrument_isin", "asset_class;name;symbol" })
    void offersUpstreamTradeRepublicWithoutTakingOverGenericCsv(String instrumentHeaders)
    {
        String csv = "datetime;date;account_type;category;type;" + instrumentHeaders
                        + ";shares;price;amount;fee;tax;currency;original_amount;original_currency;fx_rate;description;transaction_id\n"
                        + "2026-07-16T08:12:41.232Z;2026-07-16;DEFAULT;TRADING;BUY;FUND;World Fund;LU1829220133;4;425.35;-1701.40;-1.00;;EUR;;;;Buy fund;62458d93-3b2b-48d6-9750-b8c2e96621fc\n" //$NON-NLS-1$
                        + "2026-08-13T08:20:06.390201Z;2026-08-13;DEFAULT;CASH;DIVIDEND;STOCK;Apple;US0378331005;74.403626;;17.40;;-3.74;EUR;20.09;USD;0.866176;Apple dividend;019ffa35-0476-7f60-aebb-89d5a6291c21\n" //$NON-NLS-1$
                        + "2026-08-21T11:04:11.428Z;2026-08-21;DEFAULT;TRADING;SELL;DERIVATIVE;Certificate;DE000VH7RHK8;-1;0.001;0.01;-1.00;;EUR;;;;Sell certificate;dace34bc-c24a-4c0a-884c-8d96c9bc8e9e\n"; //$NON-NLS-1$
        CsvImportPreview uploaded = service.upload(DOCUMENT_ID, upload("trade-republic.csv", csv)); //$NON-NLS-1$
        assertThat(uploaded.importType()).isEqualTo("transaction");
        assertThat(uploaded.modes()).anySatisfy(mode -> {
            assertThat(mode.code()).isEqualTo("trade-republic");
            assertThat(mode.fixedMapping()).isTrue();
        });

        CsvImportPreview preview = service.updateMapping(DOCUMENT_ID, uploaded.importSessionId(),
                        new CsvMappingRequest("trade-republic", ";", BigDecimal.ZERO, BigDecimal.ZERO, List.of(),
                                        account.getUUID(), portfolio.getUUID(), null, null));

        assertThat(preview.errorCount()).as("errors=%s", preview.errors()).isZero();
        assertThat(preview.sourceColumns()).isEmpty();
        assertThat(preview.items()).extracting(item -> item.transactionType())
                        .containsExactly("BUY", "DIVIDEND", "SELL", "FEES");
        assertThat(preview.items().getFirst().amount().amount()).isEqualByComparingTo("1702.40");
        assertThat(preview.items().getFirst().fees().amount()).isEqualByComparingTo("1.00");
        assertThat(preview.items().getFirst().sourceRow()).isZero();

        var generic = service.updateMapping(DOCUMENT_ID, uploaded.importSessionId(),
                        new CsvMappingRequest("transaction", ";", BigDecimal.ZERO, BigDecimal.ZERO, List.of(),
                                        account.getUUID(), portfolio.getUUID(), null, null));
        assertThat(generic.importType()).isEqualTo("transaction");
        assertThat(generic.sourceColumns()).isNotEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = { "UTF-8", "windows-1250" })
    void originalXtbFormatUsesTheUploadedFilenameAndEncoding(String encoding, @TempDir Path directory) throws Exception
    {
        String name = "EUR_account_sample.csv";
        var sample = getClass().getResource("/name/abuchen/portfolio/datatransfer/xtb/" + name);
        var source = directory.resolve(name);
        String note = "Vklad odměny za pozvání přátel";
        String text = Files.readString(Path.of(sample.toURI())).replace("Deposit;My Trades", note + ";My Trades");
        Files.writeString(source, text, Charset.forName(encoding));
        var uploaded = service.upload(DOCUMENT_ID,
                        new MockMultipartFile("file", name, "text/csv", Files.readAllBytes(source)));
        assertThat(uploaded.importType()).isEqualTo("transaction");

        var fixed = service.updateMapping(DOCUMENT_ID, uploaded.importSessionId(),
                        new CsvMappingRequest("xtb", null, null, null, List.of(),
                                        account.getUUID(), portfolio.getUUID(), null, null));
        assertThat(fixed.errors()).isEmpty();

        var errors = new java.util.ArrayList<Exception>();
        var referenceClient = new Client();
        var extractor = new name.abuchen.portfolio.datatransfer.xtb.XTBCSVExtractor(referenceClient);
        var core = extractor.extract(new name.abuchen.portfolio.datatransfer.SecurityCache(referenceClient),
                        new name.abuchen.portfolio.datatransfer.Extractor.InputFile(source.toFile()), errors);
        assertThat(errors).isEmpty();
        assertThat(fixed.items()).extracting(item -> item.amount().amount())
                        .containsExactlyElementsOf(core.stream()
                                        .filter(item -> item.getAmount() != null)
                                        .map(item -> PortfolioService.moneyValue(item.getAmount()).amount()).toList());
        assertThat(fixed.items()).allMatch(item -> item.sourceRow() == 0);
        assertThat(service.confirm(DOCUMENT_ID, uploaded.importSessionId()).imported()).isEqualTo(fixed.items().size());
        assertThat(account.getTransactions()).anySatisfy(transaction -> assertThat(transaction.getNote()).contains(note));
    }

    @Test
    void preservesSourceRowsInLargeCsvWithBlankAndMultilineRecords()
    {
        int records = 2048;
        var csv = new StringBuilder("Date;Type;Value;Currency;Note\n");
        for (int i = 1; i <= records; i++)
        {
            if (i % 8 == 0)
                csv.append('\n');
            csv.append("2026-08-01;DEPOSIT;").append(i).append(".00;EUR;\"Line one\nLine two\"\n");
        }

        var preview = service.upload(DOCUMENT_ID, upload("many-rows.csv", csv.toString()));
        assertThat(preview.items()).hasSize(records);
        assertThat(preview.items().getFirst().sourceRow()).isEqualTo(2);
        assertThat(preview.items().getLast().sourceRow()).isEqualTo(1 + records + records / 8);
    }

    private CsvImportPreview map(CsvImportPreview preview, String mode, Map<String, String> fields,
                    String accountId, String portfolioId)
    {
        List<CsvColumnMapping> mappings = preview.sourceColumns().stream()
                        .map(column -> new CsvColumnMapping(column.columnIndex(), fields.get(column.header()), null,
                                        List.of()))
                        .toList();
        return service.updateMapping(DOCUMENT_ID, preview.importSessionId(),
                        new CsvMappingRequest(mode, preview.delimiter(), BigDecimal.valueOf(preview.skipRows()), mappings, accountId,
                                        portfolioId));
    }

    private CsvImportPreview map(CsvImportPreview preview, int skipRows, String mode, Map<String, String> fields,
                    String accountId, String portfolioId)
    {
        List<CsvColumnMapping> mappings = preview.sourceColumns().stream()
                        .map(column -> new CsvColumnMapping(column.columnIndex(), fields.get(column.header()), null,
                                        List.of()))
                        .toList();
        return service.updateMapping(DOCUMENT_ID, preview.importSessionId(),
                        new CsvMappingRequest(mode, preview.delimiter(), BigDecimal.valueOf(skipRows), mappings,
                                        accountId, portfolioId));
    }

    private CsvImportPreview mapWithDecimal(CsvImportPreview preview, String decimalSeparator)
    {
        List<CsvColumnMapping> mappings = preview.sourceColumns().stream().map(column -> {
            String target = Map.of("Date", "date", "Type", "type", "Value", "value", "Currency", "currency") //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$ //$NON-NLS-7$ //$NON-NLS-8$
                            .get(column.header());
            return new CsvColumnMapping(column.columnIndex(), target,
                            "value".equals(target) ? decimalSeparator : null, List.of()); //$NON-NLS-1$
        }).toList();
        return service.updateMapping(DOCUMENT_ID, preview.importSessionId(),
                        new CsvMappingRequest("account-transaction", ";", BigDecimal.ZERO, mappings, //$NON-NLS-1$ //$NON-NLS-2$
                                        account.getUUID(), null));
    }

    private static MockMultipartFile upload(String name, String content)
    {
        return new MockMultipartFile("file", name, "text/csv", content.getBytes(StandardCharsets.UTF_8)); //$NON-NLS-1$ //$NON-NLS-2$
    }

    private static MockMultipartFile upload(String name, byte[] content)
    {
        return new MockMultipartFile("file", name, "text/csv", content); //$NON-NLS-1$ //$NON-NLS-2$
    }
}
