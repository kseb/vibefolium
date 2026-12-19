package name.abuchen.portfolio.headless;

import static name.abuchen.portfolio.headless.ReconciliationModel.*;
import static name.abuchen.portfolio.headless.db.tables.Workspaces.WORKSPACES;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.oidcLogin;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import java.io.ByteArrayOutputStream;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.text.Normalizer;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.jooq.DSLContext;
import org.jooq.impl.DSL;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.core.oidc.OidcIdToken;
import org.springframework.security.oauth2.core.oidc.user.DefaultOidcUser;
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.OidcLoginRequestPostProcessor;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import name.abuchen.portfolio.model.Account;
import name.abuchen.portfolio.model.AccountTransaction;
import name.abuchen.portfolio.model.Client;
import name.abuchen.portfolio.model.ClientFactory;
import name.abuchen.portfolio.model.Portfolio;
import name.abuchen.portfolio.model.PortfolioTransaction;
import name.abuchen.portfolio.model.Security;
import name.abuchen.portfolio.model.Transaction.Unit;
import name.abuchen.portfolio.money.Money;
import name.abuchen.portfolio.money.Values;

@SpringBootTest
@AutoConfigureMockMvc
@Import(OidcTestConfiguration.class)
class ReconciliationIntegrationTest extends PostgresIntegrationTest
{
    @Autowired private MockMvc mvc;
    @Autowired private DSLContext database;
    @Autowired private ObjectMapper json;
    @Autowired private OidcUserProvisioningService provisioning;
    @Autowired private WorkspaceRepository workspaces;
    @Autowired private DatabasePortfolioRepository portfolios;
    @Autowired private DatabaseClientReconstructionService reconstruction;
    @MockitoBean private ReconciliationAi ai;

    private String base;
    private UUID workspace;
    private UUID ownerId;
    private String accountId;
    private OidcLoginRequestPostProcessor owner;

    @BeforeEach
    void setup()
    {
        var principal = principal(UUID.randomUUID().toString());
        ownerId = principal.localUser().id();
        workspace = workspaces.createDatabase(ownerId, "Reconciliation", "EUR").id();
        base = "/api/workspaces/" + workspace + "/reconciliations";
        owner = oidcLogin().oidcUser(principal);
        var client = new Client();
        var account = new Account("Checking");
        account.setCurrencyCode("EUR");
        accountId = account.getUUID();
        client.addAccount(account);
        portfolios.importClient(workspace, client);
        when(ai.provider()).thenReturn(new Provider(true, "https://api.openai.com/v1/chat/completions"));
    }

    @Test
    @SuppressWarnings("nls")
    void reconcilesOptionalPrivateYearlyCorpus() throws Exception
    {
        String configured = System.getProperty("portfolio.reconciliation-corpus-dir");
        Assumptions.assumeTrue(configured != null, "Set portfolio.reconciliation-corpus-dir to run the private corpus");
        Path dir = Path.of(configured);
        var client = ClientFactory.load(dir.resolve("sebbi(1).xml").toFile(), null,
                        new org.eclipse.core.runtime.NullProgressMonitor());
        workspace = workspaces.createDatabase(ownerId, "Private reconciliation corpus", "EUR").id();
        base = "/api/workspaces/" + workspace + "/reconciliations";
        portfolios.importClient(workspace, client);
        String sparda = client.getAccounts().stream().filter(account -> account.getName().equals("SpardaBank Hamburg"))
                        .findFirst().orElseThrow().getUUID();
        var expectedFiles = List.of("dkb-tagesgeld-transactions-all.csv", "dkb-giro-transactions-all.csv",
                        "smartbroker-transactions-all.csv", "sparda-transactions-all.csv", "comdirect-depot-transactions-all.csv",
                        "comdirect-giro-transactions-all.csv", "traderepublic-transactions-all.csv", "comdirect-depot-übersicht.csv",
                        "comdirect-tagesgeldplus-transactions.csv", "smartbroker-übersicht.csv", "traderepublic-vermögensübersicht.pdf");
        Map<String, Path> files;
        try (var paths = Files.list(dir))
        {
            files = paths.filter(Files::isRegularFile).collect(java.util.stream.Collectors.toMap(
                            path -> Normalizer.normalize(path.getFileName().toString(), Normalizer.Form.NFC),
                            java.util.function.Function.identity(), (first, second) -> first));
        }
        var uploads = new java.util.ArrayList<MockMultipartFile>();
        for (String name : expectedFiles)
            uploads.add(new MockMultipartFile("files", name, "application/octet-stream", Files.readAllBytes(files.get(name))));

        long before = revision();
        var result = previewPrivateCorpus(uploads, sparda);
        var proposal = result.path("proposal");
        assertThat(revision()).isEqualTo(before);
        assertThat(proposal.path("issues").valueStream().map(JsonNode::asText).toList()).isEmpty();
        assertThat(proposal.path("canConfirm").asBoolean()).isTrue();
        assertThat(proposal.path("rowResolutions").valueStream().map(row -> row.path("sources").valueStream()
                        .map(source -> source.path("line").asInt()).toList()).toList())
                        .containsExactly(List.of(16, 17), List.of(18, 19));
        var cash = proposal.path("comparisons").valueStream().filter(row -> row.path("security").isNull())
                        .filter(row -> !row.path("expected").isNull())
                        .collect(java.util.stream.Collectors.toMap(row -> row.path("owner").asText(), row -> row));
        assertThat(cash.get("DKB Girokonto").path("after").decimalValue()).isEqualByComparingTo(new BigDecimal("6.06"));
        assertThat(cash.get("SpardaBank Hamburg").path("after").decimalValue()).isEqualByComparingTo(new BigDecimal("1360.23"));
        assertThat(cash.get("TradeRepublic").path("after").decimalValue()).isEqualByComparingTo(new BigDecimal("64.88"));
        assertThat(cash.get("TradeRepublic").path("remaining").decimalValue()).isEqualByComparingTo(new BigDecimal("-0.03"));
        assertThat(proposal.path("comparisons").valueStream().filter(row -> row.path("remaining").isNumber())
                        .filter(row -> row.path("remaining").decimalValue().signum() != 0)
                        .map(row -> row.path("owner").asText()).toList()).containsExactly("TradeRepublic");
        assertThat(proposal.path("changes").valueStream()
                        .filter(change -> change.path("owner").asText().equals("TradeRepublic"))
                        .map(change -> change.path("source").path("line").asInt()).toList()).containsExactlyInAnyOrder(13, 75, 77);

        String route = base + "/" + result.path("id").asText();
        String tradeFile = result.path("files").valueStream().filter(file -> file.path("name").asText()
                        .equals("traderepublic-transactions-all.csv")).findFirst().orElseThrow().path("id").asText();
        when(ai.reviewModel(false)).thenReturn("test-standard");
        when(ai.reviewModel(true)).thenReturn("test-strong");
        when(ai.review(anyList(), anyList(), anyBoolean()))
                        .thenReturn(new ReconciliationAi.ReviewResponse(json.createArrayNode(), 10, 5));
        var review = reviewTradePair(route, tradeFile);
        var alternatives = review.path("review").path("findings").valueStream()
                        .filter(finding -> finding.path("sources").valueStream().anyMatch(src -> src.path("fileId").asText()
                                        .equals(tradeFile) && src.path("line").asInt() == 13))
                        .findFirst().orElseThrow().path("alternatives");
        var credit = alternatives.valueStream().filter(row -> row.path("omitted").path("line").asInt() == 13)
                        .findFirst().orElseThrow();
        var debit = alternatives.valueStream().filter(row -> row.path("omitted").path("line").asInt() == 15)
                        .findFirst().orElseThrow();
        assertThat(credit.path("existing").asBoolean()).isFalse();
        assertThat(debit.path("existing").asBoolean()).isTrue();
        assertThat(credit.at("/comparisons/0/after").decimalValue()).isEqualByComparingTo("64.85");
        assertThat(debit.at("/comparisons/0/after").decimalValue()).isEqualByComparingTo("64.91");
        assertThat(review.at("/review/escalatedGroups").asInt()).isPositive();

        var selected = chooseTradeAlternative(route, review, credit.path("id").asText(), true);
        assertThat(selected.path("changes").valueStream().noneMatch(change -> change.path("source").path("fileId")
                        .asText().equals(tradeFile) && change.path("source").path("line").asInt() == 13)).isTrue();
        var comparison = selected.path("comparisons").valueStream().filter(row -> row.path("owner").asText()
                        .equals("TradeRepublic") && row.path("security").isNull()).findFirst().orElseThrow();
        assertThat(comparison.path("remaining").decimalValue()).isEqualByComparingTo("0");
        assertThat(revision()).isEqualTo(before);

        var confirmation = json.writeValueAsBytes(Map.of("token", selected.path("token").asText()));
        for (int attempt = 0; attempt < 2; attempt++)
            mvc.perform(post(route + "/confirm").with(owner).with(csrf())
                            .contentType("application/json").content(confirmation)).andExpect(status().isOk());
        assertThat(revision()).isEqualTo(before + 1);
        var repeated = previewPrivateCorpus(uploads, sparda);
        String repeatedRoute = base + "/" + repeated.path("id").asText();
        String repeatedTradeFile = repeated.path("files").valueStream().filter(file -> file.path("name").asText()
                        .equals("traderepublic-transactions-all.csv")).findFirst().orElseThrow().path("id").asText();
        var repeatedReview = reviewTradePair(repeatedRoute, repeatedTradeFile);
        var repeatedResult = chooseTradeAlternative(repeatedRoute, repeatedReview, repeatedTradeFile + ":13", true);
        assertThat(repeatedResult.path("changes").valueStream().toList()).isEmpty();
        assertThat(revision()).isEqualTo(before + 1);
        verify(ai, never()).analyze(any());
        closeReviewRun(route);
        closeReviewRun(repeatedRoute);
    }

