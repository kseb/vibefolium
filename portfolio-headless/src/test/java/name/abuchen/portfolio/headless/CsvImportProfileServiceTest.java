package name.abuchen.portfolio.headless;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.mock.web.MockMultipartFile;

import com.fasterxml.jackson.databind.ObjectMapper;

import name.abuchen.portfolio.headless.ApiDtos.CsvBatchAnalyzeRequest;
import name.abuchen.portfolio.headless.ApiDtos.CsvColumnMapping;
import name.abuchen.portfolio.headless.ApiDtos.CsvImportPreview;
import name.abuchen.portfolio.headless.ApiDtos.CsvProfileUpdateRequest;
import name.abuchen.portfolio.headless.ApiDtos.CsvTypeMapping;
import name.abuchen.portfolio.headless.ApiDtos.CsvMappingRequest;
import name.abuchen.portfolio.model.Account;
import name.abuchen.portfolio.model.Client;

class CsvImportProfileServiceTest
{
    private static final String DOCUMENT_ID = "document-one"; //$NON-NLS-1$

    @TempDir
    Path directory;

    private PortfolioDocumentService documents;
    private Client client;
    private Account account;
    private CsvImportService imports;
    private CsvImportProfileService profiles;
    private PortfolioProperties properties;
    private ObjectMapper mapper;

    @BeforeEach
    void setUp()
    {
        documents = mock(PortfolioDocumentService.class);
        client = new Client();
        client.setBaseCurrency("EUR"); //$NON-NLS-1$
        account = new Account("DKB Giro"); //$NON-NLS-1$
        account.setCurrencyCode("EUR"); //$NON-NLS-1$
        client.addAccount(account);
        when(documents.getClient(DOCUMENT_ID)).thenReturn(client);
        when(documents.getClient("document-two")).thenReturn(new Client()); //$NON-NLS-1$
        imports = new CsvImportService(documents);
        properties = new PortfolioProperties(directory.toString(), null);
        mapper = new ObjectMapper().findAndRegisterModules();
        profiles = new CsvImportProfileService(properties, documents, imports, mapper,
                        Clock.fixed(Instant.parse("2026-08-12T10:00:00Z"), ZoneOffset.UTC)); //$NON-NLS-1$
    }

