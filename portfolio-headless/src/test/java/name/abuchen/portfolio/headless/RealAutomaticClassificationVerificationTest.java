package name.abuchen.portfolio.headless;

import static name.abuchen.portfolio.headless.db.tables.SecurityClassificationStates.SECURITY_CLASSIFICATION_STATES;
import static name.abuchen.portfolio.headless.db.tables.ClassificationAssignments.CLASSIFICATION_ASSIGNMENTS;
import static name.abuchen.portfolio.headless.db.tables.Securities.SECURITIES;
import static name.abuchen.portfolio.headless.db.tables.Taxonomies.TAXONOMIES;
import static name.abuchen.portfolio.headless.db.tables.Users.USERS;
import static name.abuchen.portfolio.headless.db.tables.Workspaces.WORKSPACES;
import static org.assertj.core.api.Assertions.assertThat;

import java.io.File;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.UUID;

import org.eclipse.core.runtime.NullProgressMonitor;
import org.jooq.DSLContext;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;

import name.abuchen.portfolio.model.ClientFactory;

/** Manual network verification. The source PP file is read only and never copied or modified. */
@SpringBootTest
@Import(OidcTestConfiguration.class)
@EnabledIfSystemProperty(named = "portfolio.real.classification", matches = "true")
class RealAutomaticClassificationVerificationTest extends PostgresIntegrationTest
{
    @Autowired private DSLContext database;
    @Autowired private WorkspaceRepository workspaces;
    @Autowired private DatabasePortfolioRepository portfolios;
    @Autowired private AutomaticTaxonomyService taxonomies;
    @Autowired private ClassificationPersistenceService classifications;
    @Autowired private AutomaticClassificationService automatic;
    @Autowired private DatabaseClientReconstructionService reconstruction;
    @Autowired private PortfolioExportService exports;