    private void closeReviewRun(String route) throws Exception
    {
        mvc.perform(delete(route).with(owner).with(csrf())).andExpect(status().isNoContent());
    }

    @SuppressWarnings("nls")
    private JsonNode reviewTradePair(String route, String fileId) throws Exception
    {
        var scope = read(mvc.perform(post(route + "/review/disclosure").with(owner).with(csrf())).andExpect(status().isOk()));
        var group = scope.path("groups").valueStream().filter(candidate -> candidate.path("rows").valueStream()
                        .anyMatch(row -> row.at("/source/fileId").asText().equals(fileId)
                                        && row.at("/source/line").asInt() == 13)).findFirst().orElseThrow();
        assertThat(group.path("rows").valueStream().map(row -> row.at("/source/line").asInt()).toList())
                        .containsExactlyInAnyOrder(13, 15);
        assertThat(group.path("rows").valueStream().map(row -> row.path("cells").size()).toList()).containsOnly(23);
        return read(mvc.perform(post(route + "/review").with(owner).with(csrf()).contentType("application/json")
                        .content(json.writeValueAsBytes(Map.of("token", scope.path("token").asText())))).andExpect(status().isOk()))
                        .path("proposal");
    }

    @SuppressWarnings("nls")
    private JsonNode chooseTradeAlternative(String route, JsonNode proposal, String alternativeId, boolean selected)
                    throws Exception
    {
        return read(mvc.perform(post(route + "/review/selection").with(owner).with(csrf()).contentType("application/json")
                        .content(json.writeValueAsBytes(Map.of("token", proposal.path("token").asText(),
                                        "alternativeId", alternativeId, "selected", selected)))).andExpect(status().isOk()))
                        .path("proposal");
    }

    @SuppressWarnings("nls")
    private JsonNode previewPrivateCorpus(List<MockMultipartFile> files, String sparda) throws Exception
    {
        var upload = multipart(base);
        files.forEach(upload::file);
        var start = read(mvc.perform(upload.with(owner).with(csrf())).andExpect(status().isOk()));
        var statement = start.path("files").valueStream()
                        .filter(file -> file.path("name").asText().equals("sparda-transactions-all.csv")).findFirst().orElseThrow();
        var decisions = new Decisions(List.of(new FileDecision(statement.path("id").asText(), false, sparda, null, null, null)),
                        List.of(), List.of());
        String route = base + "/" + start.path("id").asText();
        return read(mvc.perform(put(route).with(owner).with(csrf()).contentType("application/json")
                        .content(json.writeValueAsBytes(decisions))).andExpect(status().isOk()));
    }

    @Test
    @SuppressWarnings("nls")
    void previewsAndConfirmsTransfersAcrossStatementsWithReversibleSelection() throws Exception
    {
        var client = ClientFactory.duplicate(reconstruction.reconstructCurrent(workspace).client());
        var savings = new Account("Savings");
        var otherBank = new Account("Other bank");
        var rival = new Account("Other owned account");
        client.addAccount(savings);
        client.addAccount(otherBank);
        client.addAccount(rival);
        var unrelated = new AccountTransaction(AccountTransaction.Type.REMOVAL);
        unrelated.setDateTime(LocalDate.of(2026, 12, 1).atStartOfDay());
        unrelated.setMonetaryAmount(Money.of("EUR", 150_000));
        unrelated.setNote("Buchungstext: Kaufpreis");
        rival.addTransaction(unrelated);
        portfolios.appendClientDelta(workspace, revision(), client, portfolios.classificationToken(workspace));
        long before = revision();
        var run = read(mvc.perform(multipart(base)
                        .file(transferCsv("checking.csv", """
                                        2026-12-01;DEPOSIT;1000.00;EUR;Savings plan
                                        2026-12-01;WITHDRAWAL;-1500.00;EUR;Buchungstext: Urlaub Ref. AB0123400000
                                        2026-12-01;DEPOSIT;1500.00;EUR;Buchungstext: Uebertrag auf Girokonto Ref. AB0123400001
                                        """))
                        .file(transferCsv("savings.csv", """
                                        2026-12-01;WITHDRAWAL;-1500.00;EUR;Buchungstext: Übertrag auf Girokonto Ref. AB0123400002
                                        """))
                        .file(new MockMultipartFile("files", "other-bank.pdf", "application/pdf",
                                        pdf("Cash statement", "Date Description Amount EUR", "02.12.2026 Savings plan -1000,00 EUR")))
                        .with(owner).with(csrf())).andExpect(status().isOk()));
        String route = base + "/" + run.path("id").asText();
        try
        {
            var ownerByFile = Map.of("checking.csv", accountId, "savings.csv", savings.getUUID(),
                            "other-bank.pdf", otherBank.getUUID());
            var decisions = new Decisions(run.path("files").valueStream().map(file -> new FileDecision(
                            file.path("id").asText(), false, ownerByFile.get(file.path("name").asText()),
                            null, null, null)).toList(), List.of(), List.of());
            var proposal = read(mvc.perform(put(route).with(owner).with(csrf()).contentType("application/json")
                            .content(json.writeValueAsBytes(decisions))).andExpect(status().isOk())).path("proposal");
            assertThat(proposal.path("issues").size()).as("%s", proposal).isZero();
            assertThat(proposal.path("changes").valueStream().map(change -> change.at("/after/type").asText()))
                            .containsExactlyInAnyOrder("ACCOUNT_TRANSFER", "ACCOUNT_TRANSFER", "ACCOUNT_TRANSFER",
                                            "ACCOUNT_TRANSFER", "WITHDRAWAL");
            var selected = proposal.path("transfers").valueStream().filter(candidate -> candidate.path("selected").asBoolean())
                            .toList();
            assertThat(selected).hasSize(2).allMatch(candidate -> candidate.path("automatic").asBoolean());
            var transfer = selected.stream().filter(candidate -> candidate.at("/withdrawal/owner").asText().equals("Savings"))
                            .findFirst().orElseThrow();
            String id = transfer.path("id").asText();
            assertThat(transfer.at("/withdrawal/source/line").asInt()).isEqualTo(2);
            assertThat(transfer.at("/deposit/source/line").asInt()).isEqualTo(4);

            var undo = new TransferSelection(UUID.fromString(proposal.path("token").asText()), id, false);
            var unlinked = read(mvc.perform(post(route + "/transfer-selection").with(owner).with(csrf())
                            .contentType("application/json").content(json.writeValueAsBytes(undo)))
                            .andExpect(status().isOk())).path("proposal");
            mvc.perform(post(route + "/transfer-selection").with(owner).with(csrf()).contentType("application/json")
                            .content(json.writeValueAsBytes(undo))).andExpect(status().isConflict());
            assertThat(unlinked.path("comparisons").valueStream().toList())
                            .containsExactlyInAnyOrderElementsOf(proposal.path("comparisons").valueStream().toList());
            assertThat(proposal.path("comparisons").valueStream().filter(row -> row.path("owner").asText().equals("Other bank")))
                            .singleElement().satisfies(row -> {
                                assertThat(row.path("date").asText()).isEqualTo("2026-12-02");
                                assertThat(row.path("after").decimalValue()).isEqualByComparingTo("-1000");
                            });
            assertThat(unlinked.path("transfers").valueStream().filter(candidate -> candidate.path("id").asText().equals(id)))
                            .singleElement().satisfies(candidate -> assertThat(candidate.path("selected").asBoolean()).isFalse());
            var link = new TransferSelection(UUID.fromString(unlinked.path("token").asText()), id, true);
            var relinked = read(mvc.perform(post(route + "/transfer-selection").with(owner).with(csrf())
                            .contentType("application/json").content(json.writeValueAsBytes(link)))
                            .andExpect(status().isOk())).path("proposal");
            assertThat(revision()).isEqualTo(before);

            mvc.perform(post(route + "/confirm").with(owner).with(csrf()).contentType("application/json")
                            .content(json.writeValueAsBytes(Map.of("token", relinked.path("token").asText()))))
                            .andExpect(status().isOk());
            var persisted = reconstruction.reconstructCurrent(workspace).client();
            var checking = ImportedItemSupport.account(persisted, accountId);
            assertThat(checking.getTransactions()).extracting(AccountTransaction::getType).containsExactlyInAnyOrder(
                            AccountTransaction.Type.TRANSFER_IN, AccountTransaction.Type.TRANSFER_IN, AccountTransaction.Type.REMOVAL);
            assertThat(checking.getCurrentAmount(LocalDate.of(2026, 12, 2).atStartOfDay())).isEqualTo(100_000);
            assertThat(ImportedItemSupport.account(persisted, savings.getUUID()).getTransactions())
                            .singleElement().satisfies(tx -> {
                                assertThat(tx.getType()).isEqualTo(AccountTransaction.Type.TRANSFER_OUT);
                                assertThat(tx.getCrossEntry().getCrossOwner(tx)).isSameAs(checking);
                                assertThat(tx.getAmount()).isEqualTo(150_000);
                            });
            assertThat(ImportedItemSupport.account(persisted, otherBank.getUUID()).getTransactions())
                            .singleElement().satisfies(tx -> {
                                assertThat(tx.getDateTime().toLocalDate()).isEqualTo(LocalDate.parse("2026-12-02"));
                                assertThat(tx.getCrossEntry().getCrossTransaction(tx).getDateTime().toLocalDate())
                                                .isEqualTo(LocalDate.parse("2026-12-01"));
                            });
        }
        finally
        {
            closeReviewRun(route);
        }
    }

