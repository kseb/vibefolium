package name.abuchen.portfolio.headless;

import static name.abuchen.portfolio.headless.db.tables.EconomicEvents.ECONOMIC_EVENTS;
import static name.abuchen.portfolio.headless.db.tables.Securities.SECURITIES;
import static name.abuchen.portfolio.headless.db.tables.TransactionLegs.TRANSACTION_LEGS;
import static name.abuchen.portfolio.headless.db.tables.Users.USERS;
import static name.abuchen.portfolio.headless.db.tables.Workspaces.WORKSPACES;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.oidcLogin;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.math.BigDecimal;
import java.nio.file.Files;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.eclipse.core.runtime.NullProgressMonitor;
import org.jooq.DSLContext;
import org.jooq.impl.DSL;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.core.oidc.OidcIdToken;
import org.springframework.security.oauth2.core.oidc.user.DefaultOidcUser;
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.OidcLoginRequestPostProcessor;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import com.fasterxml.jackson.databind.ObjectMapper;

import name.abuchen.portfolio.model.Account;
import name.abuchen.portfolio.model.AccountTransaction;
import name.abuchen.portfolio.model.BuySellEntry;
import name.abuchen.portfolio.model.Client;
import name.abuchen.portfolio.model.ClientFactory;
import name.abuchen.portfolio.model.ClientReconstruction;
import name.abuchen.portfolio.model.Portfolio;
import name.abuchen.portfolio.model.PortfolioTransaction;
import name.abuchen.portfolio.model.Security;
import name.abuchen.portfolio.model.SecurityPrice;
import name.abuchen.portfolio.model.Transaction;
import name.abuchen.portfolio.money.Money;
import name.abuchen.portfolio.money.Values;
import name.abuchen.portfolio.snapshot.ClientSnapshot;

@SpringBootTest
@AutoConfigureMockMvc
@Import(OidcTestConfiguration.class)
class TransactionSharesCorrectionIntegrationTest extends PostgresIntegrationTest
{
    @Autowired private MockMvc mvc;
    @Autowired private DSLContext database;
    @Autowired private ObjectMapper mapper;
    @Autowired private OidcUserProvisioningService provisioning;
    @Autowired private WorkspaceRepository workspaces;
    @Autowired private DatabasePortfolioRepository portfolios;
    @MockitoSpyBean private DatabaseClientReconstructionService reconstruction;
    @Autowired private PlatformTransactionManager transactionManager;

    private UUID workspaceId;
    private UUID ownerId;
    private OidcLoginRequestPostProcessor owner;
    private Client client;
    private Account account;
    private Portfolio portfolio;
    private Security security;
    private Security other;
    private BuySellEntry sellEntry;
    private final LocalDate today = LocalDate.now();

    @BeforeEach
    void setUp()
    {
        database.deleteFrom(WORKSPACES).execute();
        database.deleteFrom(USERS).execute();
        var principal = principal("correction-owner");
        ownerId = principal.localUser().id();
        owner = oidcLogin().oidcUser(principal);
        workspaceId = workspaces.createDatabase(ownerId, "Correction", "EUR").id();

        client = new Client();
        client.setBaseCurrency("EUR");
        account = new Account("Cash");
        account.setCurrencyCode("EUR");
        client.addAccount(account);
        portfolio = new Portfolio("Main");
        portfolio.setReferenceAccount(account);
        client.addPortfolio(portfolio);

        security = security("corr-sec", "Zero-share target");
        other = security("corr-other", "Unrelated holding");
        sellEntry = trade(security, PortfolioTransaction.Type.BUY, today.minusMonths(2), 20, 20);
        sellEntry = trade(security, PortfolioTransaction.Type.SELL, today.minusMonths(1), 0, 20);
        trade(other, PortfolioTransaction.Type.BUY, today.minusMonths(3), 5, 5);

        var dividend = new AccountTransaction(today.minusMonths(2).atTime(12, 0), "EUR", 100L, security,
                        AccountTransaction.Type.DIVIDENDS);
        account.addTransaction(dividend);
        portfolios.importClient(workspaceId, client);
    }

    private String sellTransactionId()
    {
        return sellEntry.getPortfolioTransaction().getUUID();
    }

