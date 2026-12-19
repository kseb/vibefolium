package name.abuchen.portfolio.headless;

import java.util.ArrayList;
import java.util.List;
import name.abuchen.portfolio.datatransfer.Extractor.TransactionItem;
import name.abuchen.portfolio.datatransfer.Extractor.Item;
import name.abuchen.portfolio.datatransfer.ImportAction;
import name.abuchen.portfolio.datatransfer.actions.CheckTransactionDateAction;
import name.abuchen.portfolio.datatransfer.actions.CheckValidTypesAction;
import name.abuchen.portfolio.datatransfer.actions.CheckSecurityRelatedValuesAction;
import name.abuchen.portfolio.datatransfer.actions.DetectDuplicatesAction;
import name.abuchen.portfolio.datatransfer.actions.CheckCurrenciesAction;
import name.abuchen.portfolio.datatransfer.actions.CheckForexGrossValueAction;
import name.abuchen.portfolio.model.Account;
import name.abuchen.portfolio.model.AccountTransaction;
import name.abuchen.portfolio.model.Client;
import name.abuchen.portfolio.model.Portfolio;
import name.abuchen.portfolio.model.Security;

/** Shared PP validation for manual bookings and file imports. */
final class ImportedItemSupport
{
    record Validation(boolean blocking, boolean duplicate, List<String> messages) {
    }

    static List<ImportAction> actions(Client client)
    {
        return List.of(new CheckTransactionDateAction(), new CheckValidTypesAction(),
                        new CheckSecurityRelatedValuesAction(), new DetectDuplicatesAction(client),
                        new CheckCurrenciesAction(), new CheckForexGrossValueAction());
    }

    static Validation validate(Client client, Item item, ImportAction.Context context)
    {
        return validate(item, context, actions(client));
    }

    static Validation validateStatementNetDividend(Client client, TransactionItem item, ImportAction.Context context)
    {
        if (!(item.getSubject() instanceof AccountTransaction transaction))
            throw new IllegalArgumentException("A statement net dividend requires an account transaction.");
        var account = context.getAccount(transaction.getCurrencyCode());
        if (transaction.getType() != AccountTransaction.Type.DIVIDENDS || transaction.getSecurity() == null
                        || account == null || !account.getCurrencyCode().equals(transaction.getCurrencyCode())
                        || transaction.getUnits().findAny().isPresent())
            throw new IllegalArgumentException("A statement net dividend requires a security, account amount and no tax or FX units.");
        // The statement proves the net credit in the account currency. It supplies no security-currency gross value.
        return validate(item, context,
                        actions(client).stream().filter(action -> !(action instanceof CheckCurrenciesAction)).toList());
    }

    private static Validation validate(Item item, ImportAction.Context context, List<ImportAction> checks)
    {
        boolean blocking = item.isFailure() || item.isSkipped(), duplicate = false;
        var messages = new ArrayList<String>();
        if (item.getFailureMessage() != null)
            messages.add(item.getFailureMessage());
        if (!blocking)
            for (var action : checks)
            {
                var status = item.apply(action, context);
                if (status.getMessage() != null)
                    messages.add(status.getMessage());
                blocking |= status.getCode() == ImportAction.Status.Code.ERROR
                                || status.getCode() == ImportAction.Status.Code.SKIP;
                duplicate |= action instanceof DetectDuplicatesAction
                                && status.getCode() == ImportAction.Status.Code.WARNING;
            }
        return new Validation(blocking, duplicate, List.copyOf(messages));
    }

    static Account account(Client client, String id)
    {
        return client.getAccounts().stream().filter(a -> a.getUUID().equals(id)).findFirst()
                        .orElseThrow(() -> new ResourceNotFoundException("Account not found"));
    }

    static Portfolio portfolio(Client client, String id)
    {
        return client.getPortfolios().stream().filter(p -> p.getUUID().equals(id)).findFirst()
                        .orElseThrow(() -> new ResourceNotFoundException("Portfolio not found"));
    }

    static Security security(Client client, String id)
    {
        return client.getSecurities().stream().filter(s -> s.getUUID().equals(id)).findFirst()
                        .orElseThrow(() -> new ResourceNotFoundException("Security not found"));
    }

    static ImportAction.Context context(Client client, String accountId, String portfolioId, String targetAccountId,
                    String targetPortfolioId)
    {
        return new ImportAction.Context()
        {
            public Account getAccount(String currency)
            {
                return blank(accountId) ? null : account(client, accountId);
            }

            public Portfolio getPortfolio()
            {
                return blank(portfolioId) ? null : portfolio(client, portfolioId);
            }

            public Account getSecondaryAccount(String currency)
            {
                return blank(targetAccountId) ? null : account(client, targetAccountId);
            }

            public Portfolio getSecondaryPortfolio()
            {
                return blank(targetPortfolioId) ? null : portfolio(client, targetPortfolioId);
            }
        };
    }

    static boolean blank(String value)
    {
        return value == null || value.isBlank();
    }
}