    @Test
    @SuppressWarnings("nls")
    void displaysAnIsolatedAiReversalAsUnclearWithTheActualBooking() throws Exception
    {
        var run = upload(csv());
        String route = base + "/" + run.path("id").asText();
        try
        {
            when(ai.reviewModel(anyBoolean())).thenReturn("standard");
            doAnswer(call -> {
                List<ReviewGroup> groups = call.getArgument(0);
                var group = groups.getFirst();
                var source = group.rows().getFirst().source();
                var findings = json.createArrayNode();
                findings.addObject().put("groupId", group.id()).put("interpretation", "REVERSAL")
                                .put("fileId", source.fileId()).put("line", source.line());
                return new ReconciliationAi.ReviewResponse(findings, 10, 5);
            }).when(ai).review(anyList(), anyList(), anyBoolean());
            var disclosure = read(mvc.perform(post(route + "/review/disclosure").with(owner).with(csrf()))
                            .andExpect(status().isOk()));
            var finding = sendBookingReview(route, disclosure).at("/proposal/review/findings/0");
            assertThat(finding.path("interpretation").asText()).isEqualTo("UNRESOLVED");
            assertThat(finding.path("alternatives").size()).isZero();
            assertThat(finding.at("/bookings/0/owner").asText()).isEqualTo("Checking");
            assertThat(finding.at("/bookings/0/booking/type").asText()).isEqualTo("DEPOSIT");
            assertThat(finding.at("/bookings/0/amount/amount").asText()).isEqualTo("75.35");
            assertThat(finding.at("/bookings/0/sourceText").asText()).contains("75,35");
        }
        finally
        {
            closeReviewRun(route);
        }
    }