    @Test
    void correctsZeroShareSellToFullQuantityAndClosesPosition() throws Exception
    {
        var before = reconstructedSnapshotShares(security);
        assertThat(before).isEqualTo(Values.Share.factorize(20));
        long version = revision();

        correct(sellTransactionId(), "20", version).andExpect(status().isOk())
                        .andExpect(jsonPath("$.dataVersion").value(version + 1))
                        .andExpect(jsonPath("$.transactionId").value(sellTransactionId()));

        assertThat(revision()).isEqualTo(version + 1);
        assertThat(reconstructedSnapshotShares(security)).isZero();
        var sold = reconstructedTransaction(sellTransactionId());
        assertThat(sold.getShares()).isEqualTo(Values.Share.factorize(20));
        // Both the security (portfolio) and cash (account) legs carry the corrected quantity.
        var legs = database.selectFrom(TRANSACTION_LEGS).where(TRANSACTION_LEGS.EVENT_ID.eq(sellEventId())).fetch();
        assertThat(legs).extracting(leg -> leg.getSharesScaled()).containsOnly(Values.Share.factorize(20));
    }

    @Test
    void partialCorrectionLeavesExpectedHolding() throws Exception
    {
        long version = revision();
        correct(sellTransactionId(), "10", version).andExpect(status().isOk());
        assertThat(reconstructedSnapshotShares(security)).isEqualTo(Values.Share.factorize(10));
    }

    @Test
    void correctionPreservesEventLegAndPpIdentity() throws Exception
    {
        var eventId = sellEventId();
        var legIds = database.selectFrom(TRANSACTION_LEGS).where(TRANSACTION_LEGS.EVENT_ID.eq(eventId)).fetch()
                        .stream().map(leg -> leg.getId()).toList();
        var externalIds = database.selectFrom(TRANSACTION_LEGS).where(TRANSACTION_LEGS.EVENT_ID.eq(eventId)).fetch()
                        .stream().map(leg -> leg.getPpExternalId()).toList();
        var eventCount = database.fetchCount(ECONOMIC_EVENTS, ECONOMIC_EVENTS.WORKSPACE_ID.eq(workspaceId));
        var legCount = database.fetchCount(TRANSACTION_LEGS, TRANSACTION_LEGS.WORKSPACE_ID.eq(workspaceId));
        var importedAt = database.select(ECONOMIC_EVENTS.IMPORTED_AT).from(ECONOMIC_EVENTS)
                        .where(ECONOMIC_EVENTS.ID.eq(eventId)).fetchSingle(ECONOMIC_EVENTS.IMPORTED_AT);

        correct(sellTransactionId(), "20", revision()).andExpect(status().isOk());

        assertThat(database.fetchCount(ECONOMIC_EVENTS, ECONOMIC_EVENTS.WORKSPACE_ID.eq(workspaceId)))
                        .isEqualTo(eventCount);
        assertThat(database.fetchCount(TRANSACTION_LEGS, TRANSACTION_LEGS.WORKSPACE_ID.eq(workspaceId)))
                        .isEqualTo(legCount);
        assertThat(database.selectFrom(TRANSACTION_LEGS).where(TRANSACTION_LEGS.EVENT_ID.eq(eventId)).fetch()
                        .stream().map(leg -> leg.getId())).containsExactlyInAnyOrderElementsOf(legIds);
        assertThat(database.selectFrom(TRANSACTION_LEGS).where(TRANSACTION_LEGS.EVENT_ID.eq(eventId)).fetch()
                        .stream().map(leg -> leg.getPpExternalId())).containsExactlyInAnyOrderElementsOf(externalIds);
        assertThat(database.select(ECONOMIC_EVENTS.IMPORTED_AT).from(ECONOMIC_EVENTS)
                        .where(ECONOMIC_EVENTS.ID.eq(eventId)).fetchSingle(ECONOMIC_EVENTS.IMPORTED_AT))
                                        .isEqualTo(importedAt);
    }

