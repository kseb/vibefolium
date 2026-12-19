package name.abuchen.portfolio.headless;

import static org.assertj.core.api.Assertions.assertThat;
import static name.abuchen.portfolio.headless.db.tables.Securities.SECURITIES;
import static name.abuchen.portfolio.headless.db.tables.SecurityPrices.SECURITY_PRICES;
import static name.abuchen.portfolio.headless.db.tables.Accounts.ACCOUNTS;
import static name.abuchen.portfolio.headless.db.tables.InvestmentPortfolios.INVESTMENT_PORTFOLIOS;
import static name.abuchen.portfolio.headless.db.tables.EconomicEvents.ECONOMIC_EVENTS;
import static name.abuchen.portfolio.headless.db.tables.TransactionLegs.TRANSACTION_LEGS;
import static name.abuchen.portfolio.headless.db.tables.TransactionUnits.TRANSACTION_UNITS;
import static name.abuchen.portfolio.headless.db.tables.Taxonomies.TAXONOMIES;
import static name.abuchen.portfolio.headless.db.tables.Classifications.CLASSIFICATIONS;
import static name.abuchen.portfolio.headless.db.tables.ClassificationAssignments.CLASSIFICATION_ASSIGNMENTS;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import java.util.List;
import java.util.ArrayList;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.time.LocalDate;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.jooq.DSLContext;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@Import(OidcTestConfiguration.class)
@EnabledIfSystemProperty(named = "portfolio.real-file", matches = ".+")
class RealDatabaseImportVerificationTest extends PostgresIntegrationTest
{
    @DynamicPropertySource
    static void realPortfolio(DynamicPropertyRegistry registry)
    {
        registry.add("portfolio.data-directory", //$NON-NLS-1$
                        () -> Path.of(System.getProperty("portfolio.real-file")).toAbsolutePath().getParent().toString()); //$NON-NLS-1$
    }

    @Autowired
    private WorkspaceRepository workspaces;

    @Autowired
    private DatabasePortfolioRepository databasePortfolios;

    @Autowired
    private UserAccountRepository users;

    @Autowired
    private PlatformTransactionManager transactionManager;

    @Autowired
    private DSLContext database;

    @Autowired
    private DatabaseTransactionRepository databaseTransactions;

    @Autowired
    private DatabaseClientReconstructionService reconstruction;

