package name.abuchen.portfolio.headless;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.mock.web.MockMultipartFile;

import com.fasterxml.jackson.databind.ObjectMapper;

import name.abuchen.portfolio.headless.ApiDtos.CsvColumnMapping;
import name.abuchen.portfolio.headless.ApiDtos.CsvImportPreview;
import name.abuchen.portfolio.headless.ApiDtos.CsvMappingRequest;
import name.abuchen.portfolio.headless.ApiDtos.CsvTypeMapping;
import name.abuchen.portfolio.model.Account;
import name.abuchen.portfolio.model.AccountTransaction;
import name.abuchen.portfolio.model.Client;
import name.abuchen.portfolio.model.Portfolio;
import name.abuchen.portfolio.model.PortfolioTransaction;
import name.abuchen.portfolio.model.Security;
import name.abuchen.portfolio.money.Money;

class CsvUnifiedImportServiceTest
{
    private static final String DOCUMENT_ID = "document"; //$NON-NLS-1$

    @TempDir
    Path directory;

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
    void importsBuyAndDepositFromOneCsv()
    {
        var security = security("US0378331005");
        String csv = "Date;Type;Value;Currency;Shares;ISIN\n" //$NON-NLS-1$
                        + "2026-08-01;BUY;100.00;EUR;2;US0378331005\n" //$NON-NLS-1$
                        + "2026-08-02;DEPOSIT;50.00;EUR;;\n"; //$NON-NLS-1$

        CsvImportPreview preview = mapCsv(csv, fields(), defaults(), account.getUUID(), portfolio.getUUID());

        assertThat(preview.errors()).isEmpty();
        assertThat(preview.errorCount()).isZero();
        assertThat(preview.validItemCount()).isEqualTo(2);
        assertThat(preview.typeCounts()).containsEntry("BUY", 1).containsEntry("DEPOSIT", 1); //$NON-NLS-1$ //$NON-NLS-2$

        var result = service.confirm(DOCUMENT_ID, preview.importSessionId());
        assertThat(result.imported()).isEqualTo(2);
        assertThat(portfolio.getTransactions()).singleElement()
                        .satisfies(transaction -> assertThat(transaction.getType()).isEqualTo(PortfolioTransaction.Type.BUY));
        assertThat(account.getTransactions()).extracting(AccountTransaction::getType)
                        .contains(AccountTransaction.Type.DEPOSIT);
    }

    @Test
    void resolvesSellDividendAndTransferFromOneCsv()
    {
        var security = security("US0378331005");
        String csv = "Date;Type;Value;Currency;Shares;ISIN\n" //$NON-NLS-1$
                        + "2026-08-01;SELL;40.00;EUR;1;US0378331005\n" //$NON-NLS-1$
                        + "2026-08-02;DIVIDEND;5.00;EUR;;US0378331005\n" //$NON-NLS-1$
                        + "2026-08-03;TRANSFER_IN;10.00;EUR;;\n"; //$NON-NLS-1$

        CsvImportPreview preview = mapCsv(csv, fields(), defaults(), account.getUUID(), portfolio.getUUID());

        assertThat(preview.typeCounts()).containsEntry("SELL", 1).containsEntry("DIVIDEND", 1); //$NON-NLS-1$ //$NON-NLS-2$
        assertThat(preview.items()).hasSize(3);
        service.cancel(DOCUMENT_ID, preview.importSessionId());
    }

    @Test
    void mixedSecurityAndCashRowsImportInOneBatch()
    {
        var security = security("DE0007164600");
        String csv = "Date;Type;Value;Currency;Shares;ISIN\n" //$NON-NLS-1$
                        + "2026-08-01;BUY;100.00;EUR;1;DE0007164600\n" //$NON-NLS-1$
                        + "2026-08-02;DEPOSIT;25.00;EUR;;\n" //$NON-NLS-1$
                        + "2026-08-03;INTEREST;2.00;EUR;;\n" //$NON-NLS-1$
                        + "2026-08-04;DELIVERY_OUTBOUND;0;EUR;2;DE0007164600\n"; //$NON-NLS-1$

        CsvImportPreview preview = mapCsv(csv, fields(), defaults(), account.getUUID(), portfolio.getUUID());

        assertThat(preview.errors()).isEmpty();
        assertThat(preview.typeCounts()).containsEntry("BUY", 1).containsEntry("DEPOSIT", 1) //$NON-NLS-1$ //$NON-NLS-2$
                        .containsEntry("INTEREST", 1).containsEntry("DELIVERY_OUTBOUND", 1); //$NON-NLS-1$ //$NON-NLS-2$

        var result = service.confirm(DOCUMENT_ID, preview.importSessionId());
        assertThat(result.imported()).isEqualTo(4);
        assertThat(portfolio.getTransactions()).extracting(PortfolioTransaction::getType)
                        .containsExactlyInAnyOrder(PortfolioTransaction.Type.BUY, PortfolioTransaction.Type.DELIVERY_OUTBOUND);
        assertThat(account.getTransactions()).extracting(AccountTransaction::getType)
                        .contains(AccountTransaction.Type.DEPOSIT, AccountTransaction.Type.INTEREST);
    }

