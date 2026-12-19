package name.abuchen.portfolio.headless;

import static name.abuchen.portfolio.headless.db.tables.Securities.SECURITIES;
import static name.abuchen.portfolio.headless.db.tables.Users.USERS;
import static name.abuchen.portfolio.headless.db.tables.Workspaces.WORKSPACES;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.oidcLogin;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.math.BigDecimal;
import java.nio.file.Files;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

import org.eclipse.core.runtime.NullProgressMonitor;
import org.jooq.DSLContext;
import org.jooq.impl.DSL;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.core.oidc.OidcIdToken;
import org.springframework.security.oauth2.core.oidc.user.DefaultOidcUser;
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.OidcLoginRequestPostProcessor;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import com.fasterxml.jackson.databind.ObjectMapper;

import name.abuchen.portfolio.headless.db.tables.records.SecuritiesRecord;
import name.abuchen.portfolio.headless.db.tables.records.SecurityClassificationStatesRecord;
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

@SpringBootTest
@AutoConfigureMockMvc
@Import(OidcTestConfiguration.class)
class DatabaseSecurityDetailIntegrationTest extends PostgresIntegrationTest
{
    @Autowired private MockMvc mvc;
    @Autowired private DSLContext database;
    @Autowired private ObjectMapper mapper;
    @Autowired private OidcUserProvisioningService provisioning;
    @Autowired private WorkspaceRepository workspaces;
    @Autowired private DatabasePortfolioRepository portfolios;
    @MockitoSpyBean private DatabaseClientReconstructionService reconstruction;
    @Autowired private AutomaticTaxonomyService automaticTaxonomies;
    @Autowired private ClassificationPersistenceService classifications;
    @Autowired private PlatformTransactionManager transactionManager;
    @MockitoBean private MarketDataDemandService marketData;

    private UUID workspaceId;
    private Client client;
    private Security security;
    private Security sold;
    private Portfolio first;
    private Portfolio second;
    private Account account;
    private OidcLoginRequestPostProcessor owner;
    private UUID ownerId;
    private final LocalDate today = LocalDate.now();

    @BeforeEach
    void setUp()
    {
        database.deleteFrom(WORKSPACES).execute();
        database.deleteFrom(USERS).execute();
        var principal = principal("owner");
        ownerId = principal.localUser().id();
        owner = oidcLogin().oidcUser(principal);
        workspaceId = workspaces.createDatabase(ownerId, "Security detail", "EUR").id();
        client = new Client();
        client.setBaseCurrency("EUR");
        account = new Account("Cash");
        account.setCurrencyCode("EUR");
        client.addAccount(account);
        first = new Portfolio("First");
        second = new Portfolio("Second");
        for (var portfolio : List.of(first, second))
        {
            portfolio.setReferenceAccount(account);
            client.addPortfolio(portfolio);
        }
        // A non-UUID PP identifier must survive the route and reconstruction unchanged.
        security = security("stable-held-security", "Held ETF");
        sold = security("stable-sold-security", "Sold ETF");
        trade(security, first, PortfolioTransaction.Type.BUY, today.minusMonths(8), 2, 20);
        trade(security, second, PortfolioTransaction.Type.BUY, today.minusMonths(6), 3, 30);
        var dividend = new AccountTransaction(today.minusMonths(2).atTime(12, 0), "EUR", 400L, security,
                        AccountTransaction.Type.DIVIDENDS);
        dividend.addUnit(new Transaction.Unit(Transaction.Unit.Type.TAX, Money.of("EUR", 100)));
        account.addTransaction(dividend);
        trade(sold, first, PortfolioTransaction.Type.BUY, today.minusYears(3), 2, 20);
        trade(sold, first, PortfolioTransaction.Type.SELL, today.minusYears(2), 2, 24);
        portfolios.importClient(workspaceId, client);
    }

    @Test
    void securityTableFiltersAndPaginatesWithoutReturningSoldPositionsAsHoldings() throws Exception
    {
        String base = "/api/workspaces/" + workspaceId;
        mvc.perform(get(base + "/security-list").with(owner).param("q", "test.de").param("size", "1"))
                        .andExpect(status().isOk()).andExpect(jsonPath("$.totalElements").value(2))
                        .andExpect(jsonPath("$.totalPages").value(2)).andExpect(jsonPath("$.rows.length()").value(1))
                        .andExpect(jsonPath("$.rows[0].name").value("Held ETF"));
        mvc.perform(get(base + "/security-list").with(owner).param("page", "1").param("size", "1"))
                        .andExpect(status().isOk()).andExpect(jsonPath("$.rows[0].name").value("Sold ETF"));
        mvc.perform(get(base + "/security-list").with(owner).param("q", "Sold").param("direction", "DESC"))
                        .andExpect(status().isOk()).andExpect(jsonPath("$.totalElements").value(1))
                        .andExpect(jsonPath("$.rows[0].name").value("Sold ETF"));
        mvc.perform(get(base + "/holdings").with(owner).param("q", "eur"))
                        .andExpect(status().isOk()).andExpect(jsonPath("$.totalElements").value(1))
                        .andExpect(jsonPath("$.rows[0].securityId").value(security.getUUID()))
                        .andExpect(jsonPath("$.rows[0].totalShares").value(5));
        mvc.perform(get(base + "/holdings").with(owner).param("q", "sold"))
                        .andExpect(status().isOk()).andExpect(jsonPath("$.rows").isEmpty());
        mvc.perform(get(base + "/holdings").with(owner).param("page", "-1"))
                        .andExpect(status().isBadRequest());
        mvc.perform(get(base + "/overview").with(owner).param("includeHoldings", "false"))
                        .andExpect(status().isOk()).andExpect(jsonPath("$.holdings").isEmpty())
                        .andExpect(jsonPath("$.dataVersion").value(revision()));
        var other = oidcLogin().oidcUser(principal("other-list-user"));
        for (String suffix : List.of("/holdings", "/security-list"))
            mvc.perform(get(base + suffix).with(other)).andExpect(status().isNotFound());
    }