    @Test
    void importsConfiguredRealFileWithoutChangingIt() throws Exception
    {
        Path file = Path.of(System.getProperty("portfolio.real-file")).toAbsolutePath(); //$NON-NLS-1$
        byte[] before = Files.readAllBytes(file);
        PortfolioFileImportService.configureHeadlessPlatform();
        var client = name.abuchen.portfolio.model.ClientFactory.load(file.toFile(), null,
                        new org.eclipse.core.runtime.NullProgressMonitor());

        UUID[] importedWorkspaceId = new UUID[1];
        var report = new TransactionTemplate(transactionManager).execute(status -> {
            UUID ownerId = users.provision("https://real-file.test", UUID.randomUUID().toString(), //$NON-NLS-1$
                            "verification@example.test", "Real-file verification").id(); //$NON-NLS-1$ //$NON-NLS-2$
            Workspace workspace = workspaces.createDatabase(ownerId, "Real-file verification", //$NON-NLS-1$
                            client.getBaseCurrency());
            importedWorkspaceId[0] = workspace.id();
            return databasePortfolios.importClient(workspace.id(), client);
        });

        assertThat(report).isNotNull();
        assertThat(report.accounts()).isEqualTo(client.getAccounts().size());
        assertThat(report.portfolios()).isEqualTo(client.getPortfolios().size());
        assertThat(report.securities()).isEqualTo(client.getSecurities().size());
        assertThat(report.historicalPrices()).isEqualTo(client.getSecurities().stream()
                        .mapToInt(security -> security.getPrices().size()).sum());
        assertThat(report.latestPrices()).isEqualTo(client.getSecurities().stream()
                        .mapToInt(security -> security.getLatest() != null && security.getLatest().getDate() != null ? 1 : 0).sum());
        assertThat(databasePortfolios.accounts(importedWorkspaceId[0]).stream()
                        .map(account -> account.name() + "|" + account.currency()).toList()) //$NON-NLS-1$
                        .containsExactlyElementsOf(client.getAccounts().stream()
                                        .map(account -> account.getName() + "|" + account.getCurrencyCode()).toList()); //$NON-NLS-1$
        assertThat(databasePortfolios.portfolios(importedWorkspaceId[0]).stream()
                        .map(portfolio -> portfolio.name() + "|" + portfolio.referenceAccountName()).toList()) //$NON-NLS-1$
                        .containsExactlyElementsOf(client.getPortfolios().stream().map(portfolio -> portfolio.getName() + "|" //$NON-NLS-1$
                                        + (portfolio.getReferenceAccount() == null ? null
                                                        : portfolio.getReferenceAccount().getName())).toList());
        assertThat(databasePortfolios.securities(importedWorkspaceId[0]).stream()
                        .map(security -> List.of(security.name(), nullable(security.isin()), nullable(security.wkn()),
                                        nullable(security.tickerSymbol()), security.currency())).toList())
                        .containsExactlyElementsOf(client.getSecurities().stream()
                                        .map(security -> List.of(security.getName(), nullable(security.getIsin()),
                                                        nullable(security.getWkn()), nullable(security.getTickerSymbol()),
                                                        security.getCurrencyCode())).toList());
        assertThat(database.select(SECURITY_PRICES.PRICE_KIND, SECURITY_PRICES.PRICE_SCALED).from(SECURITY_PRICES)
                        .join(SECURITIES).on(SECURITIES.ID.eq(SECURITY_PRICES.SECURITY_ID))
                        .where(SECURITIES.WORKSPACE_ID.eq(importedWorkspaceId[0])).fetch())
                        .hasSize(report.historicalPrices() + report.latestPrices());
        verifyTransactions(importedWorkspaceId[0], client, report.transactions());
        assertThat(report.taxonomies().taxonomies()).isEqualTo(8);
        int expectedClassifications = client.getTaxonomies().stream()
                        .mapToInt(taxonomy -> taxonomy.getAllClassifications().size()).sum();
        int expectedAssignments = client.getTaxonomies().stream().flatMap(taxonomy -> taxonomy.getAllClassifications().stream())
                        .mapToInt(classification -> classification.getAssignments().size()).sum();
        int expectedAuxiliaryPayloads = client.getTaxonomies().stream()
                        .mapToInt(taxonomy -> taxonomy.getDimensions() == null || taxonomy.getDimensions().isEmpty() ? 0 : 1).sum()
                        + client.getTaxonomies().stream().flatMap(taxonomy -> taxonomy.getAllClassifications().stream())
                                        .mapToInt(classification -> name.abuchen.portfolio.model.ClientReconstruction
                                                        .classificationData(classification).isEmpty() ? 0 : 1).sum()
                        + client.getTaxonomies().stream().flatMap(taxonomy -> taxonomy.getAllClassifications().stream())
                                        .flatMap(classification -> classification.getAssignments().stream())
                                        .mapToInt(assignment -> name.abuchen.portfolio.model.ClientReconstruction
                                                        .assignmentData(assignment).isEmpty() ? 0 : 1).sum();
        assertThat(report.taxonomies()).isEqualTo(new ApiDtos.TaxonomyImportReport(8, expectedClassifications,
                        expectedAssignments, expectedAuxiliaryPayloads));
        assertThat(database.fetchCount(TAXONOMIES, TAXONOMIES.WORKSPACE_ID.eq(importedWorkspaceId[0])))
                        .isEqualTo(report.taxonomies().taxonomies());
        assertThat(database.fetchCount(CLASSIFICATIONS, CLASSIFICATIONS.WORKSPACE_ID.eq(importedWorkspaceId[0])))
                        .isEqualTo(report.taxonomies().classifications());
        assertThat(database.fetchCount(CLASSIFICATION_ASSIGNMENTS,
                        CLASSIFICATION_ASSIGNMENTS.WORKSPACE_ID.eq(importedWorkspaceId[0])))
                        .isEqualTo(report.taxonomies().assignments());
        System.out.printf("REAL TAXONOMY IMPORT: taxonomies=%d classifications=%d assignments=%d auxiliaryPayloads=%d%n", //$NON-NLS-1$
                        report.taxonomies().taxonomies(), report.taxonomies().classifications(),
                        report.taxonomies().assignments(), report.taxonomies().auxiliaryPayloads());
        var workspace = workspaces.findAllByOwner(database.select(name.abuchen.portfolio.headless.db.tables.Workspaces.WORKSPACES.OWNER_USER_ID)
                        .from(name.abuchen.portfolio.headless.db.tables.Workspaces.WORKSPACES)
                        .where(name.abuchen.portfolio.headless.db.tables.Workspaces.WORKSPACES.ID.eq(importedWorkspaceId[0]))
                        .fetchOne(name.abuchen.portfolio.headless.db.tables.Workspaces.WORKSPACES.OWNER_USER_ID)).stream()
                        .filter(candidate -> candidate.id().equals(importedWorkspaceId[0])).findFirst().orElseThrow();
        var reconstructed = reconstruction.reconstruct(workspace.id(), workspace.dataVersion());
        compareStructure(client, reconstructed);
        compareTaxonomies(client, reconstructed, true);
        compareFinancialResults(client, reconstructed);
        var exported = new PortfolioExportService().export("Real-file verification", reconstructed); //$NON-NLS-1$
        Path exportedFile = Files.createTempFile("real-database-roundtrip-", ".xml"); //$NON-NLS-1$ //$NON-NLS-2$
        try
        {
            Files.write(exportedFile, exported.content());
            var reloaded = name.abuchen.portfolio.model.ClientFactory.load(exportedFile.toFile(), null,
                            new org.eclipse.core.runtime.NullProgressMonitor());
            compareStructure(client, reloaded);
            compareTaxonomies(client, reloaded, false);
            compareFinancialResults(client, reloaded);
            System.out.printf("REAL DATABASE EXPORT: bytes=%d accounts=%d portfolios=%d securities=%d transactions=%d calculationsMatch=%s%n", //$NON-NLS-1$
                            exported.content().length, exported.validation().accounts(),
                            exported.validation().portfolios(), exported.validation().securities(),
                            exported.validation().transactions(), exported.validation().calculationsMatch());
        }
        finally
        {
            Files.deleteIfExists(exportedFile);
        }
        assertThat(Files.readAllBytes(file)).isEqualTo(before);
    }