    @SuppressWarnings("nls")
    private static MockMultipartFile transferCsv(String name, String rows)
    {
        return new MockMultipartFile("files", name, "text/csv", ("date;type;amount;currency;description\n" + rows)
                        .getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }

    @Test
    @SuppressWarnings("nls")
    void verifiesAnAttachedTaxComponentAndKeepsTheLocalPreviewWhenTheProviderFails() throws Exception
    {
        String reference = "1f6bcaa0-4358-41dd-89e2-be1926a1e2d5";
        var csv = new MockMultipartFile("files", "checking.csv", "text/csv", """
                        date;type;amount;tax;currency;isin;shares;transaction id;description
                        2026-03-16;DIVIDEND;8.00;-2.00;EUR;LU1829220133;5;%s;Cash dividend
                        2026-03-16;TAXES;0;-2.00;EUR;LU1829220133;;%s;Tax component
                        """.formatted(reference, reference).getBytes(java.nio.charset.StandardCharsets.UTF_8));
        var run = upload(csv);
        String route = base + "/" + run.path("id").asText();
        long revision = revision();
        when(ai.reviewModel(false)).thenReturn("standard");
        when(ai.reviewModel(true)).thenReturn("standard");
        when(ai.review(anyList(), anyList(), anyBoolean())).thenThrow(new java.io.IOException("Unavailable"));

        var scope = read(mvc.perform(post(route + "/review/disclosure").with(owner).with(csrf())).andExpect(status().isOk()));
        assertThat(scope.toString()).doesNotContain(reference);
        mvc.perform(post(route + "/review").with(owner).with(csrf()).contentType("application/json")
                        .content(json.writeValueAsBytes(Map.of("token", UUID.randomUUID())))).andExpect(status().isBadRequest());
        var failed = sendBookingReview(route, scope);
        assertThat(failed.at("/proposal/review/failedGroups").asInt()).isPositive();
        assertThat(failed.at("/proposal/changes").size()).isEqualTo(run.at("/proposal/changes").size());

        doAnswer(call -> {
            List<ReviewGroup> groups = call.getArgument(0);
            var group = groups.stream().filter(ReviewGroup::conflicting).findFirst().orElseThrow();
            var source = group.rows().getFirst().source();
            var entries = json.createArrayNode();
            entries.addObject().put("groupId", group.id()).put("interpretation", "COMPONENT")
                            .put("fileId", source.fileId()).put("line", source.line());
            return new ReconciliationAi.ReviewResponse(entries, 50, 20);
        }).when(ai).review(anyList(), anyList(), anyBoolean());
        var retry = read(mvc.perform(post(route + "/review/disclosure").with(owner).with(csrf())).andExpect(status().isOk()));
        var corrected = sendBookingReview(route, retry);
        assertThat(corrected.at("/proposal/review/findings/0/appliedAutomatically").asBoolean()).isTrue();
        assertThat(corrected.at("/proposal/changes").valueStream().map(row -> row.at("/after/type").asText()).toList())
                        .containsExactly("DIVIDEND");
        assertThat(revision()).isEqualTo(revision);
        closeReviewRun(route);
    }

    @Test
    @SuppressWarnings("nls")
    void previewsAndPersistsInterestWithItsWithholding() throws Exception
    {
        var csv = new MockMultipartFile("files", "checking.csv", "text/csv", """
                        "date","type","amount","tax","currency","description"
                        "2026-12-01","INTEREST_PAYMENT","0.870000","-0.23","EUR","Interest payment"
                        """.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        var run = upload(csv);
        var proposal = run.path("proposal");
        assertThat(proposal.path("canConfirm").asBoolean()).isTrue();
        assertThat(proposal.path("changes").valueStream().toList()).singleElement().satisfies(change -> {
            assertThat(change.at("/after/type").asText()).isEqualTo("INTEREST");
            assertThat(change.at("/after/amount").asText()).isEqualTo("0.87");
            assertThat(change.at("/after/units").valueStream().toList()).singleElement().satisfies(unit -> {
                assertThat(unit.path("type").asText()).isEqualTo("TAX");
                assertThat(unit.path("amount").asText()).isEqualTo("0.23");
            });
        });

        String route = base + "/" + run.path("id").asText();
        mvc.perform(post(route + "/confirm").with(owner).with(csrf()).contentType("application/json")
                        .content(json.writeValueAsBytes(Map.of("token", proposal.path("token").asText()))))
                        .andExpect(status().isOk());
        var client = reconstruction.reconstructCurrent(workspace).client();
        assertThat(client.getAccounts().getFirst().getTransactions()).singleElement().satisfies(tx -> {
            assertThat(tx.getMonetaryAmount()).isEqualTo(Money.of("EUR", 87));
            assertThat(tx.getUnitSum(Unit.Type.TAX)).isEqualTo(Money.of("EUR", 23));
        });
    }

    @ParameterizedTest
    @CsvSource({ "import", "reconcile" })
    @SuppressWarnings("nls")
    void editsPreviewAmountsBySourceAcrossRebuildsAndPersistsOnlyOnConfirmation(String mode) throws Exception
    {
        var csv = new MockMultipartFile("files", "checking.csv", "text/csv", """
                        date,type,amount,tax,currency,description
                        2026-12-01,INTEREST_PAYMENT,0.87,-0.23,EUR,Interest payment
                        """.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        var run = read(mvc.perform(multipart(base).file(csv).param("mode", mode).with(owner).with(csrf()))
                        .andExpect(status().isOk()));
        String route = base + "/" + run.path("id").asText();
        String file = run.path("files").get(0).path("id").asText();
        var control = new Control(accountId, null, LocalDate.of(2026, 12, 1), "0.64", new Source(file, 0));
        var decisions = new Decisions(List.of(), List.of(control), List.of());
        try
        {
            var proposal = read(mvc.perform(put(route).with(owner).with(csrf()).contentType("application/json")
                            .content(json.writeValueAsBytes(decisions))).andExpect(status().isOk())).path("proposal");
            String key = proposal.at("/changes/0/amountEditKey").asText();
            assertThat(key).isNotBlank();
            assertThat(proposal.at("/changes/0/afterAmounts/gross/amount").asText()).isEqualTo("0.87");
            assertThat(proposal.at("/changes/0/afterAmounts/taxes/amount").asText()).isEqualTo("0.23");
            assertThat(proposal.at("/changes/0/afterAmounts/booked/amount").asText()).isEqualTo("0.64");

            long version = revision();
            var token = UUID.fromString(proposal.path("token").asText());
            mvc.perform(put(route + "/booking-amounts").with(owner).with(csrf()).contentType("application/json")
                            .content(json.writeValueAsBytes(new AmountEditRequest(token, key, "0.701", "0", "0.02", false))))
                            .andExpect(status().isBadRequest());
            var edit = new AmountEditRequest(token, key, "0.70", "0", "0.02", false);
            var revised = changeAmounts(route, edit);
            assertThat(revised.at("/proposal/changes/0/amountEditKey").asText()).isEqualTo(key);
            assertThat(revised.at("/proposal/changes/0/afterAmounts/gross/amount").asText()).isEqualTo("0.72");
            assertThat(revised.at("/proposal/changes/0/afterAmounts/taxes/amount").asText()).isEqualTo("0.00");
            assertThat(revised.at("/proposal/comparisons/0/after").decimalValue()).isEqualByComparingTo("0.70");
            mvc.perform(put(route + "/booking-amounts").with(owner).with(csrf()).contentType("application/json")
                            .content(json.writeValueAsBytes(edit))).andExpect(status().isConflict());

            var rebuilt = read(mvc.perform(put(route).with(owner).with(csrf()).contentType("application/json")
                            .content(json.writeValueAsBytes(decisions))).andExpect(status().isOk()));
            assertThat(rebuilt.at("/proposal/changes/0/afterAmounts/booked/amount").asText()).isEqualTo("0.70");
            assertThat(rebuilt.at("/amountEdits/0/key").asText()).isEqualTo(key);
            var reloaded = read(mvc.perform(get(route).with(owner)).andExpect(status().isOk()));
            assertThat(reloaded.at("/proposal/changes/0/afterAmounts/booked/amount").asText()).isEqualTo("0.70");
            var reset = changeAmounts(route, new AmountEditRequest(UUID.fromString(rebuilt.at("/proposal/token").asText()),
                            key, null, null, null, true));
            assertThat(reset.path("amountEdits").isEmpty()).isTrue();
            assertThat(reset.at("/proposal/changes/0/afterAmounts/booked/amount").asText()).isEqualTo("0.64");

            changeAmounts(route, new AmountEditRequest(UUID.fromString(reset.at("/proposal/token").asText()),
                            key, "0.70", "0", "0.02", false));
            var exclude = new Decisions(List.of(new FileDecision(file, true, accountId, null, null, null)),
                            List.of(), List.of());
            var unmatched = read(mvc.perform(put(route).with(owner).with(csrf()).contentType("application/json")
                            .content(json.writeValueAsBytes(exclude))).andExpect(status().isOk()));
            assertThat(unmatched.at("/proposal/canConfirm").asBoolean()).isFalse();
            assertThat(unmatched.at("/proposal/issues").valueStream().map(JsonNode::asText))
                            .contains("Reset the unmatched amount correction.");
            changeAmounts(route, new AmountEditRequest(UUID.fromString(unmatched.at("/proposal/token").asText()),
                            key, null, null, null, true));
            var restored = read(mvc.perform(put(route).with(owner).with(csrf()).contentType("application/json")
                            .content(json.writeValueAsBytes(decisions))).andExpect(status().isOk()));
            var finalPreview = changeAmounts(route, new AmountEditRequest(UUID.fromString(restored.at("/proposal/token").asText()),
                            key, "0.70", "0", "0.02", false));
            assertThat(revision()).isEqualTo(version);
            assertThat(reconstruction.reconstructCurrent(workspace).client().getAccounts().getFirst().getTransactions()).isEmpty();
            mvc.perform(post(route + "/confirm").with(owner).with(csrf()).contentType("application/json")
                            .content(json.writeValueAsBytes(Map.of("token", finalPreview.at("/proposal/token").asText()))))
                            .andExpect(status().isOk());
            assertThat(reconstruction.reconstructCurrent(workspace).client().getAccounts().getFirst().getTransactions())
                            .singleElement().satisfies(tx -> {
                                assertThat(tx.getMonetaryAmount()).isEqualTo(Money.of("EUR", 70));
                                assertThat(tx.getUnitSum(Unit.Type.TAX).isZero()).isTrue();
                                assertThat(tx.getUnitSum(Unit.Type.FEE)).isEqualTo(Money.of("EUR", 2));
                            });
        }
        finally
        {
            closeReviewRun(route);
        }
    }

    private JsonNode changeAmounts(String route, AmountEditRequest edit) throws Exception
    {
        return read(mvc.perform(put(route + "/booking-amounts").with(owner).with(csrf()).contentType("application/json")
                        .content(json.writeValueAsBytes(edit))).andExpect(status().isOk()));
    }

    @ParameterizedTest
    @CsvSource({ "65.49, 0.64, 1, true, ", "65.72, 0.87, 1, false, ", "65.48, 0.87, 1, false, ",
                    "66.36, 0.87, 2, false, ", "66.13, 0.64, 2, true, ",
                    "65.49, 0.87, 1, false, AMOUNT_IS_FINAL" })
    @SuppressWarnings("nls")
    void usesTheStatementBalanceOnlyWhenItUniquelyIdentifiesGrossInterest(String closing, String booked,
                    int count, boolean resolved, ApiDtos.CsvAmountSemantics selectedSemantics) throws Exception
    {
        var client = ClientFactory.duplicate(reconstruction.reconstructCurrent(workspace).client());
        var account = client.getAccounts().getFirst();
        var opening = new AccountTransaction(AccountTransaction.Type.DEPOSIT);
        opening.setDateTime(LocalDate.of(2026, 11, 30).atStartOfDay());
        opening.setMonetaryAmount(Money.of("EUR", 6485));
        account.addTransaction(opening);
        portfolios.appendClientDelta(workspace, revision(), client, portfolios.classificationToken(workspace));

        String csv = "date,type,amount,tax,currency,description\n"
                        + "2026-12-01,INTEREST_PAYMENT,0.870000,-0.23,EUR,Interest payment one\n";
        if (count == 2)
            csv += "2026-12-02,INTEREST_PAYMENT,0.870000,-0.23,EUR,Interest payment two\n";
        var bookings = new MockMultipartFile("files", "checking.csv", "text/csv",
                        csv.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        var statement = new MockMultipartFile("files", "statement.pdf", "application/pdf", pdf(
                        "Net worth statement", "Cash balance as of 2026-12-02",
                        "Cashkonto " + closing.replace('.', ',') + " EUR"));
        var run = read(mvc.perform(multipart(base).file(bookings).file(statement).with(owner).with(csrf()))
                        .andExpect(status().isOk()));
        String route = base + "/" + run.path("id").asText();
        try
        {
            String statementId = run.path("files").get(1).path("id").asText();
            String bookingsId = run.path("files").get(0).path("id").asText();
            var decisions = new Decisions(List.of(new FileDecision(statementId, false, accountId, null, null, null),
                            new FileDecision(bookingsId, false, accountId, null, null, selectedSemantics)), List.of(),
                            List.of());
            var proposal = read(mvc.perform(put(route).with(owner).with(csrf()).contentType("application/json")
                            .content(json.writeValueAsBytes(decisions))).andExpect(status().isOk())).path("proposal");
            assertThat(proposal.path("canConfirm").asBoolean()).as("%s", proposal).isTrue();
            assertThat(proposal.path("changes").valueStream().map(change -> change.path("after")).toList()).hasSize(count)
                            .allSatisfy(change -> {
                                assertThat(change.path("amount").asText()).isEqualTo(booked);
                                assertThat(change.at("/units/0/amount").asText()).isEqualTo("0.23");
                            });
            assertThat(proposal.path("rowResolutions").size()).isEqualTo(resolved ? 1 : 0);
            var comparison = proposal.path("comparisons").get(0);
            assertThat(comparison.path("expected").decimalValue()).isEqualByComparingTo(closing);
            if (!resolved)
                return;
            assertThat(comparison.path("remaining").decimalValue()).isZero();
            assertThat(proposal.at("/rowResolutions/0/sources").valueStream().map(source -> source.path("fileId").asText()))
                            .contains(bookingsId, statementId);
            verifyNoInteractions(ai);

            mvc.perform(post(route + "/confirm").with(owner).with(csrf()).contentType("application/json")
                            .content(json.writeValueAsBytes(Map.of("token", proposal.path("token").asText()))))
                            .andExpect(status().isOk());
            var reloaded = reconstruction.reconstructCurrent(workspace).client().getAccounts().getFirst();
            assertThat(reloaded.getCurrentAmount(LocalDate.of(2026, 12, 3).atStartOfDay()))
                            .isEqualTo(new BigDecimal(closing).movePointRight(Values.Amount.precision()).longValueExact());
            assertThat(reloaded.getTransactions()).filteredOn(tx -> tx.getType() == AccountTransaction.Type.INTEREST)
                            .hasSize(count).allSatisfy(tx -> {
                                assertThat(tx.getGrossValue()).isEqualTo(Money.of("EUR", 87));
                                assertThat(tx.getMonetaryAmount()).isEqualTo(Money.of("EUR", 64));
                                assertThat(tx.getUnitSum(Unit.Type.TAX)).isEqualTo(Money.of("EUR", 23));
                            });
        }
        finally
        {
            closeReviewRun(route);
        }
    }

    @Test
    @SuppressWarnings("nls")
    void previewsEachCashEffectWhenBothOffsettingRowsAreNew() throws Exception
    {
        var csv = new MockMultipartFile("files", "checking.csv", "text/csv", """
                        datetime;date;type;amount;tax;currency;description
                        2026-03-16T18:42:02.984050Z;2026-03-16;Tax adjustment;0.03;;EUR;Tax Refund
                        2026-03-16T18:42:02.984003Z;2026-03-16;Tax adjustment;0;-0.03;EUR;Tax Optimisation
                        """.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        var run = upload(csv);
        String route = base + "/" + run.path("id").asText();
        when(ai.reviewModel(false)).thenReturn("standard");
        when(ai.reviewModel(true)).thenReturn("standard");
        when(ai.review(anyList(), anyList(), anyBoolean()))
                        .thenReturn(new ReconciliationAi.ReviewResponse(json.createArrayNode(), 10, 5));

        var scope = read(mvc.perform(post(route + "/review/disclosure").with(owner).with(csrf())).andExpect(status().isOk()));
        var reviewed = sendBookingReview(route, scope).path("proposal");
        var alternatives = reviewed.at("/review/findings/0/alternatives");
        assertThat(alternatives.valueStream().toList()).hasSize(2).allMatch(row -> !row.path("existing").asBoolean());
        var byLine = alternatives.valueStream().collect(java.util.stream.Collectors.toMap(
                        row -> row.at("/omitted/line").asInt(), row -> row.at("/comparisons/0/after").decimalValue()));
        assertThat(byLine.get(2)).isEqualByComparingTo("-0.03");
        assertThat(byLine.get(3)).isEqualByComparingTo("0.03");
        closeReviewRun(route);
    }

    @SuppressWarnings("nls")
    private JsonNode sendBookingReview(String route, JsonNode disclosure) throws Exception
    {
        return read(mvc.perform(post(route + "/review").with(owner).with(csrf()).contentType("application/json")
                        .content(json.writeValueAsBytes(Map.of("token", disclosure.path("token").asText()))))
                        .andExpect(status().isOk()));
    }

    @Test
    @SuppressWarnings("nls")
    void offersReviewForARemainingDifferenceWithOnlyPreviouslyBookedRows() throws Exception
    {
        var initial = upload(csv());
        String initialRoute = base + "/" + initial.path("id").asText();
        mvc.perform(post(initialRoute + "/confirm").with(owner).with(csrf())
                        .contentType("application/json").content(json.writeValueAsBytes(
                                        Map.of("token", initial.at("/proposal/token").asText())))).andExpect(status().isOk());
        closeReviewRun(initialRoute);

        var repeated = upload(csv());
        String repeatedRoute = base + "/" + repeated.path("id").asText();
        var control = new Control(accountId, null, LocalDate.of(2025, 11, 15), "75.34",
                        new Source(repeated.at("/files/0/id").asText(), 2));
        var decisions = new Decisions(List.of(), List.of(control), List.of());
        var query = read(mvc.perform(put(repeatedRoute).with(owner).with(csrf()).contentType("application/json")
                        .content(json.writeValueAsBytes(decisions))).andExpect(status().isOk()));
        assertThat(query.at("/proposal/changes").valueStream().toList()).isEmpty();
        assertThat(query.at("/proposal/reviewAvailable").asBoolean()).isTrue();
        when(ai.reviewModel(false)).thenReturn("standard");
        when(ai.reviewModel(true)).thenReturn("standard");
        var scope = read(mvc.perform(post(repeatedRoute + "/review/disclosure").with(owner).with(csrf()))
                        .andExpect(status().isOk()));
        assertThat(scope.at("/groups/0/rows/0/bookings/0").asText()).startsWith("DUPLICATE");
        assertThat(scope.at("/groups/0/rows/0/accountScope").asText()).isNotBlank()
                        .isEqualTo(scope.at("/balances/0/accountScope").asText());
        closeReviewRun(repeatedRoute);
    }

    @Test
    void previewsAndCommitsLocalReconciliationExactlyOnce() throws Exception
    {
        var initial = upload(csv());
        assertThat(revision()).isEqualTo(initial.path("proposal").path("dataVersion").asLong());
        assertThat(balance()).isZero();
        var document = initial.path("files").path(0).path("id").asText();
        var control = new Control(accountId, null, LocalDate.of(2025, 11, 15), "75.35", new Source(document, 0));
        var adjustment = new Action(ActionType.CASH_ADJUSTMENT, control.source(), null, null, null, control, null);
        var decisions = new Decisions(List.of(new FileDecision(document, true, accountId, null, null, null)), List.of(control), List.of(adjustment));
        var url = base + "/" + initial.path("id").asText();
        var preview = read(mvc.perform(put(url).with(owner).with(csrf()).contentType("application/json")
                        .content(json.writeValueAsBytes(decisions))).andExpect(status().isOk())
                        .andExpect(jsonPath("$.proposal.canConfirm").value(true))
                        .andExpect(jsonPath("$.proposal.comparisons[0].before").value(0))
                        .andExpect(jsonPath("$.proposal.comparisons[0].after").value(75.35)));
        long before = revision();
        var token = preview.path("proposal").path("token").asText();
        for (int i = 0; i < 2; i++)
            mvc.perform(post(url + "/confirm").with(owner).with(csrf()).contentType("application/json")
                            .content(json.writeValueAsBytes(Map.of("token", token))))
                            .andExpect(status().isOk()).andExpect(jsonPath("$.dataVersion").value(before + 1));
        assertThat(balance()).isEqualTo(7535);
        assertThat(database.fetchCount(DSL.table("reconciliation_audit"),
                        DSL.field("workspace_id", UUID.class).eq(workspace))).isEqualTo(1);
        verifyNoInteractions(ai);
    }

    @Test
    void ignoresInvalidAiSuggestionsAndRequiresScopedConsent() throws Exception
    {
        var initial = upload(csv());
        var url = base + "/" + initial.path("id").asText();
        var invalid = json.writeValueAsBytes(Map.of("token", UUID.randomUUID()));
        mvc.perform(post(url + "/analyze").with(owner).with(csrf()).contentType("application/json").content(invalid))
                        .andExpect(status().isBadRequest());
        var disclosure = read(mvc.perform(post(url + "/disclosure").with(owner).with(csrf()))
                        .andExpect(status().isOk()));
        when(ai.analyze(any())).thenReturn(json.readTree("""
                        [{"fileId":"unexpected","line":2,"kind":"BOOKING","amount":"1000","currency":"EUR",
                        "date":"2025-11-14","role":"DEPOSIT","identifier":"","column":-1}]
                        """));
        mvc.perform(post(url + "/analyze").with(owner).with(csrf()).contentType("application/json")
                        .content(json.writeValueAsBytes(Map.of("token", disclosure.path("token").asText()))))
                        .andExpect(status().isOk()).andExpect(jsonPath("$.proposal.suggestedActions").isEmpty());
        verify(ai).analyze(any());
        mvc.perform(get(url).with(oidcLogin().oidcUser(principal(UUID.randomUUID().toString()))))
                        .andExpect(status().isNotFound());
        assertThat(balance()).isZero();
    }

    @Test
    void reportsAnUnreadablePdfAndExcludesItFromAiAnalysis() throws Exception
    {
        var scan = new MockMultipartFile("files", "scan.pdf", "application/pdf", pdf());
        var initial = upload(scan);
        var url = base + "/" + initial.path("id").asText();
        assertThat(initial.at("/files/0/hasReadableText").asBoolean()).isFalse();
        assertThat(initial.at("/status/0/issues/0").asText()).contains("no readable text");
        assertThat(initial.at("/proposal/canConfirm").asBoolean()).isFalse();
        mvc.perform(post(url + "/disclosure").with(owner).with(csrf())).andExpect(status().isBadRequest());
        verify(ai, never()).analyze(any());

        var mixed = read(mvc.perform(multipart(base).file(scan).file(csv()).with(owner).with(csrf()))
                        .andExpect(status().isOk()));
        var mixedUrl = base + "/" + mixed.path("id").asText();
        String scanId = mixed.at("/files/0/id").asText();
        String csvId = mixed.at("/files/1/id").asText();
        var disclosure = read(mvc.perform(post(mixedUrl + "/disclosure").with(owner).with(csrf()))
                        .andExpect(status().isOk())
                        .andExpect(jsonPath("$.recipient").value("https://api.openai.com/v1/chat/completions")));
        assertThat(disclosure.path("excerpts").valueStream().map(excerpt -> excerpt.path("fileId").asText()).toList())
                        .isNotEmpty().containsOnly(csvId);

        when(ai.analyze(any())).thenReturn(json.createArrayNode());
        mvc.perform(post(mixedUrl + "/analyze").with(owner).with(csrf()).contentType("application/json")
                        .content(json.writeValueAsBytes(Map.of("token", disclosure.path("token").asText()))))
                        .andExpect(status().isOk()).andExpect(jsonPath("$.status[1].aiReviewed").value(true))
                        .andExpect(jsonPath("$.status[0].fileId").value(scanId))
                        .andExpect(jsonPath("$.status[0].aiReviewed").value(false));
        verify(ai).analyze(any());
        assertThat(balance()).isZero();
    }

    @Test
    @SuppressWarnings("nls")
    void showsIndependentBookingChangesInBlockedPreviewWithoutWriting()
                    throws Exception
    {
        var broken = new MockMultipartFile("files", "checking-executions.csv", "text/csv", """
                        Buchungstag;Geschäftstag;Stück / Nom.;Bezeichnung;WKN;Währung;Ausführungskurs;Umsatz in EUR
                        14.11.2025;13.11.2025;5;Example ETF;A1JX52;EUR;140,00;700,00
                        """.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        var result = read(mvc.perform(multipart(base).file(broken).file(csv()).with(owner).with(csrf()))
                        .andExpect(status().isOk()));
        var proposal = result.path("proposal");
        assertThat(proposal.path("issues")).isNotEmpty();
        assertThat(proposal.path("canConfirm").asBoolean()).isFalse();
        assertThat(proposal.path("changes").valueStream().map(change -> change.path("fileName").asText()).toList())
                        .containsExactly("checking.csv");
        assertThat(balance()).isZero();
    }

    @Test
    void rejectsAnAiDepositFromABlockedDepotCsv() throws Exception
    {
        var initial = upload(new MockMultipartFile("files", "checking-depot.csv", "text/csv",
                        ("Buchungstag;Geschäftstag;Stück / Nom.;Bezeichnung;WKN;Währung;Ausführungskurs;Umsatz in EUR\n"
                                        + "14.11.2025;13.11.2025;5;Example ETF;A1JX52;EUR;140,00;700,00\n")
                                                        .getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        var url = base + "/" + initial.path("id").asText();
        var file = initial.path("files").path(0).path("id").asText();
        assertThat(initial.path("proposal").path("issues").isEmpty()).isFalse();
        var disclosure = read(mvc.perform(post(url + "/disclosure").with(owner).with(csrf()))
                        .andExpect(status().isOk()));
        when(ai.analyze(any())).thenReturn(json.valueToTree(List.of(
                        Map.of("fileId", file, "line", 2, "kind", "BOOKING", "amount", "700.00",
                                        "currency", "EUR", "date", "2025-11-14", "role", "DEPOSIT"))));
        mvc.perform(post(url + "/analyze").with(owner).with(csrf()).contentType("application/json")
                        .content(json.writeValueAsBytes(Map.of("token", disclosure.path("token").asText()))))
                        .andExpect(status().isOk()).andExpect(jsonPath("$.proposal.suggestedActions").isEmpty())
                        .andExpect(jsonPath("$.proposal.changes").isEmpty())
                        .andExpect(jsonPath("$.proposal.canConfirm").value(false));
        assertThat(balance()).isZero();
    }

    @Test
    void validatesAnExplicitPdfBookingAndDiscardsUnapprovedSuggestionsWhenTheFileIsExcluded() throws Exception
    {
        var initial = upload(new MockMultipartFile("files", "checking.pdf", "application/pdf",
                        pdf("14.11.2025 Einzahlung 75,35 EUR", "14.11.2025 ETF Kauf 700,00 EUR")));
        var url = base + "/" + initial.path("id").asText();
        var file = initial.path("files").path(0).path("id").asText();
        var disclosure = read(mvc.perform(post(url + "/disclosure").with(owner).with(csrf()))
                        .andExpect(status().isOk()));
        when(ai.analyze(any())).thenReturn(json.valueToTree(List.of(
                        Map.of("fileId", file, "line", 1, "kind", "BOOKING", "amount", "75.35",
                                        "currency", "EUR", "date", "2025-11-14", "role", "DEPOSIT"),
                        Map.of("fileId", file, "line", 2, "kind", "BOOKING", "amount", "700.00",
                                        "currency", "EUR", "date", "2025-11-14", "role", "DEPOSIT"))));
        var analyzed = read(mvc.perform(post(url + "/analyze").with(owner).with(csrf()).contentType("application/json")
                        .content(json.writeValueAsBytes(Map.of("token", disclosure.path("token").asText()))))
                        .andExpect(status().isOk()).andExpect(jsonPath("$.proposal.suggestedActions.length()").value(1)));
        var action = json.treeToValue(analyzed.path("proposal").path("suggestedActions").path(0), Action.class);
        var fileDecision = new FileDecision(file, true, accountId, null, null, null);
        mvc.perform(put(url).with(owner).with(csrf()).contentType("application/json")
                        .content(json.writeValueAsBytes(new Decisions(List.of(fileDecision), List.of(), List.of()))))
                        .andExpect(status().isOk()).andExpect(jsonPath("$.proposal.suggestedActions").isEmpty());
        var preview = read(mvc.perform(put(url).with(owner).with(csrf()).contentType("application/json")
                        .content(json.writeValueAsBytes(new Decisions(List.of(fileDecision), List.of(), List.of(action)))))
                        .andExpect(status().isOk()).andExpect(jsonPath("$.proposal.changes[0].ai").value(true)));
        assertThat(balance()).isZero();
        mvc.perform(post(url + "/confirm").with(owner).with(csrf()).contentType("application/json")
                        .content(json.writeValueAsBytes(Map.of("token", preview.path("proposal").path("token").asText()))))
                        .andExpect(status().isOk());
        assertThat(balance()).isEqualTo(7535);
    }

    @Test
    void readsUnsupportedCashStatementWithVerifiedAiEvidence() throws Exception
    {
        var client = reconstruction.reconstructCurrent(workspace).client();
        var security = new Security("Example issuer", "USD");
        security.setIsin("US67066G1040");
        client.addSecurity(security);
        portfolios.appendClientDelta(workspace, revision(), client, portfolios.classificationToken(workspace));
        var initial = upload(new MockMultipartFile("files", "checking.pdf", "application/pdf", pdf(
                        "Perioden-Kontoauszug: EUR-Konto", "Buchungstag Erläuterungen Valuta Belastung Gutschrift",
                        "in EUR in EUR", "Kontostand in EUR am 31.10.2025 0,00",
                        "14.11.2025 Coupons/Dividende 13.11.2025 1,95", "Example issuer", "ISIN US67066G1040",
                        "STK 12",
                        "Kontostand in EUR am 30.11.2025 1,95")));
        assertThat(initial.path("proposal").path("issues")).isNotEmpty();
        String url = base + "/" + initial.path("id").asText();
        String file = initial.path("files").path(0).path("id").asText();
        var closing = Map.of("fileId", file, "line", 9, "kind", "BALANCE", "amount", "1.95",
                        "currency", "EUR", "date", "2025-11-30");
        var dividend = Map.of("fileId", file, "line", 5, "kind", "BOOKING", "amount", "1.95",
                        "currency", "EUR", "date", "2025-11-14", "role", "DIVIDEND", "identifier", "US67066G1040");
        var wrong = new java.util.LinkedHashMap<>(dividend);
        wrong.put("amount", "99.00");
        when(ai.analyze(any())).thenReturn(json.valueToTree(List.of(wrong)));
        var disclosure = read(mvc.perform(post(url + "/disclosure").with(owner).with(csrf())).andExpect(status().isOk()));
        mvc.perform(post(url + "/analyze").with(owner).with(csrf()).contentType("application/json")
                        .content(json.writeValueAsBytes(Map.of("token", disclosure.path("token").asText()))))
                        .andExpect(status().isOk()).andExpect(jsonPath("$.proposal.changes[0].after.amount").value("1.95"))
                        .andExpect(jsonPath("$.proposal.changes[0].ai").value(false))
                        .andExpect(jsonPath("$.proposal.canConfirm").value(true));
        disclosure = read(mvc.perform(post(url + "/disclosure").with(owner).with(csrf())).andExpect(status().isOk()));
        when(ai.analyze(any())).thenReturn(json.valueToTree(List.of(closing, dividend)));
        var analyzed = read(mvc.perform(post(url + "/analyze").with(owner).with(csrf()).contentType("application/json")
                        .content(json.writeValueAsBytes(Map.of("token", disclosure.path("token").asText()))))
                        .andExpect(status().isOk()).andExpect(jsonPath("$.proposal.canConfirm").value(true))
                        .andExpect(jsonPath("$.proposal.issues").isEmpty())
                        .andExpect(jsonPath("$.proposal.changes[0].ai").value(true))
                        .andExpect(jsonPath("$.proposal.changes[0].source.line").value(5))
                        .andExpect(jsonPath("$.proposal.comparisons[0].remaining").value(0)));
        assertThat(balance()).isZero();
        mvc.perform(post(url + "/confirm").with(owner).with(csrf()).contentType("application/json")
                        .content(json.writeValueAsBytes(Map.of("token", analyzed.path("proposal").path("token").asText()))))
                        .andExpect(status().isOk());
        assertThat(balance()).isEqualTo(195);

        assertThat(reconstruction.reconstructCurrent(workspace).client().getAccounts().getFirst().getTransactions().getFirst().getShares())
                        .isEqualTo(Values.Share.factorize(12));
        var repeat = upload(new MockMultipartFile("files", "checking.pdf", "application/pdf", pdf(
                        "Opening balance 2025-10-31 0.00 EUR", "2025-11-14 Dividend 1.95 EUR", "ISIN US67066G1040",
                        "Closing balance 2025-11-30 1.95 EUR")));
        String repeatUrl = base + "/" + repeat.path("id").asText();
        var repeatDisclosure = read(mvc.perform(post(repeatUrl + "/disclosure").with(owner).with(csrf())).andExpect(status().isOk()));
        when(ai.analyze(any())).thenReturn(json.createArrayNode());
        mvc.perform(post(repeatUrl + "/analyze").with(owner).with(csrf()).contentType("application/json")
                        .content(json.writeValueAsBytes(Map.of("token", repeatDisclosure.path("token").asText()))))
                        .andExpect(status().isOk()).andExpect(jsonPath("$.proposal.issues").isEmpty())
                        .andExpect(jsonPath("$.proposal.changes").isEmpty());
    }

    @Test
    void verifiesMixedBookingsWithoutAnInstitutionSpecificLayout() throws Exception
    {
        var initial = upload(new MockMultipartFile("files", "checking.pdf", "application/pdf", pdf(
                        "Account activity in EUR", "Opening balance 2025-10-31 0.00 EUR",
                        "2025-11-05 deposit +1 020.00 EUR", "2025-11-12 fee -2.00 EUR",
                        "2025-11-14 interest payment 0.75 EUR", "Closing balance 2025-11-30 1 018.75 EUR")));
        String url = base + "/" + initial.path("id").asText();
        String file = initial.path("files").path(0).path("id").asText();
        var disclosure = read(mvc.perform(post(url + "/disclosure").with(owner).with(csrf())).andExpect(status().isOk()));
        when(ai.analyze(any())).thenReturn(json.valueToTree(List.of(
                        Map.of("fileId", file, "kind", "BALANCE", "line", 6, "amount", "1018.75", "currency", "EUR", "date", "2025-11-30"),
                        Map.of("fileId", file, "kind", "BOOKING", "line", 3, "role", "DEPOSIT", "amount", "1020.00",
                                        "currency", "EUR", "date", "2025-11-05"),
                        Map.of("fileId", file, "kind", "BOOKING", "line", 4, "role", "FEES", "amount", "-2.00",
                                        "currency", "EUR", "date", "2025-11-12"),
                        Map.of("fileId", file, "kind", "BOOKING", "line", 5, "role", "INTEREST", "amount", "0.75",
                                        "currency", "EUR", "date", "2025-11-14"))));
        mvc.perform(post(url + "/analyze").with(owner).with(csrf()).contentType("application/json")
                        .content(json.writeValueAsBytes(Map.of("token", disclosure.path("token").asText()))))
                        .andExpect(status().isOk()).andExpect(jsonPath("$.proposal.issues").isEmpty())
                        .andExpect(jsonPath("$.proposal.canConfirm").value(true))
                        .andExpect(jsonPath("$.proposal.changes.length()").value(3))
                        .andExpect(jsonPath("$.proposal.comparisons[0].remaining").value(0));
    }

    @Test
    void keepsTheClosingBalanceOfAnAiReviewedStatementWithoutTransactions() throws Exception
    {
        var initial = upload(new MockMultipartFile("files", "checking.pdf", "application/pdf", pdf(
                        "Buchungstag Erläuterungen Wert Belastung Gutschrift", "in EUR in EUR",
                        "Es wurden keine Transaktionen vorgenommen.", "Kontostand in EUR am 30.11.2025 1,95")));
        String url = base + "/" + initial.path("id").asText();
        String file = initial.path("files").path(0).path("id").asText();
        var disclosure = read(mvc.perform(post(url + "/disclosure").with(owner).with(csrf())).andExpect(status().isOk()));
        when(ai.analyze(any())).thenReturn(json.valueToTree(List.of(Map.of("fileId", file, "line", 4, "kind", "BALANCE",
                        "amount", "1.95", "currency", "EUR", "date", "2025-11-30"))));
        mvc.perform(post(url + "/analyze").with(owner).with(csrf()).contentType("application/json")
                        .content(json.writeValueAsBytes(Map.of("token", disclosure.path("token").asText()))))
                        .andExpect(status().isOk()).andExpect(jsonPath("$.proposal.issues").isEmpty())
                        .andExpect(jsonPath("$.proposal.changes").isEmpty())
                        .andExpect(jsonPath("$.proposal.comparisons[0].expected").value(1.95));
    }

    @Test
    void comparesHoldingsCsvByWknAndIsinWithoutPassingValuationsToTheBookingImporter() throws Exception
    {
        var client = reconstruction.reconstructCurrent(workspace).client();
        var depot = new Portfolio("Example Depot");
        depot.setReferenceAccount(client.getAccounts().getFirst());
        client.addPortfolio(depot);
        var security = new Security("Example Fund", "EUR");
        security.setWkn("A1TEST");
        security.setIsin("DE000A1TEST8");
        client.addSecurity(security);
        var delivery = new PortfolioTransaction();
        delivery.setDateTime(LocalDate.of(2025, 11, 1).atStartOfDay());
        delivery.setSecurity(security);
        delivery.setType(PortfolioTransaction.Type.DELIVERY_INBOUND);
        delivery.setMonetaryAmount(Money.of("EUR", 20000));
        delivery.setShares(Values.Share.factorize(2.5));
        depot.addTransaction(delivery);
        var issuer = new Security("Example Issuer", "EUR");
        issuer.setIsin("DE000A2TEST7");
        client.addSecurity(issuer);
        var issuerDelivery = new PortfolioTransaction();
        issuerDelivery.setDateTime(LocalDate.of(2025, 11, 1).atStartOfDay());
        issuerDelivery.setSecurity(issuer);
        issuerDelivery.setType(PortfolioTransaction.Type.DELIVERY_INBOUND);
        issuerDelivery.setMonetaryAmount(Money.of("EUR", 20000));
        issuerDelivery.setShares(Values.Share.factorize(5));
        depot.addTransaction(issuerDelivery);
        portfolios.appendClientDelta(workspace, revision(), client, portfolios.classificationToken(workspace));

        var positionsWkn = new MockMultipartFile("files", "example-overview.csv", "text/csv", """
                        ;
                        Stück / Nominale;Bezeichnung;WKN;Typ;Währung;Aktueller Kurs;Wert in EUR;Datum;
                        2,500;Example Fund;A1TEST;ETF;EUR;123,45;308,62;27.11.2025;
                        5;Example Issuer Inc.;A2TEST;Aktie;EUR;50,00;250,00;27.11.2025;

                        Depotwert;EUR;308,62;
                        Datum:;30.11.2025;20:29;
                        """.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        var positionsIsin = new MockMultipartFile("files", "example-positions.csv", "text/csv", """
                        DATUM,KUNDENNUMMER,DEPOTNUMMER,ISIN,WKN,ASSETKLASSE,STÜCKE,MARKTKURS PRO STÜCK,MARKTWERT,KURSDATUM
                        2025-11-30 19:30:00,12345678,123456789,DE000A1TEST8,A1TEST,ETF,"2,5","123,45","308,62",2025-11-27 22:02:58
                        """.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        var positionsPdf = new MockMultipartFile("files", "example.pdf", "application/pdf",
                        pdf("Net worth statement as of 30.11.2025", "2,500 Stk. Example Fund", "WTS 13.10.36", "ISIN: DE000A1TEST8"));
        var initial = read(mvc.perform(multipart(base).file(positionsWkn).file(positionsIsin).file(positionsPdf).with(owner).with(csrf()))
                        .andExpect(status().isOk()).andExpect(jsonPath("$.proposal.issues").isEmpty())
                        .andExpect(jsonPath("$.proposal.changes").isEmpty()).andExpect(jsonPath("$.proposal.canConfirm").value(false))
                        .andExpect(jsonPath("$.status[0].holdings").value(true)).andExpect(jsonPath("$.status[0].columns").isEmpty())
                        .andExpect(jsonPath("$.status[1].holdings").value(true)).andExpect(jsonPath("$.proposal.comparisons.length()").value(4))
                        .andExpect(jsonPath("$.proposal.comparisons[0].date").value("2025-11-30"))
                        .andExpect(jsonPath("$.proposal.comparisons[0].remaining").value(0))
                        .andExpect(jsonPath("$.proposal.comparisons[1].remaining").value(0))
                        .andExpect(jsonPath("$.proposal.comparisons[2].remaining").value(0))
                        .andExpect(jsonPath("$.proposal.comparisons[3].remaining").value(0)));

        var url = base + "/" + initial.path("id").asText();
        var file = initial.path("files").path(0).path("id").asText();
        var disclosure = read(mvc.perform(post(url + "/disclosure").with(owner).with(csrf())).andExpect(status().isOk()));
        when(ai.analyze(any())).thenReturn(json.valueToTree(List.of(
                        Map.of("fileId", file, "kind", "BOOKING", "line", 3, "role", "DEPOSIT", "amount", "308.62"),
                        Map.of("fileId", file, "kind", "POSITION", "line", 3, "identifier", "A1TEST",
                                        "date", "2025-11-30", "shares", "2.5"))));
        mvc.perform(post(url + "/analyze").with(owner).with(csrf()).contentType("application/json")
                        .content(json.writeValueAsBytes(Map.of("token", disclosure.path("token").asText()))))
                        .andExpect(status().isOk()).andExpect(jsonPath("$.status[0].ai").value(true))
                        .andExpect(jsonPath("$.proposal.issues").isEmpty()).andExpect(jsonPath("$.proposal.changes").isEmpty())
                        .andExpect(jsonPath("$.proposal.suggestedActions").isEmpty())
                        .andExpect(jsonPath("$.proposal.comparisons[0].remaining").value(0))
                        .andExpect(jsonPath("$.proposal.comparisons[1].remaining").value(0));

        var unassigned = upload(new MockMultipartFile("files", "inventory.csv", "text/csv", """
                        Date;ISIN;Shares;Market Value
                        2025-11-30;DE000A1TEST8;2.5;308.62
                        2025-11-30;DE000A2TEST7;5;250.00
                        """.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        String unassignedId = unassigned.path("files").path(0).path("id").asText();
        String unassignedUrl = base + "/" + unassigned.path("id").asText();
        var assignmentDisclosure = read(mvc.perform(post(unassignedUrl + "/disclosure").with(owner).with(csrf())).andExpect(status().isOk()));
        when(ai.analyze(any())).thenReturn(json.valueToTree(List.of(Map.of("fileId", unassignedId, "line", 2, "kind", "OWNER",
                        "role", "PORTFOLIO", "identifier", depot.getUUID()))));
        mvc.perform(post(unassignedUrl + "/analyze").with(owner).with(csrf()).contentType("application/json")
                        .content(json.writeValueAsBytes(Map.of("token", assignmentDisclosure.path("token").asText()))))
                        .andExpect(status().isOk()).andExpect(jsonPath("$.status[0].portfolioId").value(depot.getUUID()))
                        .andExpect(jsonPath("$.status[0].ai").value(true))
                        .andExpect(jsonPath("$.proposal.issues").isEmpty())
                        .andExpect(jsonPath("$.proposal.comparisons.length()").value(2));
    }

    @Test
    void rejectsAStalePreview() throws Exception
    {
        var initial = upload(csv());
        var url = base + "/" + initial.path("id").asText();
        var file = initial.path("files").path(0).path("id").asText();
        var control = new Control(accountId, null, LocalDate.of(2025, 11, 15), "75.35", new Source(file, 0));
        var action = new Action(ActionType.CASH_ADJUSTMENT, control.source(), null, null, null, control, null);
        var preview = read(mvc.perform(put(url).with(owner).with(csrf()).contentType("application/json")
                        .content(json.writeValueAsBytes(new Decisions(List.of(new FileDecision(file, true, accountId, null, null, null)),
                                        List.of(), List.of(action))))).andExpect(status().isOk()));
        database.update(WORKSPACES).set(WORKSPACES.DATA_VERSION, WORKSPACES.DATA_VERSION.plus(1))
                        .where(WORKSPACES.ID.eq(workspace)).execute();
        mvc.perform(post(url + "/confirm").with(owner).with(csrf()).contentType("application/json")
                        .content(json.writeValueAsBytes(Map.of("token", preview.path("proposal").path("token").asText()))))
                        .andExpect(status().isConflict());
        assertThat(balance()).isZero();
    }

    @Test
    void preparesCsvAndMultilineCashPdfWithoutTheProvider() throws Exception
    {
        var statement = new MockMultipartFile("files", "checking-2025.pdf", "application/pdf",
                        pdf("Umsatzliste", "Datum Erlaeuterung Betrag EUR", "14.11.25 Example merchant",
                                        "Debit card", "-3,19"));
        var preview = read(mvc.perform(multipart(base).file(csv()).file(statement).with(owner).with(csrf()))
                        .andExpect(status().isOk()).andExpect(jsonPath("$.proposal.canConfirm").value(true))
                        .andExpect(jsonPath("$.proposal.changes.length()").value(2))
                        .andExpect(jsonPath("$.proposal.comparisons[0].after").value(72.16)));
        assertThat(balance()).isZero();
        var url = base + "/" + preview.path("id").asText();
        mvc.perform(post(url + "/confirm").with(owner).with(csrf()).contentType("application/json")
                        .content(json.writeValueAsBytes(Map.of("token", preview.path("proposal").path("token").asText()))))
                        .andExpect(status().isOk());
        assertThat(balance()).isEqualTo(7216);
        verifyNoInteractions(ai);
    }

    @Test
    void rollsBackBookingsAndRevisionWhenTheAuditWriteFails() throws Exception
    {
        var run = upload(csv());
        var url = base + "/" + run.path("id").asText();
        var source = new Source(run.path("files").path(0).path("id").asText(), 0);
        var control = new Control(accountId, null, LocalDate.of(2025, 11, 15), "75.35", source);
        var action = new Action(ActionType.CASH_ADJUSTMENT, source, null, null, null, control, null);
        var request = new Decisions(List.of(new FileDecision(source.fileId(), true, accountId, null, null, null)),
                        List.of(control), List.of(action));
        var preview = read(mvc.perform(put(url).with(owner).with(csrf()).contentType("application/json")
                        .content(json.writeValueAsBytes(request))).andExpect(status().isOk()));
        long version = revision();
        database.execute("ALTER TABLE reconciliation_audit ADD CHECK (workspace_id <> {0})", DSL.inline(workspace));
        mvc.perform(post(url + "/confirm").with(owner).with(csrf()).contentType("application/json")
                        .content(json.writeValueAsBytes(Map.of("token", preview.path("proposal").path("token").asText()))))
                        .andExpect(status().isConflict());
        assertThat(balance()).isZero();
        assertThat(revision()).isEqualTo(version);
    }

    @Test
    void combinesExistingDeletionAndNewAdjustmentInOneRevision() throws Exception
    {
        var client = ClientFactory.duplicate(reconstruction.reconstructCurrent(workspace).client());
        var duplicate = new AccountTransaction();
        duplicate.setType(AccountTransaction.Type.DEPOSIT);
        duplicate.setDateTime(LocalDate.of(2025, 8, 31).atStartOfDay());
        duplicate.setMonetaryAmount(Money.of("EUR", 10000));
        client.getAccounts().getFirst().addTransaction(duplicate);
        portfolios.appendClientDelta(workspace, revision(), client, portfolios.classificationToken(workspace));
        assertThat(balance()).isEqualTo(10000);

        var run = upload(csv());
        var url = base + "/" + run.path("id").asText();
        var source = new Source(run.path("files").path(0).path("id").asText(), 0);
        var control = new Control(accountId, null, LocalDate.of(2025, 11, 15), "75.35", source);
        var remove = new Action(ActionType.DELETE, source, duplicate.getUUID(), null, null, null, null);
        var adjust = new Action(ActionType.CASH_ADJUSTMENT, source, null, null, null, control, null);
        var request = new Decisions(List.of(new FileDecision(source.fileId(), true, accountId, null, null, null)),
                        List.of(control), List.of(remove, adjust));
        var preview = read(mvc.perform(put(url).with(owner).with(csrf()).contentType("application/json")
                        .content(json.writeValueAsBytes(request))).andExpect(status().isOk())
                        .andExpect(jsonPath("$.proposal.changes.length()").value(2)));
        long initial = revision();
        mvc.perform(post(url + "/confirm").with(owner).with(csrf()).contentType("application/json")
                        .content(json.writeValueAsBytes(Map.of("token", preview.path("proposal").path("token").asText()))))
                        .andExpect(status().isOk()).andExpect(jsonPath("$.dataVersion").value(initial + 1));
        assertThat(balance()).isEqualTo(7535);
        assertThat(reconstruction.reconstructCurrent(workspace).client().getAllTransactions())
                        .noneMatch(pair -> pair.getTransaction().getUUID().equals(duplicate.getUUID()));
    }

    @Test
    void previewsCashWhileOneApprovalCoversAllThreeSpinOffRows() throws Exception
    {
        var client = reconstruction.reconstructCurrent(workspace).client();
        var depot = new Portfolio("Broker Depot");
        depot.setReferenceAccount(client.getAccounts().getFirst());
        client.addPortfolio(depot);
        portfolios.appendClientDelta(workspace, revision(), client, portfolios.classificationToken(workspace));
        var spinOff = new MockMultipartFile("files", "broker.csv", "text/csv", """
                        date;account_type;category;type;name;symbol;shares;amount;fee;tax;transaction_id
                        2025-11-14;DEFAULT;CORPORATE_ACTION;SPIN_OFF;Example Warrant;US69932A1135;6.1332;;;;b9999999-3333-4444-5555-000000000001
                        2025-11-14;DEFAULT;CORPORATE_ACTION;SPIN_OFF_CANCELLED;Example Warrant;US69932A1135;-6.1332;;;;b9999999-3333-4444-5555-000000000002
                        2025-11-14;DEFAULT;CORPORATE_ACTION;SPIN_OFF;Example Warrant;US69932A1135;6.1332;;;;b9999999-3333-4444-5555-000000000003
                        """.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        var opened = read(mvc.perform(multipart(base).file(spinOff).file(csv()).with(owner).with(csrf()))
                        .andExpect(status().isOk()));
        var document = opened.path("files").path(0).path("id").asText();
        var url = base + "/" + opened.path("id").asText();
        var files = List.of(new FileDecision(document, false, accountId, depot.getUUID(), null, null));
        var pending = new Decisions(files, List.of(), List.of());
        mvc.perform(put(url).with(owner).with(csrf()).contentType("application/json").content(json.writeValueAsBytes(pending)))
                        .andExpect(status().isOk()).andExpect(jsonPath("$.proposal.canConfirm").value(false))
                        .andExpect(jsonPath("$.proposal.issues").isEmpty())
                        .andExpect(jsonPath("$.proposal.comparisons[0].after").value(75.35))
                        .andExpect(jsonPath("$.proposal.spinOffs[0].lines", org.hamcrest.Matchers.contains(2, 3, 4)))
                        .andExpect(jsonPath("$.proposal.spinOffs[0].shares").value(6.1332));
        var approved = new Decisions(files, List.of(), List.of(),
                        List.of(new SpinOffApproval(new Source(document, 4), depot.getUUID())));
        var preview = read(mvc.perform(put(url).with(owner).with(csrf()).contentType("application/json")
                        .content(json.writeValueAsBytes(approved))).andExpect(status().isOk())
                        .andExpect(jsonPath("$.proposal.canConfirm").value(true)).andExpect(jsonPath("$.proposal.changes.length()").value(2)));
        assertThat(balance()).isZero();
        mvc.perform(post(url + "/confirm").with(owner).with(csrf()).contentType("application/json")
                        .content(json.writeValueAsBytes(Map.of("token", preview.path("proposal").path("token").asText()))))
                        .andExpect(status().isOk());
        assertThat(balance()).isEqualTo(7535);
        assertThat(reconstruction.reconstructCurrent(workspace).client().getPortfolios().getFirst().getTransactions())
                        .singleElement().satisfies(transaction -> {
                            assertThat(transaction.getType()).isEqualTo(PortfolioTransaction.Type.DELIVERY_INBOUND);
                            assertThat(transaction.getShares()).isEqualTo(Values.Share.factorize(6.1332));
                            assertThat(transaction.getDateTime()).isEqualTo(LocalDate.of(2025, 11, 14).atStartOfDay());
                            assertThat(transaction.getNote()).contains("acquisition cost unknown", "broker.csv", "2, 3, 4");
                        });
    }

    private MockMultipartFile csv()
    {
        return new MockMultipartFile("files", "checking.csv", "text/csv",
                        "Datum;Betrag;Währung\n14.11.2025;75,35;EUR\n".getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }

    private static byte[] pdf(String... lines) throws Exception
    {
        try (var document = new PDDocument(); var output = new ByteArrayOutputStream())
        {
            var page = new PDPage();
            document.addPage(page);
            try (var stream = new PDPageContentStream(document, page))
            {
                stream.setFont(new PDType1Font(Standard14Fonts.FontName.HELVETICA), 12);
                stream.beginText();
                stream.newLineAtOffset(40, 750);
                stream.setLeading(16);
                for (String line : lines)
                {
                    stream.showText(line);
                    stream.newLine();
                }
                stream.endText();
            }
            document.save(output);
            return output.toByteArray();
        }
    }

    private JsonNode upload(MockMultipartFile file) throws Exception
    {
        return read(mvc.perform(multipart(base).file(file).with(owner).with(csrf())).andExpect(status().isOk()));
    }

    private JsonNode read(org.springframework.test.web.servlet.ResultActions result) throws Exception
    {
        return json.readTree(result.andReturn().getResponse().getContentAsByteArray());
    }

    private long balance()
    {
        return reconstruction.reconstructCurrent(workspace).client().getAccounts().getFirst()
                        .getCurrentAmount(LocalDate.of(2025, 11, 16).atStartOfDay());
    }

    private long revision()
    {
        return database.select(WORKSPACES.DATA_VERSION).from(WORKSPACES).where(WORKSPACES.ID.eq(workspace))
                        .fetchSingle(WORKSPACES.DATA_VERSION);
    }

    private PortfolioOidcPrincipal principal(String sub)
    {
        var claims = Map.<String, Object>of("sub", sub, "iss", OidcTestConfiguration.ISSUER, "preferred_username", sub); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        var token = new OidcIdToken("test", Instant.now(), Instant.now().plusSeconds(600), claims);
        var oidc = new DefaultOidcUser(List.of(new SimpleGrantedAuthority("ROLE_USER")), token);
        return new PortfolioOidcPrincipal(provisioning.provision(oidc), oidc);
    }
}