    @Test
    void ownedWorkspaceReturnsStableIdentityMetadataAndPrices() throws Exception
    {
        var detail = detail(security, "1Y");
        assertThat(detail.id()).isEqualTo(security.getUUID());
        assertThat(detail.isin()).isEqualTo(security.getIsin());
        assertThat(detail.latestPrice().amount()).isEqualByComparingTo("12");
        assertThat(detail.priceHistory()).isNotEmpty().allSatisfy(point -> {
            assertThat(point.date()).isBetween(today.minusYears(1), today);
            assertThat(point.value().currency()).isEqualTo("EUR");
        });
        verify(marketData).ensureHistorical(workspaceId, today.minusYears(1), today,
                        MarketDataDemandReason.SECURITY_CHART_RANGE_MISSING, Set.of(security.getUUID()));
    }

    @Test
    void currentSharesAndValueMatchReconstructedPPClient() throws Exception
    {
        var detail = detail(security, "1Y");
        var pp = new PortfolioService(reconstruction.reconstructCurrent(workspaceId).client());
        var holding = pp.getOverview().holdings().getFirst();
        assertThat(detail.totalShares()).isEqualByComparingTo("5").isEqualTo(holding.totalShares());
        assertThat(detail.currentMarketValue()).isEqualTo(holding.currentMarketValue());
        assertThat(detail.valueInBaseCurrency().amount()).isEqualByComparingTo("60");
    }

    @Test
    void holdingsByPortfolioMatchPP() throws Exception
    {
        var detail = detail(security, "1Y");
        var pp = new PortfolioService(reconstruction.reconstructCurrent(workspaceId).client());
        assertThat(detail.holdings()).isEqualTo(pp.getSecurity(security.getUUID()).holdings()).hasSize(2);
        assertThat(detail.holdings()).extracting(ApiDtos.SecurityHolding::portfolioId)
                        .containsExactly(first.getUUID(), second.getUUID());
        assertThat(detail.holdings()).extracting(h -> h.shares().intValue()).containsExactly(2, 3);
    }

    @Test
    void allReportingPeriodsUseExistingPPPerformancePath() throws Exception
    {
        var pp = new PortfolioService(reconstruction.reconstructCurrent(workspaceId).client());
        for (String period : List.of("1M", "3M", "6M", "YTD", "1Y", "3Y", "MAX"))
        {
            var interval = pp.securityInterval(security.getUUID(), period);
            var expected = pp.getSecurity(security.getUUID(), interval.getStart(), interval.getEnd()).performance();
            var actual = detail(security, period).performance();
            assertThat(actual).isEqualTo(expected);
            assertThat(actual.ttwror()).isNotNull();
            assertThat(actual.irr()).isNotNull();
        }
    }

    @Test
    void historicalSoldSecurityRetainsPerformanceAndTransactions() throws Exception
    {
        var detail = detail(sold, "MAX");
        assertThat(detail.totalShares()).isZero();
        assertThat(detail.currentMarketValue().amount()).isZero();
        assertThat(detail.holdings()).isEmpty();
        assertThat(detail.performance()).isNotNull();
        assertThat(detail.performance().from()).isEqualTo(today.minusYears(3).minusDays(1));
        assertThat(detail.performance().realizedGains().amount()).isEqualByComparingTo("4");
        mvc.perform(get(transactionUrl(sold)).with(owner)).andExpect(status().isOk())
                        .andExpect(jsonPath("$.length()").value(2))
                        .andExpect(jsonPath("$[1].type").value("SELL"));
    }

    @Test
    void canonicalTransactionsDoNotDuplicateLinkedLegsAndKeepDeliveriesFeesAndTaxes() throws Exception
    {
        first.addTransaction(new PortfolioTransaction(today.minusDays(5).atTime(12, 0), "EUR", 1200, security,
                        Values.Share.factorize(1), PortfolioTransaction.Type.DELIVERY_INBOUND, 0, 0));
        first.addTransaction(new PortfolioTransaction(today.minusDays(4).atTime(12, 0), "EUR", 1200, security,
                        Values.Share.factorize(1), PortfolioTransaction.Type.DELIVERY_OUTBOUND, 0, 0));
        portfolios.replaceClient(workspaceId, workspaces.findById(workspaceId).orElseThrow().dataVersion(), client);
        var response = mvc.perform(get(transactionUrl(security)).with(owner)).andExpect(status().isOk())
                        .andReturn().getResponse().getContentAsString();
        var transactions = mapper.readValue(response, ApiDtos.SecurityTransaction[].class);
        assertThat(transactions).extracting(ApiDtos.SecurityTransaction::type)
                        .containsExactly("BUY", "BUY", "DIVIDEND", "DELIVERY_INBOUND", "DELIVERY_OUTBOUND");
        assertThat(transactions).extracting(ApiDtos.SecurityTransaction::id).doesNotHaveDuplicates();
        assertThat(transactions[0].fees().amount()).isEqualByComparingTo("1");
        assertThat(transactions[2].taxes().amount()).isEqualByComparingTo("1");
        assertThat(transactions).containsExactlyElementsOf(new PortfolioService(
                        reconstruction.reconstructCurrent(workspaceId).client())
                                        .getSecurityTransactions(security.getUUID(), null, null));
    }

