package name.abuchen.portfolio.headless;

import static name.abuchen.portfolio.headless.db.tables.Users.USERS;
import static name.abuchen.portfolio.headless.db.tables.Workspaces.WORKSPACES;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.oidcLogin;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.math.BigDecimal;

import org.jooq.DSLContext;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.core.oidc.OidcIdToken;
import org.springframework.security.oauth2.core.oidc.user.DefaultOidcUser;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.test.web.servlet.MockMvc;

import com.fasterxml.jackson.databind.ObjectMapper;

@SpringBootTest
@AutoConfigureMockMvc
@Import(OidcTestConfiguration.class)
class AuthenticationWorkspaceIntegrationTest extends PostgresIntegrationTest
{
    private static final String ISSUER = "https://id.example.test"; //$NON-NLS-1$

    @Autowired private MockMvc mvc;
    @Autowired private DSLContext database;
    @Autowired private OidcUserProvisioningService provisioning;
    @Autowired private ObjectMapper mapper;

    @BeforeEach
    void reset()
    {
        database.deleteFrom(WORKSPACES).execute();
        database.deleteFrom(USERS).execute();
    }

    @Test
    void splitPerformanceEndpointsExposeRevisionAndDoNotLeakCachedResultsToAnotherOwner() throws Exception
    {
        var owner = login("performance-owner");
        String created = mvc.perform(post("/api/workspaces").with(owner).with(csrf()).contentType("application/json")
                        .content("{\"name\":\"Performance cache\",\"baseCurrency\":\"EUR\"}"))
                        .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        String id = mapper.readTree(created).path("id").asText();
        String period = "/api/workspaces/" + id + "/performance?from=2024-01-01&to=2024-12-31&includeHistory=false";
        String history = "/api/workspaces/" + id + "/performance-history?to=2024-12-31";
        for (int attempt = 0; attempt < 2; attempt++)
        {
            mvc.perform(get(period).with(owner)).andExpect(status().isOk())
                            .andExpect(jsonPath("$.dataVersion").isNumber()).andExpect(jsonPath("$.annualReturns").isEmpty());
            mvc.perform(get(history).with(owner)).andExpect(status().isOk())
                            .andExpect(jsonPath("$.dataVersion").isNumber()).andExpect(jsonPath("$.annualReturns").isEmpty());
        }
        var foreign = login("performance-foreign");
        mvc.perform(get(period).with(foreign)).andExpect(status().isNotFound());
        mvc.perform(get(history).with(foreign)).andExpect(status().isNotFound());
        mvc.perform(get(history)).andExpect(status().isUnauthorized());
    }

    @Test
    @SuppressWarnings("nls")
    void wealthProjectionSettingsArePersistedOnlyForTheOwnedWorkspace() throws Exception
    {
        var owner = login("projection-owner");
        var other = login("projection-other");
        byte[] source = getClass().getResourceAsStream("/client69.xml").readAllBytes();
        UUID first = importFixture(owner, source, "Projection A");
        UUID second = importFixture(owner, source, "Projection B");
        String url = "/api/workspaces/{id}/wealth-projection/settings";
        String settings = """
                        {"monthlyContribution":3500,"horizonYears":25,"targetDate":"2042-06-15","inflationEnabled":false,
                         "annualInflationPercent":3.5,"primaryScenario":"BASE","realChart":true,
                         "scenarios":{"BASE":{"selected":true,"annualReturnPercent":7},
                                      "CUSTOM":{"selected":false,"annualReturnPercent":9.5}}}
                        """;

        mvc.perform(get(url, first).with(owner)).andExpect(status().isNoContent());
        mvc.perform(put(url, first).with(owner).with(csrf()).contentType("application/json").content(settings))
                        .andExpect(status().isNoContent());
        mvc.perform(get(url, first).with(owner)).andExpect(status().isOk()).andExpect(content().json(settings));
        String projection = """
                        {"monthlyContribution":3500,"targetDate":"2042-06-15","primaryScenario":"BASE",
                         "scenarios":[{"id":"BASE","returnMode":"MANUAL","annualReturn":0.07}]}
                        """;
        mvc.perform(post("/api/workspaces/{id}/wealth-projection", first).with(owner).with(csrf())
                        .contentType("application/json").content(projection))
                        .andExpect(status().isOk())
                        .andExpect(jsonPath("$.scenarios[0].points[-1].date").value("2042-06-15"));
        mvc.perform(get(url, second).with(owner)).andExpect(status().isNoContent());
        mvc.perform(get(url, first).with(other)).andExpect(status().isNotFound());
        mvc.perform(put(url, first).with(other).with(csrf()).contentType("application/json").content(settings))
                        .andExpect(status().isNotFound());
    }

