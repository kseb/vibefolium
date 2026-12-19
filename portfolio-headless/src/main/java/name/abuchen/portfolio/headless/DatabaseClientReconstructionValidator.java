package name.abuchen.portfolio.headless;

import static name.abuchen.portfolio.headless.db.tables.Accounts.ACCOUNTS;
import static name.abuchen.portfolio.headless.db.tables.EconomicEvents.ECONOMIC_EVENTS;
import static name.abuchen.portfolio.headless.db.tables.InvestmentPortfolios.INVESTMENT_PORTFOLIOS;
import static name.abuchen.portfolio.headless.db.tables.Securities.SECURITIES;
import static name.abuchen.portfolio.headless.db.tables.SecurityPrices.SECURITY_PRICES;
import static name.abuchen.portfolio.headless.db.tables.TransactionLegs.TRANSACTION_LEGS;
import static name.abuchen.portfolio.headless.db.tables.TransactionUnits.TRANSACTION_UNITS;
import static name.abuchen.portfolio.headless.db.tables.Taxonomies.TAXONOMIES;
import static name.abuchen.portfolio.headless.db.tables.Classifications.CLASSIFICATIONS;
import static name.abuchen.portfolio.headless.db.tables.ClassificationAssignments.CLASSIFICATION_ASSIGNMENTS;

import java.util.HashSet;
import java.util.UUID;

import org.jooq.DSLContext;

import name.abuchen.portfolio.model.Client;

final class DatabaseClientReconstructionValidator
{
    private DatabaseClientReconstructionValidator()
    {
    }

