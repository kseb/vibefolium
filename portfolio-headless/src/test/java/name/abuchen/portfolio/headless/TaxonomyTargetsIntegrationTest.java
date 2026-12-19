package name.abuchen.portfolio.headless;

import static name.abuchen.portfolio.headless.db.tables.Classifications.CLASSIFICATIONS;
import static name.abuchen.portfolio.headless.db.tables.ClassificationAssignments.CLASSIFICATION_ASSIGNMENTS;
import static name.abuchen.portfolio.headless.db.tables.Taxonomies.TAXONOMIES;
import static name.abuchen.portfolio.headless.db.tables.Users.USERS;
import static name.abuchen.portfolio.headless.db.tables.Workspaces.WORKSPACES;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.oidcLogin;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.nio.file.Files;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;

import org.eclipse.core.runtime.NullProgressMonitor;
import org.jooq.DSLContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.core.oidc.OidcIdToken;
import org.springframework.security.oauth2.core.oidc.user.DefaultOidcUser;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import name.abuchen.portfolio.model.Account;
import name.abuchen.portfolio.model.AccountTransaction;
import name.abuchen.portfolio.model.Classification;
import name.abuchen.portfolio.model.Classification.Assignment;
import name.abuchen.portfolio.model.Client;
import name.abuchen.portfolio.model.ClientFactory;
import name.abuchen.portfolio.model.Taxonomy;

@SpringBootTest(properties = "spring.application.name=taxonomy-targets-test") //$NON-NLS-1$
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@AutoConfigureMockMvc
@Import(OidcTestConfiguration.class)
class TaxonomyTargetsIntegrationTest extends PostgresIntegrationTest
{
    @Autowired private DSLContext database;
    @Autowired private MockMvc mvc;
    @Autowired private ObjectMapper mapper;
    @Autowired private WorkspaceRepository workspaces;
    @Autowired private OidcUserProvisioningService provisioning;
    @Autowired private DatabasePortfolioRepository portfolios;
    @Autowired private DatabaseClientReconstructionService reconstruction;
    @Autowired private TaxonomyTargetsService targets;
    @Autowired private AutomaticTaxonomyService automaticTaxonomies;
    @Autowired private PortfolioExportService exports;
    @Autowired private PlatformTransactionManager transactions;
    @MockitoBean private MarketDataDemandService marketData;
    private UUID workspaceId;
    private Taxonomy taxonomy;
    private PortfolioOidcPrincipal owner;
    private long revision;

    @BeforeEach
    void setup()
    {
        database.deleteFrom(WORKSPACES).execute();
        database.deleteFrom(USERS).execute();
        owner = principal("owner");
        SecurityContextHolder.getContext().setAuthentication(new TestingAuthenticationToken(owner, null));
        workspaceId = workspaces.createDatabase(owner.localUserId(), "Targets", "EUR").id();
        Client client = new Client();
        client.setBaseCurrency("EUR");
        Account cash = new Account("Assigned cash");
        cash.setCurrencyCode("EUR");
        cash.addTransaction(new AccountTransaction(LocalDate.now().atStartOfDay(), "EUR", 10000, null,
                        AccountTransaction.Type.DEPOSIT));
        client.addAccount(cash);
        taxonomy = new Taxonomy("Targets");
        Classification root = new Classification(null, "root", "Root");
        taxonomy.setRootNode(root);
        Classification a = child(root, "A", 6000);
        child(root, "B", 4000);
        Classification europe = child(a, "Europe", 3000);
        child(a, "US", 7000);
        Assignment assignment = new Assignment(cash);
        assignment.setData("fixture-provenance", "preserve-me");
        europe.addAssignment(assignment);
        client.addTaxonomy(taxonomy);
        portfolios.importClient(workspaceId, client);
        revision = reconstruction.reconstructCurrent(workspaceId).dataVersion();
    }

    @AfterEach
    void clearAuthentication() { SecurityContextHolder.clearContext(); }

