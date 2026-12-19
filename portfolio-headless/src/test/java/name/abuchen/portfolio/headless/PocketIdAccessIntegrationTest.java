package name.abuchen.portfolio.headless;

import static name.abuchen.portfolio.headless.CleanupJobs.Job.POCKET_ID_ACCOUNTS;
import static name.abuchen.portfolio.headless.db.tables.Accounts.ACCOUNTS;
import static org.jooq.impl.DSL.field;
import static org.jooq.impl.DSL.table;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.oidcLogin;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import org.jooq.DSLContext;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClientService;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.core.oidc.OidcIdToken;
import org.springframework.security.oauth2.core.oidc.user.DefaultOidcUser;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import com.fasterxml.jackson.databind.ObjectMapper;

import name.abuchen.portfolio.headless.PocketIdDirectory.Access;
import name.abuchen.portfolio.headless.PocketIdDirectory.Membership;

@SpringBootTest(properties = { "portfolio.access.pocket-id-initial-delay-ms=3600000",
                "portfolio.classification.enabled=false", "portfolio.market-data.refresh-enabled=false",
                "portfolio.access.status-admin-group-id=portfolio-admins" })
@AutoConfigureMockMvc
@Import({ OidcTestConfiguration.Registration.class, PocketIdAccessIntegrationTest.TimeConfiguration.class })
@SuppressWarnings("nls")
class PocketIdAccessIntegrationTest extends PostgresIntegrationTest
{
    private static final String ISSUER = "https://id.example.test";
    private static final String CLIENT = "test-client";
    private static final Set<String> GROUPS = Set.of("portfolio");
    private static final Membership ALLOWED = new Membership(Access.ALLOWED, GROUPS);
    private static final Membership DENIED = new Membership(Access.DENIED);
    private static final Membership MISSING = new Membership(Access.MISSING);
    private static final String FIRST = "3c669df7-c051-4804-bba5-dc753de6f4a0";

    @TempDir static Path config;

    @Autowired private MockMvc mvc;
    @Autowired private CleanupScheduler cleanup;
    @Autowired private CleanupJobs cleanupJobs;
    @Autowired private ObjectMapper mapper;
    @Autowired private DSLContext database;
    @Autowired private WorkspaceRepository workspaces;
    @Autowired private WorkspaceService workspaceService;
    @Autowired private OidcUserProvisioningService provision;
    @Autowired private MutableClock clock;
    @Autowired private CsvImportProfileService profiles;
    @Autowired private CsvImportService csv;
    @Autowired private ClientRegistrationRepository registrations;
    @Autowired private WorkspaceArtifacts artifacts;
    @Autowired private PortfolioSessions sessions;
    @Autowired private OAuth2AuthorizedClientService authorizedClients;
    @Autowired private ObjectProvider<Clock> clockProvider;
    @MockitoBean private PocketIdDirectory directory;
    @MockitoSpyBean private UserAccountRepository users;

    @DynamicPropertySource
    static void configureDirectory(DynamicPropertyRegistry registry)
    {
        registry.add("portfolio.data-directory", () -> config.toString());
    }

    @BeforeEach
    void clientPolicy() throws Exception
    {
        when(directory.allowedGroups(ISSUER, CLIENT)).thenReturn(GROUPS);
        when(directory.access(eq(ISSUER), anyString(), eq(GROUPS))).thenReturn(ALLOWED);
    }