    private void compareTaxonomies(name.abuchen.portfolio.model.Client original,
                    name.abuchen.portfolio.model.Client reconstructed, boolean databaseProvenance)
    {
        assertThat(reconstructed.getTaxonomies()).hasSameSizeAs(original.getTaxonomies());
        for (int taxonomyIndex = 0; taxonomyIndex < original.getTaxonomies().size(); taxonomyIndex++)
        {
            var expected = original.getTaxonomies().get(taxonomyIndex);
            var actual = reconstructed.getTaxonomies().get(taxonomyIndex);
            assertThat(List.of(actual.getId(), actual.getName(), nullable(actual.getSource()),
                            actual.getDimensions() == null ? List.of() : actual.getDimensions()))
                            .isEqualTo(List.of(expected.getId(), expected.getName(), nullable(expected.getSource()),
                                            expected.getDimensions() == null ? List.of() : expected.getDimensions()));
            var expectedClassifications = expected.getAllClassifications();
            var actualClassifications = actual.getAllClassifications();
            assertThat(actualClassifications).hasSameSizeAs(expectedClassifications);
            for (int classificationIndex = 0; classificationIndex < expectedClassifications.size(); classificationIndex++)
            {
                var expectedClassification = expectedClassifications.get(classificationIndex);
                var actualClassification = actualClassifications.get(classificationIndex);
                assertThat(classificationSignature(actualClassification)).isEqualTo(
                                classificationSignature(expectedClassification));
                assertThat(name.abuchen.portfolio.model.ClientReconstruction.classificationData(actualClassification))
                                .isEqualTo(name.abuchen.portfolio.model.ClientReconstruction
                                                .classificationData(expectedClassification));
                assertThat(actualClassification.getAssignments()).hasSameSizeAs(expectedClassification.getAssignments());
                for (int assignmentIndex = 0; assignmentIndex < expectedClassification.getAssignments().size(); assignmentIndex++)
                {
                    var expectedAssignment = expectedClassification.getAssignments().get(assignmentIndex);
                    var actualAssignment = actualClassification.getAssignments().get(assignmentIndex);
                    assertThat(List.of(actualAssignment.getInvestmentVehicle().getClass().getSimpleName(),
                                    actualAssignment.getInvestmentVehicle().getUUID(), actualAssignment.getWeight(),
                                    actualAssignment.getRank())).isEqualTo(List.of(
                                                    expectedAssignment.getInvestmentVehicle().getClass().getSimpleName(),
                                                    expectedAssignment.getInvestmentVehicle().getUUID(),
                                                    expectedAssignment.getWeight(), expectedAssignment.getRank()));
                    var expectedData = new java.util.HashMap<>(name.abuchen.portfolio.model.ClientReconstruction.assignmentData(expectedAssignment));
                    // Imported assignments now explicitly carry canonical MANUAL
                    // provenance. All original auxiliary metadata must still round-trip.
                    if (databaseProvenance) expectedData.putIfAbsent(ClassificationMetadata.SOURCE_TYPE, "MANUAL");
                    assertThat(name.abuchen.portfolio.model.ClientReconstruction.assignmentData(actualAssignment)).isEqualTo(expectedData);
                }
            }

            var expectedService = new TaxonomyService(original,
                            new name.abuchen.portfolio.money.ExchangeRateProviderFactory(original));
            var actualService = new TaxonomyService(reconstructed,
                            new name.abuchen.portfolio.money.ExchangeRateProviderFactory(reconstructed));
            assertTaxonomyDetailEqual(expectedService.getTaxonomy(expected.getId()),
                            actualService.getTaxonomy(actual.getId()), "current " + expected.getName()); //$NON-NLS-1$
            List<LocalDate> dates = original.getAllTransactions().stream()
                            .map(pair -> pair.getTransaction().getDateTime().toLocalDate()).sorted().toList();
            if (!dates.isEmpty())
            {
                LocalDate historical = dates.get(dates.size() / 2);
                assertTaxonomyDetailEqual(expectedService.getTaxonomy(expected.getId(), historical),
                                actualService.getTaxonomy(actual.getId(), historical),
                                "historical " + expected.getName()); //$NON-NLS-1$
            }
        }
        int classificationCount = original.getTaxonomies().stream()
                        .mapToInt(taxonomy -> taxonomy.getAllClassifications().size()).sum();
        int assignmentCount = original.getTaxonomies().stream().flatMap(taxonomy -> taxonomy.getAllClassifications().stream())
                        .mapToInt(classification -> classification.getAssignments().size()).sum();
        System.out.printf("REAL TAXONOMY PARITY: taxonomies=%d classifications=%d assignments=%d differences=0%n", //$NON-NLS-1$
                        original.getTaxonomies().size(), classificationCount, assignmentCount);
    }