    @Test
    void batchUpdatesNativeWeightsOncePreservesRowsAndExports() throws Exception
    {
        var before = state();
        var rowsBefore = classificationMetadata();
        var cached = reconstruction.reconstructCurrent(workspaceId).client();
        mvc.perform(get(url()).with(oidcLogin().oidcUser(owner))).andExpect(status().isOk())
                        .andExpect(jsonPath("$.dataVersion").value(revision))
                        .andExpect(jsonPath("$.root.children[0].configuredWeight").value(.6));
        mvc.perform(patch(url() + "/targets").param("expectedDataVersion", Long.toString(revision))
                        .with(oidcLogin().oidcUser(owner)).with(csrf()).contentType("application/json")
                        .content(batch("A", 8000, "B", 2000, "Europe", 2500, "US", 7500).toString()))
                        .andExpect(status().isOk()).andExpect(jsonPath("$.dataVersion").value(revision + 1));
        var current = reconstruction.reconstructCurrent(workspaceId);
        assertThat(current.dataVersion()).isEqualTo(revision + 1);
        assertThat(current.client()).isNotSameAs(cached);
        assertThat(classificationMetadata()).isEqualTo(rowsBefore);
        assertThat(state()).isEqualTo(before); // Assignments, provenance, all non-target financial rows.
        assertWeights(current.client());
        mvc.perform(get(url()).with(oidcLogin().oidcUser(owner))).andExpect(status().isOk())
                        .andExpect(jsonPath("$.dataVersion").value(revision + 1))
                        .andExpect(jsonPath("$.root.children[0].targetValue.amount").value(80))
                        .andExpect(jsonPath("$.root.children[0].children[0].targetValue.amount").value(20))
                        .andExpect(jsonPath("$.root.children[0].children[0].deviationValue.amount").value(80));
        var file = Files.createTempFile("targets-export-", ".xml");
        try
        {
            Files.write(file, exports.export("Targets", current.client()).content());
            Client reloaded = ClientFactory.load(file.toFile(), null, new NullProgressMonitor());
            assertWeights(reloaded);
            var importedAgain = workspaces.createDatabase(owner.localUserId(), "Reimport", "EUR");
            portfolios.importClient(importedAgain.id(), reloaded);
            assertWeights(reconstruction.reconstructCurrent(importedAgain.id()).client());
        }
        finally { Files.deleteIfExists(file); }
        verifyNoInteractions(marketData);
    }

    @Test
    void singleTargetAllowsIncompleteTotalAndNoOpPreservesRevisionAndCache() throws Exception
    {
        var result = targets.update(workspaceId, taxonomy.getId(), revision, batch("A", 5000));
        assertThat(result.dataVersion()).isEqualTo(revision + 1);
        var current = reconstruction.reconstructCurrent(workspaceId).client();
        var after = completeState();
        targets.update(workspaceId, taxonomy.getId(), revision + 1, batch("A", 5000));
        assertThat(completeState()).isEqualTo(after);
        assertThat(reconstruction.reconstructCurrent(workspaceId).client()).isSameAs(current);
        mvc.perform(get(url()).with(oidcLogin().oidcUser(owner))).andExpect(status().isOk())
                        .andExpect(jsonPath("$.warnings[0]").value("Child target weights must total 100% for Root"));
    }

    @Test
    void staleRevisionConflictsEvenOnNoOp() throws Exception
    {
        targets.update(workspaceId, taxonomy.getId(), revision, batch("A", 5000));
        var before = completeState();
        mvc.perform(patch(url() + "/targets").param("expectedDataVersion", Long.toString(revision))
                        .with(oidcLogin().oidcUser(owner)).with(csrf()).contentType("application/json")
                        .content(batch("A", 5000).toString())).andExpect(status().isConflict());
        assertThat(completeState()).isEqualTo(before);
    }

    @Test
    void invalidBatchRejectsAllChangesAndDoesNotInvalidateCache() throws Exception
    {
        var cached = reconstruction.reconstructCurrent(workspaceId).client();
        var before = completeState();
        for (JsonNode request : List.of(batch("A", 8000), batch("A", -1), batch("A", 10001),
                        batch("Europe", 6000, "US", 6000), batch("A", 5000, "missing", 5000),
                        batch(Classification.UNASSIGNED_ID, 1000), batch(Classification.VIRTUAL_ROOT, 1000),
                        batch("root", 5000), batch("A", 5000, "A", 4000),
                        mapper.readTree("{\"targets\":[{\"classificationId\":\"A\",\"weight\":2500.5}]}"),
                        mapper.readTree("{\"targets\":[{\"classificationId\":\"A\",\"weight\":2500,\"parentId\":\"B\"}]}")))
        {
            assertThatThrownBy(() -> targets.update(workspaceId, taxonomy.getId(), revision, request))
                            .isInstanceOfAny(IllegalArgumentException.class, ResourceNotFoundException.class);
            assertThat(completeState()).isEqualTo(before);
            assertThat(reconstruction.reconstructCurrent(workspaceId).client()).isSameAs(cached);
        }
    }

