package name.abuchen.portfolio.headless;

import static name.abuchen.portfolio.headless.db.tables.Users.USERS;
import static name.abuchen.portfolio.headless.db.tables.Workspaces.WORKSPACES;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.oidcLogin;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import com.fasterxml.jackson.databind.ObjectMapper;

import org.jooq.DSLContext;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.core.oidc.OidcIdToken;
import org.springframework.security.oauth2.core.oidc.user.DefaultOidcUser;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import name.abuchen.portfolio.model.Account;
import name.abuchen.portfolio.model.AccountTransaction;
import name.abuchen.portfolio.model.Classification;
import name.abuchen.portfolio.model.Classification.Assignment;
import name.abuchen.portfolio.model.Client;
import name.abuchen.portfolio.model.ClientReconstruction;
import name.abuchen.portfolio.model.Portfolio;
import name.abuchen.portfolio.model.PortfolioTransaction;
import name.abuchen.portfolio.model.Security;
import name.abuchen.portfolio.model.SecurityPrice;
import name.abuchen.portfolio.model.SecurityProperty;
import name.abuchen.portfolio.model.Taxonomy;
import name.abuchen.portfolio.money.Values;

@SpringBootTest
@AutoConfigureMockMvc
@Import(OidcTestConfiguration.class)
class DatabaseTaxonomyAllocationIntegrationTest extends PostgresIntegrationTest
{
    @Autowired private MockMvc mvc;
    @Autowired private ObjectMapper mapper;
    @Autowired private DSLContext database;
    @Autowired private OidcUserProvisioningService provisioning;
    @Autowired private WorkspaceRepository workspaces;
    @Autowired private DatabasePortfolioRepository portfolios;
    @Autowired private DatabaseClientReconstructionService reconstruction;
    @MockitoBean private MarketDataDemandService marketData;

    @BeforeEach
    void reset()
    {
        database.deleteFrom(WORKSPACES).execute();
        database.deleteFrom(USERS).execute();
    }

