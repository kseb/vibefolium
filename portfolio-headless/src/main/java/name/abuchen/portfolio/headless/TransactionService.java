package name.abuchen.portfolio.headless;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.TreeMap;
import java.util.function.Function;

import name.abuchen.portfolio.headless.ApiDtos.MoneyValue;
import name.abuchen.portfolio.headless.ApiDtos.PriceValue;
import name.abuchen.portfolio.headless.ApiDtos.TransactionEvent;
import name.abuchen.portfolio.headless.ApiDtos.TransactionOwnerInfo;
import name.abuchen.portfolio.headless.ApiDtos.TransactionPage;
import name.abuchen.portfolio.headless.ApiDtos.TransactionTotals;
import name.abuchen.portfolio.headless.ApiDtos.TransactionType;
import name.abuchen.portfolio.model.Account;
import name.abuchen.portfolio.model.AccountTransaction;
import name.abuchen.portfolio.model.AccountTransferEntry;
import name.abuchen.portfolio.model.BuySellEntry;
import name.abuchen.portfolio.model.Client;
import name.abuchen.portfolio.model.Portfolio;
import name.abuchen.portfolio.model.PortfolioTransaction;
import name.abuchen.portfolio.model.PortfolioTransferEntry;
import name.abuchen.portfolio.model.Security;
import name.abuchen.portfolio.model.Transaction;
import name.abuchen.portfolio.model.TransactionPair;
import name.abuchen.portfolio.money.Values;

final class TransactionService
{
    private static final int MAX_PAGE_SIZE = 200;

    private final Client client;

    TransactionService(Client client)
    {
        this.client = client;
    }

    TransactionPage getTransactions(LocalDate from, LocalDate to, String type, String securityId, String accountId,
                    String portfolioId, int page, int size)
    {
        validate(from, to, type, securityId, accountId, portfolioId, page, size);
        TransactionType requestedType = parseType(type);

        List<TransactionEvent> matches = client.getAllTransactions().stream().map(this::map)
                        .filter(transaction -> from == null || !transaction.dateTime().toLocalDate().isBefore(from))
                        .filter(transaction -> to == null || !transaction.dateTime().toLocalDate().isAfter(to))
                        .filter(transaction -> requestedType == null || transaction.type() == requestedType)
                        .filter(transaction -> securityId == null || securityId.equals(transaction.securityId()))
                        .filter(transaction -> accountId == null || matchesAccount(transaction, accountId))
                        .filter(transaction -> portfolioId == null || matchesPortfolio(transaction, portfolioId))
                        .sorted(Comparator.comparing(TransactionEvent::dateTime).reversed()
                                        .thenComparing(TransactionEvent::id))
                        .toList();

        int fromIndex = (int) Math.min((long) page * size, matches.size());
        int toIndex = Math.min(fromIndex + size, matches.size());
        int totalPages = matches.isEmpty() ? 0 : (matches.size() + size - 1) / size;
        return new TransactionPage(List.copyOf(matches.subList(fromIndex, toIndex)), page, size, matches.size(),
                        totalPages, totals(matches, securityId != null));
    }

    static TransactionTotals totals(List<TransactionEvent> transactions, boolean includeShares)
    {
        BigDecimal shares = includeShares
                        ? transactions.stream().map(TransactionEvent::shares).filter(value -> value != null)
                                        .reduce(BigDecimal.ZERO, BigDecimal::add)
                        : null;
        return new TransactionTotals(shares, sumMoney(transactions, TransactionEvent::amount),
                        sumMoney(transactions, TransactionEvent::fees), sumMoney(transactions, TransactionEvent::taxes));
    }

    private static List<MoneyValue> sumMoney(List<TransactionEvent> transactions,
                    Function<TransactionEvent, MoneyValue> extractor)
    {
        var sums = new TreeMap<String, BigDecimal>();
        transactions.stream().map(extractor).filter(value -> value != null)
                        .forEach(value -> sums.merge(value.currency(), value.amount(), BigDecimal::add));
        return sums.entrySet().stream().map(entry -> new MoneyValue(entry.getValue(), entry.getKey())).toList();
    }