    private void assertTaxonomyDetailEqual(ApiDtos.TaxonomyDetail expected, ApiDtos.TaxonomyDetail actual,
                    String description)
    {
        assertThat(actual.taxonomy()).as(description).isEqualTo(expected.taxonomy());
        assertThat(actual.valuationDate()).as(description).isEqualTo(expected.valuationDate());
        assertThat(actual.totalValue()).as(description).isEqualTo(expected.totalValue());
        assertThat(actual.classifiedValue()).as(description).isEqualTo(expected.classifiedValue());
        assertThat(actual.unassignedValue()).as(description).isEqualTo(expected.unassignedValue());
        assertThat(actual.root()).as(description).isEqualTo(expected.root());
        assertThat(actual.warnings()).as(description).containsExactlyInAnyOrderElementsOf(expected.warnings());
    }

    private List<Object> classificationSignature(name.abuchen.portfolio.model.Classification classification)
    {
        return List.of(classification.getId(), nullable(classification.getName()), nullable(classification.getNote()),
                        nullable(classification.getColor()), classification.getWeight(), classification.getRank(),
                        classification.getParent() == null ? "<root>" : classification.getParent().getId()); //$NON-NLS-1$
    }

    private void compareStructure(name.abuchen.portfolio.model.Client original,
                    name.abuchen.portfolio.model.Client reconstructed)
    {
        assertThat(reconstructed.getBaseCurrency()).isEqualTo(original.getBaseCurrency());
        assertThat(reconstructed.getAccounts()).usingRecursiveFieldByFieldElementComparatorIgnoringFields("transactions", //$NON-NLS-1$
                        "attributes").containsExactlyElementsOf(original.getAccounts()); //$NON-NLS-1$
        assertThat(reconstructed.getPortfolios()).extracting(portfolio -> List.of(portfolio.getUUID(), portfolio.getName(),
                        nullable(portfolio.getNote()), portfolio.isRetired(),
                        portfolio.getReferenceAccount() == null ? "<null>" : portfolio.getReferenceAccount().getUUID(), //$NON-NLS-1$
                        nullable(portfolio.getUpdatedAt() == null ? null : portfolio.getUpdatedAt().toString())))
                        .containsExactlyElementsOf(original.getPortfolios().stream().map(portfolio -> List.of(
                                        portfolio.getUUID(), portfolio.getName(), nullable(portfolio.getNote()), portfolio.isRetired(),
                                        portfolio.getReferenceAccount() == null ? "<null>" : portfolio.getReferenceAccount().getUUID(), //$NON-NLS-1$
                                        nullable(portfolio.getUpdatedAt() == null ? null : portfolio.getUpdatedAt().toString()))).toList());
        assertThat(reconstructed.getSecurities()).extracting(this::securitySignature)
                        .containsExactlyElementsOf(original.getSecurities().stream().map(this::securitySignature).toList());
        for (int index = 0; index < original.getSecurities().size(); index++)
        {
            var expected = original.getSecurities().get(index);
            var actual = reconstructed.getSecurities().get(index);
            assertThat(actual.getPrices()).containsExactlyElementsOf(expected.getPrices());
            assertThat(actual.getLatest()).isEqualTo(expected.getLatest());
            assertThat(actual.getProperties().map(Object::toString).toList())
                            .containsExactlyElementsOf(expected.getProperties().map(Object::toString).toList());
        }

        record Owned(String owner, name.abuchen.portfolio.model.Transaction transaction) {}
        Function<name.abuchen.portfolio.model.Client, Map<String, Owned>> transactions = source -> {
            List<Owned> items = new ArrayList<>();
            source.getAccounts().forEach(owner -> owner.getTransactions()
                            .forEach(transaction -> items.add(new Owned(owner.getUUID(), transaction))));
            source.getPortfolios().forEach(owner -> owner.getTransactions()
                            .forEach(transaction -> items.add(new Owned(owner.getUUID(), transaction))));
            return items.stream().collect(Collectors.toMap(item -> item.transaction().getUUID(), Function.identity()));
        };
        Map<String, Owned> expectedTransactions = transactions.apply(original);
        Map<String, Owned> actualTransactions = transactions.apply(reconstructed);
        assertThat(actualTransactions.keySet()).containsExactlyInAnyOrderElementsOf(expectedTransactions.keySet());
        expectedTransactions.forEach((uuid, expected) -> {
            Owned actual = actualTransactions.get(uuid);
            assertThat(actual.owner()).isEqualTo(expected.owner());
            assertThat(transactionSignature(actual.transaction())).isEqualTo(transactionSignature(expected.transaction()));
            assertThat(actual.transaction().getUnits().map(this::unitSignature).toList())
                            .containsExactlyElementsOf(expected.transaction().getUnits().map(this::unitSignature).toList());
            assertThat(crossSignature(actual.transaction())).isEqualTo(crossSignature(expected.transaction()));
        });
        assertThat(reconstructed.getAllTransactions()).hasSameSizeAs(original.getAllTransactions());
    }