    @Test
    void unrelatedTransactionsAndAmountDateSecurityUnchanged() throws Exception
    {
        var before = database.selectFrom(TRANSACTION_LEGS).where(TRANSACTION_LEGS.WORKSPACE_ID.eq(workspaceId))
                        .and(TRANSACTION_LEGS.EVENT_ID.ne(sellEventId())).fetch();
        correct(sellTransactionId(), "20", revision()).andExpect(status().isOk());
        var after = database.selectFrom(TRANSACTION_LEGS).where(TRANSACTION_LEGS.WORKSPACE_ID.eq(workspaceId))
                        .and(TRANSACTION_LEGS.EVENT_ID.ne(sellEventId())).fetch();
        assertThat(after).hasSameSizeAs(before);
        for (var original : before)
        {
            var current = database.selectFrom(TRANSACTION_LEGS).where(TRANSACTION_LEGS.ID.eq(original.getId()))
                            .fetchSingle();
            assertThat(current.getAmountMinor()).isEqualTo(original.getAmountMinor());
            assertThat(current.getTransactionTime()).isEqualTo(original.getTransactionTime());
            assertThat(current.getSecurityId()).isEqualTo(original.getSecurityId());
            assertThat(current.getSharesScaled()).isEqualTo(original.getSharesScaled());
        }
        var sold = reconstructedTransaction(sellTransactionId());
        assertThat(sold.getAmount()).isEqualTo(sellEntry.getPortfolioTransaction().getAmount());
        assertThat(sold.getDateTime()).isEqualTo(sellEntry.getPortfolioTransaction().getDateTime());
        assertThat(sold.getSecurity().getUUID()).isEqualTo(security.getUUID());
    }

    @Test
    void noOpCorrectionKeepsRevisionCacheAndAudit() throws Exception
    {
        long version = revision();
        Client cached = reconstruction.reconstructCurrent(workspaceId).client();
        clearInvocations(reconstruction);
        correct(sellTransactionId(), "0", version).andExpect(status().isOk())
                        .andExpect(jsonPath("$.dataVersion").value(version))
                        .andExpect(jsonPath("$.auditId").value(org.hamcrest.Matchers.nullValue()));
        assertThat(revision()).isEqualTo(version);
        assertThat(database.fetchCount(DSL.table("transaction_shares_audit"))).isZero();
        verify(reconstruction, never()).invalidate(workspaceId);
        assertThat(reconstruction.reconstructCurrent(workspaceId).client()).isSameAs(cached);
    }

    @Test
    void staleRevisionRejected() throws Exception
    {
        long version = revision();
        correct(sellTransactionId(), "20", version - 1).andExpect(status().isConflict())
                        .andExpect(jsonPath("$.code").value("WORKSPACE_REVISION_CONFLICT"));
        assertThat(revision()).isEqualTo(version);
        assertThat(database.fetchCount(DSL.table("transaction_shares_audit"))).isZero();
    }

    @Test
    void validationFailureRollsBackWithoutAudit() throws Exception
    {
        long version = revision();
        var before = database.selectFrom(TRANSACTION_LEGS).where(TRANSACTION_LEGS.WORKSPACE_ID.eq(workspaceId)).fetch();
        for (String body : List.of("{\"shares\":-1}", "{\"shares\":\"0.123456789\"}", "{\"shares\":\"x\"}",
                        "{\"shares\":\"0.000000001\"}"))
            mvc.perform(patch(sharesUrl(sellTransactionId())).with(owner).with(csrf())
                            .param("expectedDataVersion", Long.toString(version)).contentType("application/json")
                            .content(body)).andExpect(status().isBadRequest());
        assertThat(revision()).isEqualTo(version);
        assertThat(database.fetchCount(DSL.table("transaction_shares_audit"))).isZero();
        assertThat(database.selectFrom(TRANSACTION_LEGS).where(TRANSACTION_LEGS.WORKSPACE_ID.eq(workspaceId)).fetch())
                        .containsExactlyInAnyOrderElementsOf(before);
    }

    @Test
    void cacheInvalidatedOnlyAfterCommit() throws Exception
    {
        Client cached = reconstruction.reconstructCurrent(workspaceId).client();
        long version = revision();
        clearInvocations(reconstruction);
        var transaction = new TransactionTemplate(transactionManager);
        transaction.executeWithoutResult(status -> {
            try { correct(sellTransactionId(), "20", version).andExpect(status().isOk()); }
            catch (Exception e) { throw new RuntimeException(e); }
            verify(reconstruction, never()).invalidate(workspaceId);
            status.setRollbackOnly();
        });
        assertThat(revision()).isEqualTo(version);
        assertThat(reconstruction.reconstructCurrent(workspaceId).client()).isSameAs(cached);
        transaction.executeWithoutResult(tx -> {
            try { correct(sellTransactionId(), "20", version).andExpect(status().isOk()); }
            catch (Exception e) { throw new RuntimeException(e); }
            verify(reconstruction, never()).invalidate(workspaceId);
        });
        verify(reconstruction, times(1)).invalidate(workspaceId);
        assertThat(revision()).isEqualTo(version + 1);
        assertThat(reconstruction.reconstructCurrent(workspaceId).client()).isNotSameAs(cached);
    }