    @Test
    void classifiesTheConfiguredRealPortfolioWithoutChangingItsFile() throws Exception
    {
        File source = new File(System.getProperty("portfolio.real.file")); //$NON-NLS-1$
        assertThat(source).isFile();
        long originalModified = source.lastModified();
        long originalLength = source.length();

        database.deleteFrom(WORKSPACES).execute();
        database.deleteFrom(USERS).execute();
        UUID userId = user();
        Workspace workspace = workspaces.createDatabase(userId, "Real classification verification", "EUR"); //$NON-NLS-1$ //$NON-NLS-2$
        var client = ClientFactory.load(source, null, new NullProgressMonitor());
        portfolios.importClient(workspace.id(), client);
        taxonomies.ensureStandardTaxonomies(workspace.id());
        classifications.ensureEligibility(workspace.id());

        String selectedIsin = System.getProperty("portfolio.real.classification.isin"); //$NON-NLS-1$
        UUID selectedSecurityId = selectedIsin == null ? null : database.select(SECURITIES.ID).from(SECURITIES)
                        .where(SECURITIES.WORKSPACE_ID.eq(workspace.id())).and(SECURITIES.ISIN.eq(selectedIsin))
                        .fetchSingle(SECURITIES.ID);
        if (selectedSecurityId != null)
            automatic.ensureFresh(workspace.id(), selectedSecurityId);
        else
            automatic.scheduledRefreshWorkspace(workspace.id());
        awaitRefresh(workspace.id());

        if (selectedSecurityId != null)
        {
            var providerKeys = database.select(CLASSIFICATION_ASSIGNMENTS.PROVIDER_KEY)
                            .from(CLASSIFICATION_ASSIGNMENTS)
                            .where(CLASSIFICATION_ASSIGNMENTS.WORKSPACE_ID.eq(workspace.id()))
                            .and(CLASSIFICATION_ASSIGNMENTS.SECURITY_ID.eq(selectedSecurityId))
                            .and(CLASSIFICATION_ASSIGNMENTS.SOURCE_TYPE.eq("AUTO")) //$NON-NLS-1$
                            .fetch(CLASSIFICATION_ASSIGNMENTS.PROVIDER_KEY);
            System.out.printf("REAL_ISIN_CLASSIFICATION isin=%s providerKeys=%s%n", selectedIsin, providerKeys); //$NON-NLS-1$
            assertThat(providerKeys).isNotEmpty();

            assertThat(source.lastModified()).isEqualTo(originalModified);
            assertThat(source.length()).isEqualTo(originalLength);
            return;
        }

        var coverage = classifications.coverage(workspace.id());
        int total = coverage.heldSecurities();
        var states = database.select(SECURITY_CLASSIFICATION_STATES.PROVIDER, SECURITY_CLASSIFICATION_STATES.STATUS)
                        .from(SECURITY_CLASSIFICATION_STATES)
                        .where(SECURITY_CLASSIFICATION_STATES.WORKSPACE_ID.eq(workspace.id())).fetch();
        long yahooDimensions = states.stream().filter(row -> "YAHOO".equals(row.value1())) //$NON-NLS-1$
                        .filter(row -> "CURRENT".equals(row.value2()) || "PARTIAL".equals(row.value2())) //$NON-NLS-1$ //$NON-NLS-2$
                        .count();
        long ishareDimensions = states.stream().filter(row -> "ISHARES".equals(row.value1())) //$NON-NLS-1$
                        .filter(row -> "CURRENT".equals(row.value2()) || "PARTIAL".equals(row.value2())) //$NON-NLS-1$ //$NON-NLS-2$
                        .count();

        System.out.printf("REAL_CLASSIFICATION total=%d yahooDimensions=%d iSharesDimensions=%d%n", //$NON-NLS-1$
                        total, yahooDimensions, ishareDimensions);
        System.out.printf("REAL_CLASSIFICATION_COVERAGE dimensions=%s statuses=%s providers=%s%n", //$NON-NLS-1$
                        coverage.dimensions(), coverage.statuses(), coverage.providers());
        database.select(SECURITIES.NAME, SECURITIES.ISIN, SECURITIES.TICKER_SYMBOL,
                        SECURITY_CLASSIFICATION_STATES.PROVIDER, SECURITY_CLASSIFICATION_STATES.STATUS,
                        TAXONOMIES.MANAGED_KEY)
                        .from(SECURITIES)
                        .join(SECURITY_CLASSIFICATION_STATES).on(SECURITY_CLASSIFICATION_STATES.SECURITY_ID.eq(SECURITIES.ID))
                        .join(TAXONOMIES).on(TAXONOMIES.ID.eq(SECURITY_CLASSIFICATION_STATES.TAXONOMY_ID))
                        .where(SECURITIES.WORKSPACE_ID.eq(workspace.id()))
                        .orderBy(SECURITIES.NAME, TAXONOMIES.MANAGED_KEY)
                        .forEach(row -> System.out.printf("REAL_SECURITY name=%s isin=%s ticker=%s provider=%s status=%s taxonomy=%s%n", //$NON-NLS-1$
                                        row.value1(), row.value2(), row.value3(), row.value4(), row.value5(), row.value6()));

        assertThat(total).isPositive();
        assertThat(yahooDimensions).isPositive();
        assertThat(coverage.providers()).isNotEmpty();

        var reconstructed = reconstruction.reconstruct(workspace.id(), 1L);
        var exported = exports.export("real-classification-verification", reconstructed); //$NON-NLS-1$
        java.nio.file.Path roundtrip = java.nio.file.Files.createTempFile("real-classification-roundtrip-", ".xml"); //$NON-NLS-1$ //$NON-NLS-2$
        try
        {
            java.nio.file.Files.write(roundtrip, exported.content());
            var reloaded = ClientFactory.load(roundtrip.toFile(), null, new NullProgressMonitor());
            long reconstructedAssignments = reconstructed.getTaxonomies().stream()
                            .flatMap(value -> value.getAllClassifications().stream())
                            .mapToLong(value -> value.getAssignments().size()).sum();
            long reloadedAssignments = reloaded.getTaxonomies().stream()
                            .flatMap(value -> value.getAllClassifications().stream())
                            .mapToLong(value -> value.getAssignments().size()).sum();
            assertThat(reloadedAssignments).isEqualTo(reconstructedAssignments);
        }
        finally { java.nio.file.Files.deleteIfExists(roundtrip); }
        assertThat(source.lastModified()).isEqualTo(originalModified);
        assertThat(source.length()).isEqualTo(originalLength);
    }

    private UUID user()
    {
        UUID id = UUID.randomUUID();
        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);
        database.insertInto(USERS).set(USERS.ID, id).set(USERS.OIDC_ISSUER, "https://real.test") //$NON-NLS-1$
                        .set(USERS.OIDC_SUBJECT, id.toString()).set(USERS.DISPLAY_NAME, "Real verifier") //$NON-NLS-1$
                        .set(USERS.LAST_LOGIN_AT, now).set(USERS.CREATED_AT, now).set(USERS.UPDATED_AT, now).execute();
        return id;
    }

    private void awaitRefresh(UUID workspaceId)
    {
        long deadline = System.currentTimeMillis() + 120_000;
        long previous = -1;
        int stable = 0;
        while (System.currentTimeMillis() < deadline && stable < 10)
        {
            long processed = database.fetchCount(SECURITY_CLASSIFICATION_STATES,
                            SECURITY_CLASSIFICATION_STATES.WORKSPACE_ID.eq(workspaceId)
                                            .and(SECURITY_CLASSIFICATION_STATES.MANAGEMENT_MODE.eq("AUTO")) //$NON-NLS-1$
                                            .and(SECURITY_CLASSIFICATION_STATES.STATUS.ne("ELIGIBLE"))); //$NON-NLS-1$
            stable = processed == previous ? stable + 1 : 0;
            previous = processed;
            try
            {
                Thread.sleep(500);
            }
            catch (InterruptedException e)
            {
                Thread.currentThread().interrupt();
                return;
            }
        }
    }
}