    @Test
    void foreignWorkspaceAndSecurityAreInaccessibleBeforeMarketData() throws Exception
    {
        var other = oidcLogin().oidcUser(principal("other"));
        mvc.perform(get(detailUrl(security)).with(other)).andExpect(status().isNotFound());
        mvc.perform(get(transactionUrl(security)).with(other)).andExpect(status().isNotFound());
        UUID empty = workspaces.createDatabase(ownerId, "Other owned workspace", "EUR").id();
        for (String suffix : List.of("", "/transactions"))
            mvc.perform(get("/api/workspaces/{id}/securities/{security}" + suffix, empty, security.getUUID())
                            .with(owner)).andExpect(status().isNotFound());
        verifyNoInteractions(marketData);
    }

    @Test
    void databaseAndPpIdsReturnTheSameDetailsTransactionsAndEditableMetadata() throws Exception
    {
        String dbId = securityRow().getId().toString();
        String base = "/api/workspaces/" + workspaceId + "/securities/";
        var expected = detail(security, "1Y");
        var response = mvc.perform(get(base + dbId).param("period", "1Y").with(owner))
                        .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(mapper.readValue(response, ApiDtos.SecurityDetail.class)).isEqualTo(expected);
        verify(marketData, times(2)).ensureHistorical(workspaceId, today.minusYears(1), today,
                        MarketDataDemandReason.SECURITY_CHART_RANGE_MISSING, Set.of(security.getUUID()));
        for (String suffix : List.of("/transactions", "/metadata"))
        {
            String pp = mvc.perform(get(base + security.getUUID() + suffix).with(owner))
                            .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
            String db = mvc.perform(get(base + dbId + suffix).with(owner))
                            .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
            assertThat(mapper.readTree(db)).isEqualTo(mapper.readTree(pp));
        }
        long version = revision();
        for (String id : List.of(dbId, security.getUUID()))
        {
            mvc.perform(patch(base + id).with(owner).with(csrf())
                            .param("expectedDataVersion", Long.toString(version))
                            .contentType("application/json").content("{\"name\":\"Edited " + version + "\"}"))
                            .andExpect(status().isOk()).andExpect(jsonPath("$.dataVersion").value(version + 1));
            for (String alias : List.of(dbId, security.getUUID()))
                mvc.perform(get(base + alias + "/metadata").with(owner)).andExpect(status().isOk())
                                .andExpect(jsonPath("$.name").value("Edited " + version));
            version++;
        }
        assertThat(securityRow().getPpExternalId()).isEqualTo(security.getUUID());
    }

    @Test
    void missingAndForeignIdsAreRejectedBeforeMarketDataForBothAliases() throws Exception
    {
        UUID empty = workspaces.createDatabase(ownerId, "Empty alias workspace", "EUR").id();
        var other = oidcLogin().oidcUser(principal("alias-other"));
        for (String id : List.of("missing", UUID.randomUUID().toString(), security.getUUID(),
                        securityRow().getId().toString()))
        {
            for (String suffix : List.of("", "/transactions", "/metadata"))
            {
                mvc.perform(get("/api/workspaces/{id}/securities/{security}" + suffix, empty, id).with(owner))
                                .andExpect(status().isNotFound());
                mvc.perform(get("/api/workspaces/{id}/securities/{security}" + suffix, workspaceId, id).with(other))
                                .andExpect(status().isNotFound());
            }
            mvc.perform(patch("/api/workspaces/{id}/securities/{security}", empty, id).with(owner).with(csrf())
                            .param("expectedDataVersion", "0").contentType("application/json").content("{}"))
                            .andExpect(status().isNotFound());
            mvc.perform(patch("/api/workspaces/{id}/securities/{security}", workspaceId, id).with(other).with(csrf())
                            .param("expectedDataVersion", Long.toString(revision()))
                            .contentType("application/json").content("{}"))
                            .andExpect(status().isNotFound());
        }
        for (String id : List.of("missing", UUID.randomUUID().toString()))
            for (String suffix : List.of("", "/transactions", "/metadata"))
                mvc.perform(get("/api/workspaces/{id}/securities/{security}" + suffix, workspaceId, id).with(owner))
                                .andExpect(status().isNotFound())
                                .andExpect(jsonPath("$.message").value("Security not found: " + id));
        verifyNoInteractions(marketData);
    }

    @Test
    void detailUsesRevisionCommittedDuringMarketDataDemand() throws Exception
    {
        Client before = reconstruction.reconstructCurrent(workspaceId).client();
        doAnswer(call -> {
            portfolios.upsertHistoricalPrices(workspaceId,
                            workspaces.findById(workspaceId).orElseThrow().dataVersion(),
                            List.of(new DatabasePortfolioRepository.HistoricalPriceUpdate(security.getUUID(), today,
                                            Values.Quote.factorize(15))), "TEST");
            return null;
        }).when(marketData).ensureHistorical(eq(workspaceId), any(), any(), any(), any());
        var detail = detail(security, "1Y");
        assertThat(detail.currentMarketValue().amount()).isEqualByComparingTo("75");
        assertThat(reconstruction.reconstructCurrent(workspaceId).client()).isNotSameAs(before);
    }

    @Test
    void unsupportedPeriodIsRejectedBeforeMarketData() throws Exception
    {
        mvc.perform(get(detailUrl(security)).param("period", "invalid").with(owner))
                        .andExpect(status().isBadRequest());
        verifyNoInteractions(marketData);
    }