    private List<Object> securitySignature(name.abuchen.portfolio.model.Security security)
    {
        return List.of(security.getUUID(), nullable(security.getOnlineId()), security.getName(), security.getCurrencyCode(),
                        nullable(security.getTargetCurrencyCode()), nullable(security.getNote()), nullable(security.getIsin()),
                        nullable(security.getWkn()), nullable(security.getTickerSymbol()), nullable(security.getCalendar()),
                        security.isRetired(), nullable(security.getFeed()), nullable(security.getFeedURL()),
                        nullable(security.getLatestFeed()), nullable(security.getLatestFeedURL()),
                        nullable(security.getUpdatedAt() == null ? null : security.getUpdatedAt().toString()));
    }

    private List<Object> transactionSignature(name.abuchen.portfolio.model.Transaction transaction)
    {
        return List.of(transaction.getClass().getSimpleName(),
                        transaction instanceof name.abuchen.portfolio.model.AccountTransaction account ? account.getType().name()
                                        : ((name.abuchen.portfolio.model.PortfolioTransaction) transaction).getType().name(),
                        transaction.getDateTime(), transaction.getCurrencyCode(), transaction.getAmount(), transaction.getShares(),
                        transaction.getSecurity() == null ? "<null>" : transaction.getSecurity().getUUID(), //$NON-NLS-1$
                        nullable(transaction.getNote()), nullable(transaction.getSource()),
                        transaction instanceof name.abuchen.portfolio.model.AccountTransaction account && account.getExDate() != null
                                        ? account.getExDate() : "<null>", //$NON-NLS-1$
                        nullable(transaction.getUpdatedAt() == null ? null : transaction.getUpdatedAt().toString()));
    }

    private List<Object> unitSignature(name.abuchen.portfolio.model.Transaction.Unit unit)
    {
        return List.of(unit.getType(), unit.getAmount().getCurrencyCode(), unit.getAmount().getAmount(),
                        unit.getForex() == null ? "<null>" : unit.getForex().getCurrencyCode(), //$NON-NLS-1$
                        unit.getForex() == null ? "<null>" : unit.getForex().getAmount(), //$NON-NLS-1$
                        unit.getExchangeRate() == null ? "<null>" : unit.getExchangeRate().stripTrailingZeros()); //$NON-NLS-1$
    }

