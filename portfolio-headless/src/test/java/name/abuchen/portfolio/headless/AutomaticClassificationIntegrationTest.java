package name.abuchen.portfolio.headless;

import static name.abuchen.portfolio.headless.db.tables.Users.USERS;
import static name.abuchen.portfolio.headless.db.tables.Workspaces.WORKSPACES;
import static name.abuchen.portfolio.headless.db.tables.ClassificationAssignments.CLASSIFICATION_ASSIGNMENTS;
import static name.abuchen.portfolio.headless.db.tables.Classifications.CLASSIFICATIONS;
import static name.abuchen.portfolio.headless.db.tables.SecurityClassificationStates.SECURITY_CLASSIFICATION_STATES;
import static name.abuchen.portfolio.headless.db.tables.Taxonomies.TAXONOMIES;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.jooq.DSLContext;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpStatus;
import org.springframework.test.annotation.DirtiesContext;

import com.fasterxml.jackson.databind.ObjectMapper;

import name.abuchen.portfolio.headless.ClassificationApiDtos.ManualClassificationRequest;
import name.abuchen.portfolio.headless.ClassificationApiDtos.ResearchDisclosure;
import name.abuchen.portfolio.headless.ClassificationApiDtos.ManualWeight;
import name.abuchen.portfolio.model.Account;
import name.abuchen.portfolio.model.Client;
import name.abuchen.portfolio.model.Classification;
import name.abuchen.portfolio.model.Classification.Assignment;
import name.abuchen.portfolio.model.Portfolio;
import name.abuchen.portfolio.model.PortfolioTransaction;
import name.abuchen.portfolio.model.Security;
import name.abuchen.portfolio.model.Taxonomy;
import name.abuchen.portfolio.money.Values;