    @Test
    void outerTransactionRollbackRestoresWeightsRevisionAndCache() throws Exception
    {
        var before = completeState();
        var cached = reconstruction.reconstructCurrent(workspaceId).client();
        JsonNode request = batch("A", 5000);
        new TransactionTemplate(transactions).executeWithoutResult(status -> {
            targets.update(workspaceId, taxonomy.getId(), revision, request);
            assertThat(database.select(CLASSIFICATIONS.WEIGHT_SCALED).from(CLASSIFICATIONS)
                            .where(CLASSIFICATIONS.PP_EXTERNAL_ID.eq("A")).fetchOne(0, Integer.class)).isEqualTo(5000);
            status.setRollbackOnly();
        });
        assertThat(completeState()).isEqualTo(before);
        assertThat(reconstruction.reconstructCurrent(workspaceId).client()).isSameAs(cached);
    }

    @Test
    void rejectsForeignOwnerMissingTaxonomyAndMissingCsrf() throws Exception
    {
        var other = principal("other");
        var body = batch("A", 5000).toString();
        mvc.perform(patch(url() + "/targets").param("expectedDataVersion", Long.toString(revision))
                        .with(oidcLogin().oidcUser(other)).with(csrf()).contentType("application/json").content(body))
                        .andExpect(status().isNotFound());
        mvc.perform(patch(url().replace(taxonomy.getId(), "missing") + "/targets").param("expectedDataVersion", Long.toString(revision))
                        .with(oidcLogin().oidcUser(owner)).with(csrf()).contentType("application/json").content(body))
                        .andExpect(status().isNotFound());
        mvc.perform(patch(url() + "/targets").param("expectedDataVersion", Long.toString(revision))
                        .with(oidcLogin().oidcUser(owner)).contentType("application/json").content(body))
                        .andExpect(status().isForbidden());
    }

    private void assertWeights(Client client)
    {
        var value = client.getTaxonomies().stream().filter(t -> t.getId().equals(taxonomy.getId())).findFirst().orElseThrow();
        assertThat(value.getRoot().getId()).isEqualTo("root");
        assertThat(value.getClassificationById("A").getWeight()).isEqualTo(8000);
        assertThat(value.getClassificationById("B").getWeight()).isEqualTo(2000);
        assertThat(value.getClassificationById("Europe").getWeight()).isEqualTo(2500);
        assertThat(value.getClassificationById("US").getWeight()).isEqualTo(7500);
        assertThat(value.getClassificationById("Europe").getParent().getId()).isEqualTo("A");
        assertThat(value.getClassificationById("Europe").getAssignments()).singleElement().satisfies(a -> {
            assertThat(a.getWeight()).isEqualTo(10000);
            assertThat(a.getInvestmentVehicle().getUUID()).isEqualTo(client.getAccounts().getFirst().getUUID());
            assertThat(a.getData("fixture-provenance")).isEqualTo("preserve-me");
        });
    }