    private List<String> crossSignature(name.abuchen.portfolio.model.Transaction transaction)
    {
        if (transaction.getCrossEntry() == null)
            return List.of("STANDALONE"); //$NON-NLS-1$
        return List.of(transaction.getCrossEntry().getClass().getSimpleName(),
                        transaction.getCrossEntry().getCrossTransaction(transaction).getUUID(),
                        transaction.getCrossEntry().getCrossOwner(transaction).getUUID());
    }

    private void compareFinancialResults(name.abuchen.portfolio.model.Client original,
                    name.abuchen.portfolio.model.Client reconstructed)
    {
        PortfolioService xml = new PortfolioService(original);
        PortfolioService db = new PortfolioService(reconstructed);
        assertOverviewEqual(xml.getOverview(), db.getOverview(), "current"); //$NON-NLS-1$

        List<LocalDate> eventDates = original.getAllTransactions().stream()
                        .map(pair -> pair.getTransaction().getDateTime().toLocalDate()).distinct().sorted().toList();
        for (LocalDate date : List.of(eventDates.getFirst().minusDays(1), eventDates.getFirst(),
                        eventDates.get(eventDates.size() / 2), eventDates.getLast()))
            assertOverviewEqual(xml.getOverview(date), db.getOverview(date), "valuation " + date); //$NON-NLS-1$

        LocalDate today = LocalDate.now();
        LocalDate earliest = eventDates.getFirst().minusDays(1);
        for (var period : List.of(Map.entry("YTD", LocalDate.of(today.getYear(), 1, 1)), //$NON-NLS-1$
                        Map.entry("1Y", today.minusYears(1)), Map.entry("MAX", earliest))) //$NON-NLS-1$ //$NON-NLS-2$
        {
            var expected = xml.getPerformance(period.getValue(), today);
            var actual = db.getPerformance(period.getValue(), today);
            assertThat(actual).as(period.getKey()).isEqualTo(expected);
            System.out.printf("REAL PERFORMANCE %s: TTWROR=%s/%s IRR=%s/%s start=%s/%s end=%s/%s%n", //$NON-NLS-1$
                            period.getKey(), expected.ttwror(), actual.ttwror(), expected.irr(), actual.irr(),
                            expected.startValue(), actual.startValue(), expected.endValue(), actual.endValue());
        }
    }

    private void assertOverviewEqual(name.abuchen.portfolio.headless.ApiDtos.Overview expected,
                    name.abuchen.portfolio.headless.ApiDtos.Overview actual, String description)
    {
        assertThat(actual.valuationDate()).as(description).isEqualTo(expected.valuationDate());
        assertThat(actual.baseCurrency()).as(description).isEqualTo(expected.baseCurrency());
        assertThat(actual.totalCurrentValue()).as(description).isEqualTo(expected.totalCurrentValue());
        assertThat(actual.totalCashValue()).as(description).isEqualTo(expected.totalCashValue());
        assertThat(actual.totalSecuritiesValue()).as(description).isEqualTo(expected.totalSecuritiesValue());
        assertThat(actual.accounts()).as(description).containsExactlyElementsOf(expected.accounts());
        assertThat(actual.portfolios()).as(description).containsExactlyElementsOf(expected.portfolios());
        assertThat(actual.holdings()).as(description).containsExactlyInAnyOrderElementsOf(expected.holdings());
    }