@SpringBootTest
@Import(OidcTestConfiguration.class)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class AutomaticClassificationIntegrationTest extends PostgresIntegrationTest
{
    @Autowired private DSLContext database;
    @Autowired private WorkspaceRepository workspaces;
    @Autowired private DatabasePortfolioRepository portfolios;
    @Autowired private AutomaticTaxonomyService taxonomies;
    @Autowired private ClassificationPersistenceService classifications;
    @Autowired private DatabaseClientReconstructionService reconstruction;
    @Autowired private PortfolioExportService exports;

    @BeforeEach
    void reset()
    {
        database.deleteFrom(WORKSPACES).execute();
        database.deleteFrom(USERS).execute();
    }

    @Test
    void derivesEveryAccountAsCashOnlyInManagedAssetClassAndNewMoneySeesItsValue()
    {
        Workspace workspace = workspaces.createDatabase(user(), "Automatic cash", "EUR"); //$NON-NLS-1$ //$NON-NLS-2$
        Client source = new Client();
        source.setBaseCurrency("EUR"); //$NON-NLS-1$
        Account account = new Account("Settlement account"); //$NON-NLS-1$
        account.setCurrencyCode("EUR"); //$NON-NLS-1$
        account.addTransaction(new name.abuchen.portfolio.model.AccountTransaction(LocalDate.now().atStartOfDay(),
                        "EUR", 12345, null, name.abuchen.portfolio.model.AccountTransaction.Type.DEPOSIT)); //$NON-NLS-1$
        source.addAccount(account);
        portfolios.importClient(workspace.id(), source);
        taxonomies.ensureStandardTaxonomies(workspace.id());

        var assetClass = database.selectFrom(TAXONOMIES).where(TAXONOMIES.WORKSPACE_ID.eq(workspace.id()))
                        .and(TAXONOMIES.MANAGED_KEY.eq(AutomaticTaxonomy.ASSET_CLASS.key)).fetchSingle();
        database.update(CLASSIFICATIONS).set(CLASSIFICATIONS.WEIGHT_SCALED, Classification.ONE_HUNDRED_PERCENT)
                        .where(CLASSIFICATIONS.TAXONOMY_ID.eq(assetClass.getId()))
                        .and(CLASSIFICATIONS.PP_EXTERNAL_ID.eq(AutomaticTaxonomy.ASSET_CLASS.externalId() + ":cash")) //$NON-NLS-1$
                        .execute();

        // The deterministic assignment is intentionally absent from persistence.
        assertThat(database.selectFrom(CLASSIFICATION_ASSIGNMENTS)
                        .where(CLASSIFICATION_ASSIGNMENTS.WORKSPACE_ID.eq(workspace.id()))
                        .and(CLASSIFICATION_ASSIGNMENTS.ACCOUNT_ID.isNotNull()).fetch()).isEmpty();

        Client restored = reconstruction.reconstructCurrent(workspace.id()).client();
        Taxonomy taxonomy = restored.getTaxonomies().stream()
                        .filter(value -> AutomaticTaxonomy.ASSET_CLASS.externalId().equals(value.getId()))
                        .findFirst().orElseThrow();
        Classification cash = taxonomy.getClassificationById(AutomaticTaxonomy.ASSET_CLASS.externalId() + ":cash"); //$NON-NLS-1$
        assertThat(cash.getAssignments()).singleElement().satisfies(assignment -> {
            assertThat(assignment.getInvestmentVehicle()).isEqualTo(restored.getAccounts().getFirst());
            assertThat(assignment.getWeight()).isEqualTo(Classification.ONE_HUNDRED_PERCENT);
            assertThat(assignment.getData(ClassificationMetadata.SOURCE_TYPE)).isEqualTo("AUTO"); //$NON-NLS-1$
        });

        var service = new TaxonomyService(restored,
                        new name.abuchen.portfolio.money.ExchangeRateProviderFactory(restored));
        var detail = service.getTaxonomy(taxonomy.getId());
        var cashNode = detail.root().children().stream().filter(node -> node.id().equals(cash.getId()))
                        .findFirst().orElseThrow();
        assertThat(cashNode.currentValue().amount()).isEqualByComparingTo("123.45"); //$NON-NLS-1$
        assertThat(detail.classifiedValue().amount()).isEqualByComparingTo("123.45"); //$NON-NLS-1$
        assertThat(detail.unassignedValue().amount()).isZero();

        restored.getTaxonomies().stream().filter(value -> !value.equals(taxonomy))
                        .filter(value -> AutomaticTaxonomy.SOURCE.equals(value.getSource())).forEach(value -> {
                            assertThat(value.getAllClassifications().stream().flatMap(node -> node.getAssignments().stream())
                                            .map(Assignment::getInvestmentVehicle)).doesNotContain(restored.getAccounts().getFirst());
                            assertThat(service.getTaxonomy(value.getId()).unassignedValue().amount())
                                            .isEqualByComparingTo("123.45"); //$NON-NLS-1$
                        });

        var preview = service.rebalancePreview(taxonomy.getId(), new ApiDtos.RebalancePreviewRequest(
                        new ApiDtos.MoneyValue(new BigDecimal("10"), "EUR"), ApiDtos.RebalanceMode.INVEST_NEW_MONEY)); //$NON-NLS-1$ //$NON-NLS-2$
        assertThat(preview.currentTotalValue().amount()).isEqualByComparingTo("123.45"); //$NON-NLS-1$
        assertThat(preview.optimization().classifications()).anySatisfy(projection -> {
            assertThat(projection.id()).isEqualTo(cash.getId());
            assertThat(projection.actualBefore().amount()).isEqualByComparingTo("123.45"); //$NON-NLS-1$
        });
    }

    @Test
    void createsStandardsPreviewsAppliesAndProtectsManualOverrideAcrossRefreshAndExport()
                    throws Exception
    {
        UUID userId = user();
        Workspace workspace = workspaces.createDatabase(userId, "Automatic", "EUR"); //$NON-NLS-1$ //$NON-NLS-2$
        Client client = new Client();
        client.setBaseCurrency("EUR"); //$NON-NLS-1$
        Security security = new Security();
        security.setName("NVIDIA"); //$NON-NLS-1$
        security.setCurrencyCode("USD"); //$NON-NLS-1$
        security.setIsin("US67066G1040"); //$NON-NLS-1$
        security.setTickerSymbol("NVD.DE"); //$NON-NLS-1$
        client.addSecurity(security);
        portfolios.importClient(workspace.id(), client);
        taxonomies.ensureStandardTaxonomies(workspace.id());
        classifications.ensureEligibility(workspace.id());

        assertThat(database.fetchCount(name.abuchen.portfolio.headless.db.tables.Taxonomies.TAXONOMIES,
                        name.abuchen.portfolio.headless.db.tables.Taxonomies.TAXONOMIES.WORKSPACE_ID.eq(workspace.id())))
                                        .isEqualTo(4);
        UUID securityId = database.select(name.abuchen.portfolio.headless.db.tables.Securities.SECURITIES.ID)
                        .from(name.abuchen.portfolio.headless.db.tables.Securities.SECURITIES).fetchSingle().value1();
        UUID externalSecurityId = UUID.fromString(security.getUUID());
        var candidate = classifications.candidates(workspace.id(), securityId, OffsetDateTime.now().plusDays(1), true).getFirst();
        var first = normalized("United States", "Information Technology"); //$NON-NLS-1$ //$NON-NLS-2$
        classifications.storeSnapshot(candidate, first.snapshot, first.normalized, false);
        assertThat(classifications.details(workspace.id(), securityId).taxonomies())
                        .allMatch(value -> "PROPOSED".equals(value.status())); //$NON-NLS-1$
        classifications.applyProposals(workspace.id(), securityId);
        assertThat(classifications.details(workspace.id(), securityId).taxonomies())
                        .allMatch(value -> "AUTO".equals(value.mode()) && !value.assignments().isEmpty()); //$NON-NLS-1$
        assertThat(database.select(SECURITY_CLASSIFICATION_STATES.NORMALIZATION_VERSION,
                        SECURITY_CLASSIFICATION_STATES.PROVIDER_QUALITY, SECURITY_CLASSIFICATION_STATES.EXPOSURE_BASIS)
                        .from(SECURITY_CLASSIFICATION_STATES).where(SECURITY_CLASSIFICATION_STATES.SECURITY_ID.eq(securityId)))
                                        .allSatisfy(row -> {
                                            assertThat(row.value1()).isEqualTo(ClassificationNormalization.VERSION);
                                            assertThat(row.value2()).isEqualTo("GENERAL_MARKET_METADATA"); //$NON-NLS-1$
                                            assertThat(row.value3()).isEqualTo("GENERAL_METADATA"); //$NON-NLS-1$
                                        });
        assertThat(classifications.details(workspace.id(), externalSecurityId).securityId()).isEqualTo(securityId);
        assertThat(classifications.candidates(workspace.id(), securityId, OffsetDateTime.now().minusDays(7), false))
                        .as("fresh provider data must not be fetched by the scheduler") //$NON-NLS-1$
                        .isEmpty();
        database.update(SECURITY_CLASSIFICATION_STATES).set(SECURITY_CLASSIFICATION_STATES.NORMALIZATION_VERSION, 0)
                        .where(SECURITY_CLASSIFICATION_STATES.SECURITY_ID.eq(securityId))
                        .and(SECURITY_CLASSIFICATION_STATES.MANAGEMENT_MODE.eq("AUTO")).execute(); //$NON-NLS-1$
        assertThat(classifications.candidates(workspace.id(), securityId, OffsetDateTime.now().minusDays(7), false))
                        .as("a changed normalization version makes AUTO data stale") //$NON-NLS-1$
                        .isNotEmpty();

        var beforeFailure = classifications.details(workspace.id(), securityId).taxonomies().stream()
                        .filter(value -> value.taxonomyKey().equals(AutomaticTaxonomy.COUNTRY.key)).findFirst()
                        .orElseThrow().assignments();
        classifications.recordFailure(classifications.candidates(workspace.id(), securityId,
                        OffsetDateTime.now().plusDays(8), false).getFirst(), "FAILED", "temporary provider error"); //$NON-NLS-1$ //$NON-NLS-2$
        assertThat(classifications.details(workspace.id(), securityId).taxonomies().stream()
                        .filter(value -> value.taxonomyKey().equals(AutomaticTaxonomy.COUNTRY.key)).findFirst()
                        .orElseThrow().assignments()).as("provider failure must preserve last successful assignments") //$NON-NLS-1$
                        .isEqualTo(beforeFailure);

        classifications.setManual(workspace.id(), securityId, AutomaticTaxonomy.SECTOR.key,
                        new ManualClassificationRequest("MANUAL", List.of(new ManualWeight("Industrials", new BigDecimal("100"))))); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        var current = classifications.candidates(workspace.id(), securityId, OffsetDateTime.now().plusDays(8), false).getFirst();
        var refreshed = normalized("Canada", "Technology"); //$NON-NLS-1$ //$NON-NLS-2$
        classifications.storeSnapshot(current, refreshed.snapshot, refreshed.normalized, true);
        var afterRefresh = classifications.details(workspace.id(), securityId);
        assertThat(afterRefresh.taxonomies().stream().filter(value -> value.taxonomyKey().equals(AutomaticTaxonomy.SECTOR.key))
                        .findFirst().orElseThrow().assignments()).extracting(value -> value.name()).containsExactly("Industrials"); //$NON-NLS-1$
        assertThat(afterRefresh.taxonomies().stream().filter(value -> value.taxonomyKey().equals(AutomaticTaxonomy.COUNTRY.key))
                        .findFirst().orElseThrow().assignments()).extracting(value -> value.name()).containsExactly("Canada"); //$NON-NLS-1$

        classifications.setManual(workspace.id(), securityId, AutomaticTaxonomy.SECTOR.key,
                        new ManualClassificationRequest("AUTO", List.of())); //$NON-NLS-1$
        classifications.storeSnapshot(classifications.candidates(workspace.id(), securityId,
                        OffsetDateTime.now().plusDays(8), true).getFirst(), refreshed.snapshot, refreshed.normalized, true);
        assertThat(classifications.details(workspace.id(), securityId).taxonomies().stream()
                        .filter(value -> value.taxonomyKey().equals(AutomaticTaxonomy.SECTOR.key)).findFirst().orElseThrow()
                        .assignments()).extracting(value -> value.name()).containsExactly("Information Technology"); //$NON-NLS-1$

        Client reconstructed = reconstruction.reconstruct(workspace.id(), 1L);
        var expectedTaxonomySignature = taxonomySignature(reconstructed);
        var exported = exports.export("Automatic", reconstructed); //$NON-NLS-1$
        java.nio.file.Path file = java.nio.file.Files.createTempFile("automatic-classification-", ".xml"); //$NON-NLS-1$ //$NON-NLS-2$
        try
        {
            java.nio.file.Files.write(file, exported.content());
            Client reloaded = name.abuchen.portfolio.model.ClientFactory.load(file.toFile(), null,
                            new org.eclipse.core.runtime.NullProgressMonitor());
            assertThat(taxonomySignature(reloaded)).isEqualTo(expectedTaxonomySignature);
            assertThat(reloaded.getTaxonomies()).hasSize(4);
            assertThat(reloaded.getTaxonomies().stream().flatMap(value -> value.getAllClassifications().stream())
                            .flatMap(value -> value.getAssignments().stream()).count()).isEqualTo(4);
            assertThat(reloaded.getTaxonomies()).extracting(Taxonomy::getId)
                            .contains(AutomaticTaxonomy.COUNTRY.externalId(), AutomaticTaxonomy.SECTOR.externalId());

            Taxonomy edited = reloaded.getTaxonomies().stream()
                            .filter(value -> AutomaticTaxonomy.SECTOR.externalId().equals(value.getId())).findFirst().orElseThrow();
            edited.setName("Edited Sector"); //$NON-NLS-1$
            var assigned = edited.getAllClassifications().stream().filter(value -> !value.getAssignments().isEmpty())
                            .findFirst().orElseThrow();
            var moved = assigned.getAssignments().getFirst();
            assigned.removeAssignment(moved);
            var industrials = edited.getAllClassifications().stream().filter(value -> "Industrials".equals(value.getName())) //$NON-NLS-1$
                            .findFirst().orElseThrow();
            industrials.addAssignment(new Assignment(moved.getInvestmentVehicle(), moved.getWeight()));

            Workspace reimported = workspaces.createDatabase(userId, "Reimported", "EUR"); //$NON-NLS-1$ //$NON-NLS-2$
            portfolios.importClient(reimported.id(), reloaded);
            taxonomies.ensureStandardTaxonomies(reimported.id());
            classifications.ensureEligibility(reimported.id());
            assertThat(database.selectFrom(TAXONOMIES).where(TAXONOMIES.WORKSPACE_ID.eq(reimported.id()))
                            .and(TAXONOMIES.MANAGED_KEY.eq(AutomaticTaxonomy.SECTOR.key))).singleElement()
                                            .satisfies(row -> assertThat(row.getName()).isEqualTo("Edited Sector")); //$NON-NLS-1$
            assertThat(database.selectFrom(CLASSIFICATION_ASSIGNMENTS)
                            .where(CLASSIFICATION_ASSIGNMENTS.WORKSPACE_ID.eq(reimported.id())))
                                            .allSatisfy(row -> assertThat(row.getSourceType()).isEqualTo("MANUAL")); //$NON-NLS-1$
            UUID reimportedSecurity = database.select(name.abuchen.portfolio.headless.db.tables.Securities.SECURITIES.ID)
                            .from(name.abuchen.portfolio.headless.db.tables.Securities.SECURITIES)
                            .where(name.abuchen.portfolio.headless.db.tables.Securities.SECURITIES.WORKSPACE_ID.eq(reimported.id()))
                            .fetchSingle(name.abuchen.portfolio.headless.db.tables.Securities.SECURITIES.ID);
            assertThat(classifications.candidates(reimported.id(), reimportedSecurity,
                            OffsetDateTime.now().plusDays(30), true)).singleElement()
                                            .satisfies(value -> assertThat(value.manualOnly()).isTrue());
        }
        finally { java.nio.file.Files.deleteIfExists(file); }
    }

    @Test
    void keepsImportedClassificationManualAndCreatesDistinctManagedTaxonomies()
    {
        UUID userId = user();
        Workspace workspace = workspaces.createDatabase(userId, "Imported taxonomy", "EUR"); //$NON-NLS-1$ //$NON-NLS-2$
        Client client = new Client();
        Security security = new Security("Existing stock", "US0378331005", "AAPL", null); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        security.setCurrencyCode("USD"); //$NON-NLS-1$
        client.addSecurity(security);
        Taxonomy imported = new Taxonomy("Country"); //$NON-NLS-1$
        Classification root = new Classification(null, UUID.randomUUID().toString(), "Country"); //$NON-NLS-1$
        imported.setRootNode(root);
        Classification equity = new Classification(root, UUID.randomUUID().toString(), "Aktien"); //$NON-NLS-1$
        root.addChild(equity);
        equity.addAssignment(new Assignment(security));
        client.addTaxonomy(imported);

        portfolios.importClient(workspace.id(), client);
        taxonomies.ensureStandardTaxonomies(workspace.id());
        classifications.ensureEligibility(workspace.id());

        var taxonomyRows = database.selectFrom(name.abuchen.portfolio.headless.db.tables.Taxonomies.TAXONOMIES)
                        .where(name.abuchen.portfolio.headless.db.tables.Taxonomies.TAXONOMIES.WORKSPACE_ID.eq(workspace.id())).fetch();
        assertThat(taxonomyRows).hasSize(5);
        assertThat(taxonomyRows.stream().filter(row -> row.getManagedKey() != null)).hasSize(4);
        assertThat(taxonomyRows.stream().filter(row -> "AUTO_ASSET_CLASS".equals(row.getManagedKey())).findFirst() //$NON-NLS-1$
                        .orElseThrow().getName()).isEqualTo("Asset Class"); //$NON-NLS-1$
        assertThat(database.selectFrom(name.abuchen.portfolio.headless.db.tables.ClassificationAssignments.CLASSIFICATION_ASSIGNMENTS)
                        .where(name.abuchen.portfolio.headless.db.tables.ClassificationAssignments.CLASSIFICATION_ASSIGNMENTS.WORKSPACE_ID.eq(workspace.id()))
                                        .fetch()).singleElement().satisfies(row -> assertThat(row.getSourceType()).isEqualTo("MANUAL")); //$NON-NLS-1$
    }

    @Test
    void workspaceRefreshIncludesOnlyCurrentNonZeroHoldingsAndPreservesClosedClassifications()
    {
        UUID userId = user();
        Workspace workspace = workspaces.createDatabase(userId, "Current holdings", "EUR"); //$NON-NLS-1$ //$NON-NLS-2$
        Client client = new Client();
        client.setBaseCurrency("EUR"); //$NON-NLS-1$
        Account account = new Account("Cash"); //$NON-NLS-1$
        account.setCurrencyCode("EUR"); //$NON-NLS-1$
        client.addAccount(account);
        Portfolio portfolio = new Portfolio("Broker"); //$NON-NLS-1$
        portfolio.setReferenceAccount(account);
        client.addPortfolio(portfolio);

        Security held = addSecurity(client, "Held", "US0378331005"); //$NON-NLS-1$ //$NON-NLS-2$
        Security closed = addSecurity(client, "Closed", "LU1781541179"); //$NON-NLS-1$ //$NON-NLS-2$
        Security shortPosition = addSecurity(client, "Short", "US67066G1040"); //$NON-NLS-1$ //$NON-NLS-2$
        Security future = addSecurity(client, "Future", "US5949181045"); //$NON-NLS-1$ //$NON-NLS-2$
        addTransaction(portfolio, held, PortfolioTransaction.Type.DELIVERY_INBOUND, 2);
        addTransaction(portfolio, closed, PortfolioTransaction.Type.DELIVERY_INBOUND, 1);
        addTransaction(portfolio, closed, PortfolioTransaction.Type.DELIVERY_OUTBOUND, 1);
        addTransaction(portfolio, shortPosition, PortfolioTransaction.Type.DELIVERY_OUTBOUND, 1);
        addTransaction(portfolio, future, PortfolioTransaction.Type.DELIVERY_INBOUND, 1,
                        LocalDate.now(ZoneOffset.UTC).plusDays(30).atStartOfDay());

        portfolios.importClient(workspace.id(), client);
        taxonomies.ensureStandardTaxonomies(workspace.id());

        assertThat(classifications.candidates(workspace.id(), null, OffsetDateTime.now().plusDays(1), true))
                        .extracting(candidate -> candidate.security().name()).containsExactlyInAnyOrder("Held", "Short"); //$NON-NLS-1$ //$NON-NLS-2$

        UUID closedExternalId = UUID.fromString(closed.getUUID());
        var closedCandidate = classifications
                        .candidates(workspace.id(), closedExternalId, OffsetDateTime.now().plusDays(1), true).getFirst();
        var result = normalized("United States", "Information Technology"); //$NON-NLS-1$ //$NON-NLS-2$
        classifications.storeSnapshot(closedCandidate, result.snapshot, result.normalized, true);

        assertThat(classifications.candidates(workspace.id(), null, OffsetDateTime.now().plusDays(1), true))
                        .extracting(candidate -> candidate.security().name()).doesNotContain("Closed"); //$NON-NLS-1$
        assertThat(classifications.details(workspace.id(), closedExternalId).taxonomies())
                        .allMatch(taxonomy -> !taxonomy.assignments().isEmpty());

        var heldCandidate = classifications.candidates(workspace.id(), UUID.fromString(held.getUUID()),
                        OffsetDateTime.now().plusDays(1), true).getFirst();
        classifications.storeSnapshot(heldCandidate, result.snapshot, result.normalized, true);
        var coverage = classifications.coverage(workspace.id());
        assertThat(coverage.heldSecurities()).isEqualTo(2);
        assertThat(coverage.dimensions()).allSatisfy(dimension -> {
            assertThat(dimension.held()).isEqualTo(2);
            assertThat(dimension.classified()).isEqualTo(1);
        });
        assertThat(coverage.providers()).containsEntry("TEST", 1); //$NON-NLS-1$
    }

    @ParameterizedTest
    @ValueSource(strings = { "openai", "mistral" })
    @SuppressWarnings("nls")
    void confirmsOnlyGroundedResearchForEligibleDimensionsAndReconstructsThePortfolio(String protocol) throws Exception
    {
        UUID owner = user();
        Workspace workspace = workspaces.createDatabase(owner, "AI classification research", "EUR");
        Client client = new Client();
        client.setBaseCurrency("EUR");
        Security security = addSecurity(client, "Example Fund", "IE00B3RBWM25");
        security.setTickerSymbol("EXAMPLE");
        portfolios.importClient(workspace.id(), client);
        taxonomies.ensureStandardTaxonomies(workspace.id());

        UUID securityId = UUID.fromString(security.getUUID());
        var candidate = classifications.candidates(workspace.id(), securityId, OffsetDateTime.now(), true).getFirst();
        var regular = normalized("Germany", "Information Technology");
        classifications.storeSnapshot(candidate, regular.snapshot,
                        new ClassificationNormalization.Normalized(Map.of(AutomaticTaxonomy.SECTOR,
                                        regular.normalized.assignments().get(AutomaticTaxonomy.SECTOR)), Map.of()), true);
        var provider = mock(ClassificationResearchProvider.class);
        var parser = new ClassificationResearchProvider(new ObjectMapper(), true, "test-key", "test-model", protocol);
        var recipient = parser.recipient();
        var identifiers = Map.of("isin", "IE00B3RBWM25");
        var answer = ClassificationResearchProviderTest.fundAnswer();
        var factsheet = "https://issuer.example/factsheet";
        var response = "mistral".equals(protocol) ? ClassificationResearchProviderTest.mistralEnvelope(answer, factsheet, true)
                        : ClassificationResearchProviderTest.envelope(answer, factsheet, true);
        when(provider.enabled()).thenReturn(true);
        when(provider.recipient()).thenReturn(recipient);
        when(provider.research(identifiers)).thenReturn(parser.parseResponse(response, identifiers));
        var clock = mock(Clock.class);
        when(clock.instant()).thenReturn(Instant.parse("2026-08-03T08:00:00Z"));
        var research = new ClassificationResearchService(classifications, provider, clock);
        var details = classifications.details(workspace.id(), securityId);
        var disclosure = research.withDisclosure(workspace.id(), details).aiResearch();
        assertThat(disclosure).isEqualTo(new ResearchDisclosure(recipient, identifiers));

        var preview = research.preview(owner, workspace.id(), securityId, disclosure, null);
        assertThat(preview.dimensions()).extracting(dimension -> dimension.taxonomyKey())
                        .containsExactly("AUTO_ASSET_CLASS", "AUTO_COUNTRY", "AUTO_REGION");
        assertThat(preview.dimensions()).filteredOn(dimension -> dimension.taxonomyKey().equals("AUTO_COUNTRY"))
                        .singleElement().satisfies(dimension -> assertThat(dimension.unclassifiedWeight()).isEqualByComparingTo("32.5"));
        assertThat(classifications.details(workspace.id(), securityId)).isEqualTo(details);
        assertThatThrownBy(() -> research.apply(UUID.randomUUID(), workspace.id(), securityId, preview.token()))
                        .isInstanceOfSatisfying(ClassificationResearchService.RequestError.class,
                                        error -> assertThat(error.getStatusCode()).isEqualTo(HttpStatus.CONFLICT));

        classifications.setManual(workspace.id(), securityId, AutomaticTaxonomy.ASSET_CLASS.key,
                        new ManualClassificationRequest("MANUAL", List.of(new ManualWeight("Equity", new BigDecimal("100")))));
        assertThatThrownBy(() -> research.apply(owner, workspace.id(), securityId, preview.token()))
                        .isInstanceOfSatisfying(ClassificationResearchService.RequestError.class,
                                        error -> assertThat(error.getStatusCode()).isEqualTo(HttpStatus.CONFLICT));
        assertThat(classifications.details(workspace.id(), securityId).taxonomies())
                        .filteredOn(dimension -> dimension.taxonomyKey().equals("AUTO_COUNTRY"))
                        .singleElement().satisfies(dimension -> assertThat(dimension.assignments()).isEmpty());

        var expiring = research.preview(owner, workspace.id(), securityId, disclosure, null);
        when(clock.instant()).thenReturn(Instant.parse("2026-08-03T08:15:00Z"));
        assertThatThrownBy(() -> research.apply(owner, workspace.id(), securityId, expiring.token()))
                        .isInstanceOfSatisfying(ClassificationResearchService.RequestError.class,
                                        error -> assertThat(error.getStatusCode()).isEqualTo(HttpStatus.CONFLICT));

        var refreshed = research.preview(owner, workspace.id(), securityId, disclosure, null);
        research.apply(owner, workspace.id(), securityId, refreshed.token());
        Client restored = reconstruction.reconstructCurrent(workspace.id()).client();
        var country = restored.getTaxonomies().stream().filter(taxonomy -> taxonomy.getId().equals(AutomaticTaxonomy.COUNTRY.externalId()))
                        .findFirst().orElseThrow();
        var us = country.getAllClassifications().stream().filter(node -> "United States".equals(node.getName())).findFirst().orElseThrow();
        assertThat(us.getAssignments()).singleElement().satisfies(assignment -> {
            assertThat(assignment.getInvestmentVehicle().getUUID()).isEqualTo(security.getUUID());
            assertThat(assignment.getWeight()).isEqualTo(6200);
            assertThat(assignment.getData(ClassificationMetadata.PROVIDER)).isEqualTo(ClassificationResearchProvider.PROVIDER);
        });

        String sector = AutomaticTaxonomy.SECTOR.key;
        var before = classifications.details(workspace.id(), securityId);
        var replacement = research.preview(owner, workspace.id(), securityId, disclosure, sector);
        assertThat(replacement.dimensions()).singleElement().satisfies(dimension -> {
            assertThat(dimension.taxonomyKey()).isEqualTo(sector);
            assertThat(dimension.previousAssignments()).extracting(assignment -> assignment.name())
                            .containsExactly("Information Technology");
        });
        assertThat(classifications.details(workspace.id(), securityId)).isEqualTo(before);

        var newer = normalized("Germany", "Industrials");
        classifications.storeSnapshot(candidate, newer.snapshot, new ClassificationNormalization.Normalized(
                        Map.of(AutomaticTaxonomy.SECTOR, newer.normalized.assignments().get(AutomaticTaxonomy.SECTOR)), Map.of()), true);
        assertThatThrownBy(() -> research.apply(owner, workspace.id(), securityId, replacement.token()))
                        .isInstanceOfSatisfying(ClassificationResearchService.RequestError.class,
                                        error -> assertThat(error.getStatusCode()).isEqualTo(HttpStatus.CONFLICT));

        var renewed = research.preview(owner, workspace.id(), securityId, disclosure, sector);
        var result = research.apply(owner, workspace.id(), securityId, renewed.token());
        assertThat(result.taxonomies().stream().filter(taxonomy -> !taxonomy.taxonomyKey().equals(sector)).toList())
                        .isEqualTo(before.taxonomies().stream().filter(taxonomy -> !taxonomy.taxonomyKey().equals(sector)).toList());
        assertThat(result.taxonomies()).filteredOn(taxonomy -> taxonomy.taxonomyKey().equals(sector)).singleElement()
                        .satisfies(taxonomy -> {
                            assertThat(taxonomy.mode()).isEqualTo("MANUAL");
                            assertThat(taxonomy.provider()).isEqualTo(ClassificationResearchProvider.PROVIDER);
                            assertThat(taxonomy.assignments()).singleElement().satisfies(assignment -> {
                                assertThat(assignment.name()).isEqualTo("Information Technology");
                                assertThat(assignment.weight()).isEqualByComparingTo("22.31");
                            });
                        });
        classifications.storeSnapshot(candidate, newer.snapshot, new ClassificationNormalization.Normalized(
                        Map.of(AutomaticTaxonomy.SECTOR, newer.normalized.assignments().get(AutomaticTaxonomy.SECTOR)), Map.of()), true);
        assertThat(classifications.details(workspace.id(), securityId).taxonomies()).isEqualTo(result.taxonomies());

        var reconstructed = reconstruction.reconstructCurrent(workspace.id()).client();
        var file = java.nio.file.Files.createTempFile("ai-classification-replacement-", ".xml");
        try
        {
            java.nio.file.Files.write(file, exports.export("AI replacement", reconstructed).content());
            var reloaded = name.abuchen.portfolio.model.ClientFactory.load(file.toFile(), null,
                            new org.eclipse.core.runtime.NullProgressMonitor());
            assertThat(taxonomySignature(reloaded)).isEqualTo(taxonomySignature(reconstructed));
            var reimported = workspaces.createDatabase(owner, "AI research reimport", "EUR");
            portfolios.importClient(reimported.id(), reloaded);
            assertThat(taxonomySignature(reconstruction.reconstructCurrent(reimported.id()).client()))
                            .isEqualTo(taxonomySignature(reloaded));
        }
        finally
        {
            java.nio.file.Files.deleteIfExists(file);
        }
    }

    private static Security addSecurity(Client client, String name, String isin)
    {
        Security security = new Security(name, isin, null, null);
        security.setCurrencyCode("EUR"); //$NON-NLS-1$
        client.addSecurity(security);
        return security;
    }

    private static void addTransaction(Portfolio portfolio, Security security, PortfolioTransaction.Type type,
                    double shares)
    {
        addTransaction(portfolio, security, type, shares, LocalDateTime.of(2026, 8, 1, 12, 0));
    }

    private static void addTransaction(Portfolio portfolio, Security security, PortfolioTransaction.Type type,
                    double shares, LocalDateTime date)
    {
        portfolio.addTransaction(new PortfolioTransaction(date, "EUR", //$NON-NLS-1$
                        Values.Amount.factorize(100), security, Values.Share.factorize(shares), type, 0, 0));
    }

    @Test
    void vanguardWeightedRefreshReplacesExactlyOneDimensionAndNeverMixesImportedManualRows() throws Exception
    {
        Workspace workspace = workspaces.createDatabase(user(), "Vanguard regression", "EUR");
        Client client = new Client(); client.setBaseCurrency("EUR");
        Security security = new Security("Synthetic Equity Fund", "EUR");
        security.setIsin(VanguardAllocationRegressionTest.TEST_ISIN); security.setTickerSymbol("SYNTH.DE"); client.addSecurity(security);
        Taxonomy imported = new Taxonomy("Regionen");
        var root = new Classification(null, "imported-regions", "Regionen");
        imported.setRootNode(root); root.addAssignment(new Assignment(security, 9200)); client.addTaxonomy(imported);
        portfolios.importClient(workspace.id(), client);
        taxonomies.ensureStandardTaxonomies(workspace.id()); classifications.ensureEligibility(workspace.id());
        var candidate = classifications.candidates(workspace.id(), UUID.fromString(security.getUUID()), OffsetDateTime.now(), true).getFirst();
        var snapshot = VanguardAllocationRegressionTest.snapshot();
        var normalized = new ClassificationNormalization().normalize(snapshot);
        var regionOnly = new ClassificationNormalization.Normalized(Map.of(AutomaticTaxonomy.REGION,
                        normalized.assignments().get(AutomaticTaxonomy.REGION)), Map.of());
        classifications.storeSnapshot(candidate, snapshot, regionOnly, true);
        var first = classifications.details(workspace.id(), candidate.security().id()).taxonomies().stream()
                        .filter(t -> t.taxonomyKey().equals(AutomaticTaxonomy.REGION.key)).findFirst().orElseThrow().assignments();
        for (int i = 0; i < 3; i++) classifications.storeSnapshot(candidate, snapshot, regionOnly, true);
        var again = classifications.details(workspace.id(), candidate.security().id()).taxonomies().stream()
                        .filter(t -> t.taxonomyKey().equals(AutomaticTaxonomy.REGION.key)).findFirst().orElseThrow().assignments();
        assertThat(again).extracting(a -> a.name() + "=" + a.weight()).containsExactlyElementsOf(
                        first.stream().map(a -> a.name() + "=" + a.weight()).toList());
        var reconstructed = reconstruction.reconstructCurrent(workspace.id()).client();
        var originalTaxonomy = reconstructed.getTaxonomies().stream().filter(t -> t.getId().equals(imported.getId())).findFirst().orElseThrow();
        assertThat(originalTaxonomy.getRoot().getAssignments()).singleElement().satisfies(a -> assertThat(a.getWeight()).isEqualTo(9200));
        var managed = reconstructed.getTaxonomies().stream().filter(t -> t.getId().equals(AutomaticTaxonomy.REGION.externalId())).findFirst().orElseThrow();
        assertThat(managed.getAllClassifications().stream().flatMap(c -> c.getAssignments().stream()).mapToInt(Assignment::getWeight).sum()).isEqualTo(10000);
        assertThat(managed.getAllClassifications().stream().flatMap(c -> c.getAssignments().stream()).count()).isEqualTo(first.size());
        // Refresh removes old AUTO regions instead of leaving stale exposure.
        var replacement = new ClassificationNormalization.Normalized(Map.of(AutomaticTaxonomy.REGION, Map.of("Europe", 10000)), Map.of());
        classifications.storeSnapshot(candidate, snapshot, replacement, true);
        assertThat(classifications.details(workspace.id(), candidate.security().id()).taxonomies().stream()
                        .filter(t -> t.taxonomyKey().equals(AutomaticTaxonomy.REGION.key)).findFirst().orElseThrow().assignments())
                        .singleElement().satisfies(a -> assertThat(a.name()).isEqualTo("Europe"));
        var invalid = new ClassificationNormalization.Normalized(Map.of(AutomaticTaxonomy.REGION, Map.of("Europe", 5000, "Asia Pacific", 5001)), Map.of());
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> classifications.storeSnapshot(candidate, snapshot, invalid, true))
                        .hasMessageContaining("Invalid or outdated");
        assertThat(classifications.details(workspace.id(), candidate.security().id()).taxonomies().stream()
                        .filter(t -> t.taxonomyKey().equals(AutomaticTaxonomy.REGION.key)).findFirst().orElseThrow().assignments())
                        .singleElement().satisfies(a -> assertThat(a.name()).isEqualTo("Europe"));
    }

    @Test
    void explicitRefreshRepairsPreviouslyPersistedOverflowingAutoRegionRows() throws Exception
    {
        Workspace workspace = workspaces.createDatabase(user(), "Vanguard overflow repair", "EUR");
        Client client = new Client(); client.setBaseCurrency("EUR");
        Security security = new Security("Synthetic Equity Fund", "EUR");
        security.setIsin(VanguardAllocationRegressionTest.TEST_ISIN); security.setTickerSymbol("SYNTH.DE"); client.addSecurity(security);
        portfolios.importClient(workspace.id(), client);
        taxonomies.ensureStandardTaxonomies(workspace.id()); classifications.ensureEligibility(workspace.id());

        UUID securityId = database.select(name.abuchen.portfolio.headless.db.tables.Securities.SECURITIES.ID)
                        .from(name.abuchen.portfolio.headless.db.tables.Securities.SECURITIES)
                        .where(name.abuchen.portfolio.headless.db.tables.Securities.SECURITIES.WORKSPACE_ID.eq(workspace.id()))
                        .fetchSingle().value1();
        var candidate = classifications.candidates(workspace.id(), securityId, OffsetDateTime.now(), true).getFirst();
        UUID regionTaxonomy = database.select(TAXONOMIES.ID).from(TAXONOMIES)
                        .where(TAXONOMIES.WORKSPACE_ID.eq(workspace.id()))
                        .and(TAXONOMIES.MANAGED_KEY.eq(AutomaticTaxonomy.REGION.key)).fetchSingle().value1();

        // Simulate the previously-persisted buggy state: AUTO Region rows
        // summing to 100.01% (the old provider Region normalization overflow).
        seedAutoAssignments(workspace.id(), regionTaxonomy, securityId, Map.of("North America", 4001, //$NON-NLS-1$
                        "Asia Pacific", 4500, "Europe", 1500)); //$NON-NLS-1$ //$NON-NLS-2$
        assertThat(regionAssignmentTotal(workspace.id(), securityId)).isEqualTo(10001);

        var snapshot = VanguardAllocationRegressionTest.snapshot();
        var normalized = new ClassificationNormalization().normalize(snapshot);
        var regionOnly = new ClassificationNormalization.Normalized(Map.of(AutomaticTaxonomy.REGION,
                        normalized.assignments().get(AutomaticTaxonomy.REGION)), Map.of());
        classifications.storeSnapshot(candidate, snapshot, regionOnly, true);

        assertThat(regionAssignmentTotal(workspace.id(), securityId)).isEqualTo(10000);
        assertThat(classifications.details(workspace.id(), securityId).taxonomies().stream()
                        .filter(t -> t.taxonomyKey().equals(AutomaticTaxonomy.REGION.key)).findFirst().orElseThrow()
                        .assignments()).extracting(a -> a.name() + "=" + a.weight()) //$NON-NLS-1$
                        .containsExactlyInAnyOrderElementsOf(normalized.assignments().get(AutomaticTaxonomy.REGION)
                                        .entrySet().stream()
                                        .map(e -> e.getKey() + "=" + BigDecimal.valueOf(e.getValue()).movePointLeft(2))
                                        .toList());
    }

    private void seedAutoAssignments(UUID workspaceId, UUID taxonomyId, UUID securityId, Map<String, Integer> weights)
    {
        int rank = 0;
        for (var entry : weights.entrySet())
        {
            UUID classificationId = taxonomies.ensureClassification(workspaceId, taxonomyId, AutomaticTaxonomy.REGION,
                            entry.getKey());
            database.insertInto(CLASSIFICATION_ASSIGNMENTS).set(CLASSIFICATION_ASSIGNMENTS.ID, UUID.randomUUID())
                            .set(CLASSIFICATION_ASSIGNMENTS.WORKSPACE_ID, workspaceId)
                            .set(CLASSIFICATION_ASSIGNMENTS.CLASSIFICATION_ID, classificationId)
                            .set(CLASSIFICATION_ASSIGNMENTS.TARGET_KIND, "SECURITY") //$NON-NLS-1$
                            .set(CLASSIFICATION_ASSIGNMENTS.SECURITY_ID, securityId)
                            .set(CLASSIFICATION_ASSIGNMENTS.WEIGHT_SCALED, entry.getValue())
                            .set(CLASSIFICATION_ASSIGNMENTS.RANK, rank)
                            .set(CLASSIFICATION_ASSIGNMENTS.PP_RANK, rank)
                            .set(CLASSIFICATION_ASSIGNMENTS.SOURCE_TYPE, "AUTO") //$NON-NLS-1$
                            .set(CLASSIFICATION_ASSIGNMENTS.PROVIDER, "VANGUARD") //$NON-NLS-1$
                            .set(CLASSIFICATION_ASSIGNMENTS.PROVIDER_KEY, "IE00B3RBWM25") //$NON-NLS-1$
                            .set(CLASSIFICATION_ASSIGNMENTS.PROVIDER_VERSION, "official-gpx-v1") //$NON-NLS-1$
                            .set(CLASSIFICATION_ASSIGNMENTS.NORMALIZATION_VERSION, 1).execute();
            rank++;
        }
    }

    private int regionAssignmentTotal(UUID workspaceId, UUID securityId)
    {
        return database.select(CLASSIFICATION_ASSIGNMENTS.WEIGHT_SCALED).from(CLASSIFICATION_ASSIGNMENTS)
                        .join(CLASSIFICATIONS).on(CLASSIFICATIONS.ID.eq(CLASSIFICATION_ASSIGNMENTS.CLASSIFICATION_ID))
                        .join(TAXONOMIES).on(TAXONOMIES.ID.eq(CLASSIFICATIONS.TAXONOMY_ID))
                        .where(CLASSIFICATION_ASSIGNMENTS.WORKSPACE_ID.eq(workspaceId))
                        .and(CLASSIFICATION_ASSIGNMENTS.SECURITY_ID.eq(securityId))
                        .and(TAXONOMIES.MANAGED_KEY.eq(AutomaticTaxonomy.REGION.key))
                        .fetch(CLASSIFICATION_ASSIGNMENTS.WEIGHT_SCALED).stream().mapToInt(Integer::intValue).sum();
    }

    @Test
    void zeroShareSellRoundTripsExactlyAndDoesNotClosePpHolding()
    {
        Workspace workspace = workspaces.createDatabase(user(), "Zero share source", "EUR");
        Client client = new Client(); client.setBaseCurrency("EUR");
        Security security = new Security("Unpriced source position", "EUR"); client.addSecurity(security);
        Portfolio portfolio = new Portfolio("Source"); client.addPortfolio(portfolio);
        Account account = new Account("Source cash"); account.setCurrencyCode("EUR"); client.addAccount(account);
        for (var type : List.of(PortfolioTransaction.Type.BUY, PortfolioTransaction.Type.SELL))
        {
            var entry = new name.abuchen.portfolio.model.BuySellEntry(type);
            entry.setSecurity(security); entry.setCurrencyCode("EUR"); entry.setAmount(10000);
            entry.setShares(type == PortfolioTransaction.Type.BUY ? Values.Share.factorize(200) : 0);
            entry.setDate(type == PortfolioTransaction.Type.BUY ? LocalDateTime.of(2025, 1, 1, 0, 0) : LocalDateTime.of(2025, 2, 1, 0, 0));
            entry.setPortfolio(portfolio); entry.setAccount(account); entry.insert();
        }
        portfolios.importClient(workspace.id(), client);
        Client restored = reconstruction.reconstructCurrent(workspace.id()).client();
        assertThat(restored.getPortfolios().getFirst().getTransactions()).extracting(PortfolioTransaction::getShares)
                        .containsExactly(Values.Share.factorize(200), 0L);
        for (Client value : List.of(client, restored))
        {
            var snapshot = name.abuchen.portfolio.snapshot.ClientSnapshot.create(value,
                            new name.abuchen.portfolio.money.CurrencyConverterImpl(new name.abuchen.portfolio.money.ExchangeRateProviderFactory(value), "EUR"), LocalDate.now());
            assertThat(snapshot.getPositionsByVehicle().get(value.getSecurities().getFirst()).getPosition().getShares())
                            .isEqualTo(Values.Share.factorize(200));
        }
    }

    private Snapshot normalized(String country, String sector)
    {
        var snapshot = new ClassificationSnapshot("TEST", "NVD.DE", "v1", LocalDate.of(2026, 8, 13), "Equity", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
                        Map.of(country, new BigDecimal("100")), Map.of(sector, new BigDecimal("100")), null, Map.of()); //$NON-NLS-1$ //$NON-NLS-2$
        return new Snapshot(snapshot, new ClassificationNormalization().normalize(snapshot));
    }

    private static List<String> taxonomySignature(Client client)
    {
        List<String> answer = new java.util.ArrayList<>();
        for (Taxonomy taxonomy : client.getTaxonomies())
        {
            answer.add("T|" + taxonomy.getId() + "|" + taxonomy.getSource() + "|" + taxonomy.getName()); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            for (Classification classification : taxonomy.getAllClassifications())
            {
                answer.add("C|" + classification.getId() + "|" //$NON-NLS-1$ //$NON-NLS-2$
                                + (classification.getParent() == null ? "" : classification.getParent().getId()) + "|" //$NON-NLS-1$ //$NON-NLS-2$
                                + classification.getName() + "|" + classification.getWeight()); //$NON-NLS-1$
                for (Assignment assignment : classification.getAssignments())
                    answer.add("A|" + classification.getId() + "|" //$NON-NLS-1$ //$NON-NLS-2$
                                    + assignment.getInvestmentVehicle().getUUID() + "|" + assignment.getWeight()); //$NON-NLS-1$
            }
        }
        return answer;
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

    private record Snapshot(ClassificationSnapshot snapshot, ClassificationNormalization.Normalized normalized) {}
}
