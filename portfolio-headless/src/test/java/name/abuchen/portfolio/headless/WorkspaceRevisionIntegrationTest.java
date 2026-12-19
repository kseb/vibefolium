package name.abuchen.portfolio.headless;

import static name.abuchen.portfolio.headless.db.tables.Accounts.ACCOUNTS;
import static name.abuchen.portfolio.headless.db.tables.ClassificationAssignments.CLASSIFICATION_ASSIGNMENTS;
import static name.abuchen.portfolio.headless.db.tables.EconomicEvents.ECONOMIC_EVENTS;
import static name.abuchen.portfolio.headless.db.tables.InvestmentPortfolios.INVESTMENT_PORTFOLIOS;
import static name.abuchen.portfolio.headless.db.tables.Securities.SECURITIES;
import static name.abuchen.portfolio.headless.db.tables.Users.USERS;
import static name.abuchen.portfolio.headless.db.tables.Workspaces.WORKSPACES;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicBoolean;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import org.jooq.DSLContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import name.abuchen.portfolio.headless.ClassificationApiDtos.ManualClassificationRequest;
import name.abuchen.portfolio.headless.ClassificationApiDtos.ManualWeight;
import name.abuchen.portfolio.model.Account;
import name.abuchen.portfolio.model.Client;
import name.abuchen.portfolio.model.ClientFactory;
import name.abuchen.portfolio.model.Portfolio;
import name.abuchen.portfolio.model.Security;

