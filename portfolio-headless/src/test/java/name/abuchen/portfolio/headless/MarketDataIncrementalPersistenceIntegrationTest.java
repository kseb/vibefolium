package name.abuchen.portfolio.headless;

import static name.abuchen.portfolio.headless.db.tables.Accounts.ACCOUNTS;
import static name.abuchen.portfolio.headless.db.tables.ClassificationAssignments.CLASSIFICATION_ASSIGNMENTS;
import static name.abuchen.portfolio.headless.db.tables.Classifications.CLASSIFICATIONS;
import static name.abuchen.portfolio.headless.db.tables.EconomicEvents.ECONOMIC_EVENTS;
import static name.abuchen.portfolio.headless.db.tables.InvestmentPortfolios.INVESTMENT_PORTFOLIOS;
import static name.abuchen.portfolio.headless.db.tables.Securities.SECURITIES;
import static name.abuchen.portfolio.headless.db.tables.SecurityClassificationStates.SECURITY_CLASSIFICATION_STATES;
import static name.abuchen.portfolio.headless.db.tables.SecurityPrices.SECURITY_PRICES;
import static name.abuchen.portfolio.headless.db.tables.Taxonomies.TAXONOMIES;
import static name.abuchen.portfolio.headless.db.tables.TransactionLegs.TRANSACTION_LEGS;
import static name.abuchen.portfolio.headless.db.tables.TransactionUnits.TRANSACTION_UNITS;
import static name.abuchen.portfolio.headless.db.tables.Users.USERS;
import static name.abuchen.portfolio.headless.db.tables.Workspaces.WORKSPACES;
import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import org.jooq.DSLContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.core.oidc.OidcIdToken;
import org.springframework.security.oauth2.core.oidc.user.DefaultOidcUser;
import org.springframework.test.annotation.DirtiesContext;

import name.abuchen.portfolio.model.Account;
import name.abuchen.portfolio.model.AccountTransaction;
import name.abuchen.portfolio.model.Classification;
import name.abuchen.portfolio.model.Classification.Assignment;
import name.abuchen.portfolio.model.Client;
import name.abuchen.portfolio.model.LatestSecurityPrice;
import name.abuchen.portfolio.model.Portfolio;
import name.abuchen.portfolio.model.PortfolioTransaction;
import name.abuchen.portfolio.model.Security;
import name.abuchen.portfolio.model.SecurityPrice;
import name.abuchen.portfolio.model.Taxonomy;
import name.abuchen.portfolio.model.Transaction;
import name.abuchen.portfolio.money.Money;
import name.abuchen.portfolio.money.Values;