    @Test
    void metadataEditPreservesDatabaseHistoryAndPPExportIdentity() throws Exception
    {
        automaticTaxonomies.ensureStandardTaxonomies(workspaceId);
        classifications.ensureEligibility(workspaceId);
        UUID dbId = securityRow().getId();
        classifications.setManual(workspaceId, dbId, AutomaticTaxonomy.SECTOR.key,
                        new ClassificationApiDtos.ManualClassificationRequest("MANUAL", List.of(
                                        new ClassificationApiDtos.ManualWeight("Industrials", new BigDecimal("100")))));
        var candidate = classifications.candidates(workspaceId, dbId, OffsetDateTime.now(), true).getFirst();
        var snapshot = new ClassificationSnapshot("TEST", "test", "1", today,
                        null, Map.of("Canada", new BigDecimal("100")), Map.of(), null, Map.of());
        var normalized = new ClassificationNormalization().normalize(snapshot);
        classifications.storeSnapshot(candidate, snapshot, normalized, true);
        var history = storedHistory();
        var manual = classificationStates("MANUAL");
        long version = revision();
        Client cached = reconstruction.reconstructCurrent(workspaceId).client();
        var identity = securityRow();

        patchMetadata(mapper.writeValueAsString(Map.of("name", " Corrected ETF ", "isin", " us0378331005 ",
                        "tickerSymbol", " NEW.DE ", "wkn", " 865985 ")), version)
                        .andExpect(status().isOk()).andExpect(jsonPath("$.dataVersion").value(version + 1));
        assertThat(revision()).isEqualTo(version + 1);
        assertThat(securityRow().getId()).isEqualTo(identity.getId());
        assertThat(securityRow().getPpExternalId()).isEqualTo(identity.getPpExternalId());
        assertThat(storedHistory()).isEqualTo(history);
        assertThat(classificationStates("MANUAL")).isEqualTo(manual);
        assertThat(classificationStates("AUTO")).allSatisfy(row -> {
            assertThat(row.getStatus()).isEqualTo("STALE");
            assertThat(row.getProposal()).isNull();
        });
        var refreshedCandidate = classifications.candidates(workspaceId, dbId,
                        OffsetDateTime.now().minusDays(7), false).getFirst();
        assertThat(refreshedCandidate.security().isin()).isEqualTo("US0378331005");
        assertThat(classifications.storeSnapshot(candidate, snapshot, normalized, true)).isZero();
        classifications.recordFailure(candidate, "FAILED", "Old provider result");
        assertThat(classificationStates("AUTO")).allSatisfy(row -> assertThat(row.getStatus()).isEqualTo("STALE"));
        assertThat(storedHistory()).isEqualTo(history);
        assertThat(revision()).isEqualTo(version + 1);
        Client current = reconstruction.reconstructCurrent(workspaceId).client();
        assertThat(current).isNotSameAs(cached);
        assertThat(current.getSecurities().stream().filter(value -> value.getUUID().equals(security.getUUID()))
                        .findFirst().orElseThrow().getIsin()).isEqualTo("US0378331005");
        byte[] exported = mvc.perform(get("/api/workspaces/{id}/export", workspaceId).with(owner))
                        .andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray();
        var file = Files.createTempFile("metadata-export-", ".xml");
        try
        {
            Files.write(file, exported);
            Client reloaded = ClientFactory.load(file.toFile(), null,
                            new NullProgressMonitor());
            var corrected = reloaded.getSecurities().stream().filter(value -> value.getUUID().equals(security.getUUID()))
                            .findFirst().orElseThrow();
            assertThat(corrected.getName()).isEqualTo("Corrected ETF");
            assertThat(corrected.getIsin()).isEqualTo("US0378331005");
            assertThat(corrected.getTickerSymbol()).isEqualTo("NEW.DE");
            assertThat(corrected.getWkn()).isEqualTo("865985");
            assertThat(corrected.getPrices()).containsExactlyElementsOf(security.getPrices());
            assertThat(new PortfolioService(reloaded).getSecurityTransactions(security.getUUID(), null, null))
                            .isEqualTo(new PortfolioService(current).getSecurityTransactions(security.getUUID(), null, null));
            assertThat(reloaded.getTaxonomies().stream().flatMap(t -> t.getAllClassifications().stream())
                            .flatMap(c -> c.getAssignments().stream()).filter(a -> a.getInvestmentVehicle() == corrected).count())
                                            .isEqualTo(3);
        }
        finally { Files.deleteIfExists(file); }
        verifyNoInteractions(marketData);
    }

    @Test
    void refreshedClassificationUsesNewFingerprintAndNameOnlyEditKeepsStates() throws Exception
    {
        automaticTaxonomies.ensureStandardTaxonomies(workspaceId);
        classifications.ensureEligibility(workspaceId);
        UUID id = securityRow().getId();
        var before = classificationStates("AUTO");
        patchMetadata("{\"name\":\"Renamed\"}", revision()).andExpect(status().isOk());
        assertThat(classificationStates("AUTO")).isEqualTo(before);
        patchMetadata("{\"tickerSymbol\":\"NEW.DE\"}", revision()).andExpect(status().isOk());
        var candidate = classifications.candidates(workspaceId, id, OffsetDateTime.now(), false).getFirst();
        assertThat(candidate.security().ticker()).isEqualTo("NEW.DE");
        var snapshot = new ClassificationSnapshot("TEST", "test", "1", today, "Equity",
                        Map.of("Canada", new BigDecimal("100")),
                        Map.of("Industrials", new BigDecimal("100")), null, Map.of());
        classifications.storeSnapshot(candidate, snapshot, new ClassificationNormalization().normalize(snapshot), true);
        assertThat(classifications.candidates(workspaceId, id, OffsetDateTime.now().minusDays(7), false)).isEmpty();
        patchMetadata("{\"wkn\":\"NEW\"}", revision()).andExpect(status().isOk());
        assertThat(classificationStates("AUTO")).allSatisfy(row -> assertThat(row.getStatus()).isEqualTo("STALE"));
    }