    @Test
    void databaseEndpointPreservesRootInternalSplitAndUnassignedValuesWithoutWrites() throws Exception
    {
        var owner = principal("allocation-owner");
        var workspace = workspaces.createDatabase(owner.localUser().id(), "Allocation", "EUR");
        Client client = new Client();
        client.setBaseCurrency("EUR");
        Account rootCash = cash(client, "Root cash", 2000);
        Account directCash = cash(client, "Internal cash", 3000);
        cash(client, "Unclassified cash", 4000);
        Security security = new Security("Split security", "EUR");
        security.addPrice(new SecurityPrice(LocalDate.now(), Values.Quote.factorize(100.01)));
        client.addSecurity(security);
        Portfolio portfolio = new Portfolio("Portfolio");
        portfolio.setReferenceAccount(rootCash);
        portfolio.addTransaction(new PortfolioTransaction(LocalDate.now().atStartOfDay(), "EUR", 10001, security,
                        Values.Share.factorize(1), PortfolioTransaction.Type.DELIVERY_INBOUND, 0, 0));
        client.addPortfolio(portfolio);
        Taxonomy taxonomy = new Taxonomy("Allocation");
        Classification root = new Classification(null, "root", "Root");
        taxonomy.setRootNode(root);
        root.addAssignment(new Assignment(rootCash));
        Classification parent = child(root, "parent", 10000);
        parent.addAssignment(new Assignment(directCash));
        child(parent, "europe", 6000).addAssignment(new Assignment(security, 6000));
        child(parent, "america", 4000).addAssignment(new Assignment(security, 4000));
        client.addTaxonomy(taxonomy);
        taxonomy.setUsedForRebalancing(rootCash, false);
        portfolios.importClient(workspace.id(), client);
        long revision = reconstruction.reconstructCurrent(workspace.id()).dataVersion();
        String url = "/api/workspaces/" + workspace.id() + "/taxonomies/" + taxonomy.getId();

        mvc.perform(get(url).with(oidcLogin().oidcUser(owner))).andExpect(status().isOk())
                        .andExpect(jsonPath("$.totalValue.amount").value(190.01))
                        .andExpect(jsonPath("$.classifiedValue.amount").value(150.01))
                        .andExpect(jsonPath("$.unassignedValue.amount").value(40))
                        .andExpect(jsonPath("$.root.currentValue.amount").value(150.01))
                        .andExpect(jsonPath("$.root.targetValue.amount").value(150.01))
                        .andExpect(jsonPath("$.root.children[0].targetValue.amount").value(130.01))
                        .andExpect(jsonPath("$.root.children[0].children[0].targetValue.amount").value(60.01))
                        .andExpect(jsonPath("$.root.children[0].children[0].currentValue.amount").value(60.01))
                        .andExpect(jsonPath("$.warnings").isEmpty());
        mvc.perform(get(url + "/classifications/root").with(oidcLogin().oidcUser(owner)))
                        .andExpect(status().isOk()).andExpect(jsonPath("$.contributions.length()").value(4));
        mvc.perform(get(url + "/classifications/$unassigned$").with(oidcLogin().oidcUser(owner)))
                        .andExpect(status().isOk()).andExpect(jsonPath("$.currentValue.amount").value(40))
                        .andExpect(jsonPath("$.contributions.length()").value(1));
        mvc.perform(get(url).with(oidcLogin().oidcUser(principal("other"))))
                        .andExpect(status().isNotFound());
        assertThat(reconstruction.reconstructCurrent(workspace.id()).dataVersion()).isEqualTo(revision);
        var before = financialState();
        var cached = reconstruction.reconstructCurrent(workspace.id()).client();
        String previewUrl = url + "/rebalance-preview";
        String request = "{\"amount\":{\"currency\":\"EUR\",\"amount\":100}}";
        String response = mvc.perform(post(previewUrl).with(oidcLogin().oidcUser(owner)).with(csrf())
                        .contentType("application/json").content(request)).andExpect(status().isOk())
                        .andExpect(jsonPath("$.requestedAmount.amount").value(100))
                        .andExpect(jsonPath("$.currentTotalValue.amount").value(190.01))
                        .andExpect(jsonPath("$.netAdjustment.amount").value(100))
                        .andExpect(jsonPath("$.residual.amount").value(0))
                        .andExpect(jsonPath("$.compatibility").value("BUY_ONLY_COMPATIBLE"))
                        .andExpect(jsonPath("$.anyAmbiguous").value(true))
                        .andExpect(jsonPath("$.mode").value("FULL_REBALANCE"))
                        .andReturn().getResponse().getContentAsString();
        var preview = mapper.readValue(response, ApiDtos.RebalancePreview.class);
        assertThat(preview.adjustments()).extracting(ApiDtos.RebalanceAdjustment::investmentVehicleId)
                        .containsExactlyInAnyOrder(directCash.getUUID(), security.getUUID());
        assertThat(preview.adjustments()).allSatisfy(row -> assertThat(row.exact()).isTrue());
        mvc.perform(post(previewUrl).with(oidcLogin().oidcUser(owner)).with(csrf())
                        .contentType("application/json").content(request.replace("EUR", "USD")))
                        .andExpect(status().isBadRequest());
        mvc.perform(post(previewUrl).with(oidcLogin().oidcUser(owner)).with(csrf())
                        .contentType("application/json").content("{\"amount\":{\"currency\":\"EUR\",\"amount\":0.001}}"))
                        .andExpect(status().isBadRequest());
        mvc.perform(post(previewUrl).with(oidcLogin().oidcUser(owner)).with(csrf())
                        .contentType("application/json").content("{}"))
                        .andExpect(status().isBadRequest());
        mvc.perform(post(previewUrl).with(oidcLogin().oidcUser(owner))
                        .contentType("application/json").content(request)).andExpect(status().isForbidden());
        var foreign = principal("preview-other");
        mvc.perform(post(previewUrl).with(oidcLogin().oidcUser(foreign)).with(csrf())
                        .contentType("application/json").content(request)).andExpect(status().isNotFound());
        mvc.perform(post(url.replace(taxonomy.getId(), "missing") + "/rebalance-preview")
                        .with(oidcLogin().oidcUser(owner)).with(csrf()).contentType("application/json").content(request))
                        .andExpect(status().isNotFound());
        String newMoneyRequest = "{\"candidatePolicy\":\"ALL_SECURITIES\",\"mode\":\"INVEST_NEW_MONEY\",\"amount\":{\"currency\":\"EUR\",\"amount\":2000}}";
        String newMoneyResponse = mvc.perform(post(previewUrl).with(oidcLogin().oidcUser(owner)).with(csrf())
                        .contentType("application/json").content(newMoneyRequest)).andExpect(status().isOk())
                        .andExpect(jsonPath("$.mode").value("INVEST_NEW_MONEY"))
                        .andExpect(jsonPath("$.optimization.status").value("OPTIMIZED"))
                        .andExpect(jsonPath("$.optimization.totalAllocated.amount").value(2000))
                        .andExpect(jsonPath("$.optimization.projectedPortfolioValue.amount").value(2190.01))
                        .andExpect(jsonPath("$.containsNegativeAdjustments").value(false))
                        .andExpect(jsonPath("$.residual.amount").value(0))
                        .andReturn().getResponse().getContentAsString();
        mvc.perform(post(previewUrl).with(oidcLogin().oidcUser(owner)).with(csrf())
                        .contentType("application/json").content(newMoneyRequest.replace("\"candidatePolicy\":\"ALL_SECURITIES\",", "")))
                        .andExpect(status().isOk())
                        .andExpect(jsonPath("$.optimization.candidateUniverse.policy").value("BROAD_ETFS"))
                        .andExpect(jsonPath("$.optimization.status").value("NO_ELIGIBLE_VEHICLES"))
                        .andExpect(jsonPath("$.adjustments.length()").value(0));
        mvc.perform(post(previewUrl).with(oidcLogin().oidcUser(owner)).with(csrf())
                        .contentType("application/json").content(newMoneyRequest.replace("ALL_SECURITIES", "UNKNOWN")))
                        .andExpect(status().isBadRequest());
        var purchases = mapper.readValue(newMoneyResponse, ApiDtos.RebalancePreview.class);
        assertThat(purchases.adjustments()).allSatisfy(row -> assertThat(row.adjustment().amount()).isPositive());
        assertThat(purchases.adjustments().stream().map(row -> row.adjustment().amount())
                        .reduce(java.math.BigDecimal.ZERO, java.math.BigDecimal::add)).isEqualByComparingTo("2000");
        assertThat(purchases.adjustments()).allSatisfy(row -> assertThat(row.investmentVehicleId())
                        .isIn(directCash.getUUID(), security.getUUID()));
        mvc.perform(post(previewUrl).with(oidcLogin().oidcUser(owner)).with(csrf())
                        .contentType("application/json").content(newMoneyRequest.replace("2000", "-1")))
                        .andExpect(status().isBadRequest());
        mvc.perform(post(previewUrl).with(oidcLogin().oidcUser(owner)).with(csrf())
                        .contentType("application/json").content(newMoneyRequest.replace("INVEST_NEW_MONEY", "UNKNOWN")))
                        .andExpect(status().isBadRequest());
        mvc.perform(post(previewUrl).with(oidcLogin().oidcUser(owner))
                        .contentType("application/json").content(newMoneyRequest)).andExpect(status().isForbidden());
        mvc.perform(post(previewUrl).with(oidcLogin().oidcUser(foreign)).with(csrf())
                        .contentType("application/json").content(newMoneyRequest)).andExpect(status().isNotFound());
        assertThat(financialState()).isEqualTo(before);
        assertThat(reconstruction.reconstructCurrent(workspace.id()).dataVersion()).isEqualTo(revision);
        assertThat(reconstruction.reconstructCurrent(workspace.id()).client()).isSameAs(cached);
        verifyNoInteractions(marketData);
    }