    @Test
    void recordsExplicitOpensAndOrdersPortfoliosByRecency() throws Exception
    {
        var owner = login("recent-owner");
        var other = login("recent-other");
        byte[] source = getClass().getResourceAsStream("/client69.xml").readAllBytes();
        UUID first = importFixture(owner, source, "Alpha");
        UUID second = importFixture(owner, source, "Beta");
        UUID third = importFixture(owner, source, "Gamma");

        mvc.perform(get("/api/workspaces/{id}", third).with(owner)).andExpect(status().isOk())
                        .andExpect(jsonPath("$.lastOpenedAt").doesNotExist());
        mvc.perform(post("/api/workspaces/{id}/open", third).with(other).with(csrf()))
                        .andExpect(status().isNotFound());

        String opened = mvc.perform(post("/api/workspaces/{id}/open", third).with(owner).with(csrf()))
                        .andExpect(status().isOk()).andExpect(jsonPath("$.lastOpenedAt").isString())
                        .andReturn().getResponse().getContentAsString();
        var openedWorkspace = mapper.readTree(opened);
        String timestamp = openedWorkspace.path("lastOpenedAt").asText();
        Instant.parse(timestamp);
        mvc.perform(get("/api/workspaces/{id}", third).with(owner)).andExpect(status().isOk())
                        .andExpect(jsonPath("$.lastOpenedAt").value(timestamp))
                        .andExpect(jsonPath("$.dataVersion").value(openedWorkspace.path("dataVersion").asInt()));

        mvc.perform(post("/api/workspaces/{id}/open", second).with(owner).with(csrf()))
                        .andExpect(status().isOk());
        mvc.perform(get("/api/workspaces").with(owner)).andExpect(status().isOk())
                        .andExpect(jsonPath("$[0].id").value(second.toString()))
                        .andExpect(jsonPath("$[1].id").value(third.toString()))
                        .andExpect(jsonPath("$[2].id").value(first.toString()));
    }

    @Test
    void deletesOnlyAnOwnedPortfolioAndItsData() throws Exception
    {
        var owner = login("delete-owner");
        var other = login("delete-other");
        byte[] source = getClass().getResourceAsStream("/client69.xml").readAllBytes();
        UUID removed = importFixture(owner, source, "Delete me");
        UUID retained = importFixture(owner, source, "Keep me");
        UUID unrelated = importFixture(other, source, "Other user");

        mvc.perform(delete("/api/workspaces/{id}", removed).with(other).with(csrf()))
                        .andExpect(status().isNotFound());
        mvc.perform(delete("/api/workspaces/{id}", removed).with(owner)).andExpect(status().isForbidden());
        mvc.perform(delete("/api/workspaces/{id}", removed).with(owner).with(csrf()))
                        .andExpect(status().isNoContent());
        mvc.perform(get("/api/workspaces/{id}/export", removed).with(owner)).andExpect(status().isNotFound());
        mvc.perform(get("/api/workspaces").with(owner)).andExpect(status().isOk())
                        .andExpect(jsonPath("$.length()").value(1))
                        .andExpect(jsonPath("$[0].id").value(retained.toString()));
        mvc.perform(get("/api/workspaces/{id}/overview", unrelated).with(other)).andExpect(status().isOk());

        var accounts = name.abuchen.portfolio.headless.db.tables.Accounts.ACCOUNTS;
        var events = name.abuchen.portfolio.headless.db.tables.EconomicEvents.ECONOMIC_EVENTS;
        assertThat(database.fetchExists(accounts, accounts.WORKSPACE_ID.eq(removed))).isFalse();
        assertThat(database.fetchExists(events, events.WORKSPACE_ID.eq(removed))).isFalse();
    }