    @Test
    void createsReloadsUpdatesRenamesAndDeletesStablePersistentProfile() throws Exception
    {
        CsvImportPreview preview = configured(upload("Date;Type;Value;Currency;Note\n" //$NON-NLS-1$
                        + "2026-08-01;DEPOSIT;450.00;EUR;Transfer\n")); //$NON-NLS-1$
        var created = profiles.createFromSession(DOCUMENT_ID, "DKB Giro", preview.importSessionId()); //$NON-NLS-1$

        assertThat(created.targetAccountId()).isEqualTo(account.getUUID());
        assertThat(created.skipRows()).isZero();
        assertThat(created.columns()).extracting(column -> column.sourceHeader())
                        .containsExactly("Date", "Type", "Value", "Currency", "Note"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$
        assertThat(created.expectedHeaders()).containsExactly("Date", "Type", "Value", "Currency", "Note"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$
        assertThat(created.expectedColumnCount()).isEqualTo(5);
        assertThat(profiles.storageFile()).isEqualTo(directory.resolve("config/csv-import-profiles.json")); //$NON-NLS-1$
        assertThat(created.amountSemantics()).isEqualTo(ApiDtos.CsvAmountSemantics.AMOUNT_IS_FINAL);
        assertThat(mapper.readTree(profiles.storageFile().toFile()).get("version").asInt()).isEqualTo(2); //$NON-NLS-1$
        try (var files = Files.list(profiles.storageFile().getParent()))
        {
            assertThat(files.filter(path -> path.getFileName().toString().startsWith(".csv-import-profiles-"))) //$NON-NLS-1$
                            .isEmpty();
        }

        var reloaded = new CsvImportProfileService(properties, documents, imports, mapper, Clock.systemUTC());
        assertThat(reloaded.list(DOCUMENT_ID)).singleElement().satisfies(profile -> {
            assertThat(profile.id()).isEqualTo(created.id());
            assertThat(profile.name()).isEqualTo("DKB Giro"); //$NON-NLS-1$
            assertThat(profile.columns()).hasSize(5);
        });

        var request = new CsvProfileUpdateRequest("DKB Main", created.importType(), //$NON-NLS-1$
                        ApiDtos.CsvAmountSemantics.AMOUNT_EXCLUDES_CHARGES, BigDecimal.valueOf(2),
                        BigDecimal.ZERO, created.delimiter(), created.targetAccountId(), null, created.columns(), null);
        var updated = reloaded.update(DOCUMENT_ID, created.id(), request);
        assertThat(updated.id()).isEqualTo(created.id());
        assertThat(updated.name()).isEqualTo("DKB Main"); //$NON-NLS-1$
        assertThat(updated.skipRows()).isEqualTo(2);
        assertThat(updated.amountSemantics()).isEqualTo(ApiDtos.CsvAmountSemantics.AMOUNT_EXCLUDES_CHARGES);
        assertThat(new CsvImportProfileService(properties, documents, imports, mapper, Clock.systemUTC())
                        .get(DOCUMENT_ID, created.id()).amountSemantics())
                                        .isEqualTo(ApiDtos.CsvAmountSemantics.AMOUNT_EXCLUDES_CHARGES);

        reloaded.delete(DOCUMENT_ID, created.id());
        assertThat(reloaded.list(DOCUMENT_ID)).isEmpty();
        assertThat(new CsvImportProfileService(properties, documents, imports, mapper, Clock.systemUTC())
                        .list(DOCUMENT_ID)).isEmpty();
    }

    @Test
    void appliesByExactHeaderIdentityAcrossReorderingAndReportsMissingColumns()
    {
        CsvImportPreview configured = configured(upload("Date;Type;Value;Currency;Note\n" //$NON-NLS-1$
                        + "2026-08-01;DEPOSIT;450.00;EUR;Transfer\n")); //$NON-NLS-1$
        var profile = profiles.createFromSession(DOCUMENT_ID, "Reusable", configured.importSessionId()); //$NON-NLS-1$

        CsvImportPreview reordered = upload("Note;Currency;Value;Type;Date\n" //$NON-NLS-1$
                        + "Transfer;EUR;450.00;DEPOSIT;2026-08-01\n"); //$NON-NLS-1$
        CsvImportPreview applied = imports.applyProfile(DOCUMENT_ID, reordered.importSessionId(), profile);
        assertThat(applied.errors()).isEmpty();
        assertThat(applied.validItemCount()).isOne();
        assertThat(applied.items()).singleElement().satisfies(item -> {
            assertThat(item.transactionType()).isEqualTo("DEPOSIT"); //$NON-NLS-1$
            assertThat(item.amount().amount()).isEqualByComparingTo("450.00"); //$NON-NLS-1$
            assertThat(item.accountId()).isEqualTo(account.getUUID());
        });

        CsvImportPreview changed = upload("Date;Type;Currency;Note\n" //$NON-NLS-1$
                        + "2026-08-01;DEPOSIT;EUR;Transfer\n"); //$NON-NLS-1$
        CsvImportPreview invalid = imports.applyProfile(DOCUMENT_ID, changed.importSessionId(), profile);
        assertThat(invalid.errors()).anyMatch(message -> message.contains("expects CSV column 'Value'")); //$NON-NLS-1$
        assertThat(invalid.errorCount()).isGreaterThan(0);
    }

    @Test
    void preservesMissingTargetsAndEnforcesDocumentAndNameIsolation() throws Exception
    {
        CsvImportPreview configured = configured(upload("Date;Type;Value;Currency;Note\n" //$NON-NLS-1$
                        + "2026-08-01;DEPOSIT;450.00;EUR;Transfer\n")); //$NON-NLS-1$
        var profile = profiles.createFromSession(DOCUMENT_ID, "Bank", configured.importSessionId()); //$NON-NLS-1$
        client.removeAccount(account);

        assertThat(profiles.get(DOCUMENT_ID, profile.id()).status()).isEqualTo("MISSING_ACCOUNT"); //$NON-NLS-1$
        assertThat(profiles.get(DOCUMENT_ID, profile.id()).targetAccountId()).isEqualTo(account.getUUID());
        assertThatThrownBy(() -> profiles.get("document-two", profile.id())) //$NON-NLS-1$
                        .isInstanceOf(CsvProfileException.class);
        assertThatThrownBy(() -> imports.applyProfile("document-two", configured.importSessionId(), profile)) //$NON-NLS-1$
                        .isInstanceOf(CsvImportException.class);

        Files.writeString(profiles.storageFile(), "not-json", StandardCharsets.UTF_8); //$NON-NLS-1$
        var malformed = new CsvImportProfileService(properties, documents, imports, mapper, Clock.systemUTC());
        assertThatThrownBy(() -> malformed.list(DOCUMENT_ID)).isInstanceOf(CsvProfileException.class)
                        .hasMessageContaining("malformed"); //$NON-NLS-1$
        assertThat(Files.exists(directory.resolve("config/csv-import-profiles.json"))).isTrue(); //$NON-NLS-1$
    }

    @Test
    void autoSelectsStrongStructuralMatchAfterProfileSpecificSkipDespiteRenameReorderAndExtraColumn() throws Exception
    {
        CsvImportPreview source = configuredWithSkip(upload("Report\nAccount\nDate;Type;Value;Currency;Note\n" //$NON-NLS-1$
                        + "2026-08-01;DEPOSIT;450.00;EUR;Transfer\n"), 2, ";"); //$NON-NLS-1$ //$NON-NLS-2$
        var profile = profiles.createFromSession(DOCUMENT_ID, "DKB", source.importSessionId()); //$NON-NLS-1$
        String persistedBefore = Files.readString(profiles.storageFile());

        CsvImportPreview detected = profiles.uploadAndDetect(DOCUMENT_ID,
                        multipart("completely-renamed.csv", "Report\nAccount\nNote;Extra;Currency;Value;Type;Date\n" //$NON-NLS-1$ //$NON-NLS-2$
                                        + "Transfer;x;EUR;450.00;DEPOSIT;2026-08-01\n")); //$NON-NLS-1$

        assertThat(detected.profileDetection().status()).isEqualTo("AUTO_SELECTED"); //$NON-NLS-1$
        assertThat(detected.profileDetection().selectedProfileId()).isEqualTo(profile.id());
        assertThat(detected.profileDetection().confidence()).isEqualTo(0.90);
        assertThat(detected.validItemCount()).isOne();
        assertThat(detected.skipRows()).isEqualTo(2);
        assertThat(detected.accountId()).isEqualTo(account.getUUID());
        assertThat(detected.sourceColumns()).filteredOn(column -> column.targetField() != null)
                        .extracting(column -> column.header()).containsExactlyInAnyOrder("Date", "Type", "Value", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                                        "Currency", "Note"); //$NON-NLS-1$ //$NON-NLS-2$
        assertThat(client.getAccounts().getFirst().getTransactions()).isEmpty();
        assertThat(Files.readString(profiles.storageFile())).isEqualTo(persistedBefore);
    }

    @Test
    @SuppressWarnings("nls")
    void matchingColumnLayoutDoesNotOverrideTheDetectedStatementAccount()
    {
        account.setName("Example Girokonto");
        var savings = new Account("Example Tagesgeld");
        savings.setCurrencyCode("EUR");
        client.addAccount(savings);
        String header = "Date;Type;Value;Currency;Note\n";
        var checking = configured(upload(header + "2026-08-01;DEPOSIT;450.00;EUR;Transfer\n"));
        profiles.createFromSession(DOCUMENT_ID, "Checking", checking.importSessionId());

        var detected = profiles.uploadAndDetect(DOCUMENT_ID,
                        multipart("example-tagesgeldplus.csv", header + "2026-08-02;DEPOSIT;1000.00;EUR;Transfer\n"));

        assertThat(detected.accountId()).isEqualTo(savings.getUUID());
        assertThat(detected.profileDetection().status()).isEqualTo("SUGGESTED");
        assertThat(detected.profileDetection().candidates()).singleElement()
                        .satisfies(candidate -> assertThat(candidate.compatibility()).isEqualTo("STRONG_MATCH"));

        client.removeAccount(savings);
        var unmatched = profiles.uploadAndDetect(DOCUMENT_ID,
                        multipart("example-tagesgeldplus.csv", header + "2026-08-02;DEPOSIT;1000.00;EUR;Transfer\n"));
        assertThat(unmatched.accountId()).isNull();
        assertThat(unmatched.profileDetection().status()).isEqualTo("SUGGESTED");
    }

    @Test
    void filenameCannotRescueMissingHeadersAndDifferentFormatProducesNoMatch()
    {
        CsvImportPreview source = configured(upload("Date;Type;Value;Currency;Note\n" //$NON-NLS-1$
                        + "2026-08-01;DEPOSIT;450.00;EUR;Transfer\n")); //$NON-NLS-1$
        var profile = profiles.createFromSession(DOCUMENT_ID, "DKB", source.importSessionId()); //$NON-NLS-1$
        profiles.update(DOCUMENT_ID, profile.id(), new CsvProfileUpdateRequest(profile.name(), profile.importType(),
                        BigDecimal.ZERO, profile.delimiter(), profile.targetAccountId(), profile.targetPortfolioId(),
                        profile.columns(), "DKB*.csv")); //$NON-NLS-1$

        CsvImportPreview detected = profiles.uploadAndDetect(DOCUMENT_ID,
                        multipart("DKB-current.csv", "Date;Type;Currency;Note\n" //$NON-NLS-1$ //$NON-NLS-2$
                                        + "2026-08-01;DEPOSIT;EUR;Transfer\n")); //$NON-NLS-1$

        assertThat(detected.profileDetection().status()).isEqualTo("NO_MATCH"); //$NON-NLS-1$
        assertThat(detected.profileDetection().candidates()).singleElement().satisfies(candidate -> {
            assertThat(candidate.compatibility()).isEqualTo("INCOMPATIBLE"); //$NON-NLS-1$
            assertThat(candidate.fileNameMatched()).isTrue();
            assertThat(candidate.missing()).contains("Value"); //$NON-NLS-1$
        });
    }

    @Test
    void identicalFormatsForDifferentAccountsAreAmbiguousAndNeverChooseATarget()
    {
        var second = new Account("DKB Visa"); //$NON-NLS-1$
        second.setCurrencyCode("EUR"); //$NON-NLS-1$
        client.addAccount(second);
        CsvImportPreview first = configured(upload("Date;Type;Value;Currency;Note\n" //$NON-NLS-1$
                        + "2026-08-01;DEPOSIT;450.00;EUR;Transfer\n")); //$NON-NLS-1$
        profiles.createFromSession(DOCUMENT_ID, "DKB Giro", first.importSessionId()); //$NON-NLS-1$
        CsvImportPreview secondSession = configuredFor(upload("Date;Type;Value;Currency;Note\n" //$NON-NLS-1$
                        + "2026-08-01;DEPOSIT;450.00;EUR;Transfer\n"), second, 0, ";"); //$NON-NLS-1$ //$NON-NLS-2$
        profiles.createFromSession(DOCUMENT_ID, "DKB Visa", secondSession.importSessionId()); //$NON-NLS-1$

        CsvImportPreview detected = profiles.uploadAndDetect(DOCUMENT_ID,
                        multipart("renamed.csv", "Date;Type;Value;Currency;Note\n" //$NON-NLS-1$ //$NON-NLS-2$
                                        + "2026-08-02;DEPOSIT;20.00;EUR;Test\n")); //$NON-NLS-1$

        assertThat(detected.profileDetection().status()).isEqualTo("AMBIGUOUS"); //$NON-NLS-1$
        assertThat(detected.profileDetection().selectedProfileId()).isNull();
        assertThat(detected.profileDetection().candidates()).filteredOn(candidate -> candidate.confidence() == 0.95)
                        .hasSize(2);
        assertThat(detected.accountId()).isNull();
    }

    @Test
    void noProfilesAndDifferentDelimiterReturnNoMatchWithoutChangingTheUpload()
    {
        CsvImportPreview noProfiles = profiles.uploadAndDetect(DOCUMENT_ID,
                        multipart("unknown.csv", "Date,Type,Value,Currency,Note\n" //$NON-NLS-1$ //$NON-NLS-2$
                                        + "2026-08-02,DEPOSIT,20.00,EUR,Test\n")); //$NON-NLS-1$
        assertThat(noProfiles.profileDetection().status()).isEqualTo("NO_MATCH"); //$NON-NLS-1$
        assertThat(noProfiles.profileDetection().candidates()).isEmpty();
        assertThat(noProfiles.delimiter()).isEqualTo(","); //$NON-NLS-1$

        CsvImportPreview source = configured(upload("Date;Type;Value;Currency;Note\n" //$NON-NLS-1$
                        + "2026-08-01;DEPOSIT;450.00;EUR;Transfer\n")); //$NON-NLS-1$
        profiles.createFromSession(DOCUMENT_ID, "Semicolon", source.importSessionId()); //$NON-NLS-1$
        CsvImportPreview comma = profiles.uploadAndDetect(DOCUMENT_ID,
                        multipart("comma.csv", "Date,Type,Value,Currency,Note\n" //$NON-NLS-1$ //$NON-NLS-2$
                                        + "2026-08-02,DEPOSIT,20.00,EUR,Test\n")); //$NON-NLS-1$
        assertThat(comma.profileDetection().status()).isEqualTo("NO_MATCH"); //$NON-NLS-1$
        assertThat(comma.profileDetection().candidates()).singleElement()
                        .satisfies(candidate -> assertThat(candidate.compatibility()).isEqualTo("INCOMPATIBLE")); //$NON-NLS-1$
        assertThat(comma.accountId()).isNull();
    }

    @Test
    void batchDetectsEachFileIndependentlyAndTransferAnalysisStillUsesNormalizedResults()
    {
        var second = new Account("Sparda"); //$NON-NLS-1$
        second.setCurrencyCode("EUR"); //$NON-NLS-1$
        client.addAccount(second);
        CsvImportPreview semicolon = configured(upload("Date;Type;Value;Currency;Note\n" //$NON-NLS-1$
                        + "2026-08-01;DEPOSIT;1.00;EUR;Setup\n")); //$NON-NLS-1$
        var dkb = profiles.createFromSession(DOCUMENT_ID, "DKB", semicolon.importSessionId()); //$NON-NLS-1$
        CsvImportPreview comma = configuredFor(imports.upload(DOCUMENT_ID,
                        multipart("sparda.csv", "Date,Type,Value,Currency,Note\n" //$NON-NLS-1$ //$NON-NLS-2$
                                        + "2026-08-01,DEPOSIT,1.00,EUR,Setup\n")), second, 0, ","); //$NON-NLS-1$ //$NON-NLS-2$
        var sparda = profiles.createFromSession(DOCUMENT_ID, "Sparda", comma.importSessionId()); //$NON-NLS-1$

        var batches = new CsvImportBatchService(documents, imports, profiles, Clock.systemUTC());
        var batch = batches.create(DOCUMENT_ID);
        batch = batches.addFile(DOCUMENT_ID, batch.batchId(),
                        multipart("anything.csv", "Date;Type;Value;Currency;Note\n" //$NON-NLS-1$ //$NON-NLS-2$
                                        + "2026-08-01;REMOVAL;100.00;EUR;Transfer\n"), null, null); //$NON-NLS-1$
        batch = batches.addFile(DOCUMENT_ID, batch.batchId(),
                        multipart("also-renamed.csv", "Date,Type,Value,Currency,Note\n" //$NON-NLS-1$ //$NON-NLS-2$
                                        + "2026-08-02,DEPOSIT,100.00,EUR,Transfer\n"), null, null); //$NON-NLS-1$

        assertThat(batch.files()).hasSize(2);
        assertThat(batch.files().get(0).preview().profileDetection().selectedProfileId()).isEqualTo(dkb.id());
        assertThat(batch.files().get(0).accountId()).isEqualTo(account.getUUID());
        assertThat(batch.files().get(1).preview().profileDetection().selectedProfileId()).isEqualTo(sparda.id());
        assertThat(batch.files().get(1).accountId()).isEqualTo(second.getUUID());
        assertThat(batches.analyze(DOCUMENT_ID, batch.batchId(), new CsvBatchAnalyzeRequest(3))
                        .transferCandidates()).singleElement();
    }

    @Test
    void excessiveSkipRowsOnOneCandidateDoesNotPreventAnotherProfileFromMatching()
    {
        CsvImportPreview longFile = configuredWithSkip(upload("One\nTwo\nThree\nFour\nDate;Type;Value;Currency;Note\n" //$NON-NLS-1$
                        + "2026-08-01;DEPOSIT;1.00;EUR;Setup\n"), 4, ";"); //$NON-NLS-1$ //$NON-NLS-2$
        profiles.createFromSession(DOCUMENT_ID, "Long preamble", longFile.importSessionId()); //$NON-NLS-1$
        CsvImportPreview shortFile = configured(upload("Date;Type;Value;Currency;Note\n" //$NON-NLS-1$
                        + "2026-08-01;DEPOSIT;1.00;EUR;Setup\n")); //$NON-NLS-1$
        var shortProfile = profiles.createFromSession(DOCUMENT_ID, "No preamble", shortFile.importSessionId()); //$NON-NLS-1$

        CsvImportPreview detected = profiles.uploadAndDetect(DOCUMENT_ID,
                        multipart("short.csv", "Date;Type;Value;Currency;Note\n" //$NON-NLS-1$ //$NON-NLS-2$
                                        + "2026-08-02;DEPOSIT;2.00;EUR;Test\n")); //$NON-NLS-1$

        assertThat(detected.profileDetection().status()).isEqualTo("AUTO_SELECTED"); //$NON-NLS-1$
        assertThat(detected.profileDetection().selectedProfileId()).isEqualTo(shortProfile.id());
        assertThat(detected.profileDetection().candidates()).filteredOn(candidate -> candidate.confidence() == 0)
                        .singleElement().satisfies(candidate -> assertThat(candidate.compatibility())
                                        .isEqualTo("INCOMPATIBLE")); //$NON-NLS-1$
    }

    @Test
    void manualOverrideClearsTheAutomaticBadgeAndAppliesTheChosenTarget()
    {
        var second = new Account("Manual target"); //$NON-NLS-1$
        second.setCurrencyCode("EUR"); //$NON-NLS-1$
        client.addAccount(second);
        CsvImportPreview source = configured(upload("Date;Type;Value;Currency;Note\n" //$NON-NLS-1$
                        + "2026-08-01;DEPOSIT;1.00;EUR;Setup\n")); //$NON-NLS-1$
        var automatic = profiles.createFromSession(DOCUMENT_ID, "Automatic", source.importSessionId()); //$NON-NLS-1$
        profiles.update(DOCUMENT_ID, automatic.id(), new CsvProfileUpdateRequest(automatic.name(),
                        automatic.importType(), BigDecimal.ZERO, automatic.delimiter(), automatic.targetAccountId(),
                        automatic.targetPortfolioId(), automatic.columns(), "bank*.csv")); //$NON-NLS-1$
        CsvImportPreview alternative = configuredFor(upload("Date;Type;Value;Currency;Note;Other\n" //$NON-NLS-1$
                        + "2026-08-01;DEPOSIT;1.00;EUR;Setup;x\n"), second, 0, ";"); //$NON-NLS-1$ //$NON-NLS-2$
        var manual = profiles.createFromSession(DOCUMENT_ID, "Manual", alternative.importSessionId()); //$NON-NLS-1$

        CsvImportPreview detected = profiles.uploadAndDetect(DOCUMENT_ID,
                        multipart("bank.csv", "Date;Type;Value;Currency;Note\n" //$NON-NLS-1$ //$NON-NLS-2$
                                        + "2026-08-02;DEPOSIT;2.00;EUR;Test\n")); //$NON-NLS-1$
        assertThat(detected.profileDetection().status()).isEqualTo("AUTO_SELECTED"); //$NON-NLS-1$

        CsvImportPreview overridden = imports.applyProfileManually(DOCUMENT_ID, detected.importSessionId(), manual);
        assertThat(overridden.profileDetection()).isNull();
        assertThat(overridden.accountId()).isEqualTo(second.getUUID());
    }

    @Test
    void persistsAndAppliesSkipTrailingRows()
    {
        CsvImportPreview preview = configuredFor(upload("Date;Type;Value;Currency;Note\n" //$NON-NLS-1$
                        + "2026-08-01;DEPOSIT;450.00;EUR;Transfer\n" //$NON-NLS-1$
                        + "Gesamtsumme: 450,00 EUR\n"), account, 0, ";"); //$NON-NLS-1$
        assertThat(preview.skipTrailingRows()).isEqualTo(1);
        var profile = profiles.createFromSession(DOCUMENT_ID, "Footer", preview.importSessionId()); //$NON-NLS-1$
        assertThat(profile.skipTrailingRows()).isEqualTo(1);

        CsvImportPreview reupload = upload("Date;Type;Value;Currency;Note\n" //$NON-NLS-1$
                        + "2026-08-02;REMOVAL;20.00;EUR;Test\n" //$NON-NLS-1$
                        + "Gesamtsumme: 20,00 EUR\n"); //$NON-NLS-1$
        CsvImportPreview applied = imports.applyProfile(DOCUMENT_ID, reupload.importSessionId(), profile);
        assertThat(applied.skipTrailingRows()).isEqualTo(1);
        assertThat(applied.validItemCount()).isOne();
        assertThat(applied.items()).singleElement().satisfies(item -> {
            assertThat(item.transactionType()).isEqualTo("WITHDRAWAL"); //$NON-NLS-1$
            assertThat(item.accountId()).isEqualTo(account.getUUID());
        });
    }

    private CsvImportPreview upload(String content)
    {
        return imports.upload(DOCUMENT_ID, multipart("bank.csv", content)); //$NON-NLS-1$
    }

    private static MockMultipartFile multipart(String name, String content)
    {
        return new MockMultipartFile("file", name, "text/csv", content.getBytes(StandardCharsets.UTF_8)); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    void persistsAndReappliesExactTypeSelections() throws Exception
    {
        var preview = configured(upload("Date;Type;Value;Currency;Note\n2026-08-01;DEPOSIT;10;EUR;Transfer\n"));
        var columns = preview.sourceColumns().stream().map(c -> new CsvColumnMapping(c.columnIndex(), c.targetField(),
                        c.decimalSeparator(), c.typeMappings(), "type".equals(c.targetField())
                                        ? List.of(new ApiDtos.CsvExactTypeMapping("DEPOSIT", "INTEREST")) : List.of())).toList();
        preview = imports.updateMapping(DOCUMENT_ID, preview.importSessionId(), new CsvMappingRequest(preview.importType(), ";",
                        BigDecimal.ZERO, BigDecimal.ZERO, columns, account.getUUID(), null));
        var saved = profiles.createFromSession(DOCUMENT_ID, "Exact types", preview.importSessionId());
        var reloaded = new CsvImportProfileService(properties, documents, imports, mapper, Clock.systemUTC());
        var profile = reloaded.get(DOCUMENT_ID, saved.id());
        var next = upload("Date;Type;Value;Currency;Note\n2026-08-02;DEPOSIT;10;EUR;Transfer\n");
        var applied = imports.applyProfileManually(DOCUMENT_ID, next.importSessionId(), profile);
        assertThat(applied.items()).singleElement().satisfies(item -> assertThat(item.transactionType()).isEqualTo("INTEREST"));
        assertThat(applied.sourceColumns()).filteredOn(c -> "type".equals(c.targetField())).singleElement()
                        .satisfies(c -> assertThat(c.typeValues().getFirst().selectedTargetType()).isEqualTo("INTEREST"));
    }

    private CsvImportPreview configured(CsvImportPreview preview)
    {
        return configuredFor(preview, account, 0, ";"); //$NON-NLS-1$
    }

    private CsvImportPreview configuredWithSkip(CsvImportPreview preview, int skipRows, String delimiter)
    {
        CsvImportPreview reparsed = imports.updateMapping(DOCUMENT_ID, preview.importSessionId(),
                        new CsvMappingRequest("account-transaction", delimiter, BigDecimal.valueOf(skipRows), //$NON-NLS-1$
                                        List.of(), account.getUUID(), null));
        return configuredFor(reparsed, account, skipRows, delimiter);
    }

    private CsvImportPreview configuredFor(CsvImportPreview preview, Account target, int skipRows, String delimiter)
    {
        Map<String, String> fields = Map.of("Date", "date", "Type", "type", "Value", "value", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$
                        "Currency", "currency", "Note", "note"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        List<CsvColumnMapping> mappings = preview.sourceColumns().stream().map(column -> new CsvColumnMapping(
                        column.columnIndex(), fields.get(column.header()), "Value".equals(column.header()) ? "." : null, //$NON-NLS-1$ //$NON-NLS-2$
                        "Type".equals(column.header()) //$NON-NLS-1$
                                        ? List.of(new CsvTypeMapping("DEPOSIT", "Deposit", "DEPOSIT"), //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                                                        new CsvTypeMapping("REMOVAL", "Removal", "REMOVAL")) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                                        : List.of()))
                        .toList();
        return imports.updateMapping(DOCUMENT_ID, preview.importSessionId(), new CsvMappingRequest(
                        "account-transaction", delimiter, BigDecimal.valueOf(skipRows), mappings, target.getUUID(), //$NON-NLS-1$
                        null));
    }
}