    @Test
    @SuppressWarnings("nls")
    void derivesClassificationsForAnExistingWorkspaceWithoutWrites() throws Exception
    {
        var owner = principal("derived-taxonomies-owner");
        var workspace = workspaces.createDatabase(owner.localUser().id(), "Derived taxonomies", "EUR");
        Client client = new Client();
        client.setBaseCurrency("EUR");
        Account euro = cash(client, "Euro cash", 2500);
        Account dollar = new Account("Dollar cash");
        dollar.setCurrencyCode("USD");
        client.addAccount(dollar);

        Portfolio portfolio = new Portfolio("Portfolio");
        portfolio.setReferenceAccount(euro);
        client.addPortfolio(portfolio);
        List<Security> securities = List.of(new Security("MSCI World ETF", "EUR"),
                        new Security("Example company", "EUR"), new Security("Government bond", "EUR"),
                        new Security("Managed equity fund", "EUR"), new Security("Unidentified instrument", "EUR"));
        securities.get(1).setPropertyValue(SecurityProperty.Type.FEED, "quoteType", "EQUITY");
        securities.get(2).setPropertyValue(SecurityProperty.Type.FEED, "quoteType", "BOND");
        securities.get(3).setPropertyValue(SecurityProperty.Type.FEED, "quoteType", "MUTUALFUND");
        for (Security security : securities)
        {
            security.addPrice(new SecurityPrice(LocalDate.now(), Values.Quote.factorize(50.01)));
            client.addSecurity(security);
            portfolio.addTransaction(new PortfolioTransaction(LocalDate.now().atStartOfDay(), "EUR", 5001, security,
                            Values.Share.factorize(1), PortfolioTransaction.Type.DELIVERY_INBOUND, 0, 0));
        }

        portfolios.importClient(workspace.id(), client);
        var before = reconstruction.reconstructCurrent(workspace.id());
        String url = "/api/workspaces/" + workspace.id() + "/taxonomies";
        String currency = url + "/" + DerivedTaxonomy.CURRENCY.id;
        String type = url + "/" + DerivedTaxonomy.INSTRUMENT_TYPE.id;
        String profile = url + "/" + DerivedTaxonomy.INSTRUMENT_PROFILE.id;

        mvc.perform(get(url).with(oidcLogin().oidcUser(owner))).andExpect(status().isOk())
                        .andExpect(jsonPath("$.length()").value(3))
                        .andExpect(jsonPath("$[0].name").value("Currency"))
                        .andExpect(jsonPath("$[0].derived").value(true))
                        .andExpect(jsonPath("$[1].name").value("Instrument type"))
                        .andExpect(jsonPath("$[1].derived").value(true))
                        .andExpect(jsonPath("$[2].name").value("Instrument profile"))
                        .andExpect(jsonPath("$[2].derived").value(true));
        mvc.perform(get(currency).with(oidcLogin().oidcUser(owner))).andExpect(status().isOk())
                        .andExpect(jsonPath("$.taxonomy.managed").value(true))
                        .andExpect(jsonPath("$.root.children[0].name").value("EUR"))
                        .andExpect(jsonPath("$.root.children[1].name").value("USD"))
                        .andExpect(jsonPath("$.root.children[0].currentValue.amount").value(275.05))
                        .andExpect(jsonPath("$.root.children[0].targetValue").doesNotExist())
                        .andExpect(jsonPath("$.unassignedValue.amount").value(0))
                        .andExpect(jsonPath("$.warnings").isEmpty());
        mvc.perform(get(type).with(oidcLogin().oidcUser(owner))).andExpect(status().isOk())
                        .andExpect(jsonPath("$.classifiedValue.amount").value(225.04))
                        .andExpect(jsonPath("$.unassignedValue.amount").value(50.01))
                        .andExpect(jsonPath("$.root.children[0].name").value("Bonds"))
                        .andExpect(jsonPath("$.root.children[2].name").value("ETFs"))
                        .andExpect(jsonPath("$.root.children[3].name").value("Other funds"))
                        .andExpect(jsonPath("$.root.children[4].name").value("Individual stocks"));
        mvc.perform(get(type + "/classifications/" + DerivedTaxonomy.INSTRUMENT_TYPE.id + ":stock")
                        .with(oidcLogin().oidcUser(owner))).andExpect(status().isOk())
                        .andExpect(jsonPath("$.contributions[0].name").value("Example company"))
                        .andExpect(jsonPath("$.contributions[0].contributionValue.amount").value(50.01));
        mvc.perform(get(profile).with(oidcLogin().oidcUser(owner))).andExpect(status().isOk())
                        .andExpect(jsonPath("$.classifiedValue.amount").value(175.03))
                        .andExpect(jsonPath("$.unassignedValue.amount").value(100.02));
        mvc.perform(get(profile + "/classifications/" + DerivedTaxonomy.INSTRUMENT_PROFILE.id + ":broad-market-etf")
                        .with(oidcLogin().oidcUser(owner))).andExpect(status().isOk())
                        .andExpect(jsonPath("$.contributions[0].name").value("MSCI World ETF"))
                        .andExpect(jsonPath("$.contributions[0].contributionValue.amount").value(50.01));
        mvc.perform(get(profile).with(oidcLogin().oidcUser(principal("derived-taxonomies-other"))))
                        .andExpect(status().isNotFound());
        mvc.perform(post(profile + "/rebalance-preview").with(oidcLogin().oidcUser(owner)).with(csrf())
                        .contentType("application/json").content("{\"amount\":{\"currency\":\"EUR\",\"amount\":100}}"))
                        .andExpect(status().isBadRequest());

        var after = reconstruction.reconstructCurrent(workspace.id());
        assertThat(after.dataVersion()).isEqualTo(before.dataVersion());
        assertThat(after.client()).isSameAs(before.client());
        assertThat(after.client().getTaxonomies()).isEmpty();
        verifyNoInteractions(marketData);
    }

