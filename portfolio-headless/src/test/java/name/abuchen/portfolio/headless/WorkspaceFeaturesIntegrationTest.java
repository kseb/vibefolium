package name.abuchen.portfolio.headless;

import static name.abuchen.portfolio.headless.db.tables.Users.USERS;
import static name.abuchen.portfolio.headless.db.tables.Workspaces.WORKSPACES;
import static name.abuchen.portfolio.headless.db.tables.TransactionLegs.TRANSACTION_LEGS;
import static name.abuchen.portfolio.headless.db.tables.TransactionUnits.TRANSACTION_UNITS;
import static name.abuchen.portfolio.headless.db.tables.EconomicEvents.ECONOMIC_EVENTS;
import static org.assertj.core.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.jooq.DSLContext;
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
import org.springframework.test.web.servlet.MockMvc;
import com.fasterxml.jackson.databind.ObjectMapper;
import name.abuchen.portfolio.model.Client;

@SpringBootTest(properties = { "portfolio.market-data.refresh-enabled=false",
                "portfolio.classification.refresh-enabled=false",
                "spring.application.name=WorkspaceFeaturesIntegrationTest" })
@org.springframework.test.annotation.DirtiesContext(classMode = org.springframework.test.annotation.DirtiesContext.ClassMode.AFTER_CLASS)
@AutoConfigureMockMvc
@Import(OidcTestConfiguration.class)
class WorkspaceFeaturesIntegrationTest extends PostgresIntegrationTest
{
    @Autowired
    MockMvc mvc;
    @Autowired
    DSLContext database;
    @Autowired
    ObjectMapper mapper;
    @Autowired
    OidcUserProvisioningService provisioning;
    @Autowired
    WorkspaceRepository workspaces;
    @Autowired
    DatabasePortfolioRepository portfolios;
    @Autowired
    DatabaseClientReconstructionService reconstruction;
    UUID id;
    OidcLoginRequestPostProcessor owner;
    Client client;

    @BeforeEach
    void setup()
    {
        database.deleteFrom(WORKSPACES).execute();
        database.deleteFrom(USERS).execute();
        var principal = principal("features-owner");
        owner = oidcLogin().oidcUser(principal);
        id = workspaces.createDatabase(principal.localUser().id(), "Feature tests", "EUR").id();
        client = BookingModelTest.client();
        portfolios.importClient(id, client);
    }

    @ParameterizedTest
    @ValueSource(strings = { "BUY", "SELL", "DIVIDEND", "DEPOSIT", "WITHDRAWAL", "INTEREST", "INTEREST_CHARGE", "FEES",
                    "FEES_REFUND", "TAXES", "TAX_REFUND", "DELIVERY_INBOUND", "DELIVERY_OUTBOUND", "ACCOUNT_TRANSFER",
                    "PORTFOLIO_TRANSFER" })
    void everyTypeCanBePreviewedCreatedAndEditedWithoutReplacingIdentities(String type) throws Exception
    {
        var draft = BookingModelTest.draft(client, type, "100");
        long version = version();
        mvc.perform(post(base() + "/transactions/preview").with(owner).with(csrf()).contentType("application/json")
                        .content(mapper.writeValueAsBytes(Map.of("draft", draft)))).andExpect(status().isOk())
                        .andExpect(jsonPath("$.dataVersion").value(version));
        assertThat(version()).isEqualTo(version);
        String json = mvc
                        .perform(post(base() + "/transactions").with(owner).with(csrf())
                                        .param("expectedDataVersion", Long.toString(version))
                                        .contentType("application/json").content(mapper.writeValueAsBytes(draft)))
                        .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        String event = mapper.readTree(json).get("transactionId").asText();
        var stored = database.selectFrom(TRANSACTION_LEGS).where(TRANSACTION_LEGS.EVENT_ID.eq(UUID.fromString(event)))
                        .fetch();
        var ids = stored.stream().map(r -> r.getId()).toList();
        var ppIds = stored.stream().map(r -> r.getPpExternalId()).toList();
        mvc.perform(get(base() + "/transactions/" + event + "/details").with(owner)).andExpect(status().isOk())
                        .andExpect(jsonPath("$.draft.type").value(type));
        mvc.perform(put(base() + "/transactions/" + event).with(owner).with(csrf())
                        .param("expectedDataVersion", Long.toString(version + 1)).contentType("application/json")
                        .content(mapper.writeValueAsBytes(BookingModelTest.draft(client, type, "110"))))
                        .andExpect(status().isOk()).andExpect(jsonPath("$.dataVersion").value(version + 2));
        var after = database.selectFrom(TRANSACTION_LEGS).where(TRANSACTION_LEGS.EVENT_ID.eq(UUID.fromString(event)))
                        .fetch();
        assertThat(after.stream().map(r -> r.getId()).toList()).containsExactlyInAnyOrderElementsOf(ids);
        assertThat(after.stream().map(r -> r.getPpExternalId()).toList()).containsExactlyInAnyOrderElementsOf(ppIds);
        assertThat(database.fetchCount(org.jooq.impl.DSL.table("booking_audit"))).isEqualTo(2);
        var rebuilt = reconstruction.reconstructCurrent(id).client();
        assertThat(BookingModel.allLegs(rebuilt)).hasSize(after.size());
        mvc.perform(get(base() + "/export").with(owner)).andExpect(status().isOk());
    }