@SpringBootTest
@Import(OidcTestConfiguration.class)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class MarketDataIncrementalPersistenceIntegrationTest extends PostgresIntegrationTest
{
    private static final LocalDate TRANSACTION_DATE = LocalDate.of(2026, 8, 1);

    @Autowired private DSLContext database;
    @Autowired private WorkspaceRepository workspaces;
    @Autowired private DatabasePortfolioRepository portfolios;
    @Autowired private AutomaticTaxonomyService taxonomies;
    @Autowired private ClassificationPersistenceService classifications;
    @Autowired private DatabaseCsvWorkspaceAccess access;
    @Autowired private DatabaseClientReconstructionService reconstruction;
    @Autowired private PortfolioExportService exports;

    @BeforeEach
    void reset()
    {
        database.deleteFrom(WORKSPACES).execute();
        database.deleteFrom(USERS).execute();
    }

    @AfterEach
    void clearSecurityContext()
    {
        SecurityContextHolder.clearContext();
    }

    @Test
    void latestPriceUpdatePreservesIdsTransactionsAndClassificationProvenanceAndExports() throws Exception
    {
        Fixture fixture = fixture();
        DatabaseCsvWorkspaceAccess.Snapshot providerSnapshot = access.snapshot(fixture.workspaceId().toString());

        // Simulate a classification commit after the provider received its isolated PP Client.
        // The former replaceClient path would overwrite this state with the stale snapshot.
        markClassificationState(fixture.workspaceId(), fixture.securityId());
        DatabaseIdentities identities = identities(fixture.workspaceId());
        ClassificationMetadataRows metadata = classificationMetadata(fixture.workspaceId());

        long beforeVersion = dataVersion(fixture.workspaceId());
        var update = new DatabasePortfolioRepository.LatestPriceUpdate(fixture.securityExternalId(),
                        LocalDate.of(2026, 8, 30), Values.Quote.factorize(123.45),
                        Values.Quote.factorize(124), Values.Quote.factorize(122), 123_456L);
        assertThat(access.commitLatestMarketData(providerSnapshot, List.of(update),
                        Set.of(fixture.securityExternalId()), Instant.parse("2026-08-30T18:00:00Z"), "YAHOO")) //$NON-NLS-1$ //$NON-NLS-2$
                                        .isTrue();

        assertThat(dataVersion(fixture.workspaceId())).isEqualTo(beforeVersion + 1);
        assertThat(identities(fixture.workspaceId())).isEqualTo(identities);
        assertThat(classificationMetadata(fixture.workspaceId())).isEqualTo(metadata);

        Client reconstructed = reconstruction.reconstruct(fixture.workspaceId(), beforeVersion + 1);
        Security reconstructedSecurity = security(reconstructed, fixture.securityExternalId());
        assertThat(reconstructedSecurity.getUUID()).isEqualTo(fixture.securityExternalId());
        assertThat(reconstructedSecurity.getLatest().getDate()).isEqualTo(update.date());
        assertThat(reconstructedSecurity.getLatest().getValue()).isEqualTo(update.value());
        assertThat(reconstructedSecurity.getLatest().getHigh()).isEqualTo(update.high());
        assertThat(reconstructedSecurity.getLatest().getLow()).isEqualTo(update.low());
        assertThat(reconstructedSecurity.getLatest().getVolume()).isEqualTo(update.volume());

        var exported = exports.export("Incremental market data", reconstructed); //$NON-NLS-1$
        assertThat(exported.validation().calculationsMatch()).isTrue();
        java.nio.file.Path file = java.nio.file.Files.createTempFile("incremental-market-data-", ".xml"); //$NON-NLS-1$ //$NON-NLS-2$
        try
        {
            java.nio.file.Files.write(file, exported.content());
            Client reloaded = name.abuchen.portfolio.model.ClientFactory.load(file.toFile(), null,
                            new org.eclipse.core.runtime.NullProgressMonitor());
            assertThat(reloaded.getAccounts()).hasSize(1);
            assertThat(reloaded.getPortfolios()).hasSize(1);
            assertThat(reloaded.getTaxonomies()).hasSize(5);
            assertThat(reloaded.getAccounts().getFirst().getTransactions()).hasSize(1);
            assertThat(reloaded.getPortfolios().getFirst().getTransactions()).hasSize(1);
            assertThat(security(reloaded, fixture.securityExternalId()).getLatest().getValue()).isEqualTo(update.value());
        }
        finally
        {
            java.nio.file.Files.deleteIfExists(file);
        }

        DatabaseCsvWorkspaceAccess.Snapshot identicalSnapshot = access.snapshot(fixture.workspaceId().toString());
        assertThat(access.commitLatestMarketData(identicalSnapshot, List.of(update),
                        Set.of(fixture.securityExternalId()), Instant.parse("2026-08-30T19:00:00Z"), "YAHOO")) //$NON-NLS-1$ //$NON-NLS-2$
                                        .isFalse();
        assertThat(dataVersion(fixture.workspaceId())).isEqualTo(beforeVersion + 1);
        assertThat(identities(fixture.workspaceId())).isEqualTo(identities);
        assertThat(classificationMetadata(fixture.workspaceId())).isEqualTo(metadata);
    }

    @Test
    void historicalUpsertChangesOnlyRequestedSecurityDatesAndIncrementsVersionOnce()
    {
        Fixture fixture = fixture();
        DatabaseIdentities identities = identities(fixture.workspaceId());
        List<StoredPrice> before = historicalPrices(fixture.workspaceId());
        StoredPrice existing = before.stream().filter(row -> row.securityId().equals(fixture.securityId())).findFirst()
                        .orElseThrow();
        LocalDate newDate = LocalDate.of(2026, 8, 29);
        assertThat(before).noneMatch(row -> row.securityId().equals(fixture.securityId()) && row.date().equals(newDate));

        long beforeVersion = dataVersion(fixture.workspaceId());
        DatabaseCsvWorkspaceAccess.Snapshot snapshot = access.snapshot(fixture.workspaceId().toString());
        long changedValue = existing.value() + 1;
        long insertedValue = Values.Quote.factorize(130);
        assertThat(access.commitHistoricalMarketData(snapshot,
                        List.of(new DatabasePortfolioRepository.HistoricalPriceUpdate(fixture.securityExternalId(),
                                        existing.date(), changedValue),
                                        new DatabasePortfolioRepository.HistoricalPriceUpdate(
                                                        fixture.securityExternalId(), newDate, insertedValue)),
                        "YAHOO")) //$NON-NLS-1$
                                        .isTrue();

        assertThat(dataVersion(fixture.workspaceId())).isEqualTo(beforeVersion + 1);
        assertThat(identities(fixture.workspaceId())).isEqualTo(identities);
        List<StoredPrice> after = historicalPrices(fixture.workspaceId());
        assertThat(after).hasSize(before.size() + 1);
        assertThat(after).filteredOn(row -> row.id().equals(existing.id())).singleElement()
                        .satisfies(row -> assertThat(row.value()).isEqualTo(changedValue));
        assertThat(after).filteredOn(row -> row.securityId().equals(fixture.securityId()) && row.date().equals(newDate))
                        .singleElement().satisfies(row -> assertThat(row.value()).isEqualTo(insertedValue));
        for (StoredPrice row : before)
        {
            if (row.id().equals(existing.id()))
                continue;
            assertThat(after).contains(row);
        }

        Client reconstructed = reconstruction.reconstruct(fixture.workspaceId(), beforeVersion + 1);
        Security security = security(reconstructed, fixture.securityExternalId());
        assertThat(security.getPrices()).anySatisfy(price -> {
            assertThat(price.getDate()).isEqualTo(existing.date());
            assertThat(price.getValue()).isEqualTo(changedValue);
        }).anySatisfy(price -> {
            assertThat(price.getDate()).isEqualTo(newDate);
            assertThat(price.getValue()).isEqualTo(insertedValue);
        });
    }

    @Test
    void latestObservationQueryPreservesDateAndKindPriorityAndWorkspaceIsolation()
    {
        var fixture = fixture();
        var initial = portfolios.latestPriceObservations(fixture.workspaceId());
        assertThat(initial).hasSize(2);
        assertThat(initial.get(fixture.securityExternalId()).priceDate()).isEqualTo(TRANSACTION_DATE.plusDays(1));
        assertThat(initial.get(fixture.securityExternalId()).kind()).isEqualTo("LATEST");
        // A different workspace must not contribute observations.
        fixture();
        assertThat(portfolios.latestPriceObservations(fixture.workspaceId())).isEqualTo(initial);
        var newest = TRANSACTION_DATE.plusDays(2);
        var observedAt = Instant.parse("2026-08-04T12:00:00Z");
        database.insertInto(SECURITY_PRICES).set(SECURITY_PRICES.ID, UUID.randomUUID())
                        .set(SECURITY_PRICES.SECURITY_ID, fixture.securityId())
                        .set(SECURITY_PRICES.PRICE_DATE, newest).set(SECURITY_PRICES.PRICE_KIND, "HISTORICAL")
                        .set(SECURITY_PRICES.PRICE_SCALED, Values.Quote.factorize(102))
                        .set(SECURITY_PRICES.OBSERVED_AT, observedAt.atOffset(ZoneOffset.UTC))
                        .set(SECURITY_PRICES.PROVIDER_ID, "TEST").execute();
        var updated = portfolios.latestPriceObservations(fixture.workspaceId());
        assertThat(updated).hasSize(2);
        assertThat(updated.get(fixture.securityExternalId()))
                        .isEqualTo(new DatabasePortfolioRepository.PriceObservation(fixture.securityExternalId(),
                                        newest, observedAt, "TEST", "HISTORICAL"));
    }

    private Fixture fixture()
    {
        UUID userId = user();
        authenticate(userId);
        Workspace workspace = workspaces.createDatabase(userId, "Market data", "EUR"); //$NON-NLS-1$ //$NON-NLS-2$

        Client client = new Client();
        client.setBaseCurrency("EUR"); //$NON-NLS-1$
        Account account = new Account("Cash"); //$NON-NLS-1$
        account.setCurrencyCode("EUR"); //$NON-NLS-1$
        account.addTransaction(new AccountTransaction(TRANSACTION_DATE.minusDays(1).atStartOfDay(), "EUR", //$NON-NLS-1$
                        Values.Amount.factorize(1_000), null, AccountTransaction.Type.DEPOSIT));
        client.addAccount(account);

        Security security = new Security("Incremental Inc.", "US0378331005", "INC.DE", null); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        security.setCurrencyCode("EUR"); //$NON-NLS-1$
        security.addPrice(new SecurityPrice(TRANSACTION_DATE, Values.Quote.factorize(100)));
        security.addPrice(new SecurityPrice(TRANSACTION_DATE.plusDays(1), Values.Quote.factorize(101)));
        security.setLatest(new LatestSecurityPrice(TRANSACTION_DATE.plusDays(1), Values.Quote.factorize(101)));
        client.addSecurity(security);

        Security unrelated = new Security("Unrelated Ltd.", "US5949181045", "OTHER.DE", null); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        unrelated.setCurrencyCode("EUR"); //$NON-NLS-1$
        unrelated.addPrice(new SecurityPrice(TRANSACTION_DATE, Values.Quote.factorize(50)));
        unrelated.setLatest(new LatestSecurityPrice(TRANSACTION_DATE, Values.Quote.factorize(50)));
        client.addSecurity(unrelated);

        Portfolio portfolio = new Portfolio("Broker"); //$NON-NLS-1$
        portfolio.setReferenceAccount(account);
        var delivery = new PortfolioTransaction(LocalDateTime.of(2026, 8, 2, 12, 0), "EUR", //$NON-NLS-1$
                        Values.Amount.factorize(1_000), security, Values.Share.factorize(10),
                        PortfolioTransaction.Type.DELIVERY_INBOUND, 0, 0);
        delivery.addUnit(new Transaction.Unit(Transaction.Unit.Type.FEE,
                        Money.of("EUR", Values.Amount.factorize(1)))); //$NON-NLS-1$
        portfolio.addTransaction(delivery);
        client.addPortfolio(portfolio);

        Taxonomy taxonomy = new Taxonomy("Imported taxonomy"); //$NON-NLS-1$
        Classification root = new Classification(null, "imported-root", "Imported taxonomy"); //$NON-NLS-1$ //$NON-NLS-2$
        taxonomy.setRootNode(root);
        Classification equity = new Classification(root, "imported-equity", "Equity"); //$NON-NLS-1$ //$NON-NLS-2$
        root.addChild(equity);
        equity.addAssignment(new Assignment(security));
        client.addTaxonomy(taxonomy);

        portfolios.importClient(workspace.id(), client);
        taxonomies.ensureStandardTaxonomies(workspace.id());
        classifications.ensureEligibility(workspace.id());
        UUID securityId = database.select(SECURITIES.ID).from(SECURITIES)
                        .where(SECURITIES.WORKSPACE_ID.eq(workspace.id()))
                        .and(SECURITIES.PP_EXTERNAL_ID.eq(security.getUUID())).fetchSingle(SECURITIES.ID);
        return new Fixture(workspace.id(), securityId, security.getUUID());
    }

    private void markClassificationState(UUID workspaceId, UUID securityId)
    {
        database.update(CLASSIFICATION_ASSIGNMENTS).set(CLASSIFICATION_ASSIGNMENTS.SOURCE_TYPE, "AUTO") //$NON-NLS-1$
                        .set(CLASSIFICATION_ASSIGNMENTS.PROVIDER, "TEST_PROVIDER") //$NON-NLS-1$
                        .set(CLASSIFICATION_ASSIGNMENTS.PROVIDER_KEY, "exact-key") //$NON-NLS-1$
                        .set(CLASSIFICATION_ASSIGNMENTS.PROVIDER_VERSION, "v1") //$NON-NLS-1$
                        .set(CLASSIFICATION_ASSIGNMENTS.PROVIDER_QUALITY, "OFFICIAL_ISSUER") //$NON-NLS-1$
                        .set(CLASSIFICATION_ASSIGNMENTS.EXPOSURE_BASIS, "HOLDINGS") //$NON-NLS-1$
                        .set(CLASSIFICATION_ASSIGNMENTS.NORMALIZATION_VERSION, 7)
                        .set(CLASSIFICATION_ASSIGNMENTS.AS_OF_DATE, LocalDate.of(2026, 8, 30))
                        .set(CLASSIFICATION_ASSIGNMENTS.LAST_REFRESHED_AT,
                                        OffsetDateTime.parse("2026-08-30T18:00:00Z")) //$NON-NLS-1$
                        .where(CLASSIFICATION_ASSIGNMENTS.WORKSPACE_ID.eq(workspaceId))
                        .and(CLASSIFICATION_ASSIGNMENTS.SECURITY_ID.eq(securityId)).execute();

        var states = database.selectFrom(SECURITY_CLASSIFICATION_STATES)
                        .where(SECURITY_CLASSIFICATION_STATES.WORKSPACE_ID.eq(workspaceId))
                        .and(SECURITY_CLASSIFICATION_STATES.SECURITY_ID.eq(securityId))
                        .orderBy(SECURITY_CLASSIFICATION_STATES.TAXONOMY_ID).fetch();
        assertThat(states).hasSize(4);
        database.update(SECURITY_CLASSIFICATION_STATES)
                        .set(SECURITY_CLASSIFICATION_STATES.MANAGEMENT_MODE, "AUTO") //$NON-NLS-1$
                        .set(SECURITY_CLASSIFICATION_STATES.STATUS, "CURRENT") //$NON-NLS-1$
                        .set(SECURITY_CLASSIFICATION_STATES.PROVIDER, "TEST_PROVIDER") //$NON-NLS-1$
                        .set(SECURITY_CLASSIFICATION_STATES.PROVIDER_KEY, "exact-key") //$NON-NLS-1$
                        .set(SECURITY_CLASSIFICATION_STATES.PROVIDER_VERSION, "v1") //$NON-NLS-1$
                        .set(SECURITY_CLASSIFICATION_STATES.PROVIDER_QUALITY, "OFFICIAL_ISSUER") //$NON-NLS-1$
                        .set(SECURITY_CLASSIFICATION_STATES.EXPOSURE_BASIS, "HOLDINGS") //$NON-NLS-1$
                        .set(SECURITY_CLASSIFICATION_STATES.NORMALIZATION_VERSION, 7)
                        .set(SECURITY_CLASSIFICATION_STATES.AS_OF_DATE, LocalDate.of(2026, 8, 30))
                        .where(SECURITY_CLASSIFICATION_STATES.WORKSPACE_ID.eq(workspaceId))
                        .and(SECURITY_CLASSIFICATION_STATES.SECURITY_ID.eq(securityId))
                        .and(SECURITY_CLASSIFICATION_STATES.TAXONOMY_ID.eq(states.getFirst().getTaxonomyId())).execute();
        database.update(SECURITY_CLASSIFICATION_STATES)
                        .set(SECURITY_CLASSIFICATION_STATES.MANAGEMENT_MODE, "MANUAL") //$NON-NLS-1$
                        .set(SECURITY_CLASSIFICATION_STATES.STATUS, "CURRENT") //$NON-NLS-1$
                        .set(SECURITY_CLASSIFICATION_STATES.MESSAGE, "Manual override") //$NON-NLS-1$
                        .where(SECURITY_CLASSIFICATION_STATES.WORKSPACE_ID.eq(workspaceId))
                        .and(SECURITY_CLASSIFICATION_STATES.SECURITY_ID.eq(securityId))
                        .and(SECURITY_CLASSIFICATION_STATES.TAXONOMY_ID.eq(states.get(1).getTaxonomyId())).execute();
    }

    private DatabaseIdentities identities(UUID workspaceId)
    {
        return new DatabaseIdentities(ids(ACCOUNTS.ID, ACCOUNTS.WORKSPACE_ID, workspaceId),
                        ids(INVESTMENT_PORTFOLIOS.ID, INVESTMENT_PORTFOLIOS.WORKSPACE_ID, workspaceId),
                        ids(SECURITIES.ID, SECURITIES.WORKSPACE_ID, workspaceId),
                        ids(ECONOMIC_EVENTS.ID, ECONOMIC_EVENTS.WORKSPACE_ID, workspaceId),
                        ids(TRANSACTION_LEGS.ID, TRANSACTION_LEGS.WORKSPACE_ID, workspaceId),
                        unitIds(workspaceId),
                        ids(TAXONOMIES.ID, TAXONOMIES.WORKSPACE_ID, workspaceId),
                        ids(CLASSIFICATIONS.ID, CLASSIFICATIONS.WORKSPACE_ID, workspaceId),
                        ids(CLASSIFICATION_ASSIGNMENTS.ID, CLASSIFICATION_ASSIGNMENTS.WORKSPACE_ID, workspaceId));
    }

    private List<UUID> ids(org.jooq.TableField<?, UUID> id, org.jooq.TableField<?, UUID> workspaceIdField,
                    UUID workspaceId)
    {
        return database.select(id).from(id.getTable()).where(workspaceIdField.eq(workspaceId)).orderBy(id).fetch(id);
    }

    private List<UUID> unitIds(UUID workspaceId)
    {
        return database.select(TRANSACTION_UNITS.ID).from(TRANSACTION_UNITS).join(TRANSACTION_LEGS)
                        .on(TRANSACTION_LEGS.ID.eq(TRANSACTION_UNITS.TRANSACTION_LEG_ID))
                        .where(TRANSACTION_LEGS.WORKSPACE_ID.eq(workspaceId)).orderBy(TRANSACTION_UNITS.ID)
                        .fetch(TRANSACTION_UNITS.ID);
    }

    private ClassificationMetadataRows classificationMetadata(UUID workspaceId)
    {
        List<Map<String, Object>> assignments = database.selectFrom(CLASSIFICATION_ASSIGNMENTS)
                        .where(CLASSIFICATION_ASSIGNMENTS.WORKSPACE_ID.eq(workspaceId))
                        .orderBy(CLASSIFICATION_ASSIGNMENTS.ID).fetch().intoMaps();
        List<Map<String, Object>> states = database.selectFrom(SECURITY_CLASSIFICATION_STATES)
                        .where(SECURITY_CLASSIFICATION_STATES.WORKSPACE_ID.eq(workspaceId))
                        .orderBy(SECURITY_CLASSIFICATION_STATES.SECURITY_ID,
                                        SECURITY_CLASSIFICATION_STATES.TAXONOMY_ID).fetch().intoMaps();
        return new ClassificationMetadataRows(assignments, states);
    }

    private List<StoredPrice> historicalPrices(UUID workspaceId)
    {
        return database.select(SECURITY_PRICES.ID, SECURITY_PRICES.SECURITY_ID, SECURITY_PRICES.PRICE_DATE,
                        SECURITY_PRICES.PRICE_SCALED, SECURITY_PRICES.PROVIDER_ID, SECURITY_PRICES.VERSION)
                        .from(SECURITY_PRICES).join(SECURITIES).on(SECURITIES.ID.eq(SECURITY_PRICES.SECURITY_ID))
                        .where(SECURITIES.WORKSPACE_ID.eq(workspaceId))
                        .and(SECURITY_PRICES.PRICE_KIND.eq("HISTORICAL")) //$NON-NLS-1$
                        .orderBy(SECURITY_PRICES.ID).fetch(row -> new StoredPrice(row.value1(), row.value2(),
                                        row.value3(), row.value4(), row.value5(), row.value6()));
    }

    private long dataVersion(UUID workspaceId)
    {
        return database.select(WORKSPACES.DATA_VERSION).from(WORKSPACES).where(WORKSPACES.ID.eq(workspaceId))
                        .fetchSingle(WORKSPACES.DATA_VERSION);
    }

    private UUID user()
    {
        UUID id = UUID.randomUUID();
        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);
        database.insertInto(USERS).set(USERS.ID, id).set(USERS.OIDC_ISSUER, "https://id.test") //$NON-NLS-1$
                        .set(USERS.OIDC_SUBJECT, id.toString()).set(USERS.DISPLAY_NAME, "Test") //$NON-NLS-1$
                        .set(USERS.LAST_LOGIN_AT, now).set(USERS.CREATED_AT, now).set(USERS.UPDATED_AT, now).execute();
        return id;
    }

    private static void authenticate(UUID userId)
    {
        Instant now = Instant.now();
        OidcIdToken token = new OidcIdToken("test-token", now, now.plusSeconds(300), //$NON-NLS-1$
                        Map.of("sub", userId.toString(), "iss", "https://id.test")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        var oidcUser = new DefaultOidcUser(List.of(), token);
        var localUser = new UserAccount(userId, "https://id.test", userId.toString(), null, "Test", //$NON-NLS-1$ //$NON-NLS-2$
                        OffsetDateTime.now(ZoneOffset.UTC), 0);
        SecurityContextHolder.getContext()
                        .setAuthentication(new TestingAuthenticationToken(new PortfolioOidcPrincipal(localUser, oidcUser), null));
    }

    private static Security security(Client client, String externalId)
    {
        return client.getSecurities().stream().filter(value -> value.getUUID().equals(externalId)).findFirst()
                        .orElseThrow();
    }

    private record Fixture(UUID workspaceId, UUID securityId, String securityExternalId) {}

    private record DatabaseIdentities(List<UUID> accounts, List<UUID> portfolios, List<UUID> securities,
                    List<UUID> events, List<UUID> legs, List<UUID> units, List<UUID> taxonomies,
                    List<UUID> classifications, List<UUID> assignments) {}

    private record ClassificationMetadataRows(List<Map<String, Object>> assignments,
                    List<Map<String, Object>> states) {}

    private record StoredPrice(UUID id, UUID securityId, LocalDate date, long value, String provider, long version) {}
}