    private TransactionEvent map(TransactionPair<?> pair)
    {
        Transaction transaction = pair.getTransaction();
        var type = mapType(transaction);
        Security security = transaction.getSecurity();
        Account account = pair.getOwner() instanceof Account value ? value : null;
        Portfolio portfolio = pair.getOwner() instanceof Portfolio value ? value : null;
        TransactionOwnerInfo sourceAccount = null;
        TransactionOwnerInfo destinationAccount = null;
        TransactionOwnerInfo sourcePortfolio = null;
        TransactionOwnerInfo destinationPortfolio = null;
        MoneyValue sourceAmount = null;
        MoneyValue destinationAmount = null;

        if (transaction.getCrossEntry() instanceof BuySellEntry entry)
        {
            account = entry.getAccount();
            portfolio = entry.getPortfolio();
        }
        else if (transaction.getCrossEntry() instanceof AccountTransferEntry entry)
        {
            account = entry.getSourceAccount();
            sourceAccount = owner(entry.getSourceAccount());
            destinationAccount = owner(entry.getTargetAccount());
            sourceAmount = money(entry.getSourceTransaction());
            destinationAmount = money(entry.getTargetTransaction());
        }
        else if (transaction.getCrossEntry() instanceof PortfolioTransferEntry entry)
        {
            portfolio = entry.getSourcePortfolio();
            sourcePortfolio = owner(entry.getSourcePortfolio());
            destinationPortfolio = owner(entry.getTargetPortfolio());
        }

        BigDecimal shares = transaction.getShares() == 0 ? null
                        : BigDecimal.valueOf(transaction.getShares(), Values.Share.precision());
        PriceValue price = transaction instanceof PortfolioTransaction portfolioTransaction
                        && portfolioTransaction.getShares() != 0
                                        ? new PriceValue(BigDecimal.valueOf(
                                                        portfolioTransaction.getGrossPricePerShare().getAmount(),
                                                        Values.Quote.precision()), transaction.getCurrencyCode())
                                        : null;
        MoneyValue grossAmount = type == TransactionType.BUY || type == TransactionType.SELL
                        || type == TransactionType.DIVIDEND ? PortfolioService.moneyValue(transaction.getGrossValue())
                                        : null;

        return new TransactionEvent(transaction.getUUID(), transaction.getDateTime(), type,
                        security != null ? security.getUUID() : null, security != null ? security.getName() : null,
                        account != null ? account.getUUID() : null, account != null ? account.getName() : null,
                        portfolio != null ? portfolio.getUUID() : null, portfolio != null ? portfolio.getName() : null,
                        sourceAccount, destinationAccount, sourcePortfolio, destinationPortfolio, shares, price,
                        PortfolioService.moneyValue(transaction.getMonetaryAmount()), grossAmount,
                        unitValue(transaction, Transaction.Unit.Type.FEE),
                        unitValue(transaction, Transaction.Unit.Type.TAX), sourceAmount, destinationAmount,
                        transaction.getCurrencyCode(), transaction.getNote(), null);
    }

    private void validate(LocalDate from, LocalDate to, String type, String securityId, String accountId,
                    String portfolioId, int page, int size)
    {
        if (from != null && to != null && from.isAfter(to))
            throw new IllegalArgumentException("Query parameter 'from' must not be after 'to'"); //$NON-NLS-1$
        parseType(type);
        if (page < 0)
            throw new IllegalArgumentException("Query parameter 'page' must be zero or greater"); //$NON-NLS-1$
        if (size < 1 || size > MAX_PAGE_SIZE)
            throw new IllegalArgumentException("Query parameter 'size' must be between 1 and " + MAX_PAGE_SIZE); //$NON-NLS-1$
        if (securityId != null && client.getSecurities().stream().noneMatch(s -> securityId.equals(s.getUUID())))
            throw new ResourceNotFoundException("Security not found: " + securityId); //$NON-NLS-1$
        if (accountId != null && client.getAccounts().stream().noneMatch(a -> accountId.equals(a.getUUID())))
            throw new ResourceNotFoundException("Account not found: " + accountId); //$NON-NLS-1$
        if (portfolioId != null && client.getPortfolios().stream().noneMatch(p -> portfolioId.equals(p.getUUID())))
            throw new ResourceNotFoundException("Portfolio not found: " + portfolioId); //$NON-NLS-1$
    }