    @Test
    void metadataValidationNoOpAndRevisionConflictAreAtomic() throws Exception
    {
        long version = revision();
        var original = securityRow();
        for (String body : List.of("{\"isin\":\"invalid\"}", "{\"isin\":\"US0378331004\"}",
                        "{\"name\":\"  \"}", "{\"name\":12}", "{\"currency\":\"USD\"}"))
            patchMetadata(body, version).andExpect(status().isBadRequest());
        assertThat(securityRow()).isEqualTo(original);
        clearInvocations(reconstruction);
        patchMetadata("{\"name\":\" Held ETF \"}", version).andExpect(status().isOk());
        patchMetadata("{}", version).andExpect(status().isOk());
        verify(reconstruction, never()).invalidate(workspaceId);
        assertThat(revision()).isEqualTo(version);
        patchMetadata("{\"name\":\"New name\"}", version - 1).andExpect(status().isConflict())
                        .andExpect(jsonPath("$.code").value("WORKSPACE_REVISION_CONFLICT"));
        assertThat(securityRow()).isEqualTo(original);
        patchMetadata("{\"tickerSymbol\":null,\"isin\":\" \"}", version).andExpect(status().isOk());
        assertThat(securityRow().getIsin()).isNull();
        assertThat(securityRow().getTickerSymbol()).isNull();
        assertThat(revision()).isEqualTo(version + 1);
    }

    @Test
    void quotePausePersistsAndCanBeResumedWithoutChangingTheSecurityOrPrices() throws Exception
    {
        var original = securityRow();
        long version = revision();
        patchMetadata("""
                        {"quoteRefreshPaused":true,"quotePauseReviewOn":"wrong"}
                        """, version).andExpect(status().isBadRequest());
        assertThat(revision()).isEqualTo(version);

        patchMetadata("""
                        {"quoteRefreshPaused":true,"quotePauseReason":"Trading suspended","quotePauseReviewOn":"2026-12-01"}
                        """, version).andExpect(status().isOk())
                        .andExpect(jsonPath("$.quoteRefreshPaused").value(true))
                        .andExpect(jsonPath("$.tickerSymbol").value(original.getTickerSymbol()))
                        .andExpect(jsonPath("$.dataVersion").value(version + 1));
        mvc.perform(get(detailUrl(security) + "/metadata").with(owner)).andExpect(status().isOk())
                        .andExpect(jsonPath("$.quotePauseReason").value("Trading suspended"))
                        .andExpect(jsonPath("$.quotePauseReviewOn").value("2026-12-01"));
        assertThat(portfolios.quoteRefreshPauses(workspaceId)).containsKey(security.getUUID());
        assertThat(securityRow()).isEqualTo(original);
        var model = reconstruction.reconstructCurrent(workspaceId).client();
        var reconstructed = model.getSecurities().stream().filter(item -> item.getUUID().equals(security.getUUID()))
                        .findFirst().orElseThrow();
        assertThat(reconstructed.getPrices()).containsExactlyElementsOf(security.getPrices());
        assertThat(reconstructed.getTickerSymbol()).isEqualTo(security.getTickerSymbol());

        patchMetadata("""
                        {"quoteRefreshPaused":false}
                        """, version + 1).andExpect(status().isOk())
                        .andExpect(jsonPath("$.quoteRefreshPaused").value(false));
        assertThat(portfolios.quoteRefreshPauses(workspaceId)).isEmpty();
    }

    @Test
    void duplicateIsinIsRejectedOnlyWithinWorkspace() throws Exception
    {
        database.update(SECURITIES).set(SECURITIES.ISIN, "us0378331005")
                        .where(SECURITIES.PP_EXTERNAL_ID.eq(sold.getUUID())).execute();
        long version = revision();
        patchMetadata("{\"isin\":\"US0378331005\"}", version).andExpect(status().isConflict())
                        .andExpect(jsonPath("$.code").value("DUPLICATE_SECURITY_ISIN"))
                        .andExpect(jsonPath("$.details.securityId").value(sold.getUUID()));
        assertThat(revision()).isEqualTo(version);
        UUID otherWorkspace = workspaces.createDatabase(ownerId, "Foreign identifiers", "EUR").id();
        portfolios.importClient(otherWorkspace, client);
        database.update(SECURITIES).set(SECURITIES.ISIN, "US5949181045")
                        .where(SECURITIES.WORKSPACE_ID.eq(otherWorkspace)).execute();
        patchMetadata("{\"isin\":\"US5949181045\"}", version).andExpect(status().isOk());
    }

    @Test
    void metadataOwnershipAuthenticationAndCsrfAreEnforced() throws Exception
    {
        String url = detailUrl(security);
        long version = revision();
        mvc.perform(patch(url)
                        .with(owner).param("expectedDataVersion", Long.toString(version))
                        .contentType("application/json").content("{\"name\":\"Denied\"}"))
                        .andExpect(status().isForbidden());
        mvc.perform(patch(url)
                        .with(csrf())
                        .param("expectedDataVersion", Long.toString(version)).contentType("application/json").content("{}"))
                        .andExpect(status().isUnauthorized());
        var other = oidcLogin().oidcUser(principal("metadata-other"));
        mvc.perform(patch(url)
                        .with(other).with(csrf())
                        .param("expectedDataVersion", Long.toString(version)).contentType("application/json").content("{}"))
                        .andExpect(status().isNotFound());
        UUID empty = workspaces.createDatabase(ownerId, "Empty metadata workspace", "EUR").id();
        mvc.perform(patch(
                        "/api/workspaces/{id}/securities/{security}", empty, security.getUUID()).with(owner)
                        .with(csrf())
                        .param("expectedDataVersion", "0").contentType("application/json").content("{}"))
                        .andExpect(status().isNotFound());
        mvc.perform(get(url + "/metadata").with(other)).andExpect(status().isNotFound());
        mvc.perform(get(url + "/metadata").with(owner)).andExpect(status().isOk())
                        .andExpect(jsonPath("$.name").value(security.getName()))
                        .andExpect(jsonPath("$.dataVersion").value(version));
        assertThat(revision()).isEqualTo(version);
    }