    @Test
    void groupMembershipControlsNewAndExistingSessionsAndReusesAnExistingAccount() throws Exception
    {
        String subject = UUID.randomUUID().toString();
        var existing = users.provision(ISSUER, subject, null, "Existing member");
        var workspace = workspaceService.createDatabase(existing.id(), "Existing portfolio", "EUR");
        when(directory.access(ISSUER, subject, GROUPS)).thenReturn(ALLOWED);
        var member = principal(subject);
        assertThat(member.localUserId()).isEqualTo(existing.id());
        var login = login(member);
        var session = new MockHttpSession();
        mvc.perform(get("/api/workspaces/{id}", workspace.id()).session(session).with(login)).andExpect(status().isOk());

        String outsider = UUID.randomUUID().toString();
        when(directory.access(ISSUER, outsider, GROUPS)).thenReturn(DENIED);
        assertThatThrownBy(() -> principal(outsider)).isInstanceOf(OAuth2AuthenticationException.class);
        assertThatThrownBy(() -> principal("https://other.example.test", subject))
                        .isInstanceOf(OAuth2AuthenticationException.class);
        assertThat(users.findByIssuer(ISSUER)).noneMatch(user -> user.oidcSubject().equals(outsider));

        when(directory.access(ISSUER, subject, GROUPS)).thenReturn(DENIED);
        clock.advanceMinute();
        mvc.perform(get("/api/workspaces").session(session).with(login)).andExpect(status().isForbidden());
        mvc.perform(get("/api/auth/me").session(session).with(login)).andExpect(status().isOk())
                        .andExpect(jsonPath("$.accessGranted").value(false));
        clock.advance(Duration.ofHours(25));
        cleanup.pocketIdAccounts();
        assertThat(workspaces.findById(workspace.id())).isPresent();

        when(directory.access(ISSUER, subject, GROUPS)).thenReturn(ALLOWED);
        clock.advanceMinute();
        mvc.perform(get("/api/workspaces/{id}", workspace.id()).session(session).with(login)).andExpect(status().isOk());
    }