    @Test
    void auditStoresOldAndNewQuantity() throws Exception
    {
        correct(sellTransactionId(), "20", revision()).andExpect(status().isOk());
        var rows = database.select(DSL.field("old_shares_scaled", Long.class), DSL.field("new_shares_scaled", Long.class),
                        DSL.field("transaction_pp_external_id", String.class), DSL.field("user_id", UUID.class),
                        DSL.field("reason", String.class)).from(DSL.table("transaction_shares_audit")).fetch();
        assertThat(rows).hasSize(1);
        assertThat(rows.get(0).value1()).isZero();
        assertThat(rows.get(0).value2()).isEqualTo(Values.Share.factorize(20));
        assertThat(rows.get(0).value3()).isEqualTo(sellTransactionId());
        assertThat(rows.get(0).value4()).isEqualTo(ownerId);
        assertThat(rows.get(0).value5()).isEqualTo("fix");
    }

    @Test
    void reconstructionContainsCorrectedShares() throws Exception
    {
        correct(sellTransactionId(), "20", revision()).andExpect(status().isOk());
        Client reconstructed = reconstruction.reconstructCurrent(workspaceId).client();
        var sold = reconstructedTransaction(sellTransactionId());
        assertThat(sold.getShares()).isEqualTo(Values.Share.factorize(20));
        assertThat(sold.getType()).isEqualTo(PortfolioTransaction.Type.SELL);
        assertThat(sold.getSecurity().getUUID()).isEqualTo(security.getUUID());
        assertThat(sold.getAmount()).isEqualTo(sellEntry.getPortfolioTransaction().getAmount());
        assertThat(sold.getDateTime()).isEqualTo(sellEntry.getPortfolioTransaction().getDateTime());
    }

    @Test
    void exportReloadPreservesCorrection() throws Exception
    {
        correct(sellTransactionId(), "20", revision()).andExpect(status().isOk());
        byte[] exported = mvc.perform(get("/api/workspaces/{id}/export", workspaceId).with(owner))
                        .andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray();
        var file = Files.createTempFile("shares-correction-export-", ".xml");
        try
        {
            Files.write(file, exported);
            Client reloaded = ClientFactory.load(file.toFile(), null, new NullProgressMonitor());
            var sold = reloaded.getPortfolios().stream().flatMap(p -> p.getTransactions().stream())
                            .filter(t -> t.getUUID().equals(sellTransactionId())).findFirst().orElseThrow();
            assertThat(sold.getShares()).isEqualTo(Values.Share.factorize(20));
            assertThat(sold.getUUID()).isEqualTo(sellTransactionId());
            assertThat(sold.getAmount()).isEqualTo(sellEntry.getPortfolioTransaction().getAmount());
            assertThat(sold.getDateTime()).isEqualTo(sellEntry.getPortfolioTransaction().getDateTime());
            assertThat(sold.getSecurity().getUUID()).isEqualTo(security.getUUID());
            assertThat(new PortfolioService(reloaded).getOverview().holdings()).extracting(h -> h.securityId())
                            .doesNotContain(security.getUUID());
        }
        finally { Files.deleteIfExists(file); }
    }