    @Test
    void metadataInvalidatesCacheOnlyAfterCommitAndRollbackKeepsCache() throws Exception
    {
        Client cached = reconstruction.reconstructCurrent(workspaceId).client();
        long version = revision();
        var transaction = new TransactionTemplate(transactionManager);
        clearInvocations(reconstruction);
        transaction.executeWithoutResult(status -> {
            try { patchMetadata("{\"name\":\"Rolled back\"}", version).andExpect(status().isOk()); }
            catch (Exception e) { throw new RuntimeException(e); }
            verify(reconstruction, never()).invalidate(workspaceId);
            status.setRollbackOnly();
        });
        assertThat(revision()).isEqualTo(version);
        assertThat(reconstruction.reconstructCurrent(workspaceId).client()).isSameAs(cached);
        transaction.executeWithoutResult(tx -> {
            try { patchMetadata("{\"name\":\"Committed\"}", version).andExpect(status().isOk()); }
            catch (Exception e) { throw new RuntimeException(e); }
            verify(reconstruction, never()).invalidate(workspaceId);
        });
        verify(reconstruction, times(1)).invalidate(workspaceId);
        assertThat(revision()).isEqualTo(version + 1);
        assertThat(reconstruction.reconstructCurrent(workspaceId).client()).isNotSameAs(cached);
    }

    @Test
    void explicitMergeCombinesHistoryKeepsIdentityAndExports() throws Exception
    {
        var original = securityRow();
        var other = database.selectFrom(SECURITIES).where(SECURITIES.WORKSPACE_ID.eq(workspaceId))
                        .and(SECURITIES.PP_EXTERNAL_ID.eq(sold.getUUID())).fetchSingle();
        var legs = name.abuchen.portfolio.headless.db.tables.TransactionLegs.TRANSACTION_LEGS;
        var beforeLegs = database.selectFrom(legs).fetch();
        var history = storedHistory();
        Client cached = reconstruction.reconstructCurrent(workspaceId).client();
        long version = revision();
        var request = new SecurityMergeService.Request(sold.getUUID(), new BigDecimal("2"), "CURRENT", "CURRENT");
        var previewResponse = mergeRequest("/preview", request, version).andExpect(status().isOk())
                        .andExpect(jsonPath("$.mergedShares").value(10)).andExpect(jsonPath("$.overlappingPrices").value(2))
                        .andReturn().getResponse().getContentAsString();
        assertThat(mapper.readTree(previewResponse).get("dataVersion").asLong()).isEqualTo(version);
        assertThat(revision()).isEqualTo(version);
        assertThat(storedHistory()).isEqualTo(history);
        assertThat(database.fetchCount(DSL.table("security_merge_audit"))).isZero();
        mergeRequest("", request, version).andExpect(status().isOk())
                        .andExpect(jsonPath("$.securityId").value(security.getUUID()))
                        .andExpect(jsonPath("$.dataVersion").value(version + 1));
        assertThat(revision()).isEqualTo(version + 1);
        assertThat(securityRow().getId()).isEqualTo(original.getId());
        assertThat(securityRow().getName()).isEqualTo(sold.getName());
        assertThat(database.fetchCount(SECURITIES, SECURITIES.ID.eq(other.getId()))).isZero();
        for (var leg : beforeLegs)
        {
            var expected = leg.copy();
            expected.setId(leg.getId()); // copy() clears primary keys.
            expected.setSecurityId(original.getId());
            if (leg.getSecurityId().equals(original.getId())) expected.setSharesScaled(leg.getSharesScaled() * 2);
            var actual = database.selectFrom(legs).where(legs.ID.eq(leg.getId())).fetchSingle();
            assertThat(actual.getAmountMinor()).isEqualTo(leg.getAmountMinor());
            assertThat(actual.getTransactionTime()).isEqualTo(leg.getTransactionTime());
            assertThat(actual.getPpExternalId()).isEqualTo(leg.getPpExternalId());
            assertThat(actual.getSecurityId()).isEqualTo(original.getId());
            assertThat(actual.getSharesScaled()).isEqualTo(expected.getSharesScaled());
        }
        assertThat(storedHistory().get("economic_events")).isEqualTo(history.get("economic_events"));
        assertThat(storedHistory().get("transaction_units")).isEqualTo(history.get("transaction_units"));
        assertThat(database.fetchCount(DSL.table("security_merge_audit"))).isEqualTo(1);
        var audit = database.select(DSL.field("snapshot", org.jooq.JSONB.class)).from(DSL.table("security_merge_audit")).fetchSingle(0, org.jooq.JSONB.class);
        assertThat(mapper.readTree(audit.data()).get("securities").size()).isEqualTo(2);
        Client merged = reconstruction.reconstructCurrent(workspaceId).client();
        assertThat(merged).isNotSameAs(cached);
        assertThat(merged.getSecurities()).hasSize(1);
        assertThat(merged.getSecurities().getFirst().getUUID()).isEqualTo(security.getUUID());
        assertThat(merged.getSecurities().getFirst().getPrices().getFirst().getValue()).isEqualTo(Values.Quote.factorize(5));
        assertThat(new PortfolioService(merged).getSecurity(security.getUUID()).totalShares()).isEqualByComparingTo("10");
        var exported = mvc.perform(get("/api/workspaces/{id}/export", workspaceId).with(owner)).andExpect(status().isOk())
                        .andReturn().getResponse().getContentAsByteArray();
        var file = Files.createTempFile("merged-security-", ".xml");
        try
        {
            Files.write(file, exported);
            Client reloaded = ClientFactory.load(file.toFile(), null, new NullProgressMonitor());
            assertThat(reloaded.getSecurities()).hasSize(1);
            assertThat(new PortfolioService(reloaded).getSecurityTransactions(security.getUUID(), null, null))
                            .isEqualTo(new PortfolioService(merged).getSecurityTransactions(security.getUUID(), null, null));
            assertThat(new PortfolioService(reloaded).getOverview()).isEqualTo(new PortfolioService(merged).getOverview());
        }
        finally { Files.deleteIfExists(file); }
        mergeRequest("", request, version).andExpect(status().isConflict());
        assertThat(revision()).isEqualTo(version + 1);
        verifyNoInteractions(marketData);
    }