    @Test
    @SuppressWarnings("nls")
    void derivedViewsGroupShortFundNamesAsEtfsInAnExistingWorkspace() throws Exception
    {
        var owner = principal("short-funds-owner");
        var workspace = workspaces.createDatabase(owner.localUser().id(), "Short fund names", "EUR");
        Client client = new Client();
        client.setBaseCurrency("EUR");
        Account euro = cash(client, "Euro cash", 0);
        Portfolio portfolio = new Portfolio("Portfolio");
        portfolio.setReferenceAccount(euro);
        client.addPortfolio(portfolio);

        var assetClass = AutomaticTaxonomy.ASSET_CLASS;
        var taxonomy = ClientReconstruction.taxonomy(assetClass.externalId(), assetClass.displayName);
        taxonomy.setSource(AutomaticTaxonomy.SOURCE);
        var root = new Classification(null, assetClass.rootExternalId(), assetClass.displayName);
        taxonomy.setRootNode(root);
        var equity = new Classification(root, assetClass.externalId() + ":equity", "Equity");
        root.addChild(equity);
        client.addTaxonomy(taxonomy);

        var profileBuckets = Map.of("MSCI World USD (Acc)", "broad-market-etf",
                        "MSCI World Information Technology USD (Acc)", "sector-etf",
                        "Global Clean Energy USD (Dist)", "thematic-etf");
        for (String name : profileBuckets.keySet().stream().sorted().toList())
        {
            var security = new Security(name, "EUR");
            security.addPrice(new SecurityPrice(LocalDate.now(), Values.Quote.factorize(50)));
            client.addSecurity(security);
            equity.addAssignment(new Assignment(security));
            portfolio.addTransaction(new PortfolioTransaction(LocalDate.now().atStartOfDay(), "EUR", 5000,
                            security, Values.Share.factorize(1), PortfolioTransaction.Type.DELIVERY_INBOUND, 0, 0));
        }

        portfolios.importClient(workspace.id(), client);
        var before = reconstruction.reconstructCurrent(workspace.id());
        String url = "/api/workspaces/" + workspace.id() + "/taxonomies/";
        String type = DerivedTaxonomy.INSTRUMENT_TYPE.id;
        String profile = DerivedTaxonomy.INSTRUMENT_PROFILE.id;

        mvc.perform(get(url + type + "/classifications/" + type + ":etf").with(oidcLogin().oidcUser(owner)))
                        .andExpect(status().isOk())
                        .andExpect(jsonPath("$.currentValue.amount").value(150))
                        .andExpect(jsonPath("$.contributions.length()").value(3));
        for (var entry : profileBuckets.entrySet())
            mvc.perform(get(url + profile + "/classifications/" + profile + ":" + entry.getValue())
                            .with(oidcLogin().oidcUser(owner))).andExpect(status().isOk())
                            .andExpect(jsonPath("$.contributions.length()").value(1))
                            .andExpect(jsonPath("$.contributions[0].name").value(entry.getKey()));
        assertThat(reconstruction.reconstructCurrent(workspace.id()).dataVersion()).isEqualTo(before.dataVersion());
        verifyNoInteractions(marketData);
    }