    @Test
    void conflictInvalidAmountAndForeignOwnerCannotChangeStoredData() throws Exception
    {
        var draft = BookingModelTest.draft(client, "BUY", "100");
        long version = version();
        mvc.perform(post(base() + "/transactions").with(owner).with(csrf())
                        .param("expectedDataVersion", Long.toString(version + 5)).contentType("application/json")
                        .content(mapper.writeValueAsBytes(draft))).andExpect(status().isConflict());
        mvc.perform(post(base() + "/transactions").with(owner).with(csrf())
                        .param("expectedDataVersion", Long.toString(version)).contentType("application/json")
                        .content(mapper.writeValueAsBytes(BookingModelTest.draft(client, "BUY", "100.001"))))
                        .andExpect(status().isBadRequest());
        mvc.perform(get(base() + "/income").with(oidcLogin().oidcUser(principal("other-owner"))))
                        .andExpect(status().isNotFound());
        assertThat(version()).isEqualTo(version);
        assertThat(database.fetchCount(ECONOMIC_EVENTS)).isZero();
    }

    @Test
    void incomeDrilldownAcceptsPpIdentitiesAndOnlyIncludesIncome() throws Exception
    {
        for (String type : List.of("DIVIDEND", "INTEREST", "INTEREST_CHARGE", "DEPOSIT"))
            mvc.perform(post(base() + "/transactions").with(owner).with(csrf())
                            .param("expectedDataVersion", Long.toString(version())).contentType("application/json")
                            .content(mapper.writeValueAsBytes(BookingModelTest.draft(client, type, "100"))))
                            .andExpect(status().isOk());
        mvc.perform(get(base() + "/income").with(owner).param("from", "2024-01-01").param("to", "2024-12-31"))
                        .andExpect(status().isOk()).andExpect(jsonPath("$.totals.count").value(3));
        mvc.perform(get(base() + "/transactions").with(owner).param("incomeOnly", "true").param("accountId",
                        client.getAccounts().getFirst().getUUID())).andExpect(status().isOk())
                        .andExpect(jsonPath("$.totalElements").value(3));
        mvc.perform(get(base() + "/data-quality").with(owner)).andExpect(status().isOk());
    }