    private static TransactionType parseType(String type)
    {
        if (type == null || type.isBlank())
            return null;
        try
        {
            return TransactionType.valueOf(type.toUpperCase(Locale.ROOT));
        }
        catch (IllegalArgumentException exception)
        {
            throw new IllegalArgumentException("Unknown transaction type: " + type); //$NON-NLS-1$
        }
    }

    private static TransactionType mapType(Transaction transaction)
    {
        if (transaction instanceof PortfolioTransaction portfolioTransaction)
        {
            return switch (portfolioTransaction.getType())
            {
                case BUY -> TransactionType.BUY;
                case SELL -> TransactionType.SELL;
                case TRANSFER_IN, TRANSFER_OUT -> TransactionType.TRANSFER;
                case DELIVERY_INBOUND -> TransactionType.DELIVERY_INBOUND;
                case DELIVERY_OUTBOUND -> TransactionType.DELIVERY_OUTBOUND;
            };
        }

        AccountTransaction.Type type = ((AccountTransaction) transaction).getType();
        return switch (type)
        {
            case DEPOSIT -> TransactionType.DEPOSIT;
            case REMOVAL -> TransactionType.WITHDRAWAL;
            case INTEREST -> TransactionType.INTEREST;
            case INTEREST_CHARGE -> TransactionType.INTEREST_CHARGE;
            case DIVIDENDS -> TransactionType.DIVIDEND;
            case FEES -> TransactionType.FEES;
            case FEES_REFUND -> TransactionType.FEES_REFUND;
            case TAXES -> TransactionType.TAXES;
            case TAX_REFUND -> TransactionType.TAX_REFUND;
            case BUY -> TransactionType.BUY;
            case SELL -> TransactionType.SELL;
            case TRANSFER_IN, TRANSFER_OUT -> TransactionType.TRANSFER;
        };
    }

    private static boolean matchesAccount(TransactionEvent transaction, String accountId)
    {
        return accountId.equals(transaction.accountId()) || hasId(transaction.sourceAccount(), accountId)
                        || hasId(transaction.destinationAccount(), accountId);
    }

    private static boolean matchesPortfolio(TransactionEvent transaction, String portfolioId)
    {
        return portfolioId.equals(transaction.portfolioId()) || hasId(transaction.sourcePortfolio(), portfolioId)
                        || hasId(transaction.destinationPortfolio(), portfolioId);
    }

    private static boolean hasId(TransactionOwnerInfo owner, String id)
    {
        return owner != null && id.equals(owner.id());
    }

    private static TransactionOwnerInfo owner(Account account)
    {
        return account != null ? new TransactionOwnerInfo(account.getUUID(), account.getName()) : null;
    }

    private static TransactionOwnerInfo owner(Portfolio portfolio)
    {
        return portfolio != null ? new TransactionOwnerInfo(portfolio.getUUID(), portfolio.getName()) : null;
    }

    private static MoneyValue money(Transaction transaction)
    {
        return transaction != null ? PortfolioService.moneyValue(transaction.getMonetaryAmount()) : null;
    }

    private static MoneyValue unitValue(Transaction transaction, Transaction.Unit.Type type)
    {
        return transaction.getUnit(type).isPresent() ? PortfolioService.moneyValue(transaction.getUnitSum(type)) : null;
    }
}