    @Test
    void freshUserCreatesAndReopensEmptyDatabasePortfolio() throws Exception
    {
        var login = login("fresh"); //$NON-NLS-1$
        mvc.perform(get("/api/workspaces").with(login)).andExpect(status().isOk()).andExpect(content().json("[]")); //$NON-NLS-1$ //$NON-NLS-2$
        String body = mvc.perform(post("/api/workspaces").with(login).with(csrf()).contentType("application/json") //$NON-NLS-1$ //$NON-NLS-2$
                        .content("{\"name\":\"Empty portfolio\",\"baseCurrency\":\"EUR\"}")) //$NON-NLS-1$
                        .andExpect(status().isOk()).andExpect(jsonPath("$.name").value("Empty portfolio")) //$NON-NLS-1$ //$NON-NLS-2$
                        .andExpect(jsonPath("$.baseCurrency").value("EUR")).andReturn().getResponse().getContentAsString(); //$NON-NLS-1$ //$NON-NLS-2$
        UUID id = UUID.fromString(mapper.readTree(body).path("id").asText()); //$NON-NLS-1$

        mvc.perform(get("/api/workspaces/{id}/overview", id).with(login)).andExpect(status().isOk()) //$NON-NLS-1$
                        .andExpect(jsonPath("$.accounts.length()").value(0)) //$NON-NLS-1$
                        .andExpect(jsonPath("$.portfolios.length()").value(0)) //$NON-NLS-1$
                        .andExpect(jsonPath("$.holdings.length()").value(0)); //$NON-NLS-1$
        mvc.perform(get("/api/workspaces/{id}/performance", id).with(login)).andExpect(status().isOk()) //$NON-NLS-1$
                        .andExpect(jsonPath("$.hasData").value(false)) //$NON-NLS-1$
                        .andExpect(jsonPath("$.annualReturns.length()").value(0)) //$NON-NLS-1$
                        .andExpect(jsonPath("$.sinceInception").doesNotExist()); //$NON-NLS-1$
        mvc.perform(get("/api/workspaces/{id}/performance", id).param("portfolioId", UUID.randomUUID().toString()) //$NON-NLS-1$ //$NON-NLS-2$
                        .with(login)).andExpect(status().isNotFound())
                        .andExpect(jsonPath("$.code").value("RESOURCE_NOT_FOUND")); //$NON-NLS-1$ //$NON-NLS-2$
        mvc.perform(get("/api/workspaces/{id}/taxonomies", id).with(login)).andExpect(status().isOk()) //$NON-NLS-1$
                        .andExpect(jsonPath("$.length()").value(7)); //$NON-NLS-1$
        mvc.perform(get("/api/workspaces/{id}", id).with(login)).andExpect(status().isOk()); //$NON-NLS-1$
    }

    @Test
    void importsTwiceExportsValidatedStateAndIsolatesOwners() throws Exception
    {
        UserAccount owner = provisioning.provision(oidc("owner")); //$NON-NLS-1$
        UserAccount other = provisioning.provision(oidc("other")); //$NON-NLS-1$
        var ownerLogin = oidcLogin().oidcUser(new PortfolioOidcPrincipal(owner, oidc("owner"))); //$NON-NLS-1$
        var otherLogin = oidcLogin().oidcUser(new PortfolioOidcPrincipal(other, oidc("other"))); //$NON-NLS-1$
        byte[] source = getClass().getResourceAsStream("/client69.xml").readAllBytes(); //$NON-NLS-1$

        UUID first = importFixture(ownerLogin, source, "Imported one"); //$NON-NLS-1$
        UUID second = importFixture(ownerLogin, source, "Imported two"); //$NON-NLS-1$
        assertThat(first).isNotEqualTo(second);
        mvc.perform(get("/api/workspaces/{id}/overview", first).with(ownerLogin)).andExpect(status().isOk()); //$NON-NLS-1$
        mvc.perform(get("/api/workspaces/{id}/export", first).with(ownerLogin)).andExpect(status().isOk()) //$NON-NLS-1$
                        .andExpect(header().string("X-Portfolio-Export-Validated", "true")) //$NON-NLS-1$ //$NON-NLS-2$
                        .andExpect(header().string("Content-Disposition", org.hamcrest.Matchers.containsString("Imported one.xml"))) //$NON-NLS-1$ //$NON-NLS-2$
                        .andExpect(result -> {
                            java.nio.file.Path exported = java.nio.file.Files.createTempFile("validated-export-", ".xml"); //$NON-NLS-1$ //$NON-NLS-2$
                            try
                            {
                                java.nio.file.Files.write(exported, result.getResponse().getContentAsByteArray());
                                assertThat(name.abuchen.portfolio.model.ClientFactory.load(exported.toFile(), null,
                                                new org.eclipse.core.runtime.NullProgressMonitor()).getBaseCurrency()).isEqualTo("EUR"); //$NON-NLS-1$
                            }
                            finally { java.nio.file.Files.deleteIfExists(exported); }
                        });

        mvc.perform(get("/api/workspaces").with(otherLogin)).andExpect(status().isOk()).andExpect(content().json("[]")); //$NON-NLS-1$ //$NON-NLS-2$
        for (String route : List.of("", "/overview", "/accounts", "/export", "/taxonomies")) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$
            mvc.perform(get("/api/workspaces/{id}" + route, first).with(otherLogin)).andExpect(status().isNotFound()); //$NON-NLS-1$
        mvc.perform(post("/api/workspaces/{id}/classifications/refresh", first).with(otherLogin).with(csrf())) //$NON-NLS-1$
                        .andExpect(status().isNotFound());
        mvc.perform(get("/api/documents").with(ownerLogin)).andExpect(status().isNotFound()); //$NON-NLS-1$
    }