    private void verifyTransactions(UUID workspaceId, name.abuchen.portfolio.model.Client client,
                    name.abuchen.portfolio.headless.ApiDtos.TransactionImportReport report)
    {
        record Owned(String ownerExternalId, name.abuchen.portfolio.model.Transaction transaction) {}
        List<Owned> source = new ArrayList<>();
        client.getAccounts().forEach(account -> account.getTransactions()
                        .forEach(transaction -> source.add(new Owned(account.getUUID(), transaction))));
        client.getPortfolios().forEach(portfolio -> portfolio.getTransactions()
                        .forEach(transaction -> source.add(new Owned(portfolio.getUUID(), transaction))));
        assertThat(source).isNotEmpty();
        assertThat(report.transactionLegs()).isEqualTo(source.size());
        assertThat(database.fetchCount(TRANSACTION_LEGS, TRANSACTION_LEGS.WORKSPACE_ID.eq(workspaceId)))
                        .isEqualTo(source.size());
        assertThat(database.fetchCount(ECONOMIC_EVENTS, ECONOMIC_EVENTS.WORKSPACE_ID.eq(workspaceId)))
                        .isEqualTo(report.economicEvents());
        assertThat(database.fetchCount(TRANSACTION_UNITS)).isEqualTo(report.transactionUnits());

        int sourceUnitCount = 0;
        for (Owned item : source)
        {
            var transaction = item.transaction();
            var leg = database.selectFrom(TRANSACTION_LEGS).where(TRANSACTION_LEGS.WORKSPACE_ID.eq(workspaceId))
                            .and(TRANSACTION_LEGS.PP_EXTERNAL_ID.eq(transaction.getUUID())).fetchOne();
            assertThat(leg).as("transaction %s", transaction.getUUID()).isNotNull(); //$NON-NLS-1$
            assertThat(leg.getPpExternalId()).isEqualTo(transaction.getUUID());
            assertThat(leg.getPpTransactionType()).isEqualTo(transaction instanceof name.abuchen.portfolio.model.AccountTransaction account
                            ? account.getType().name()
                            : ((name.abuchen.portfolio.model.PortfolioTransaction) transaction).getType().name());
            assertThat(leg.getTransactionTime()).isEqualTo(transaction.getDateTime());
            assertThat(leg.getCurrencyCode()).isEqualTo(transaction.getCurrencyCode());
            assertThat(leg.getAmountMinor()).isEqualTo(transaction.getAmount());
            assertThat(leg.getSharesScaled()).isEqualTo(transaction.getShares());
            assertThat(leg.getNote()).isEqualTo(transaction.getNote());
            assertThat(leg.getSource()).isEqualTo(transaction.getSource());
            assertThat(leg.getExDateTime()).isEqualTo(transaction instanceof name.abuchen.portfolio.model.AccountTransaction account
                            ? account.getExDate() : null);
            String ownerExternalId = "ACCOUNT".equals(leg.getLegKind()) //$NON-NLS-1$
                            ? database.select(ACCOUNTS.PP_EXTERNAL_ID).from(ACCOUNTS).where(ACCOUNTS.ID.eq(leg.getAccountId()))
                                            .fetchOne(ACCOUNTS.PP_EXTERNAL_ID)
                            : database.select(INVESTMENT_PORTFOLIOS.PP_EXTERNAL_ID).from(INVESTMENT_PORTFOLIOS)
                                            .where(INVESTMENT_PORTFOLIOS.ID.eq(leg.getInvestmentPortfolioId()))
                                            .fetchOne(INVESTMENT_PORTFOLIOS.PP_EXTERNAL_ID);
            assertThat(ownerExternalId).isEqualTo(item.ownerExternalId());
            String securityExternalId = leg.getSecurityId() == null ? null
                            : database.select(SECURITIES.PP_EXTERNAL_ID).from(SECURITIES)
                                            .where(SECURITIES.ID.eq(leg.getSecurityId())).fetchOne(SECURITIES.PP_EXTERNAL_ID);
            assertThat(securityExternalId).isEqualTo(transaction.getSecurity() == null ? null : transaction.getSecurity().getUUID());

            List<name.abuchen.portfolio.model.Transaction.Unit> sourceUnits = transaction.getUnits().toList();
            var storedUnits = database.selectFrom(TRANSACTION_UNITS).where(TRANSACTION_UNITS.TRANSACTION_LEG_ID.eq(leg.getId()))
                            .orderBy(TRANSACTION_UNITS.RANK).fetch();
            assertThat(storedUnits).hasSameSizeAs(sourceUnits);
            for (int rank = 0; rank < sourceUnits.size(); rank++)
            {
                var expected = sourceUnits.get(rank);
                var actual = storedUnits.get(rank);
                assertThat(actual.getRank()).isEqualTo(rank);
                assertThat(actual.getUnitType()).isEqualTo(expected.getType().name());
                assertThat(actual.getAmountCurrencyCode()).isEqualTo(expected.getAmount().getCurrencyCode());
                assertThat(actual.getAmountMinor()).isEqualTo(expected.getAmount().getAmount());
                assertThat(actual.getForexCurrencyCode()).isEqualTo(expected.getForex() == null ? null : expected.getForex().getCurrencyCode());
                assertThat(actual.getForexAmountMinor()).isEqualTo(expected.getForex() == null ? null : expected.getForex().getAmount());
                if (expected.getExchangeRate() == null)
                    assertThat(actual.getExchangeRate()).isNull();
                else
                    assertThat(actual.getExchangeRate()).isEqualByComparingTo(expected.getExchangeRate());
            }
            sourceUnitCount += sourceUnits.size();
        }
        assertThat(report.transactionUnits()).isEqualTo(sourceUnitCount);
        assertThat(report.economicEvents()).isEqualTo(report.buySellEvents() + report.accountTransfers()
                        + report.portfolioTransfers() + report.standaloneTransactions());

        var xmlPage = new TransactionService(client).getTransactions(null, null, null, null, null, null, 0, 200);
        var dbPage = databaseTransactions.transactions(workspaceId, null, null, null, null, null, null, 0, 200);
        assertThat(dbPage.totalElements()).isEqualTo(xmlPage.totalElements());
        for (var expectedType : List.of(name.abuchen.portfolio.headless.ApiDtos.TransactionType.BUY,
                        name.abuchen.portfolio.headless.ApiDtos.TransactionType.SELL,
                        name.abuchen.portfolio.headless.ApiDtos.TransactionType.DIVIDEND,
                        name.abuchen.portfolio.headless.ApiDtos.TransactionType.TRANSFER))
        {
            var expected = xmlPage.transactions().stream().filter(event -> event.type() == expectedType).findFirst().orElse(null);
            if (expected == null)
                continue;
            var actual = databaseTransactions.transactions(workspaceId, expected.dateTime().toLocalDate(),
                            expected.dateTime().toLocalDate(), expectedType.name(), null, null, null, 0, 200)
                            .transactions().stream().filter(event -> event.dateTime().equals(expected.dateTime())
                                            && java.util.Objects.equals(event.securityName(), expected.securityName())
                                            && java.util.Objects.equals(event.amount(), expected.amount()))
                            .findFirst().orElseThrow();
            assertThat(actual.type()).isEqualTo(expected.type());
            assertThat(actual.securityName()).isEqualTo(expected.securityName());
            assertThat(actual.accountName()).isEqualTo(expected.accountName());
            assertThat(actual.portfolioName()).isEqualTo(expected.portfolioName());
            if (expected.shares() == null)
                assertThat(actual.shares()).isNull();
            else
                assertThat(actual.shares()).isEqualByComparingTo(expected.shares());
            assertThat(actual.amount()).isEqualTo(expected.amount());
            assertThat(actual.grossAmount()).isEqualTo(expected.grossAmount());
            assertThat(actual.fees()).isEqualTo(expected.fees());
            assertThat(actual.taxes()).isEqualTo(expected.taxes());
            assertThat(actual.sourceAmount()).isEqualTo(expected.sourceAmount());
            assertThat(actual.destinationAmount()).isEqualTo(expected.destinationAmount());
        }
        System.out.printf("REAL TRANSACTION IMPORT: events=%d legs=%d units=%d buySell=%d accountTransfers=%d portfolioTransfers=%d standalone=%d%n", //$NON-NLS-1$
                        report.economicEvents(), report.transactionLegs(), report.transactionUnits(), report.buySellEvents(),
                        report.accountTransfers(), report.portfolioTransfers(), report.standaloneTransactions());
        database.select(ECONOMIC_EVENTS.EVENT_TYPE, org.jooq.impl.DSL.count()).from(ECONOMIC_EVENTS)
                        .where(ECONOMIC_EVENTS.WORKSPACE_ID.eq(workspaceId)).groupBy(ECONOMIC_EVENTS.EVENT_TYPE)
                        .orderBy(ECONOMIC_EVENTS.EVENT_TYPE).forEach(row -> System.out.printf("REAL EVENT TYPE: %s=%d%n", //$NON-NLS-1$
                                        row.value1(), row.value2()));
        database.select(TRANSACTION_UNITS.UNIT_TYPE, org.jooq.impl.DSL.count()).from(TRANSACTION_UNITS)
                        .join(TRANSACTION_LEGS).on(TRANSACTION_LEGS.ID.eq(TRANSACTION_UNITS.TRANSACTION_LEG_ID))
                        .where(TRANSACTION_LEGS.WORKSPACE_ID.eq(workspaceId)).groupBy(TRANSACTION_UNITS.UNIT_TYPE)
                        .orderBy(TRANSACTION_UNITS.UNIT_TYPE).forEach(row -> System.out.printf("REAL UNIT TYPE: %s=%d%n", //$NON-NLS-1$
                                        row.value1(), row.value2()));
        System.out.printf("REAL FOREX UNITS: %d%n", database.fetchCount(TRANSACTION_UNITS, //$NON-NLS-1$
                        TRANSACTION_UNITS.FOREX_CURRENCY_CODE.isNotNull().and(TRANSACTION_UNITS.EXCHANGE_RATE.isNotNull())));
    }

    private static String nullable(String value)
    {
        return value == null ? "<null>" : value; //$NON-NLS-1$
    }
}