    @Test
    void multiTaxonomyApiUsesDatabaseReconstructionWithoutChangingRevisionsOrFinancialState() throws Exception
    {
        var owner = principal("multi-owner");
        var foreign = principal("multi-foreign");
        var workspace = workspaces.createDatabase(owner.localUser().id(), "Multi targets", "EUR");
        var fixture = new MultiTaxonomyNewMoneyAllocationTest.Fixture();
        fixture.conflict();
        fixture.dimension(AutomaticTaxonomy.ASSET_CLASS, 10000, 10000, 0);
        fixture.dimension(AutomaticTaxonomy.COUNTRY, 10000, 10000, 0);
        fixture.portfolio.setReferenceAccount(cash(fixture.client, "Cash", 0));
        portfolios.importClient(workspace.id(), fixture.client);
        var cached = reconstruction.reconstructCurrent(workspace.id());
        var before = financialState();
        var url = "/api/workspaces/" + workspace.id() + "/taxonomies/" + fixture.region.getId() + "/rebalance-preview";
        var request = new ApiDtos.RebalancePreviewRequest(fixture.money(10000), ApiDtos.RebalanceMode.INVEST_NEW_MONEY,
                        List.of(fixture.select(AutomaticTaxonomy.REGION, ApiDtos.TaxonomyPriority.HIGH),
                                        fixture.select(AutomaticTaxonomy.SECTOR, ApiDtos.TaxonomyPriority.MEDIUM),
                                        fixture.select(AutomaticTaxonomy.ASSET_CLASS, ApiDtos.TaxonomyPriority.MEDIUM),
                                        fixture.select(AutomaticTaxonomy.COUNTRY, ApiDtos.TaxonomyPriority.LOW)), ApiDtos.CandidatePolicy.ALL_SECURITIES);
        var body = mapper.writeValueAsString(request);
        mvc.perform(post(url).with(oidcLogin().oidcUser(owner)).with(csrf()).contentType("application/json").content(body))
                        .andExpect(status().isOk())
                        .andExpect(jsonPath("$.optimization.status").value("OPTIMIZED"))
                        .andExpect(jsonPath("$.optimization.taxonomies.length()").value(4))
                        .andExpect(jsonPath("$.optimization.taxonomies[0].taxonomy").value("REGION"))
                        .andExpect(jsonPath("$.optimization.taxonomies[0].normalizedWeight").value(.375))
                        .andExpect(jsonPath("$.optimization.taxonomies[1].impact").value("WORSENED"))
                        .andExpect(jsonPath("$.optimization.combined.improvement").value(org.hamcrest.Matchers.greaterThan(0.0)))
                        .andExpect(jsonPath("$.optimization.totalAllocated.amount").value(100))
                        .andExpect(jsonPath("$.residual.amount").value(0));
        mvc.perform(post(url).with(oidcLogin().oidcUser(owner)).contentType("application/json").content(body))
                        .andExpect(status().isForbidden());
        mvc.perform(post(url).with(oidcLogin().oidcUser(foreign)).with(csrf()).contentType("application/json").content(body))
                        .andExpect(status().isNotFound());
        mvc.perform(post(url).with(oidcLogin().oidcUser(owner)).with(csrf()).contentType("application/json")
                        .content(body.replace("HIGH", "UNKNOWN"))).andExpect(status().isBadRequest());
        assertThat(financialState()).isEqualTo(before);
        assertThat(reconstruction.reconstructCurrent(workspace.id()).dataVersion()).isEqualTo(cached.dataVersion());
        assertThat(reconstruction.reconstructCurrent(workspace.id()).client()).isSameAs(cached.client());
        verifyNoInteractions(marketData);
    }

    private Map<String, List<String>> financialState()
    {
        Map<String, List<String>> state = new TreeMap<>();
        // Compare complete rows, including revision, timestamps, prices, metadata
        // and every classification/assignment. These are fixed test table names.
        for (String table : List.of("workspaces", "economic_events", "transaction_legs", "transaction_units",
                        "securities", "security_properties", "security_prices", "taxonomies", "classifications",
                        "classification_assignments", "accounts", "investment_portfolios", "security_classification_states"))
            state.put(table, database.fetch("select to_jsonb(t)::text as row from " + table + " t order by 1")
                            .getValues("row", String.class));
        return state;
    }

    private static Classification child(Classification parent, String id, int weight)
    {
        Classification child = new Classification(parent, id, id);
        child.setWeight(weight);
        child.setRank(parent.getChildren().size());
        parent.addChild(child);
        return child;
    }

    private static Account cash(Client client, String name, long cents)
    {
        Account account = new Account(name);
        account.setCurrencyCode("EUR");
        account.addTransaction(new AccountTransaction(LocalDate.now().atStartOfDay(), "EUR", cents, null,
                        AccountTransaction.Type.DEPOSIT));
        client.addAccount(account);
        return account;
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