    @Test
    void buildsEmptyWorkspaceFromCsvWithCanonicalOpeningBalanceAndDurableExport() throws Exception
    {
        var login = login("csv-zero"); //$NON-NLS-1$
        String created = mvc.perform(post("/api/workspaces").with(login).with(csrf()) //$NON-NLS-1$
                        .contentType("application/json") //$NON-NLS-1$
                        .content("{\"name\":\"CSV only\",\"baseCurrency\":\"EUR\"}")) //$NON-NLS-1$
                        .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        UUID workspaceId = UUID.fromString(mapper.readTree(created).path("id").asText()); //$NON-NLS-1$

        var csv = new MockMultipartFile("file", "bank.csv", "text/csv", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                        "Date;Type;Value;Currency\n2025-03-15;Removal;100,00;EUR\n2025-03-16;Deposit;50,00;EUR\n" //$NON-NLS-1$
                                        .getBytes(java.nio.charset.StandardCharsets.UTF_8));
        String uploaded = mvc.perform(multipart("/api/workspaces/{id}/imports/csv", workspaceId).file(csv) //$NON-NLS-1$
                        .with(login).with(csrf())).andExpect(status().isOk())
                        .andExpect(jsonPath("$.accounts.length()").value(0)).andReturn().getResponse() //$NON-NLS-1$
                        .getContentAsString();
        String sessionId = mapper.readTree(uploaded).path("importSessionId").asText(); //$NON-NLS-1$

        String accountPreview = mvc.perform(post("/api/workspaces/{id}/imports/csv/{session}/accounts", //$NON-NLS-1$
                        workspaceId, sessionId).with(login).with(csrf()).contentType("application/json") //$NON-NLS-1$
                        .content("{\"name\":\"New bank\",\"currency\":\"EUR\",\"openingBalance\":1000.00," //$NON-NLS-1$
                                        + "\"openingBalanceDate\":\"2025-03-14\"}")) //$NON-NLS-1$
                        .andExpect(status().isOk()).andExpect(jsonPath("$.openingBalances[0].origin") //$NON-NLS-1$
                                        .value("MANUAL_OPENING_BALANCE")) //$NON-NLS-1$
                        .andReturn().getResponse().getContentAsString();
        var accountTree = mapper.readTree(accountPreview);
        String accountId = accountTree.path("accountId").asText(); //$NON-NLS-1$
        var columns = new java.util.ArrayList<Map<String, Object>>();
        Map<String, String> fields = Map.of("Date", "date", "Type", "type", "Value", "value", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$
                        "Currency", "currency"); //$NON-NLS-1$ //$NON-NLS-2$
        accountTree.path("sourceColumns").forEach(column -> columns.add(Map.of( //$NON-NLS-1$
                        "columnIndex", column.path("columnIndex").asInt(), //$NON-NLS-1$ //$NON-NLS-2$
                        "targetField", fields.get(column.path("header").asText()), //$NON-NLS-1$ //$NON-NLS-2$
                        "decimalSeparator", "Value".equals(column.path("header").asText()) ? "," : ".", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                        "typeMappings", List.of()))); //$NON-NLS-1$
        String mapping = mapper.writeValueAsString(Map.of("importType", "account-transaction", //$NON-NLS-1$ //$NON-NLS-2$
                        "delimiter", ";", "skipRows", BigDecimal.ZERO, "columns", columns, //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                        "accountId", accountId, "portfolioId", "")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        mvc.perform(put("/api/workspaces/{id}/imports/csv/{session}/mapping", workspaceId, sessionId) //$NON-NLS-1$
                        .with(login).with(csrf()).contentType("application/json").content(mapping)) //$NON-NLS-1$
                        .andExpect(status().isOk()).andExpect(jsonPath("$.validItemCount").value(2)); //$NON-NLS-1$
        mvc.perform(post("/api/workspaces/{id}/imports/csv/{session}/confirm", workspaceId, sessionId) //$NON-NLS-1$
                        .with(login).with(csrf())).andExpect(status().isOk())
                        // Revision 1 creates the PP-visible standard taxonomies; CSV data is revision 2.
                        .andExpect(jsonPath("$.workspace.dataVersion").value(2)); //$NON-NLS-1$

        mvc.perform(get("/api/workspaces/{id}/accounts", workspaceId).with(login)).andExpect(status().isOk()) //$NON-NLS-1$
                        .andExpect(jsonPath("$[0].currentBalance").value(950.0)); //$NON-NLS-1$
        mvc.perform(get("/api/workspaces/{id}/transactions", workspaceId).with(login)).andExpect(status().isOk()) //$NON-NLS-1$
                        .andExpect(jsonPath("$.totalElements").value(3)); //$NON-NLS-1$
        mvc.perform(get("/api/workspaces/{id}/transactions", workspaceId).with(login)
                        .param("sort", "AMOUNT").param("direction", "ASC").param("size", "1"))
                        .andExpect(status().isOk()).andExpect(jsonPath("$.totalElements").value(3))
                        .andExpect(jsonPath("$.transactions[0].amount.amount").value(50.0));
        mvc.perform(get("/api/workspaces/{id}/transactions", workspaceId).with(login)
                        .param("sort", "AMOUNT").param("direction", "DESC").param("size", "1"))
                        .andExpect(status().isOk())
                        .andExpect(jsonPath("$.transactions[0].amount.amount").value(1000.0));
        mvc.perform(get("/api/workspaces/{id}/transactions", workspaceId).with(login)
                        .param("sort", "AMOUNT").param("direction", "ASC").param("size", "1").param("page", "1"))
                        .andExpect(status().isOk())
                        .andExpect(jsonPath("$.transactions[0].amount.amount").value(100.0));
        mvc.perform(get("/api/workspaces/{id}/transactions", workspaceId).with(login)
                        .param("sort", "DATE").param("direction", "ASC").param("size", "1"))
                        .andExpect(status().isOk())
                        .andExpect(jsonPath("$.transactions[0].amount.amount").value(1000.0));
        for (String sort : List.of("IMPORTED", "TYPE", "DESCRIPTION", "SHARES"))
        {
            mvc.perform(get("/api/workspaces/{id}/transactions", workspaceId).with(login)
                            .param("sort", sort).param("size", "1")).andExpect(status().isOk())
                            .andExpect(jsonPath("$.transactions.length()").value(1));
        }
        mvc.perform(get("/api/workspaces/{id}/export", workspaceId).with(login)).andExpect(status().isOk()) //$NON-NLS-1$
                        .andExpect(result -> {
                            var file = java.nio.file.Files.createTempFile("csv-only-", ".xml"); //$NON-NLS-1$ //$NON-NLS-2$
                            try
                            {
                                java.nio.file.Files.write(file, result.getResponse().getContentAsByteArray());
                                var reloaded = name.abuchen.portfolio.model.ClientFactory.load(file.toFile(), null,
                                                new org.eclipse.core.runtime.NullProgressMonitor());
                                assertThat(reloaded.getAccounts().getFirst().getTransactions()).anySatisfy(tx -> {
                                    assertThat(tx.getSource()).isEqualTo(CsvImportService.OPENING_BALANCE_SOURCE);
                                    assertThat(tx.getAmount()).isEqualTo(100_000L);
                                });
                            }
                            finally { java.nio.file.Files.deleteIfExists(file); }
                        });
    }

    @Test
    void staleCsvConfirmationRollsBackProposedAccountAndOpeningBalance() throws Exception
    {
        var login = login("csv-rollback"); //$NON-NLS-1$
        String created = mvc.perform(post("/api/workspaces").with(login).with(csrf()) //$NON-NLS-1$
                        .contentType("application/json") //$NON-NLS-1$
                        .content("{\"name\":\"Rollback\",\"baseCurrency\":\"EUR\"}")) //$NON-NLS-1$
                        .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        UUID workspaceId = UUID.fromString(mapper.readTree(created).path("id").asText()); //$NON-NLS-1$

        var csv = new MockMultipartFile("file", "bank.csv", "text/csv", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                        "Date;Type;Value;Currency\n2025-03-15;Deposit;50,00;EUR\n" //$NON-NLS-1$
                                        .getBytes(java.nio.charset.StandardCharsets.UTF_8));
        String uploaded = mvc.perform(multipart("/api/workspaces/{id}/imports/csv", workspaceId).file(csv) //$NON-NLS-1$
                        .with(login).with(csrf())).andExpect(status().isOk()).andReturn().getResponse()
                        .getContentAsString();
        String sessionId = mapper.readTree(uploaded).path("importSessionId").asText(); //$NON-NLS-1$

        mvc.perform(post("/api/workspaces/{id}/imports/csv/{session}/accounts", workspaceId, sessionId) //$NON-NLS-1$
                        .with(login).with(csrf()).contentType("application/json") //$NON-NLS-1$
                        .content("{\"name\":\"Must not persist\",\"currency\":\"EUR\"," //$NON-NLS-1$
                                        + "\"openingBalance\":1000.00,\"openingBalanceDate\":\"2025-03-14\"}")) //$NON-NLS-1$
                        .andExpect(status().isOk());

        database.update(WORKSPACES).set(WORKSPACES.DATA_VERSION, WORKSPACES.DATA_VERSION.plus(1L))
                        .where(WORKSPACES.ID.eq(workspaceId)).execute();
        mvc.perform(post("/api/workspaces/{id}/imports/csv/{session}/confirm", workspaceId, sessionId) //$NON-NLS-1$
                        .with(login).with(csrf())).andExpect(status().isConflict());

        mvc.perform(get("/api/workspaces/{id}/accounts", workspaceId).with(login)).andExpect(status().isOk()) //$NON-NLS-1$
                        .andExpect(content().json("[]")); //$NON-NLS-1$
        mvc.perform(get("/api/workspaces/{id}/transactions", workspaceId).with(login)).andExpect(status().isOk()) //$NON-NLS-1$
                        .andExpect(jsonPath("$.totalElements").value(0)); //$NON-NLS-1$
    }

    private UUID importFixture(org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.OidcLoginRequestPostProcessor login,
                    byte[] source, String name) throws Exception
    {
        var file = new MockMultipartFile("file", "fixture.xml", "application/xml", source); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        String response = mvc.perform(multipart("/api/workspaces/imports").file(file).param("name", name) //$NON-NLS-1$ //$NON-NLS-2$
                        .with(login).with(csrf())).andExpect(status().isOk())
                        .andExpect(jsonPath("$.workspace.name").value(name)) //$NON-NLS-1$
                        .andExpect(jsonPath("$.validation.baseCurrency").value("EUR")) //$NON-NLS-1$ //$NON-NLS-2$
                        .andReturn().getResponse().getContentAsString();
        return UUID.fromString(mapper.readTree(response).path("workspace").path("id").asText()); //$NON-NLS-1$ //$NON-NLS-2$
    }

    private org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.OidcLoginRequestPostProcessor login(String subject)
    {
        UserAccount user = provisioning.provision(oidc(subject));
        return oidcLogin().oidcUser(new PortfolioOidcPrincipal(user, oidc(subject)));
    }

    private static OidcUser oidc(String subject)
    {
        Instant now = Instant.now();
        Map<String, Object> claims = Map.of("iss", ISSUER, "sub", subject, "email", subject + "@example.test", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
                        "name", subject); //$NON-NLS-1$
        return new DefaultOidcUser(List.of(new SimpleGrantedAuthority("ROLE_USER")), //$NON-NLS-1$
                        new OidcIdToken("id-token", now, now.plusSeconds(300), claims)); //$NON-NLS-1$
    }
}
