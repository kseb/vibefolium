package name.abuchen.portfolio.headless;

import static name.abuchen.portfolio.headless.db.tables.Users.USERS;
import static name.abuchen.portfolio.headless.db.tables.Workspaces.WORKSPACES;
import static name.abuchen.portfolio.headless.db.tables.EconomicEvents.ECONOMIC_EVENTS;
import static org.assertj.core.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.apache.pdfbox.pdmodel.*;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.jooq.DSLContext;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.core.oidc.OidcIdToken;
import org.springframework.security.oauth2.core.oidc.user.DefaultOidcUser;
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.OidcLoginRequestPostProcessor;
import org.springframework.test.web.servlet.MockMvc;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.JsonNode;
import name.abuchen.portfolio.model.Client;

@SpringBootTest(properties = { "portfolio.market-data.refresh-enabled=false",
                "portfolio.classification.refresh-enabled=false", "spring.application.name=PdfImportIntegrationTest" })
@org.springframework.test.annotation.DirtiesContext(classMode = org.springframework.test.annotation.DirtiesContext.ClassMode.AFTER_CLASS)
@AutoConfigureMockMvc
@Import(OidcTestConfiguration.class)
class PdfImportIntegrationTest extends PostgresIntegrationTest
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
    UUID id;
    OidcLoginRequestPostProcessor owner;
    Client client;

    @BeforeEach
    void setup()
    {
        database.deleteFrom(WORKSPACES).execute();
        database.deleteFrom(USERS).execute();
        var now = Instant.now();
        var oidc = new DefaultOidcUser(List.of(new SimpleGrantedAuthority("ROLE_USER")),
                        new OidcIdToken("token", now, now.plusSeconds(300),
                                        Map.of("iss", OidcTestConfiguration.ISSUER, "sub", "pdf-owner", "name", "PDF owner"))); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$
        var principal = new PortfolioOidcPrincipal(provisioning.provision(oidc), oidc);
        owner = oidcLogin().oidcUser(principal);
        id = workspaces.createDatabase(principal.localUser().id(), "PDF tests", "EUR").id();
        client = BookingModelTest.client();
        portfolios.importClient(id, client);
    }

    @ParameterizedTest
    @ValueSource(strings = { "traderepublic-dividend", "ing-dividend", "comdirect-buy" })
    void extractsRealPdfTextImportsThroughPpAndIsIdempotent(String fixture) throws Exception
    {
        var preview = upload(fixture);
        assertThat(preview.get("items").size()).isPositive();
        assertThat(preview.get("files").get(0).get("errors").size()).isZero();
        var selected = new java.util.ArrayList<String>();
        preview.get("items").forEach(item -> selected.add(item.get("id").asText()));
        String session = preview.get("id").asText();
        var reviewed = review(session, selected, List.of());
        assertThat(reviewed.get("canConfirm").asBoolean()).as(reviewed.toPrettyString()).isTrue();
        var first = mvc.perform(post(base() + "/" + session + "/confirm").with(owner).with(csrf()))
                        .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        int count = database.fetchCount(ECONOMIC_EVENTS);
        assertThat(count).isPositive();
        var second = mvc.perform(post(base() + "/" + session + "/confirm").with(owner).with(csrf()))
                        .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(second).isEqualTo(first);
        assertThat(database.fetchCount(ECONOMIC_EVENTS)).isEqualTo(count);
        mvc.perform(get("/api/workspaces/" + id + "/export").with(owner)).andExpect(status().isOk());
        var again = upload(fixture);
        var choose = new java.util.ArrayList<String>();
        again.get("items").forEach(i -> choose.add(i.get("id").asText()));
        var duplicate = review(again.get("id").asText(), choose, List.of());
        assertThat(duplicate.get("canConfirm").asBoolean()).isFalse();
        assertThat(database.fetchCount(ECONOMIC_EVENTS)).isEqualTo(count);
    }

    @Test
    void unreadableFileMustBeExplicitlyExcludedAndCancellationDeletesSession() throws Exception
    {
        var response = mvc.perform(multipart(base())
                        .file(new MockMultipartFile("files", "broken.pdf", "application/pdf", "not a PDF".getBytes()))
                        .with(owner).with(csrf())).andExpect(status().isOk()).andReturn().getResponse()
                        .getContentAsString();
        var preview = mapper.readTree(response);
        assertThat(preview.get("files").get(0).get("errors").size()).isPositive();
        String session = preview.get("id").asText();
        mvc.perform(post(base() + "/" + session + "/confirm").with(owner).with(csrf()))
                        .andExpect(status().isBadRequest());
        mvc.perform(delete(base() + "/" + session).with(owner).with(csrf())).andExpect(status().isOk());
        mvc.perform(post(base() + "/" + session + "/confirm").with(owner).with(csrf()))
                        .andExpect(status().isNotFound());
    }

    @Test
    void aBrokenFileBlocksTheWholeBatchUntilExplicitExclusion() throws Exception
    {
        var preview = mapper.readTree(mvc
                        .perform(multipart(base()).file(statement("ing-dividend"))
                                        .file(new MockMultipartFile("files", "broken.pdf", "application/pdf",
                                                        "not a PDF".getBytes()))
                                        .with(owner).with(csrf()))
                        .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        var selected = selected(preview);
        String session = preview.get("id").asText();
        assertThat(review(session, selected, List.of()).get("canConfirm").asBoolean()).isFalse();
        mvc.perform(post(base() + "/" + session + "/confirm").with(owner).with(csrf()))
                        .andExpect(status().isBadRequest());
        assertThat(database.fetchCount(ECONOMIC_EVENTS)).isZero();
        String broken = java.util.stream.StreamSupport.stream(preview.get("files").spliterator(), false)
                        .filter(f -> f.get("name").asText().equals("broken.pdf")).findFirst().orElseThrow().get("id")
                        .asText();
        assertThat(review(session, selected, List.of(broken)).get("canConfirm").asBoolean()).isTrue();
        mvc.perform(post(base() + "/" + session + "/confirm").with(owner).with(csrf())).andExpect(status().isOk());
        assertThat(database.selectFrom(name.abuchen.portfolio.headless.db.tables.TransactionLegs.TRANSACTION_LEGS)
                        .fetch()).allMatch(r -> r.getSource().equals("ing-dividend.pdf"));
    }

    @Test
    void duplicatesInsideTheBatchRequireSelectionAndOnlyOneEventIsStored() throws Exception
    {
        var preview = mapper.readTree(mvc
                        .perform(multipart(base()).file(statement("ing-dividend")).file(statement("ing-dividend"))
                                        .with(owner).with(csrf()))
                        .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        String session = preview.get("id").asText();
        var reviewed = review(session, selected(preview), List.of());
        assertThat(reviewed.get("canConfirm").asBoolean()).isFalse();
        assertThat(java.util.stream.StreamSupport.stream(reviewed.get("items").spliterator(), false))
                        .anyMatch(i -> i.get("duplicate").asBoolean());
        var allowed = java.util.stream.StreamSupport.stream(reviewed.get("items").spliterator(), false)
                        .filter(i -> !i.get("duplicate").asBoolean()).map(i -> i.get("id").asText()).toList();
        assertThat(review(session, allowed, List.of()).get("canConfirm").asBoolean()).isTrue();
        mvc.perform(post(base() + "/" + session + "/confirm").with(owner).with(csrf())).andExpect(status().isOk());
        assertThat(database.fetchCount(ECONOMIC_EVENTS)).isOne();
    }

    @Test
    void stagedOwnersAreDiscardedOnCancelAndConflictsCannotPersistAnyPdfEvent() throws Exception
    {
        int accounts = database.fetchCount(name.abuchen.portfolio.headless.db.tables.Accounts.ACCOUNTS);
        var preview = upload("ing-dividend");
        String session = preview.get("id").asText();
        mvc.perform(post(base() + "/" + session + "/entities").with(owner).with(csrf()).contentType("application/json")
                        .content(mapper.writeValueAsBytes(
                                        Map.of("kind", "ACCOUNT", "name", "Staged cash", "currency", "EUR"))))
                        .andExpect(status().isOk());
        assertThat(database.fetchCount(name.abuchen.portfolio.headless.db.tables.Accounts.ACCOUNTS))
                        .isEqualTo(accounts);
        mvc.perform(delete(base() + "/" + session).with(owner).with(csrf())).andExpect(status().isOk());
        assertThat(database.fetchCount(name.abuchen.portfolio.headless.db.tables.Accounts.ACCOUNTS))
                        .isEqualTo(accounts);
        preview = upload("ing-dividend");
        session = preview.get("id").asText();
        assertThat(review(session, selected(preview), List.of()).get("canConfirm").asBoolean()).isTrue();
        mvc.perform(post("/api/workspaces/" + id + "/booking-entities").with(owner).with(csrf())
                        .contentType("application/json")
                        .content(mapper.writeValueAsBytes(
                                        Map.of("kind", "ACCOUNT", "name", "Concurrent cash", "currency", "EUR"))))
                        .andExpect(status().isOk());
        mvc.perform(post(base() + "/" + session + "/confirm").with(owner).with(csrf()))
                        .andExpect(status().isConflict());
        assertThat(database.fetchCount(ECONOMIC_EVENTS)).isZero();
    }

    private List<String> selected(JsonNode preview)
    {
        return java.util.stream.StreamSupport.stream(preview.get("items").spliterator(), false)
                        .map(i -> i.get("id").asText()).toList();
    }

    private MockMultipartFile statement(String fixture) throws Exception
    {
        String text = new String(getClass().getResourceAsStream("/pdf/" + fixture + ".txt").readAllBytes(),
                        StandardCharsets.UTF_8);
        return new MockMultipartFile("files", fixture + ".pdf", "application/pdf", pdf(text));
    }

    private JsonNode upload(String fixture) throws Exception
    {
        return mapper.readTree(mvc.perform(multipart(base()).file(statement(fixture)).with(owner).with(csrf()))
                        .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
    }

    private JsonNode review(String session, List<String> selected, List<String> excluded) throws Exception
    {
        return mapper.readTree(mvc
                        .perform(put(base() + "/" + session).with(owner).with(csrf()).contentType("application/json")
                                        .content(mapper.writeValueAsBytes(Map.of("accountId",
                                                        client.getAccounts().getFirst().getUUID(), "portfolioId",
                                                        client.getPortfolios().getFirst().getUUID(), "selectedIds",
                                                        selected, "excludedFiles", excluded))))
                        .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
    }

    static byte[] pdf(String text) throws Exception
    {
        try (var doc = new PDDocument(); var out = new ByteArrayOutputStream())
        {
            var font = new PDType1Font(Standard14Fonts.FontName.HELVETICA);
            PDPageContentStream content = null;
            int row = 0;
            try
            {
                for (String line : text.split("\\R"))
                {
                    if (row % 70 == 0)
                    {
                        if (content != null)
                        {
                            content.endText();
                            content.close();
                        }
                        var page = new PDPage();
                        doc.addPage(page);
                        content = new PDPageContentStream(doc, page);
                        content.beginText();
                        content.setFont(font, 8);
                        content.newLineAtOffset(20, 770);
                        content.setLeading(10);
                    }
                    var safe = new StringBuilder();
                    for (char c : line.toCharArray())
                    {
                        try
                        {
                            font.encode(Character.toString(c));
                            safe.append(c);
                        }
                        catch (IllegalArgumentException e)
                        {
                            safe.append(' ');
                        }
                    }
                    content.showText(safe.toString());
                    content.newLine();
                    row++;
                }
            }
            finally
            {
                if (content != null)
                {
                    content.endText();
                    content.close();
                }
            }
            doc.save(out);
            return out.toByteArray();
        }
    }

    private String base()
    {
        return "/api/workspaces/" + id + "/imports/pdf";
    }
}