    @Test
    void unsupportedTypeRejected() throws Exception
    {
        // A DIVIDEND is a standalone account transaction without share semantics.
        String dividendId = client.getAccounts().getFirst().getTransactions().stream()
                        .filter(t -> t.getType() == AccountTransaction.Type.DIVIDENDS).findFirst().orElseThrow()
                        .getUUID();
        mvc.perform(post(sharesUrl(dividendId) + "-preview").with(owner).with(csrf())
                        .contentType("application/json").content("{\"shares\":20}")).andExpect(status().isBadRequest())
                        .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("quantity correction")));
        mvc.perform(patch(sharesUrl(dividendId)).with(owner).with(csrf())
                        .param("expectedDataVersion", Long.toString(revision())).contentType("application/json")
                        .content("{\"shares\":20}")).andExpect(status().isBadRequest());
        assertThat(database.fetchCount(DSL.table("transaction_shares_audit"))).isZero();
    }

    @Test
    void foreignWorkspaceAndUnknownTransactionInaccessible() throws Exception
    {
        var foreign = oidcLogin().oidcUser(principal("correction-other"));
        mvc.perform(post(sharesUrl(sellTransactionId()) + "-preview").with(foreign).with(csrf())
                        .contentType("application/json").content("{\"shares\":20}")).andExpect(status().isNotFound());
        UUID empty = workspaces.createDatabase(ownerId, "Empty correction", "EUR").id();
        mvc.perform(post("/api/workspaces/{id}/transactions/{tx}/shares-preview", empty, sellTransactionId())
                        .with(owner).with(csrf()).contentType("application/json").content("{\"shares\":20}"))
                        .andExpect(status().isNotFound());
        mvc.perform(post(sharesUrl("missing") + "-preview").with(owner).with(csrf()).contentType("application/json")
                        .content("{\"shares\":20}")).andExpect(status().isNotFound());
    }

    @Test
    void correctedClosedPositionNoLongerBlocksValuation() throws Exception
    {
        UUID unpricedWorkspace = workspaces.createDatabase(ownerId, "Unpriced correction", "EUR").id();
        Client unpriced = new Client();
        unpriced.setBaseCurrency("EUR");
        Account cash = new Account("Cash");
        cash.setCurrencyCode("EUR");
        unpriced.addAccount(cash);
        Portfolio book = new Portfolio("Book");
        book.setReferenceAccount(cash);
        unpriced.addPortfolio(book);
        Security target = new Security("Unpriced target", "EUR");
        unpriced.addSecurity(target);
        BuySellEntry sell = tradeOn(unpriced, book, cash, target, PortfolioTransaction.Type.BUY,
                        today.minusMonths(2), 20, 20);
        sell = tradeOn(unpriced, book, cash, target, PortfolioTransaction.Type.SELL, today.minusMonths(1), 0, 20);
        portfolios.importClient(unpricedWorkspace, unpriced);

        long version = workspaces.findById(unpricedWorkspace).orElseThrow().dataVersion();
        assertThat(holding(unpricedWorkspace, target)).isEqualTo(Values.Share.factorize(20));
        assertThat(new PortfolioService(reconstruction.reconstructCurrent(unpricedWorkspace).client())
                        .getOverview().holdings()).extracting(h -> h.securityId()).contains(target.getUUID());

        mvc.perform(patch("/api/workspaces/{id}/transactions/{tx}/shares", unpricedWorkspace,
                        sell.getPortfolioTransaction().getUUID()).with(owner).with(csrf())
                        .param("expectedDataVersion", Long.toString(version)).contentType("application/json")
                        .content("{\"shares\":20}")).andExpect(status().isOk());

        assertThat(holding(unpricedWorkspace, target)).isZero();
        assertThat(new PortfolioService(reconstruction.reconstructCurrent(unpricedWorkspace).client())
                        .getOverview().holdings()).extracting(h -> h.securityId()).doesNotContain(target.getUUID());
    }

    @ParameterizedTest
    @ValueSource(doubles = { 20, 200, 100 })
    void realRegressionValuesClosePositions(double quantity) throws Exception
    {
        UUID target = workspaces.createDatabase(ownerId, "Regression " + quantity, "EUR").id();
        Client fixture = new Client();
        fixture.setBaseCurrency("EUR");
        Account cash = new Account("Cash");
        cash.setCurrencyCode("EUR");
        fixture.addAccount(cash);
        Portfolio book = new Portfolio("Book");
        book.setReferenceAccount(cash);
        fixture.addPortfolio(book);
        Security held = new Security("Regression target", "EUR");
        fixture.addSecurity(held);
        tradeOn(fixture, book, cash, held, PortfolioTransaction.Type.BUY, today.minusMonths(2), quantity, quantity);
        BuySellEntry sell = tradeOn(fixture, book, cash, held, PortfolioTransaction.Type.SELL, today.minusMonths(1),
                        0, quantity);
        portfolios.importClient(target, fixture);

        long version = workspaces.findById(target).orElseThrow().dataVersion();
        assertThat(holding(target, held)).isEqualTo(Values.Share.factorize(quantity));
        mvc.perform(patch("/api/workspaces/{id}/transactions/{tx}/shares", target, sell.getPortfolioTransaction().getUUID())
                        .with(owner).with(csrf()).param("expectedDataVersion", Long.toString(version))
                        .contentType("application/json").content("{\"shares\":" + quantity + "}"))
                        .andExpect(status().isOk());
        assertThat(holding(target, held)).isZero();
    }

    private long holding(UUID workspaceId, Security selected)
    {
        Client reconstructed = reconstruction.reconstructCurrent(workspaceId).client();
        Security inClient = reconstructed.getSecurities().stream()
                        .filter(s -> s.getUUID().equals(selected.getUUID())).findFirst().orElseThrow();
        var snapshot = ClientSnapshot.create(reconstructed,
                        new name.abuchen.portfolio.money.CurrencyConverterImpl(
                                        new name.abuchen.portfolio.money.ExchangeRateProviderFactory(reconstructed),
                                        "EUR"),
                        today);
        var position = snapshot.getJointPortfolio().getPositionsBySecurity().get(inClient);
        return position == null ? 0 : position.getShares();
    }

    private long reconstructedSnapshotShares(Security selected)
    {
        return holding(workspaceId, selected);
    }

    private PortfolioTransaction reconstructedTransaction(String ppExternalId)
    {
        Client reconstructed = reconstruction.reconstructCurrent(workspaceId).client();
        return reconstructed.getPortfolios().stream().flatMap(p -> p.getTransactions().stream())
                        .filter(t -> t.getUUID().equals(ppExternalId)).findFirst().orElseThrow();
    }

    private UUID sellEventId()
    {
        return database.select(TRANSACTION_LEGS.EVENT_ID).from(TRANSACTION_LEGS)
                        .where(TRANSACTION_LEGS.PP_EXTERNAL_ID.eq(sellTransactionId())).fetchSingle(TRANSACTION_LEGS.EVENT_ID);
    }

    private ResultActions correct(String transactionId, String shares, long version) throws Exception
    {
        return mvc.perform(patch(sharesUrl(transactionId)).with(owner).with(csrf())
                        .param("expectedDataVersion", Long.toString(version)).contentType("application/json")
                        .content("{\"shares\":" + shares + ",\"reason\":\"fix\"}"));
    }

    private String sharesUrl(String transactionId)
    {
        return "/api/workspaces/" + workspaceId + "/transactions/" + transactionId + "/shares";
    }

    private long revision()
    {
        return workspaces.findById(workspaceId).orElseThrow().dataVersion();
    }

    private Security security(String id, String name)
    {
        Security result = ClientReconstruction.security(id);
        result.setName(name);
        result.setIsin("DE0000000001");
        result.setTickerSymbol("TEST.DE");
        result.setCurrencyCode("EUR");
        result.addPrice(new SecurityPrice(today.minusYears(4), Values.Quote.factorize(10)));
        result.addPrice(new SecurityPrice(today.minusDays(1), Values.Quote.factorize(12)));
        client.addSecurity(result);
        return result;
    }

    private BuySellEntry trade(Security selected, PortfolioTransaction.Type type, LocalDate date, double shares,
                    double amount)
    {
        return tradeOn(client, portfolio, account, selected, type, date, shares, amount);
    }

    private static BuySellEntry tradeOn(Client target, Portfolio book, Account cash, Security selected,
                    PortfolioTransaction.Type type, LocalDate date, double shares, double amount)
    {
        var entry = new BuySellEntry(book, cash);
        entry.setType(type);
        entry.setDate(date.atTime(12, 0));
        entry.setSecurity(selected);
        entry.setShares(Values.Share.factorize(shares));
        entry.setMonetaryAmount(Money.of("EUR", Values.Amount.factorize(amount)));
        entry.insert();
        return entry;
    }

    private PortfolioOidcPrincipal principal(String subject)
    {
        var now = Instant.now();
        var oidc = new DefaultOidcUser(List.of(new SimpleGrantedAuthority("ROLE_USER")),
                        new OidcIdToken("id-token", now, now.plusSeconds(300),
                                        Map.of("iss", OidcTestConfiguration.ISSUER, "sub", subject, "name", subject))); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        return new PortfolioOidcPrincipal(provisioning.provision(oidc), oidc);
    }
}