    @Test
    void mergeResolvesManualTaxonomyAndPropertyConflictsAsReviewed() throws Exception
    {
        automaticTaxonomies.ensureStandardTaxonomies(workspaceId);
        classifications.ensureEligibility(workspaceId);
        UUID currentId = securityRow().getId();
        UUID otherId = database.select(SECURITIES.ID).from(SECURITIES)
                        .where(SECURITIES.WORKSPACE_ID.eq(workspaceId)).and(SECURITIES.PP_EXTERNAL_ID.eq(sold.getUUID())).fetchSingle(SECURITIES.ID);
        classifications.setManual(workspaceId, currentId, AutomaticTaxonomy.SECTOR.key,
                        new ClassificationApiDtos.ManualClassificationRequest("MANUAL", List.of(
                                        new ClassificationApiDtos.ManualWeight("Industrials", new BigDecimal("100")))));
        classifications.setManual(workspaceId, otherId, AutomaticTaxonomy.SECTOR.key,
                        new ClassificationApiDtos.ManualClassificationRequest("MANUAL", List.of(
                                        new ClassificationApiDtos.ManualWeight("Technology", new BigDecimal("100")))));
        var properties = name.abuchen.portfolio.headless.db.tables.SecurityProperties.SECURITY_PROPERTIES;
        for (UUID id : List.of(currentId, otherId))
            database.insertInto(properties).set(properties.ID, UUID.randomUUID()).set(properties.SECURITY_ID, id)
                            .set(properties.PROPERTY_TYPE, "FEED").set(properties.PROPERTY_NAME, "test-property")
                            .set(properties.PROPERTY_VALUE, id.equals(currentId) ? "old" : "new").set(properties.RANK, 0).execute();
        var assignments = name.abuchen.portfolio.headless.db.tables.ClassificationAssignments.CLASSIFICATION_ASSIGNMENTS;
        database.update(assignments).set(assignments.AUXILIARY_DATA, TaxonomyDataJson.write(Map.of("test", 1)))
                        .where(assignments.SECURITY_ID.eq(otherId)).execute();
        long version = revision();
        var request = new SecurityMergeService.Request(sold.getUUID(), BigDecimal.ONE, "OTHER", "OTHER");
        mergeRequest("/preview", request, version).andExpect(status().isOk())
                        .andExpect(jsonPath("$.overlappingTaxonomies.length()").value(1))
                        .andExpect(jsonPath("$.conflictingProperties").value(1));
        mergeRequest("", request, version).andExpect(status().isOk());
        assertThat(classifications.details(workspaceId, currentId).taxonomies().stream()
                        .filter(t -> t.taxonomyKey().equals(AutomaticTaxonomy.SECTOR.key)).findFirst().orElseThrow().mode()).isEqualTo("MANUAL");
        assertThat(classifications.details(workspaceId, currentId).taxonomies().stream()
                        .filter(t -> t.taxonomyKey().equals(AutomaticTaxonomy.SECTOR.key)).findFirst().orElseThrow().assignments())
                        .extracting(a -> a.name()).containsExactly("Technology");
        assertThat(database.selectFrom(properties).where(properties.SECURITY_ID.eq(currentId)).fetchSingle().getPropertyValue()).isEqualTo("new");
        assertThat(classificationStates("AUTO")).allSatisfy(row -> assertThat(row.getStatus()).isEqualTo("STALE"));
        mvc.perform(get("/api/workspaces/{id}/export", workspaceId).with(owner)).andExpect(status().isOk());
    }