    @Test
    void editingAnImportedForeignTradePreservesSourcesUnitsAndBothIdentities() throws Exception
    {
        client.getSecurities().getFirst().setCurrencyCode("USD");
        var applied = BookingModel.apply(client, BookingModelTest.forexDraft(client, "BUY"), null);
        applied.legs().forEach(p -> p.getTransaction().setSource("original.csv"));
        database.deleteFrom(WORKSPACES).where(WORKSPACES.ID.eq(id)).execute();
        id = workspaces.createDatabase(principal("features-owner").localUser().id(), "Imported FX", "EUR").id();
        portfolios.importClient(id, client);
        var before = database.selectFrom(TRANSACTION_LEGS).fetch();
        var units = database.selectFrom(TRANSACTION_UNITS).fetch();
        String event = before.getFirst().getEventId().toString();
        var details = mapper.readTree(mvc.perform(get(base() + "/transactions/" + event + "/details").with(owner))
                        .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        var draft = (com.fasterxml.jackson.databind.node.ObjectNode) details.get("draft");
        draft.put("amount", "110");
        draft.put("note", "Manual correction");
        draft.get("units").forEach(u -> {
            if (u.get("type").asText().equals("FEE"))
                ((com.fasterxml.jackson.databind.node.ObjectNode) u).put("amount", "20");
        });
        mvc.perform(post(base() + "/transactions/preview").with(owner).with(csrf()).contentType("application/json")
                        .content(mapper.writeValueAsBytes(Map.of("transactionId", event, "draft", draft))))
                        .andExpect(status().isOk());
        mvc.perform(put(base() + "/transactions/" + event).with(owner).with(csrf())
                        .param("expectedDataVersion", Long.toString(version())).contentType("application/json")
                        .content(mapper.writeValueAsBytes(draft))).andExpect(status().isOk());
        var after = database.selectFrom(TRANSACTION_LEGS).fetch();
        assertThat(after.stream().map(r -> r.getId()).toList())
                        .containsExactlyInAnyOrderElementsOf(before.stream().map(r -> r.getId()).toList());
        assertThat(after).allMatch(r -> r.getSource().equals("original.csv") && r.getAmountMinor() == 11000);
        assertThat(database.selectFrom(TRANSACTION_UNITS).fetch().stream().map(r -> r.getId()).toList())
                        .containsExactlyInAnyOrderElementsOf(units.stream().map(r -> r.getId()).toList());
        assertThat(BookingModel.allLegs(reconstruction.reconstructCurrent(id).client()))
                        .allMatch(p -> p.getTransaction().getSource().equals("original.csv"));
        mvc.perform(get(base() + "/export").with(owner)).andExpect(status().isOk());
    }

    @Test
    void auditFailureRollsBackBothBookingLegsAndTheRevision() throws Exception
    {
        long version = version();
        database.execute("ALTER TABLE booking_audit ADD CONSTRAINT reject_test CHECK (false)");
        try
        {
            mvc.perform(post(base() + "/transactions").with(owner).with(csrf())
                            .param("expectedDataVersion", Long.toString(version)).contentType("application/json")
                            .content(mapper.writeValueAsBytes(BookingModelTest.draft(client, "BUY", "100"))))
                            .andExpect(status().isConflict());
            assertThat(database.fetchCount(ECONOMIC_EVENTS)).isZero();
            assertThat(database.fetchCount(TRANSACTION_LEGS)).isZero();
            assertThat(database.fetchCount(TRANSACTION_UNITS)).isZero();
            assertThat(version()).isEqualTo(version);
            assertThat(BookingModel.allLegs(reconstruction.reconstructCurrent(id).client())).isEmpty();
        }
        finally
        {
            database.execute("ALTER TABLE booking_audit DROP CONSTRAINT reject_test");
        }
    }

    private String base()
    {
        return "/api/workspaces/" + id;
    }

    private long version()
    {
        return workspaces.findById(id).orElseThrow().dataVersion();
    }

    private PortfolioOidcPrincipal principal(String subject)
    {
        var now = Instant.now();
        var oidc = new DefaultOidcUser(List.of(new SimpleGrantedAuthority("ROLE_USER")), new OidcIdToken("id-token",
                        now, now.plusSeconds(300), Map.of("iss", OidcTestConfiguration.ISSUER, "sub", subject, "name", subject))); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        return new PortfolioOidcPrincipal(provisioning.provision(oidc), oidc);
    }
}