    static void validate(DSLContext database, UUID workspaceId, Client client)
    {
        require(database.fetchCount(ACCOUNTS, ACCOUNTS.WORKSPACE_ID.eq(workspaceId)) == client.getAccounts().size(),
                        "account count"); //$NON-NLS-1$
        require(database.fetchCount(INVESTMENT_PORTFOLIOS,
                        INVESTMENT_PORTFOLIOS.WORKSPACE_ID.eq(workspaceId)) == client.getPortfolios().size(),
                        "portfolio count"); //$NON-NLS-1$
        require(database.fetchCount(SECURITIES, SECURITIES.WORKSPACE_ID.eq(workspaceId)) == client.getSecurities().size(),
                        "security count"); //$NON-NLS-1$
        require(database.fetchCount(TAXONOMIES, TAXONOMIES.WORKSPACE_ID.eq(workspaceId)) == client.getTaxonomies().size(),
                        "taxonomy count"); //$NON-NLS-1$
        int classificationCount = client.getTaxonomies().stream()
                        .mapToInt(taxonomy -> taxonomy.getAllClassifications().size()).sum();
        int assignmentCount = client.getTaxonomies().stream().flatMap(taxonomy -> taxonomy.getAllClassifications().stream())
                        .mapToInt(classification -> classification.getAssignments().size()).sum();
        require(database.fetchCount(CLASSIFICATIONS, CLASSIFICATIONS.WORKSPACE_ID.eq(workspaceId)) == classificationCount,
                        "classification count"); //$NON-NLS-1$
        int storedAssignments = database.fetchCount(CLASSIFICATION_ASSIGNMENTS,
                        CLASSIFICATION_ASSIGNMENTS.WORKSPACE_ID.eq(workspaceId));
        int storedManagedAssetClassAccounts = database.selectCount().from(CLASSIFICATION_ASSIGNMENTS)
                        .join(CLASSIFICATIONS).on(CLASSIFICATIONS.ID.eq(CLASSIFICATION_ASSIGNMENTS.CLASSIFICATION_ID))
                        .join(TAXONOMIES).on(TAXONOMIES.ID.eq(CLASSIFICATIONS.TAXONOMY_ID))
                        .where(CLASSIFICATION_ASSIGNMENTS.WORKSPACE_ID.eq(workspaceId))
                        .and(CLASSIFICATION_ASSIGNMENTS.TARGET_KIND.eq("ACCOUNT")) //$NON-NLS-1$
                        .and(TAXONOMIES.MANAGED_KEY.eq(AutomaticTaxonomy.ASSET_CLASS.key)).fetchOne(0, int.class);
        boolean hasCanonicalManagedAssetClass = client.getTaxonomies().stream()
                        .anyMatch(taxonomy -> AutomaticTaxonomy.ASSET_CLASS.externalId().equals(taxonomy.getId())
                                        && AutomaticTaxonomy.SOURCE.equals(taxonomy.getSource())
                                        && taxonomy.getClassificationById(
                                                        AutomaticTaxonomy.ASSET_CLASS.externalId() + ":cash") != null); //$NON-NLS-1$
        int overriddenStoredAccounts = hasCanonicalManagedAssetClass ? storedManagedAssetClassAccounts : 0;
        int derivedAssetClassAccounts = hasCanonicalManagedAssetClass ? client.getAccounts().size() : 0;
        require(storedAssignments - overriddenStoredAccounts + derivedAssetClassAccounts == assignmentCount,
                        "classification assignment count"); //$NON-NLS-1$

        int transactionCount = client.getAccounts().stream().mapToInt(account -> account.getTransactions().size()).sum()
                        + client.getPortfolios().stream().mapToInt(portfolio -> portfolio.getTransactions().size()).sum();
        int unitCount = client.getAccounts().stream().flatMap(account -> account.getTransactions().stream())
                        .mapToInt(transaction -> (int) transaction.getUnits().count()).sum()
                        + client.getPortfolios().stream().flatMap(portfolio -> portfolio.getTransactions().stream())
                                        .mapToInt(transaction -> (int) transaction.getUnits().count()).sum();
        require(database.fetchCount(TRANSACTION_LEGS, TRANSACTION_LEGS.WORKSPACE_ID.eq(workspaceId)) == transactionCount,
                        "transaction leg count"); //$NON-NLS-1$
        require(database.selectCount().from(TRANSACTION_UNITS).join(TRANSACTION_LEGS)
                        .on(TRANSACTION_LEGS.ID.eq(TRANSACTION_UNITS.TRANSACTION_LEG_ID))
                        .where(TRANSACTION_LEGS.WORKSPACE_ID.eq(workspaceId)).fetchOne(0, int.class) == unitCount,
                        "transaction unit count"); //$NON-NLS-1$

        int priceCount = client.getSecurities().stream().mapToInt(security -> security.getPrices().size()
                        + (security.getLatest() == null ? 0 : 1)).sum();
        require(database.selectCount().from(SECURITY_PRICES).join(SECURITIES)
                        .on(SECURITIES.ID.eq(SECURITY_PRICES.SECURITY_ID)).where(SECURITIES.WORKSPACE_ID.eq(workspaceId))
                        .fetchOne(0, int.class) == priceCount, "security price count"); //$NON-NLS-1$

        var transactionIds = new HashSet<String>();
        client.getAccounts().forEach(account -> account.getTransactions().forEach(tx -> transactionIds.add(tx.getUUID())));
        client.getPortfolios().forEach(portfolio -> portfolio.getTransactions().forEach(tx -> transactionIds.add(tx.getUUID())));
        require(transactionIds.size() == transactionCount, "unique PP transaction identities"); //$NON-NLS-1$

        long reconstructedEvents = client.getAllTransactions().size();
        require(database.fetchCount(ECONOMIC_EVENTS, ECONOMIC_EVENTS.WORKSPACE_ID.eq(workspaceId)) == reconstructedEvents,
                        "economic event grouping"); //$NON-NLS-1$
    }

    private static void require(boolean condition, String subject)
    {
        if (!condition)
            throw new IllegalStateException("Database Client reconstruction lost " + subject); //$NON-NLS-1$
    }
}