    @Test
    void systemStatusRequiresBothGroupsAndRevalidatesExistingSessions() throws Exception
    {
        String subject = UUID.randomUUID().toString();
        when(directory.access(ISSUER, subject, GROUPS)).thenReturn(ALLOWED);
        var login = login(principal(subject));
        mvc.perform(get("/api/admin/status")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/admin/status").with(login)).andExpect(status().isForbidden());
        mvc.perform(get("/api/auth/me").with(login)).andExpect(jsonPath("$.canViewStatus").value(false));

        when(directory.access(ISSUER, subject, GROUPS))
                        .thenReturn(new Membership(Access.ALLOWED, Set.of("portfolio", "portfolio-admins")));
        clock.advanceMinute();
        mvc.perform(get("/api/auth/me").with(login)).andExpect(jsonPath("$.canViewStatus").value(true));
        mvc.perform(get("/api/admin/status").with(login)).andExpect(status().isOk())
                        .andExpect(header().string("Cache-Control", "no-store"))
                        .andExpect(jsonPath("$.inventory.users").isArray())
                        .andExpect(jsonPath("$.jobs.length()").value(5));

        when(directory.access(ISSUER, subject, GROUPS)).thenReturn(ALLOWED);
        clock.advanceMinute();
        mvc.perform(get("/api/admin/status").with(login)).andExpect(status().isForbidden());
        mvc.perform(get("/api/auth/me").with(login)).andExpect(jsonPath("$.accessGranted").value(true))
                        .andExpect(jsonPath("$.canViewStatus").value(false));

        when(directory.access(ISSUER, subject, GROUPS)).thenThrow(new IOException("Pocket ID unavailable"));
        clock.advanceMinute();
        mvc.perform(get("/api/admin/status").with(login)).andExpect(status().isForbidden());
    }

    @Test
    void anAccountThatReappearsStartsAFullNewRetentionPeriodIfItDisappearsAgain() throws Exception
    {
        String subject = UUID.randomUUID().toString();
        when(directory.access(ISSUER, subject, GROUPS)).thenReturn(ALLOWED);
        var account = principal(subject);
        var login = login(account);

        // The protected-request check can detect the deletion before the scheduled check.
        when(directory.access(ISSUER, subject, GROUPS)).thenReturn(MISSING);
        clock.advanceMinute();
        mvc.perform(get("/api/workspaces").with(login)).andExpect(status().isForbidden());

        clock.advance(Duration.ofHours(23));
        when(directory.access(ISSUER, subject, GROUPS)).thenReturn(DENIED);
        mvc.perform(get("/api/auth/me").with(login)).andExpect(status().isOk())
                        .andExpect(jsonPath("$.accessGranted").value(false));

        when(directory.access(ISSUER, subject, GROUPS)).thenReturn(MISSING);
        clock.advanceMinute();
        cleanup.pocketIdAccounts();
        clock.advance(Duration.ofHours(2));
        cleanup.pocketIdAccounts();
        assertThat(users.find(account.localUserId())).isPresent();

        clock.advance(Duration.ofHours(22));
        cleanup.pocketIdAccounts();
        assertThat(users.find(account.localUserId())).isEmpty();
    }

    @Test
    void confirmedDeletionRetriesCleanupAndCascadesOnlyTheDeletedAccountsData() throws Exception
    {
        String second = UUID.randomUUID().toString();
        when(directory.access(ISSUER, FIRST, GROUPS)).thenReturn(ALLOWED);
        when(directory.access(ISSUER, second, GROUPS)).thenReturn(ALLOWED);
        var removed = principal(FIRST);
        var survivor = principal(second);
        var removedLogin = login(removed);
        var survivorLogin = login(survivor);
        var removedSession = new MockHttpSession();
        var survivorSession = new MockHttpSession();
        var removedWorkspace = workspaceService.createDatabase(removed.localUserId(), "Removed", "EUR");
        var keptWorkspace = workspaceService.createDatabase(survivor.localUserId(), "Retained", "EUR");
        insertFinancialRecords(removed.localUserId(), removedWorkspace.id());
        insertFinancialRecords(survivor.localUserId(), keptWorkspace.id());
        String removedPreview = storeProfile(removedWorkspace.id(), removedLogin, removedSession, "Removed profile");
        String survivorPreview = storeProfile(keptWorkspace.id(), survivorLogin, survivorSession, "Retained profile");
        mvc.perform(get("/api/auth/me").session(removedSession).with(removedLogin)).andExpect(status().isOk())
                        .andExpect(jsonPath("$.accessGranted").value(true));
        mvc.perform(get("/api/admin/users").session(removedSession).with(removedLogin)).andExpect(status().isNotFound());

        when(directory.access(ISSUER, FIRST, GROUPS)).thenReturn(MISSING);
        clock.advanceMinute();
        cleanup.pocketIdAccounts();
        mvc.perform(get("/api/workspaces").session(removedSession).with(removedLogin)).andExpect(status().isForbidden());
        assertThat(users.find(removed.localUserId())).isPresent();

        // Start with a fresh directory cache while keeping the original database.
        var restarted = new PocketIdAccessService(registrations, directory, users, workspaces, artifacts,
                        sessions, authorizedClients, clockProvider);
        clock.advance(Duration.ofHours(24).minusSeconds(1));
        cleanupJobs.run(POCKET_ID_ACCOUNTS, restarted::reconcile);
        assertThat(users.find(removed.localUserId())).isPresent();
        assertThat(removedSession.isInvalid()).isFalse();
        assertThat(Files.readString(profiles.storageFile())).contains("Removed profile");

        when(directory.access(ISSUER, FIRST, GROUPS)).thenThrow(new IOException("Pocket ID offline")).thenReturn(MISSING);
        clock.advance(Duration.ofSeconds(1));
        cleanupJobs.run(POCKET_ID_ACCOUNTS, restarted::reconcile);
        assertThat(accountCleanup().state()).isEqualTo(CleanupJobs.State.FAILED);
        assertThat(users.find(removed.localUserId())).isPresent();
        assertThat(Files.readString(profiles.storageFile())).contains("Removed profile");

        // A confirmed missing response after the deadline can now trigger cleanup.
        doThrow(new IllegalStateException("database temporarily unavailable")).doCallRealMethod().when(users)
                        .delete(removed.localUser());
        clock.advanceMinute();
        cleanupJobs.run(POCKET_ID_ACCOUNTS, restarted::reconcile);
        assertThat(accountCleanup().errors()).isPositive();
        assertThat(removedSession.isInvalid()).isTrue();
        assertThat(users.find(removed.localUserId())).isPresent();
        assertThat(Files.readString(profiles.storageFile())).doesNotContain("Removed profile");

        clock.advanceMinute();
        cleanupJobs.run(POCKET_ID_ACCOUNTS, restarted::reconcile);
        assertThat(accountCleanup().removed()).isEqualTo(1);
        assertThat(users.find(removed.localUserId())).isEmpty();
        assertThat(workspaces.findById(removedWorkspace.id())).isEmpty();
        assertThat(database.fetchExists(ACCOUNTS, ACCOUNTS.WORKSPACE_ID.eq(removedWorkspace.id()))).isFalse();
        assertThat(hasBookingAudit(removed.localUserId())).isFalse();
        assertThat(Files.readString(profiles.storageFile())).contains("Retained profile").doesNotContain("Removed profile");
        assertThatThrownBy(() -> csv.profileConfiguration(removedWorkspace.id().toString(), removedPreview))
                        .isInstanceOf(CsvImportException.class);
        assertThat(csv.profileConfiguration(keptWorkspace.id().toString(), survivorPreview)).isNotNull();

        assertThat(survivorSession.isInvalid()).isFalse();
        assertThat(database.fetchExists(ACCOUNTS, ACCOUNTS.WORKSPACE_ID.eq(keptWorkspace.id()))).isTrue();
        assertThat(hasBookingAudit(survivor.localUserId())).isTrue();
        mvc.perform(get("/api/workspaces/{id}", keptWorkspace.id()).session(survivorSession).with(survivorLogin))
                        .andExpect(status().isOk());
        mvc.perform(get("/api/auth/me").with(removedLogin)).andExpect(status().isUnauthorized());
    }

    private CleanupJobs.Status accountCleanup()
    {
        return cleanupJobs.status().stream().filter(job -> job.job() == POCKET_ID_ACCOUNTS).findFirst().orElseThrow();
    }

    private void insertFinancialRecords(UUID owner, UUID workspaceId)
    {
        UUID account = UUID.randomUUID();
        database.insertInto(ACCOUNTS).set(ACCOUNTS.ID, account).set(ACCOUNTS.WORKSPACE_ID, workspaceId)
                        .set(ACCOUNTS.PP_EXTERNAL_ID, account.toString()).set(ACCOUNTS.NAME, "Bank account")
                        .set(ACCOUNTS.CURRENCY_CODE, "EUR").set(ACCOUNTS.RANK, 0).execute();
        database.insertInto(table("booking_audit")).columns(field("id"), field("workspace_id"), field("event_id"),
                        field("user_id"), field("before_json"), field("after_json"))
                        .values(UUID.randomUUID(), workspaceId, UUID.randomUUID(), owner, "{}", "{}").execute();
    }

    private boolean hasBookingAudit(UUID owner)
    {
        return database.fetchExists(table("booking_audit"), field("user_id", UUID.class).eq(owner));
    }

    private String storeProfile(UUID id, RequestPostProcessor login, MockHttpSession session, String name) throws Exception
    {
        byte[] content = "Date;Type;Value;Currency\n2025-03-16;Deposit;50,00;EUR\n".getBytes(StandardCharsets.UTF_8);
        var upload = new MockMultipartFile("file", "bank.csv", "text/csv", content);
        var response = mvc.perform(multipart("/api/workspaces/{id}/imports/csv", id).file(upload)
                        .session(session).with(login).with(csrf())).andExpect(status().isOk()).andReturn().getResponse();
        String preview = mapper.readTree(response.getContentAsString()).path("importSessionId").asText();
        mvc.perform(post("/api/workspaces/{id}/import-profiles/csv", id).session(session).with(login).with(csrf())
                        .contentType("application/json").content(mapper.writeValueAsString(Map.of("name", name,
                                        "importSessionId", preview)))).andExpect(status().isOk());
        return preview;
    }

    private PortfolioOidcPrincipal principal(String subject)
    {
        return principal(ISSUER, subject);
    }

    private PortfolioOidcPrincipal principal(String issuer, String subject)
    {
        var now = clock.instant();
        var token = new OidcIdToken("token", now, now.plusSeconds(300), Map.of("iss", issuer, "sub", subject));
        var oidc = new DefaultOidcUser(List.of(new SimpleGrantedAuthority("ROLE_ADMIN")), token);
        return new PortfolioOidcPrincipal(provision.provision(oidc), oidc);
    }

    private RequestPostProcessor login(PortfolioOidcPrincipal principal)
    {
        return oidcLogin().oidcUser(principal);
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class TimeConfiguration
    {
        @Bean
        MutableClock pocketIdClock()
        {
            return new MutableClock();
        }
    }

    static class MutableClock extends Clock
    {
        private Instant now = Instant.now().truncatedTo(ChronoUnit.SECONDS);

        void advanceMinute()
        {
            advance(Duration.ofMinutes(1));
        }

        void advance(Duration duration)
        {
            now = now.plus(duration);
        }

        @Override public ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(ZoneId zone) { return Clock.fixed(now, zone); }
        @Override public Instant instant() { return now; }
    }
}