    @Test
    void mergeValidationForeignAccessAndRollbackLeaveDataUntouched() throws Exception
    {
        long version = revision();
        var before = storedHistory();
        for (var request : List.of(
                        new SecurityMergeService.Request(security.getUUID(), BigDecimal.ONE, "OTHER", "CURRENT"),
                        new SecurityMergeService.Request(sold.getUUID(), BigDecimal.ZERO, "OTHER", "CURRENT"),
                        new SecurityMergeService.Request(sold.getUUID(), new BigDecimal("0.000000001"), "OTHER", "CURRENT"),
                        new SecurityMergeService.Request(sold.getUUID(), BigDecimal.ONE, "invalid", "CURRENT")))
            mergeRequest("/preview", request, version).andExpect(status().isBadRequest());
        var request = new SecurityMergeService.Request(sold.getUUID(), BigDecimal.ONE, "OTHER", "CURRENT");
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post(detailUrl(security) + "/merge")
                        .with(oidcLogin().oidcUser(principal("merge-other"))).with(csrf()).param("expectedDataVersion", Long.toString(version))
                        .contentType("application/json").content(mapper.writeValueAsString(request))).andExpect(status().isNotFound());
        UUID foreignWorkspace = workspaces.createDatabase(ownerId, "Foreign merge", "EUR").id();
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post(
                        "/api/workspaces/" + foreignWorkspace + "/securities/" + security.getUUID() + "/merge/preview")
                        .with(owner).with(csrf()).contentType("application/json").content(mapper.writeValueAsString(request)))
                        .andExpect(status().isNotFound());
        Client cached = reconstruction.reconstructCurrent(workspaceId).client();
        clearInvocations(reconstruction);
        new TransactionTemplate(transactionManager).executeWithoutResult(tx -> {
            try { mergeRequest("", request, version).andExpect(status().isOk()); }
            catch (Exception e) { throw new RuntimeException(e); }
            verify(reconstruction, never()).invalidate(workspaceId);
            tx.setRollbackOnly();
        });
        assertThat(storedHistory()).isEqualTo(before);
        assertThat(revision()).isEqualTo(version);
        assertThat(reconstruction.reconstructCurrent(workspaceId).client()).isSameAs(cached);
        assertThat(database.fetchCount(DSL.table("security_merge_audit"))).isZero();
    }

    @Test
    void mergeCurrencyPrecisionAndCrossWorkspaceTargetsAreRejected() throws Exception
    {
        long version = revision();
        var request = new SecurityMergeService.Request(sold.getUUID(), BigDecimal.ONE, "OTHER", "CURRENT");
        mvc.perform(get(detailUrl(security) + "/merge").with(owner)).andExpect(status().isOk())
                        .andExpect(jsonPath("$[0].id").value(sold.getUUID()));
        var otherId = database.select(SECURITIES.ID).from(SECURITIES).where(SECURITIES.WORKSPACE_ID.eq(workspaceId))
                        .and(SECURITIES.PP_EXTERNAL_ID.eq(sold.getUUID())).fetchSingle(SECURITIES.ID);
        database.update(SECURITIES).set(SECURITIES.CURRENCY_CODE, "USD").where(SECURITIES.ID.eq(otherId)).execute();
        mergeRequest("/preview", request, version).andExpect(status().isBadRequest())
                        .andExpect(jsonPath("$.message").value(containsString("same currency")));
        database.update(SECURITIES).set(SECURITIES.CURRENCY_CODE, "EUR").where(SECURITIES.ID.eq(otherId)).execute();
        var legs = name.abuchen.portfolio.headless.db.tables.TransactionLegs.TRANSACTION_LEGS;
        database.update(legs).set(legs.SHARES_SCALED, 1L).where(legs.SECURITY_ID.eq(securityRow().getId())).execute();
        mergeRequest("/preview", new SecurityMergeService.Request(sold.getUUID(), new BigDecimal("1.5"), "OTHER", "CURRENT"), version)
                        .andExpect(status().isBadRequest());
        mergeRequest("", request, version - 1).andExpect(status().isConflict());
        UUID foreign = workspaces.createDatabase(ownerId, "Foreign target", "EUR").id();
        var foreignClient = new Client();
        foreignClient.setBaseCurrency("EUR");
        var foreignSecurity = new Security("Foreign", "EUR");
        foreignClient.addSecurity(foreignSecurity);
        portfolios.importClient(foreign, foreignClient);
        mergeRequest("/preview", new SecurityMergeService.Request(foreignSecurity.getUUID(), BigDecimal.ONE, "OTHER", "CURRENT"), version)
                        .andExpect(status().isNotFound());
        assertThat(revision()).isEqualTo(version);
        assertThat(database.fetchCount(DSL.table("security_merge_audit"))).isZero();
    }

    private ResultActions mergeRequest(String suffix, SecurityMergeService.Request request, long version) throws Exception
    {
        return mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post(detailUrl(security) + "/merge" + suffix)
                        .with(owner).with(csrf()).param("expectedDataVersion", Long.toString(version))
                        .contentType("application/json").content(mapper.writeValueAsString(request)));
    }

    private long revision() { return workspaces.findById(workspaceId).orElseThrow().dataVersion(); }

    private SecuritiesRecord securityRow()
    {
        return database.selectFrom(SECURITIES).where(SECURITIES.WORKSPACE_ID.eq(workspaceId))
                        .and(SECURITIES.PP_EXTERNAL_ID.eq(security.getUUID())).fetchSingle();
    }

    private List<SecurityClassificationStatesRecord> classificationStates(String mode)
    {
        var table = name.abuchen.portfolio.headless.db.tables.SecurityClassificationStates.SECURITY_CLASSIFICATION_STATES;
        return database.selectFrom(table).where(table.WORKSPACE_ID.eq(workspaceId))
                        .and(table.SECURITY_ID.eq(securityRow().getId())).and(table.MANAGEMENT_MODE.eq(mode))
                        .orderBy(table.TAXONOMY_ID).fetch();
    }

    private Map<String, Set<Map<String, Object>>> storedHistory()
    {
        var result = new LinkedHashMap<String, Set<Map<String, Object>>>();
        for (String table : List.of("economic_events", "transaction_legs", "transaction_units", "classification_assignments", "security_prices"))
            result.put(table, database.selectFrom(DSL.table(DSL.name(table)))
                            .fetchMaps().stream().collect(Collectors.toSet()));
        return result;
    }

    private ResultActions patchMetadata(String body, long version) throws Exception
    {
        return mvc.perform(patch(detailUrl(security))
                        .with(owner).with(csrf())
                        .param("expectedDataVersion", Long.toString(version)).contentType("application/json").content(body));
    }

    private ApiDtos.SecurityDetail detail(Security selected, String period) throws Exception
    {
        var response = mvc.perform(get(detailUrl(selected)).param("period", period).with(owner))
                        .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        return mapper.readValue(response, ApiDtos.SecurityDetail.class);
    }

    private String detailUrl(Security selected)
    {
        return "/api/workspaces/" + workspaceId + "/securities/" + selected.getUUID();
    }

    private String transactionUrl(Security selected)
    {
        return detailUrl(selected) + "/transactions";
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

    private void trade(Security selected, Portfolio portfolio, PortfolioTransaction.Type type, LocalDate date,
                    double shares, double amount)
    {
        var entry = new BuySellEntry(portfolio, account);
        entry.setType(type);
        entry.setDate(date.atTime(12, 0));
        entry.setSecurity(selected);
        entry.setShares(Values.Share.factorize(shares));
        entry.setMonetaryAmount(Money.of("EUR", Values.Amount.factorize(amount)));
        if (selected == security)
            entry.getPortfolioTransaction().addUnit(new Transaction.Unit(Transaction.Unit.Type.FEE, Money.of("EUR", 100)));
        entry.insert();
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