    @Test
    void regexMappingWorksAcrossAllTargetFamilies()
    {
        var security = security("DE0000000001");
        String csv = "Date;Type;Value;Currency;Shares;ISIN\n" //$NON-NLS-1$
                        + "2026-08-02;COMPENSATION;7.74;EUR;;DE0000000001\n" //$NON-NLS-1$
                        + "2026-08-03;TILG;8.60;EUR;;DE0000000001\n" //$NON-NLS-1$
                        + "2026-08-04;REDEMPTION;0;EUR;3;DE0000000001\n"; //$NON-NLS-1$

        Map<String, List<CsvTypeMapping>> typeMappings = new HashMap<>();
        typeMappings.put("type", List.of( //$NON-NLS-1$
                        new CsvTypeMapping("DEPOSIT", "Deposit", "COMPENSATION|TILG"), //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                        new CsvTypeMapping("DELIVERY_OUTBOUND", "Delivery (Outbound)", "REDEMPTION|WARRANT_EXERCISE"))); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$

        CsvImportPreview preview = mapCsv(csv, fields(), typeMappings, account.getUUID(), portfolio.getUUID());

        assertThat(preview.errors()).isEmpty();
        assertThat(preview.items()).hasSize(3);
        assertThat(preview.items()).extracting(item -> item.transactionType())
                        .containsExactly("DEPOSIT", "DEPOSIT", "DELIVERY_OUTBOUND"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$

        var result = service.confirm(DOCUMENT_ID, preview.importSessionId());
        assertThat(result.imported()).isEqualTo(3);
        assertThat(account.getTransactions()).extracting(AccountTransaction::getType)
                        .containsExactly(AccountTransaction.Type.DEPOSIT, AccountTransaction.Type.DEPOSIT);
        assertThat(account.getTransactions()).allSatisfy(transaction -> {
            assertThat(transaction.getShares()).isZero();
            assertThat(transaction.getSecurity()).isNull();
        });
    }

    @Test
    void buyValidationStillRequiresSecurityAndShares()
    {
        String csv = "Date;Type;Value;Currency;Shares\n2026-08-01;BUY;100.00;EUR;\n"; //$NON-NLS-1$
        CsvImportPreview preview = mapCsv(csv, fields(), defaults(), account.getUUID(), portfolio.getUUID());

        assertThat(preview.errorCount()).isGreaterThan(0);
        assertThat(preview.validItemCount()).isZero();
    }

    @Test
    void depositDoesNotRequireShares()
    {
        String csv = "Date;Type;Value;Currency\n2026-08-02;DEPOSIT;50.00;EUR\n"; //$NON-NLS-1$
        CsvImportPreview preview = mapCsv(csv, fields(), defaults(), account.getUUID(), null);

        assertThat(preview.errorCount()).isZero();
        assertThat(preview.validItemCount()).isOne();
        assertThat(service.confirm(DOCUMENT_ID, preview.importSessionId()).imported()).isOne();
        assertThat(account.getTransactions()).singleElement()
                        .satisfies(transaction -> assertThat(transaction.getShares()).isZero());
    }

    @Test
    void deliveryOutboundCreatesNoArtificialCashBooking()
    {
        var security = security("DE0007164600");
        String csv = "Date;Type;Value;Currency;Shares;ISIN\n" //$NON-NLS-1$
                        + "2026-08-03;DELIVERY_OUTBOUND;0;EUR;4;DE0007164600\n"; //$NON-NLS-1$
        CsvImportPreview preview = mapCsv(csv, fields(), defaults(), account.getUUID(), portfolio.getUUID());

        assertThat(preview.errorCount()).isZero();
        assertThat(service.confirm(DOCUMENT_ID, preview.importSessionId()).imported()).isOne();
        assertThat(portfolio.getTransactions()).singleElement()
                        .satisfies(transaction -> assertThat(transaction.getType())
                                        .isEqualTo(PortfolioTransaction.Type.DELIVERY_OUTBOUND));
        assertThat(account.getTransactions()).isEmpty();
    }

    @Test
    void cashRowsCreateNoPortfolioTransaction()
    {
        String csv = "Date;Type;Value;Currency\n2026-08-01;DEPOSIT;10.00;EUR\n2026-08-02;REMOVAL;5.00;EUR\n"; //$NON-NLS-1$
        CsvImportPreview preview = mapCsv(csv, fields(), defaults(), account.getUUID(), null);

        assertThat(preview.errorCount()).isZero();
        assertThat(service.confirm(DOCUMENT_ID, preview.importSessionId()).imported()).isEqualTo(2);
        assertThat(account.getTransactions()).hasSize(2);
        assertThat(portfolio.getTransactions()).isEmpty();
    }

    @Test
    void unmappedRowIsReportedClearly()
    {
        String csv = "Date;Type;Value;Currency\n2026-08-01;DEPOSIT;10.00;EUR\n2026-08-02;MYSTERY;5.00;EUR\n"; //$NON-NLS-1$
        CsvImportPreview preview = mapCsv(csv, fields(), defaults(), account.getUUID(), null);

        assertThat(preview.errorCount()).isGreaterThan(0);
        assertThat(preview.errors()).anyMatch(message -> message.contains("Unmapped transaction type") //$NON-NLS-1$
                        && message.contains("MYSTERY")); //$NON-NLS-1$
        assertThat(preview.validItemCount()).isEqualTo(1);
    }

    @Test
    void existingSingleFamilyCsvImportStillWorks()
    {
        String csv = "Date;Type;Value;Currency;Note\n2026-08-01;DEPOSIT;12,34;EUR;Salary\n"; //$NON-NLS-1$
        CsvImportPreview uploaded = service.upload(DOCUMENT_ID, upload(csv));
        List<CsvColumnMapping> mappings = uploaded.sourceColumns().stream().map(column -> {
            String target = Map.of("Date", "date", "Type", "type", "Value", "value", "Currency", "currency", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$
                            "Note", "note").get(column.header()); //$NON-NLS-1$ //$NON-NLS-2$
            return new CsvColumnMapping(column.columnIndex(), target,
                            "value".equals(target) ? "," : null, //$NON-NLS-1$ //$NON-NLS-2$
                            "type".equals(target) ? defaults().get("type") : List.of()); //$NON-NLS-1$ //$NON-NLS-2$
        }).toList();
        CsvImportPreview preview = service.updateMapping(DOCUMENT_ID, uploaded.importSessionId(),
                        new CsvMappingRequest("transaction", uploaded.delimiter(), //$NON-NLS-1$
                                        BigDecimal.valueOf(uploaded.skipRows()), mappings, account.getUUID(), null));

        assertThat(preview.errors()).isEmpty();
        assertThat(preview.items()).singleElement()
                        .satisfies(item -> assertThat(item.amount().amount()).isEqualByComparingTo("12.34")); //$NON-NLS-1$
        assertThat(service.confirm(DOCUMENT_ID, preview.importSessionId()).imported()).isOne();
    }

    @Test
    void duplicateHandlingRemainsUnchanged()
    {
        var security = security("US0378331005");
        String csv = "Date;Type;Value;Currency;Shares;ISIN\n2026-08-08;BUY;100;EUR;2;US0378331005\n"; //$NON-NLS-1$

        CsvImportPreview first = mapCsv(csv, fields(), defaults(), account.getUUID(), portfolio.getUUID());
        assertThat(service.confirm(DOCUMENT_ID, first.importSessionId()).imported()).isOne();

        CsvImportPreview duplicate = mapCsv(csv, fields(), defaults(), account.getUUID(), portfolio.getUUID());
        assertThat(duplicate.duplicateCount()).isOne();
        assertThat(service.confirm(DOCUMENT_ID, duplicate.importSessionId()).duplicates()).isOne();
    }

    @Test
    void tradeRepublicStyleMixedExportResolvesAllTargetTypes()
    {
        var security = security("US0378331005");
        String csv = "Date;Type;Value;Currency;Shares;ISIN\n" //$NON-NLS-1$
                        + "2026-08-01;BUY;100.00;EUR;2;US0378331005\n" //$NON-NLS-1$
                        + "2026-08-02;SELL;40.00;EUR;1;US0378331005\n" //$NON-NLS-1$
                        + "2026-08-03;REDEMPTION;0;EUR;3;US0378331005\n" //$NON-NLS-1$
                        + "2026-08-04;WARRANT_EXERCISE;0;EUR;1;US0378331005\n" //$NON-NLS-1$
                        + "2026-08-05;COMPENSATION;7.74;EUR;;US0378331005\n" //$NON-NLS-1$
                        + "2026-08-06;TILG;8.60;EUR;;US0378331005\n"; //$NON-NLS-1$

        Map<String, List<CsvTypeMapping>> typeMappings = new HashMap<>();
        typeMappings.put("type", List.of( //$NON-NLS-1$
                        new CsvTypeMapping("BUY", "Buy", "BUY"), //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                        new CsvTypeMapping("SELL", "Sell", "SELL"), //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                        new CsvTypeMapping("DELIVERY_OUTBOUND", "Delivery (Outbound)", "REDEMPTION|WARRANT_EXERCISE"), //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                        new CsvTypeMapping("DEPOSIT", "Deposit", "COMPENSATION|TILG"))); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$

        CsvImportPreview preview = mapCsv(csv, fields(), typeMappings, account.getUUID(), portfolio.getUUID());

        assertThat(preview.errors()).isEmpty();
        assertThat(preview.typeCounts()).containsEntry("BUY", 1).containsEntry("SELL", 1) //$NON-NLS-1$ //$NON-NLS-2$
                        .containsEntry("DELIVERY_OUTBOUND", 2).containsEntry("DEPOSIT", 2); //$NON-NLS-1$ //$NON-NLS-2$

        var result = service.confirm(DOCUMENT_ID, preview.importSessionId());
        assertThat(result.imported()).isEqualTo(6);
        assertThat(account.getTransactions()).filteredOn(transaction -> transaction.getType() == AccountTransaction.Type.DEPOSIT)
                        .hasSize(2);
        assertThat(portfolio.getTransactions()).filteredOn(transaction -> transaction.getType() == PortfolioTransaction.Type.DELIVERY_OUTBOUND)
                        .hasSize(2);
    }

    @Test
    void migratesOldAccountAndPortfolioProfiles() throws Exception
    {
        ObjectMapper mapper = new ObjectMapper().findAndRegisterModules();
        Path storageFile = directory.resolve("config/csv-import-profiles.json"); //$NON-NLS-1$
        Files.createDirectories(storageFile.getParent());
        Files.writeString(storageFile, oldStorage().replace("__ACCOUNT_ID__", account.getUUID()) //$NON-NLS-1$
                        .replace("__PORTFOLIO_ID__", portfolio.getUUID()), StandardCharsets.UTF_8);

        var properties = new PortfolioProperties(directory.toString(), null);
        var profiles = new CsvImportProfileService(properties, documents, service, mapper,
                        Clock.fixed(Instant.parse("2026-08-12T10:00:00Z"), ZoneOffset.UTC)); //$NON-NLS-1$

        var accountProfile = profiles.get(DOCUMENT_ID, "account-profile"); //$NON-NLS-1$
        var portfolioProfile = profiles.get(DOCUMENT_ID, "portfolio-profile"); //$NON-NLS-1$

        assertThat(accountProfile.importType()).isEqualTo("transaction"); //$NON-NLS-1$
        assertThat(portfolioProfile.importType()).isEqualTo("transaction"); //$NON-NLS-1$

        var accountTypes = typeTargets(accountProfile);
        assertThat(accountTypes).contains("TRANSFER_IN", "DEPOSIT", "REMOVAL"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertThat(accountTypes).doesNotContain("PORTFOLIO_TRANSFER_IN"); //$NON-NLS-1$

        var portfolioTypes = typeTargets(portfolioProfile);
        assertThat(portfolioTypes).contains("PORTFOLIO_TRANSFER_IN", "PORTFOLIO_TRANSFER_OUT", "BUY", "DELIVERY_OUTBOUND"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        assertThat(portfolioTypes).doesNotContain("TRANSFER_IN"); //$NON-NLS-1$

        // Old account profile still applies a simple deposit file.
        CsvImportPreview uploaded = service.upload(DOCUMENT_ID,
                        upload("Date;Type;Value;Currency\n2026-08-01;DEPOSIT;20.00;EUR\n")); //$NON-NLS-1$
        CsvImportPreview applied = service.applyProfile(DOCUMENT_ID, uploaded.importSessionId(), accountProfile);
        assertThat(applied.validItemCount()).isOne();
        assertThat(applied.items()).singleElement()
                        .satisfies(item -> assertThat(item.transactionType()).isEqualTo("DEPOSIT")); //$NON-NLS-1$
    }

    private static List<String> typeTargets(ApiDtos.CsvImportProfile profile)
    {
        return profile.columns().stream().filter(column -> "type".equals(column.targetField())) //$NON-NLS-1$
                        .flatMap(column -> column.typeMappings().stream()).map(CsvTypeMapping::targetType).toList();
    }

    private static String oldStorage()
    {
        return """
                        {"version":1,"profiles":[
                        {"id":"account-profile","documentId":"document","name":"Old account","importType":"account-transaction","skipRows":0,"skipTrailingRows":0,"delimiter":";","targetAccountId":"__ACCOUNT_ID__","targetPortfolioId":null,"columns":[{"sourceHeader":"Date","headerOccurrence":0,"targetField":"date","decimalSeparator":null,"typeMappings":[]},{"sourceHeader":"Type","headerOccurrence":0,"targetField":"type","decimalSeparator":null,"typeMappings":[{"targetType":"DEPOSIT","label":"Deposit","csvValue":"DEPOSIT"},{"targetType":"REMOVAL","label":"Removal","csvValue":"REMOVAL"},{"targetType":"TRANSFER_IN","label":"Transfer (Inbound)","csvValue":"TRANSFER_IN"}]},{"sourceHeader":"Value","headerOccurrence":0,"targetField":"value","decimalSeparator":".","typeMappings":[]},{"sourceHeader":"Currency","headerOccurrence":0,"targetField":"currency","decimalSeparator":null,"typeMappings":[]}],"expectedHeaders":["Date","Type","Value","Currency"],"expectedColumnCount":4,"fileNamePattern":null,"createdAt":"2026-08-12T10:00:00Z","updatedAt":"2026-08-12T10:00:00Z"},
                        {"id":"portfolio-profile","documentId":"document","name":"Old portfolio","importType":"portfolio-transaction","skipRows":0,"skipTrailingRows":0,"delimiter":";","targetAccountId":"__ACCOUNT_ID__","targetPortfolioId":"__PORTFOLIO_ID__","columns":[{"sourceHeader":"Date","headerOccurrence":0,"targetField":"date","decimalSeparator":null,"typeMappings":[]},{"sourceHeader":"Type","headerOccurrence":0,"targetField":"type","decimalSeparator":null,"typeMappings":[{"targetType":"BUY","label":"Buy","csvValue":"BUY"},{"targetType":"SELL","label":"Sell","csvValue":"SELL"},{"targetType":"TRANSFER_IN","label":"Transfer (Inbound)","csvValue":"TRANSFER_IN"},{"targetType":"TRANSFER_OUT","label":"Transfer (Outbound)","csvValue":"TRANSFER_OUT"},{"targetType":"DELIVERY_OUTBOUND","label":"Delivery (Outbound)","csvValue":"DELIVERY_OUTBOUND"}]},{"sourceHeader":"Value","headerOccurrence":0,"targetField":"value","decimalSeparator":".","typeMappings":[]},{"sourceHeader":"Currency","headerOccurrence":0,"targetField":"currency","decimalSeparator":null,"typeMappings":[]},{"sourceHeader":"Shares","headerOccurrence":0,"targetField":"shares","decimalSeparator":null,"typeMappings":[]},{"sourceHeader":"ISIN","headerOccurrence":0,"targetField":"isin","decimalSeparator":null,"typeMappings":[]}],"expectedHeaders":["Date","Type","Value","Currency","Shares","ISIN"],"expectedColumnCount":6,"fileNamePattern":null,"createdAt":"2026-08-12T10:00:00Z","updatedAt":"2026-08-12T10:00:00Z"}
                        ]}""";
    }

    private Security security(String isin)
    {
        var security = new Security("Example", isin, null, null); //$NON-NLS-1$
        security.setCurrencyCode("EUR"); //$NON-NLS-1$
        client.addSecurity(security);
        return security;
    }

    private CsvImportPreview map(CsvImportPreview preview, Map<String, String> fields,
                    Map<String, List<CsvTypeMapping>> typeMappings, String accountId, String portfolioId)
    {
        List<CsvColumnMapping> mappings = preview.sourceColumns().stream().map(column -> {
            String target = fields.get(column.header());
            return new CsvColumnMapping(column.columnIndex(), target,
                            "value".equals(target) ? "." : null, //$NON-NLS-1$ //$NON-NLS-2$
                            typeMappings.getOrDefault(target, List.of()));
        }).toList();
        return service.updateMapping(DOCUMENT_ID, preview.importSessionId(),
                        new CsvMappingRequest("transaction", preview.delimiter(), //$NON-NLS-1$
                                        BigDecimal.valueOf(preview.skipRows()), mappings, accountId, portfolioId));
    }

    private CsvImportPreview mapCsv(String csv, Map<String, String> fields,
                    Map<String, List<CsvTypeMapping>> typeMappings, String accountId, String portfolioId)
    {
        return map(service.upload(DOCUMENT_ID, upload(csv)), fields, typeMappings, accountId, portfolioId);
    }

    private static Map<String, String> fields()
    {
        Map<String, String> fields = new HashMap<>();
        fields.put("Date", "date"); //$NON-NLS-1$ //$NON-NLS-2$
        fields.put("Type", "type"); //$NON-NLS-1$ //$NON-NLS-2$
        fields.put("Value", "value"); //$NON-NLS-1$ //$NON-NLS-2$
        fields.put("Currency", "currency"); //$NON-NLS-1$ //$NON-NLS-2$
        fields.put("Shares", "shares"); //$NON-NLS-1$ //$NON-NLS-2$
        fields.put("ISIN", "isin"); //$NON-NLS-1$ //$NON-NLS-2$
        fields.put("Note", "note"); //$NON-NLS-1$ //$NON-NLS-2$
        return fields;
    }

    private static Map<String, List<CsvTypeMapping>> defaults()
    {
        Map<String, List<CsvTypeMapping>> mappings = new HashMap<>();
        mappings.put("type", List.of( //$NON-NLS-1$
                        new CsvTypeMapping("BUY", "Buy", "BUY"), //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                        new CsvTypeMapping("SELL", "Sell", "SELL"), //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                        new CsvTypeMapping("DELIVERY_INBOUND", "Delivery (Inbound)", "DELIVERY_INBOUND"), //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                        new CsvTypeMapping("DELIVERY_OUTBOUND", "Delivery (Outbound)", "DELIVERY_OUTBOUND"), //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                        new CsvTypeMapping("DEPOSIT", "Deposit", "DEPOSIT"), //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                        new CsvTypeMapping("REMOVAL", "Withdrawal", "REMOVAL"), //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                        new CsvTypeMapping("DIVIDENDS", "Dividend", "DIVIDEND"), //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                        new CsvTypeMapping("INTEREST", "Interest", "INTEREST"), //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                        new CsvTypeMapping("INTEREST_CHARGE", "Interest Charge", "INTEREST_CHARGE"), //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                        new CsvTypeMapping("FEES", "Fees", "FEES"), //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                        new CsvTypeMapping("FEES_REFUND", "Fees Refund", "FEES_REFUND"), //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                        new CsvTypeMapping("TAXES", "Taxes", "TAXES"), //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                        new CsvTypeMapping("TAX_REFUND", "Tax Refund", "TAX_REFUND"), //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                        new CsvTypeMapping("TRANSFER_IN", "Transfer (Inbound)", "TRANSFER_IN"), //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                        new CsvTypeMapping("TRANSFER_OUT", "Transfer (Outbound)", "TRANSFER_OUT"), //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                        new CsvTypeMapping("PORTFOLIO_TRANSFER_IN", "Transfer (Inbound)", "PORTFOLIO_TRANSFER_IN"), //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                        new CsvTypeMapping("PORTFOLIO_TRANSFER_OUT", "Transfer (Outbound)", "PORTFOLIO_TRANSFER_OUT"))); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        return mappings;
    }

    private MockMultipartFile upload(String content)
    {
        return new MockMultipartFile("file", "transactions.csv", "text/csv", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                        content.getBytes(StandardCharsets.UTF_8));
    }
}