@SpringBootTest
@Import(OidcTestConfiguration.class)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class WorkspaceRevisionIntegrationTest extends PostgresIntegrationTest
{
    @Autowired private DSLContext database;
    @Autowired private WorkspaceRepository workspaces;
    @Autowired private DatabasePortfolioRepository portfolios;
    @Autowired private AutomaticTaxonomyService taxonomies;
    @Autowired private ClassificationPersistenceService classifications;
    @Autowired private DatabaseClientReconstructionService reconstruction;
    @Autowired private PortfolioExportService exports;
    @Autowired private PlatformTransactionManager transactions;

    @BeforeEach
    void reset()
    {
        database.deleteFrom(WORKSPACES).execute();
        database.deleteFrom(USERS).execute();
    }

    @AfterEach
    void clearHook()
    {
        reconstruction.beforeCacheInsert(null);
    }

    @Test
    void manualClassificationAdvancesOnceInvalidatesCachePreservesIdsAndExports() throws Exception
    {
        Fixture fixture = fixture();
        long before = revision(fixture.workspaceId());
        Client cached = reconstruction.reconstructCurrent(fixture.workspaceId()).client();
        Ids ids = ids(fixture.workspaceId());

        classifications.setManual(fixture.workspaceId(), fixture.securityId(), AutomaticTaxonomy.SECTOR.key,
                        manual("Industrials")); //$NON-NLS-1$

        assertThat(revision(fixture.workspaceId())).isEqualTo(before + 1);
        assertThat(ids(fixture.workspaceId())).isEqualTo(ids);
        Client current = reconstruction.reconstructCurrent(fixture.workspaceId()).client();
        assertThat(current).isNotSameAs(cached);
        assertThat(assignedNames(current, AutomaticTaxonomy.SECTOR.externalId())).containsExactly("Industrials"); //$NON-NLS-1$

        var exported = exports.export("Revision export", current); //$NON-NLS-1$
        java.nio.file.Path file = java.nio.file.Files.createTempFile("revision-export-", ".xml"); //$NON-NLS-1$ //$NON-NLS-2$
        try
        {
            java.nio.file.Files.write(file, exported.content());
            Client reloaded = ClientFactory.load(file.toFile(), null, new org.eclipse.core.runtime.NullProgressMonitor());
            assertThat(assignedNames(reloaded, AutomaticTaxonomy.SECTOR.externalId())).containsExactly("Industrials"); //$NON-NLS-1$
        }
        finally
        {
            java.nio.file.Files.deleteIfExists(file);
        }
    }

    @Test
    void proposalIsMetadataOnlyButApplyingItAdvancesOnce()
    {
        Fixture fixture = fixture();
        var candidate = candidate(fixture);
        var normalized = normalized("Canada", "Technology"); //$NON-NLS-1$ //$NON-NLS-2$
        long beforeProposal = revision(fixture.workspaceId());

        classifications.storeSnapshot(candidate, normalized.snapshot(), normalized.normalized(), false);
        assertThat(revision(fixture.workspaceId())).isEqualTo(beforeProposal);

        classifications.applyProposals(fixture.workspaceId(), fixture.securityId());
        assertThat(revision(fixture.workspaceId())).isEqualTo(beforeProposal + 1);
        Client current = reconstruction.reconstructCurrent(fixture.workspaceId()).client();
        assertThat(assignedNames(current, AutomaticTaxonomy.COUNTRY.externalId())).containsExactly("Canada"); //$NON-NLS-1$
    }

    @Test
    void automaticAssignmentAdvancesOnceAndRetainsProvenance()
    {
        Fixture fixture = fixture();
        var normalized = normalized("Canada", "Technology"); //$NON-NLS-1$ //$NON-NLS-2$
        long before = revision(fixture.workspaceId());

        classifications.storeSnapshot(candidate(fixture), normalized.snapshot(), normalized.normalized(), true);

        assertThat(revision(fixture.workspaceId())).isEqualTo(before + 1);
        assertThat(database.select(CLASSIFICATION_ASSIGNMENTS.SOURCE_TYPE,
                        CLASSIFICATION_ASSIGNMENTS.PROVIDER, CLASSIFICATION_ASSIGNMENTS.PROVIDER_KEY)
                        .from(CLASSIFICATION_ASSIGNMENTS)
                        .where(CLASSIFICATION_ASSIGNMENTS.WORKSPACE_ID.eq(fixture.workspaceId())))
                                        .allSatisfy(row -> {
                                            assertThat(row.value1()).isEqualTo("AUTO"); //$NON-NLS-1$
                                            assertThat(row.value2()).isEqualTo("TEST"); //$NON-NLS-1$
                                            assertThat(row.value3()).isEqualTo("fixture"); //$NON-NLS-1$
                                        });
        assertThat(assignedNames(reconstruction.reconstructCurrent(fixture.workspaceId()).client(),
                        AutomaticTaxonomy.COUNTRY.externalId())).containsExactly("Canada"); //$NON-NLS-1$
    }

    @Test
    void unchangedAutomaticRefreshDoesNotAdvanceRevision()
    {
        Fixture fixture = fixture();
        var normalized = normalized("United States", "Information Technology"); //$NON-NLS-1$ //$NON-NLS-2$
        classifications.storeRefresh(candidate(fixture), dimensions(normalized));
        long afterFirst = revision(fixture.workspaceId());

        classifications.storeRefresh(candidate(fixture), dimensions(normalized));

        assertThat(revision(fixture.workspaceId())).isEqualTo(afterFirst);
        assertThat(assignedNames(reconstruction.reconstructCurrent(fixture.workspaceId()).client(),
                        AutomaticTaxonomy.COUNTRY.externalId())).containsExactly("United States"); //$NON-NLS-1$
    }

    @Test
    void changedAutomaticRefreshAdvancesRevisionExactlyOnce()
    {
        Fixture fixture = fixture();
        classifications.storeRefresh(candidate(fixture),
                        dimensions(normalized("United States", "Information Technology"))); //$NON-NLS-1$ //$NON-NLS-2$
        long baseline = revision(fixture.workspaceId());

        // COUNTRY and SECTOR change; ASSET_CLASS and REGION stay identical. One
        // logical refresh must advance the revision exactly once.
        classifications.storeRefresh(candidate(fixture), dimensions(normalized("Canada", "Health Care"))); //$NON-NLS-1$ //$NON-NLS-2$

        assertThat(revision(fixture.workspaceId())).isEqualTo(baseline + 1);
        assertThat(assignedNames(reconstruction.reconstructCurrent(fixture.workspaceId()).client(),
                        AutomaticTaxonomy.COUNTRY.externalId())).containsExactly("Canada"); //$NON-NLS-1$
    }

    @Test
    void automaticRefreshInvalidatesCacheOnlyAfterCommit()
    {
        Fixture fixture = fixture();
        Client cached = reconstruction.reconstructCurrent(fixture.workspaceId()).client();

        classifications.storeRefresh(candidate(fixture), dimensions(normalized("Canada", "Technology"))); //$NON-NLS-1$ //$NON-NLS-2$

        Client current = reconstruction.reconstructCurrent(fixture.workspaceId()).client();
        assertThat(current).isNotSameAs(cached);
        assertThat(assignedNames(current, AutomaticTaxonomy.COUNTRY.externalId())).containsExactly("Canada"); //$NON-NLS-1$
    }

    @Test
    void operationalStatusDoesNotAdvanceRevision()
    {
        Fixture fixture = fixture();
        long before = revision(fixture.workspaceId());

        classifications.ensureEligibility(fixture.workspaceId());
        classifications.recordFailure(candidate(fixture), "FAILED", "provider unavailable"); //$NON-NLS-1$ //$NON-NLS-2$

        assertThat(revision(fixture.workspaceId())).isEqualTo(before);
    }

    @Test
    void rollbackKeepsRevisionCacheAndAssignmentsUnchanged()
    {
        Fixture fixture = fixture();
        long before = revision(fixture.workspaceId());
        Client cached = reconstruction.reconstructCurrent(fixture.workspaceId()).client();

        assertThatThrownBy(() -> new TransactionTemplate(transactions).executeWithoutResult(status -> {
            classifications.setManual(fixture.workspaceId(), fixture.securityId(), AutomaticTaxonomy.SECTOR.key,
                            manual("Industrials")); //$NON-NLS-1$
            throw new IllegalStateException("force rollback"); //$NON-NLS-1$
        })).isInstanceOf(IllegalStateException.class);

        assertThat(revision(fixture.workspaceId())).isEqualTo(before);
        assertThat(database.fetchCount(CLASSIFICATION_ASSIGNMENTS,
                        CLASSIFICATION_ASSIGNMENTS.WORKSPACE_ID.eq(fixture.workspaceId()))).isZero();
        assertThat(reconstruction.reconstructCurrent(fixture.workspaceId()).client()).isSameAs(cached);
    }

    @Test
    void concurrentReadersShareOneReconstructionAndOtherWorkspacesStayIndependent() throws Exception
    {
        Fixture fixture = fixture();
        Fixture other = fixture();
        reconstruction.invalidate(fixture.workspaceId());
        reconstruction.invalidate(other.workspaceId());
        long builds = reconstruction.reconstructionCount();
        long coalesced = reconstruction.coalescedReconstructionCount();
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var first = new AtomicBoolean(true);
        reconstruction.beforeCacheInsert(() -> {
            if (first.getAndSet(false))
            {
                entered.countDown();
                try { assertThat(release.await(10, TimeUnit.SECONDS)).isTrue(); }
                catch (InterruptedException e) { Thread.currentThread().interrupt(); throw new AssertionError(e); }
            }
        });
        var owner = CompletableFuture.supplyAsync(() -> reconstruction.reconstructCurrent(fixture.workspaceId()));
        try
        {
            assertThat(entered.await(10, TimeUnit.SECONDS)).isTrue();
            var waiter = CompletableFuture.supplyAsync(() -> reconstruction.reconstructCurrent(fixture.workspaceId()));
            await().atMost(Duration.ofSeconds(10)).until(() -> reconstruction.coalescedReconstructionCount() > coalesced);
            // An independent workspace can still complete while this build is blocked.
            var independent = CompletableFuture.supplyAsync(() -> reconstruction.reconstructCurrent(other.workspaceId()));
            assertThat(independent.get(10, TimeUnit.SECONDS).client()).isNotNull();
            assertThat(reconstruction.reconstructionCount() - builds).isEqualTo(2);
            release.countDown();
            assertThat(waiter.get(10, TimeUnit.SECONDS).client()).isSameAs(owner.get(10, TimeUnit.SECONDS).client());
            assertThat(reconstruction.reconstructionCount() - builds).isEqualTo(2);
        }
        finally { release.countDown(); owner.get(10, TimeUnit.SECONDS); }
    }

    @Test
    void failedReconstructionDoesNotBlockSubsequentReaders()
    {
        Fixture fixture = fixture();
        reconstruction.invalidate(fixture.workspaceId());
        var fail = new AtomicBoolean(true);
        reconstruction.beforeCacheInsert(() -> { if (fail.getAndSet(false)) throw new IllegalStateException("Test failure"); });
        assertThatThrownBy(() -> reconstruction.reconstructCurrent(fixture.workspaceId()))
                        .isInstanceOf(IllegalStateException.class).hasMessage("Test failure");
        var rebuilt = reconstruction.reconstructCurrent(fixture.workspaceId());
        assertThat(reconstruction.reconstructCurrent(fixture.workspaceId()).client()).isSameAs(rebuilt.client());
    }

    @Test
    void concurrentCommitCannotInstallOldReconstructionAsCurrent() throws Exception
    {
        Fixture fixture = fixture();
        long before = revision(fixture.workspaceId());
        reconstruction.invalidate(fixture.workspaceId());
        CountDownLatch reachedInsertion = new CountDownLatch(1);
        CountDownLatch continueInsertion = new CountDownLatch(1);
        reconstruction.beforeCacheInsert(() -> {
            reachedInsertion.countDown();
            try
            {
                if (!continueInsertion.await(10, TimeUnit.SECONDS))
                    throw new AssertionError("Timed out waiting to continue reconstruction"); //$NON-NLS-1$
            }
            catch (InterruptedException e)
            {
                Thread.currentThread().interrupt();
                throw new AssertionError(e);
            }
        });

        CompletableFuture<Client> racing = CompletableFuture
                        .supplyAsync(() -> reconstruction.reconstruct(fixture.workspaceId(), before));
        assertThat(reachedInsertion.await(10, TimeUnit.SECONDS)).isTrue();
        classifications.setManual(fixture.workspaceId(), fixture.securityId(), AutomaticTaxonomy.SECTOR.key,
                        manual("Industrials")); //$NON-NLS-1$
        continueInsertion.countDown();

        Client result = racing.get(10, TimeUnit.SECONDS);
        assertThat(revision(fixture.workspaceId())).isEqualTo(before + 1);
        assertThat(assignedNames(result, AutomaticTaxonomy.SECTOR.externalId())).containsExactly("Industrials"); //$NON-NLS-1$
        assertThat(reconstruction.reconstructCurrent(fixture.workspaceId()).client()).isSameAs(result);
    }

    private Fixture fixture()
    {
        UUID userId = UUID.randomUUID();
        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);
        database.insertInto(USERS).set(USERS.ID, userId).set(USERS.OIDC_ISSUER, "https://id.test") //$NON-NLS-1$
                        .set(USERS.OIDC_SUBJECT, userId.toString()).set(USERS.DISPLAY_NAME, "Test") //$NON-NLS-1$
                        .set(USERS.LAST_LOGIN_AT, now).set(USERS.CREATED_AT, now).set(USERS.UPDATED_AT, now).execute();
        Workspace workspace = workspaces.createDatabase(userId, "Revision", "EUR"); //$NON-NLS-1$ //$NON-NLS-2$
        Client client = new Client();
        client.setBaseCurrency("EUR"); //$NON-NLS-1$
        Account account = new Account("Cash"); //$NON-NLS-1$
        account.setCurrencyCode("EUR"); //$NON-NLS-1$
        client.addAccount(account);
        Portfolio portfolio = new Portfolio("Broker"); //$NON-NLS-1$
        portfolio.setReferenceAccount(account);
        client.addPortfolio(portfolio);
        Security security = new Security("Example", "US0378331005", "TEST.DE", null); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        security.setCurrencyCode("EUR"); //$NON-NLS-1$
        client.addSecurity(security);
        portfolios.importClient(workspace.id(), client);
        taxonomies.ensureStandardTaxonomies(workspace.id());
        classifications.ensureEligibility(workspace.id());
        UUID securityId = database.select(SECURITIES.ID).from(SECURITIES)
                        .where(SECURITIES.WORKSPACE_ID.eq(workspace.id())).fetchSingle(SECURITIES.ID);
        return new Fixture(workspace.id(), securityId);
    }

    private ClassificationPersistenceService.Candidate candidate(Fixture fixture)
    {
        return classifications.candidates(fixture.workspaceId(), fixture.securityId(),
                        OffsetDateTime.now().plusDays(1), true).getFirst();
    }

    private static ManualClassificationRequest manual(String name)
    {
        return new ManualClassificationRequest("MANUAL", List.of(new ManualWeight(name, new BigDecimal("100")))); //$NON-NLS-1$ //$NON-NLS-2$
    }

    private static Normalized normalized(String country, String sector)
    {
        var snapshot = new ClassificationSnapshot("TEST", "fixture", "v1", LocalDate.of(2026, 8, 13), //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                        "Equity", Map.of(country, new BigDecimal("100")), //$NON-NLS-1$ //$NON-NLS-2$
                        Map.of(sector, new BigDecimal("100")), null, Map.of()); //$NON-NLS-1$
        return new Normalized(snapshot, new ClassificationNormalization().normalize(snapshot));
    }

    private static Map<AutomaticTaxonomy, ClassificationPersistenceService.Dimension> dimensions(Normalized normalized)
    {
        Map<AutomaticTaxonomy, ClassificationPersistenceService.Dimension> answer = new java.util.EnumMap<>(
                        AutomaticTaxonomy.class);
        normalized.normalized().assignments().forEach((taxonomy, assignments) -> answer.put(taxonomy,
                        new ClassificationPersistenceService.Dimension(normalized.snapshot(), assignments,
                                        normalized.normalized().warnings(taxonomy),
                                        normalized.snapshot().source(taxonomy))));
        return answer;
    }

    private long revision(UUID workspaceId)
    {
        return database.select(WORKSPACES.DATA_VERSION).from(WORKSPACES).where(WORKSPACES.ID.eq(workspaceId))
                        .fetchSingle(WORKSPACES.DATA_VERSION);
    }

    private Ids ids(UUID workspaceId)
    {
        return new Ids(database.select(ACCOUNTS.ID).from(ACCOUNTS).where(ACCOUNTS.WORKSPACE_ID.eq(workspaceId))
                        .fetchSet(ACCOUNTS.ID),
                        database.select(INVESTMENT_PORTFOLIOS.ID).from(INVESTMENT_PORTFOLIOS)
                                        .where(INVESTMENT_PORTFOLIOS.WORKSPACE_ID.eq(workspaceId))
                                        .fetchSet(INVESTMENT_PORTFOLIOS.ID),
                        database.select(SECURITIES.ID).from(SECURITIES).where(SECURITIES.WORKSPACE_ID.eq(workspaceId))
                                        .fetchSet(SECURITIES.ID),
                        database.select(ECONOMIC_EVENTS.ID).from(ECONOMIC_EVENTS)
                                        .where(ECONOMIC_EVENTS.WORKSPACE_ID.eq(workspaceId))
                                        .fetchSet(ECONOMIC_EVENTS.ID));
    }

    private static List<String> assignedNames(Client client, String taxonomyId)
    {
        return client.getTaxonomies().stream().filter(value -> taxonomyId.equals(value.getId())).findFirst()
                        .orElseThrow().getAllClassifications().stream()
                        .filter(value -> !value.getAssignments().isEmpty()).map(value -> value.getName()).sorted().toList();
    }

    private record Fixture(UUID workspaceId, UUID securityId) {}
    private record Normalized(ClassificationSnapshot snapshot, ClassificationNormalization.Normalized normalized) {}
    private record Ids(Set<UUID> accounts, Set<UUID> portfolios, Set<UUID> securities, Set<UUID> events) {}
}