    @Test
    @SuppressWarnings("nls")
    void listsManagedTaxonomiesAndOnlyAllowsDeletingAnOwnTreeAtTheConfirmedRevision() throws Exception
    {
        // Taxonomy deletion can leave gaps in the ranks of saved trees.
        database.update(TAXONOMIES).set(TAXONOMIES.RANK, 2).where(TAXONOMIES.WORKSPACE_ID.eq(workspaceId)).execute();
        automaticTaxonomies.ensureStandardTaxonomies(workspaceId);
        var before = reconstruction.reconstructCurrent(workspaceId);
        String managedId = AutomaticTaxonomy.SECTOR.externalId();
        String managedUrl = "/api/workspaces/" + workspaceId + "/taxonomies/" + managedId;
        String listUrl = "/api/workspaces/" + workspaceId + "/taxonomies";
        String current = Long.toString(before.dataVersion());

        var listing = mvc.perform(get(listUrl).with(oidcLogin().oidcUser(owner))).andExpect(status().isOk())
                        .andReturn().getResponse().getContentAsString();
        assertThat(mapper.readTree(listing).valueStream().toList())
                        .anySatisfy(entry -> {
                            assertThat(entry.path("id").asText()).isEqualTo(managedId);
                            assertThat(entry.path("managed").asBoolean()).isTrue();
                        })
                        .anySatisfy(entry -> {
                            assertThat(entry.path("id").asText()).isEqualTo(taxonomy.getId());
                            assertThat(entry.path("managed").asBoolean(true)).isFalse();
                        });
        mvc.perform(get(managedUrl).with(oidcLogin().oidcUser(owner))).andExpect(status().isOk())
                        .andExpect(jsonPath("$.taxonomy.managed").value(true));
        mvc.perform(delete(managedUrl).param("expectedDataVersion", current).with(oidcLogin().oidcUser(owner)).with(csrf()))
                        .andExpect(status().isBadRequest());
        mvc.perform(delete(url()).param("expectedDataVersion", current).with(oidcLogin().oidcUser(principal("other"))).with(csrf()))
                        .andExpect(status().isNotFound());
        mvc.perform(delete(url()).param("expectedDataVersion", Long.toString(before.dataVersion() - 1))
                        .with(oidcLogin().oidcUser(owner)).with(csrf())).andExpect(status().isConflict());
        assertThat(reconstruction.reconstructCurrent(workspaceId).dataVersion()).isEqualTo(before.dataVersion());

        mvc.perform(delete(url()).param("expectedDataVersion", current).with(oidcLogin().oidcUser(owner)).with(csrf()))
                        .andExpect(status().isNoContent());
        mvc.perform(get(url()).with(oidcLogin().oidcUser(owner))).andExpect(status().isNotFound());
        var after = reconstruction.reconstructCurrent(workspaceId);
        assertThat(after.dataVersion()).isEqualTo(before.dataVersion() + 1);
        assertThat(after.client().getTaxonomies()).extracting(Taxonomy::getId)
                        .contains(managedId).doesNotContain(taxonomy.getId());
        assertThat(after.client().getAccounts()).extracting(Account::getName).containsExactly("Assigned cash");
        assertThat(after.client().getAccounts().getFirst().getTransactions()).hasSize(1);
        assertThat(database.fetchCount(CLASSIFICATION_ASSIGNMENTS, CLASSIFICATION_ASSIGNMENTS.WORKSPACE_ID.eq(workspaceId)))
                        .isZero();
        assertThat(new String(exports.export("After deletion", after.client()).content(), java.nio.charset.StandardCharsets.UTF_8))
                        .contains(managedId).doesNotContain(taxonomy.getId());
    }

    private String url() { return "/api/workspaces/" + workspaceId + "/taxonomies/" + taxonomy.getId(); }
    private JsonNode batch(Object... entries)
    {
        var request = mapper.createObjectNode();
        var array = request.putArray("targets");
        for (int i = 0; i < entries.length; i += 2)
            array.addObject().put("classificationId", (String) entries[i]).put("weight", (Integer) entries[i + 1]);
        return request;
    }
    private List<String> classificationMetadata()
    {
        return database.fetch("select (to_jsonb(t) - 'weight_scaled')::text as row from classifications t order by 1").getValues("row", String.class);
    }
    private Map<String, List<String>> state()
    {
        Map<String, List<String>> state = new TreeMap<>();
        for (String table : List.of("taxonomies", "classification_assignments", "security_classification_states", "securities",
                        "accounts", "economic_events", "transaction_legs", "transaction_units", "investment_portfolios", "security_prices"))
            state.put(table, database.fetch("select to_jsonb(t)::text as row from " + table + " t order by 1").getValues("row", String.class));
        return state;
    }
    private Map<String, List<String>> completeState()
    {
        var result = state();
        for (String table : List.of("classifications", "workspaces"))
            result.put(table, database.fetch("select to_jsonb(t)::text as row from " + table + " t order by 1").getValues("row", String.class));
        return result;
    }
    private static Classification child(Classification parent, String name, int weight)
    {
        var child = new Classification(parent, name, name);
        child.setRank(parent.getChildren().size()); child.setWeight(weight); parent.addChild(child);
        return child;
    }
    private PortfolioOidcPrincipal principal(String subject)
    {
        var now = Instant.now();
        var oidc = new DefaultOidcUser(List.of(new SimpleGrantedAuthority("ROLE_USER")), new OidcIdToken("token", now,
                        now.plusSeconds(300), Map.of("iss", OidcTestConfiguration.ISSUER, "sub", subject))); //$NON-NLS-1$ //$NON-NLS-2$
        return new PortfolioOidcPrincipal(provisioning.provision(oidc), oidc);
    }
}
