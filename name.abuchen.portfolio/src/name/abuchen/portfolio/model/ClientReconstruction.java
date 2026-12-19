package name.abuchen.portfolio.model;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Narrow supported entry point for rebuilding persisted model identities.
 * Persistence adapters supply already validated values; this class deliberately
 * has no knowledge of their storage technology.
 */
public final class ClientReconstruction
{
    private ClientReconstruction()
    {
    }

    public static Account account(String uuid, String name)
    {
        return new Account(uuid, name);
    }

    public static Portfolio portfolio(String uuid, String name)
    {
        return new Portfolio(uuid, name);
    }

    public static Security security(String uuid)
    {
        return new Security(uuid);
    }

    public static AccountTransaction accountTransaction(String uuid)
    {
        return new AccountTransaction(uuid);
    }

    public static PortfolioTransaction portfolioTransaction(String uuid)
    {
        return new PortfolioTransaction(uuid);
    }

    public static BuySellEntry buySell(Portfolio portfolio, PortfolioTransaction portfolioTransaction,
                    Account account, AccountTransaction accountTransaction)
    {
        return new BuySellEntry(portfolio, portfolioTransaction, account, accountTransaction);
    }

    public static AccountTransferEntry accountTransfer(Account source, AccountTransaction sourceTransaction,
                    Account target, AccountTransaction targetTransaction)
    {
        return new AccountTransferEntry(source, sourceTransaction, target, targetTransaction);
    }

    public static PortfolioTransferEntry portfolioTransfer(Portfolio source,
                    PortfolioTransaction sourceTransaction, Portfolio target, PortfolioTransaction targetTransaction)
    {
        return new PortfolioTransferEntry(source, sourceTransaction, target, targetTransaction);
    }

    public static Taxonomy taxonomy(String id, String name)
    {
        return new Taxonomy(id, name);
    }

    public static Map<String, Object> classificationData(Classification classification)
    {
        Map<String, Object> data = new LinkedHashMap<>();
        classification.getData().forEach(entry -> data.put(entry.getKey(), entry.getValue()));
        return data;
    }

    public static Map<String, Object> assignmentData(Classification.Assignment assignment)
    {
        Map<String, Object> data = new LinkedHashMap<>();
        assignment.getData().forEach(entry -> data.put(entry.getKey(), entry.getValue()));
        return data;
    }

    public static void restoreClassificationData(Classification classification, Map<String, Object> data)
    {
        classification.restoreData(data);
    }

    public static void restoreAssignmentData(Classification.Assignment assignment, Map<String, Object> data)
    {
        assignment.restoreData(data);
    }
}
