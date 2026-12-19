package name.abuchen.portfolio.headless;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import name.abuchen.portfolio.datatransfer.Extractor;
import name.abuchen.portfolio.datatransfer.actions.InsertAction;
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
import name.abuchen.portfolio.money.CurrencyUnit;
import name.abuchen.portfolio.money.Money;
import name.abuchen.portfolio.money.Values;

/**
 * Constructs and edits real PP events on an isolated Client. No database or UI
 * formulas.
 */
final class BookingModel
{
    record UnitDraft(String type, String amount, String currency, String forexAmount, String forexCurrency,
                    String exchangeRate) {
    }

    record Draft(String type, LocalDateTime dateTime, String accountId, String portfolioId, String securityId,
                    String targetAccountId, String targetPortfolioId, String currency, String amount,
                    String targetAmount, String shares, String fees, String taxes, String forexCurrency,
                    String forexGross, String exchangeRate, String note, LocalDateTime exDate, List<UnitDraft> units,
                    List<UnitDraft> targetUnits) {
    }

    record Applied(Extractor.Item item, List<TransactionPair<?>> legs, List<String> warnings) {
    }

    static Applied apply(Client client, Draft d, TransactionPair<?> existing)
    {
        if (d == null || d.type() == null || d.dateTime() == null)
            throw new IllegalArgumentException("Type and date are required");
        if (CurrencyUnit.getInstance(d.currency()) == null)
            throw new IllegalArgumentException("Unknown currency");
        long amount = scaled(d.amount(), Values.Money.precision(), false);
        long shares = scaled(d.shares(), Values.Share.precision(), false);
        if (existing != null && !type(existing.getTransaction()).equals(d.type()))
            throw new IllegalArgumentException("The booking type cannot be changed");
        Transaction old = existing == null ? null : existing.getTransaction();
        if (existing != null)
            existing.deleteTransaction(client);
        Security security = ImportedItemSupport.blank(d.securityId()) ? null
                        : ImportedItemSupport.security(client, d.securityId());
        Extractor.Item item;
        List<TransactionPair<?>> legs;
        switch (d.type())
        {
            case "BUY", "SELL" -> {
                var account = ImportedItemSupport.account(client, d.accountId());
                var portfolio = ImportedItemSupport.portfolio(client, d.portfolioId());
                var entry = old == null ? new BuySellEntry(portfolio, account) : (BuySellEntry) old.getCrossEntry();
                entry.setAccount(account);
                entry.setPortfolio(portfolio);
                entry.setType(PortfolioTransaction.Type.valueOf(d.type()));
                entry.setDate(d.dateTime());
                entry.setSecurity(security);
                entry.setShares(shares);
                entry.setMonetaryAmount(Money.of(d.currency(), amount));
                entry.setNote(d.note());
                configureUnits(entry.getPortfolioTransaction(), d, false);
                item = new Extractor.BuySellEntryItem(entry);
                legs = List.of(new TransactionPair<>(account, entry.getAccountTransaction()),
                                new TransactionPair<>(portfolio, entry.getPortfolioTransaction()));
            }
            case "ACCOUNT_TRANSFER" -> {
                var source = ImportedItemSupport.account(client, d.accountId());
                var target = ImportedItemSupport.account(client, d.targetAccountId());
                if (source.equals(target))
                    throw new IllegalArgumentException("Transfer requires different accounts");
                var entry = old == null ? new AccountTransferEntry(source, target)
                                : (AccountTransferEntry) old.getCrossEntry();
                entry.setSourceAccount(source);
                entry.setTargetAccount(target);
                entry.setDate(d.dateTime());
                entry.setNote(d.note());
                entry.getSourceTransaction().setMonetaryAmount(Money.of(d.currency(), amount));
                long targetAmount = ImportedItemSupport.blank(d.targetAmount())
                                && d.currency().equals(target.getCurrencyCode()) ? amount
                                                : scaled(d.targetAmount(), Values.Money.precision(), true);
                entry.getTargetTransaction().setMonetaryAmount(Money.of(target.getCurrencyCode(), targetAmount));
                configureUnits(entry.getSourceTransaction(), d, false);
                configureUnits(entry.getTargetTransaction(), d, true);
                if (!source.getCurrencyCode().equals(target.getCurrencyCode()) && d.units() == null)
                    entry.getSourceTransaction().addUnit(new Transaction.Unit(Transaction.Unit.Type.GROSS_VALUE,
                                    entry.getSourceTransaction().getMonetaryAmount(),
                                    entry.getTargetTransaction().getMonetaryAmount(), decimal(d.exchangeRate())));
                item = new Extractor.AccountTransferItem(entry, true);
                legs = List.of(new TransactionPair<>(source, entry.getSourceTransaction()),
                                new TransactionPair<>(target, entry.getTargetTransaction()));
            }
            case "PORTFOLIO_TRANSFER" -> {
                var source = ImportedItemSupport.portfolio(client, d.portfolioId());
                var target = ImportedItemSupport.portfolio(client, d.targetPortfolioId());
                if (source.equals(target))
                    throw new IllegalArgumentException("Transfer requires different portfolios");
                var entry = old == null ? new PortfolioTransferEntry(source, target)
                                : (PortfolioTransferEntry) old.getCrossEntry();
                entry.setSourcePortfolio(source);
                entry.setTargetPortfolio(target);
                entry.setDate(d.dateTime());
                entry.setNote(d.note());
                entry.setSecurity(security);
                entry.setShares(shares);
                entry.setCurrencyCode(d.currency());
                entry.setAmount(amount);
                configureUnits(entry.getSourceTransaction(), d, false);
                configureUnits(entry.getTargetTransaction(), d, true);
                item = new Extractor.PortfolioTransferItem(entry);
                legs = List.of(new TransactionPair<>(source, entry.getSourceTransaction()),
                                new TransactionPair<>(target, entry.getTargetTransaction()));
            }
            case "DELIVERY_INBOUND", "DELIVERY_OUTBOUND" -> {
                var portfolio = ImportedItemSupport.portfolio(client, d.portfolioId());
                var tx = old == null ? new PortfolioTransaction() : (PortfolioTransaction) old;
                tx.setType(PortfolioTransaction.Type.valueOf(d.type()));
                tx.setDateTime(d.dateTime());
                tx.setSecurity(security);
                tx.setMonetaryAmount(Money.of(d.currency(), amount));
                tx.setShares(shares);
                tx.setNote(d.note());
                configureUnits(tx, d, false);
                item = new Extractor.TransactionItem(tx);
                legs = List.of(new TransactionPair<>(portfolio, tx));
            }
            default -> {
                var account = ImportedItemSupport.account(client, d.accountId());
                var tx = old == null ? new AccountTransaction() : (AccountTransaction) old;
                var ppType = switch (d.type())
                {
                    case "DIVIDEND" -> "DIVIDENDS";
                    case "WITHDRAWAL" -> "REMOVAL";
                    default -> d.type();
                };
                var kind = AccountTransaction.Type.valueOf(ppType);
                if (kind == AccountTransaction.Type.BUY || kind == AccountTransaction.Type.SELL
                                || kind == AccountTransaction.Type.TRANSFER_IN
                                || kind == AccountTransaction.Type.TRANSFER_OUT)
                    throw new IllegalArgumentException("A linked event is required");
                tx.setType(kind);
                tx.setDateTime(d.dateTime());
                tx.setExDate(d.exDate());
                tx.setSecurity(security);
                tx.setMonetaryAmount(Money.of(d.currency(), amount));
                tx.setShares(shares);
                tx.setNote(d.note());
                configureUnits(tx, d, false);
                item = new Extractor.TransactionItem(tx);
                legs = List.of(new TransactionPair<>(account, tx));
            }
        }
        if ((d.type().equals("BUY") || d.type().equals("SELL") || d.type().startsWith("DELIVERY")
                        || d.type().equals("PORTFOLIO_TRANSFER")) && shares == 0)
            throw new IllegalArgumentException("Share quantity must be positive");
        var context = ImportedItemSupport.context(client, d.accountId(), d.portfolioId(), d.targetAccountId(),
                        d.targetPortfolioId());
        var validation = ImportedItemSupport.validate(client, item, context);
        if (validation.blocking())
            throw new IllegalArgumentException(String.join("; ", validation.messages()));
        var status = item.apply(new InsertAction(client), context);
        if (status.getCode() != name.abuchen.portfolio.datatransfer.ImportAction.Status.Code.OK)
            throw new IllegalArgumentException(status.getMessage());
        return new Applied(item, legs, validation.messages());
    }

    static String createEntity(Client client, BookingService.EntityRequest request)
    {
        if (request == null || request.kind() == null || request.name() == null || request.name().isBlank()
                        || request.name().length() > 500)
            throw new IllegalArgumentException("A name of at most 500 characters is required");
        if (CurrencyUnit.getInstance(request.currency()) == null)
            throw new IllegalArgumentException("Unknown currency");
        return switch (request.kind())
        {
            case "ACCOUNT" -> {
                var a = new Account(request.name().trim());
                a.setCurrencyCode(request.currency());
                client.addAccount(a);
                yield a.getUUID();
            }
            case "PORTFOLIO" -> {
                var p = new Portfolio(request.name().trim());
                p.setReferenceAccount(ImportedItemSupport.account(client, request.referenceAccountId()));
                client.addPortfolio(p);
                yield p.getUUID();
            }
            case "SECURITY" -> {
                var security = new Security(request.name().trim(), request.currency());
                client.addSecurity(security);
                yield security.getUUID();
            }
            default -> throw new IllegalArgumentException("Unknown entity kind");
        };
    }

    static List<TransactionPair<?>> allLegs(Client client)
    {
        var legs = new ArrayList<TransactionPair<?>>();
        client.getAccounts().forEach(a -> a.getTransactions().forEach(tx -> legs.add(new TransactionPair<>(a, tx))));
        client.getPortfolios().forEach(p -> p.getTransactions().forEach(tx -> legs.add(new TransactionPair<>(p, tx))));
        return legs;
    }

    static String type(Transaction tx)
    {
        if (tx.getCrossEntry() instanceof AccountTransferEntry)
            return "ACCOUNT_TRANSFER";
        if (tx.getCrossEntry() instanceof PortfolioTransferEntry)
            return "PORTFOLIO_TRANSFER";
        if (tx instanceof PortfolioTransaction pt)
            return pt.getType().name();
        return switch (((AccountTransaction) tx).getType())
        {
            case DIVIDENDS -> "DIVIDEND";
            case REMOVAL -> "WITHDRAWAL";
            default -> ((AccountTransaction) tx).getType().name();
        };
    }

    static Draft draft(TransactionPair<?> pair)
    {
        Transaction tx = pair.getTransaction();
        String account = pair.getOwner() instanceof Account a ? a.getUUID() : "",
                        portfolio = pair.getOwner() instanceof Portfolio p ? p.getUUID() : "";
        String targetAccount = "", targetPortfolio = "", targetAmount = "";
        List<UnitDraft> targetUnits = null;
        if (tx.getCrossEntry() instanceof BuySellEntry e)
        {
            tx = e.getPortfolioTransaction();
            account = e.getAccount().getUUID();
            portfolio = e.getPortfolio().getUUID();
        }
        if (tx.getCrossEntry() instanceof AccountTransferEntry e)
        {
            tx = e.getSourceTransaction();
            account = e.getSourceAccount().getUUID();
            targetAccount = e.getTargetAccount().getUUID();
            targetAmount = amount(e.getTargetTransaction().getAmount());
            targetUnits = units(e.getTargetTransaction());
        }
        if (tx.getCrossEntry() instanceof PortfolioTransferEntry e)
        {
            tx = e.getSourceTransaction();
            portfolio = e.getSourcePortfolio().getUUID();
            targetPortfolio = e.getTargetPortfolio().getUUID();
            targetUnits = units(e.getTargetTransaction());
        }
        return new Draft(type(tx), tx.getDateTime(), account, portfolio,
                        tx.getSecurity() == null ? "" : tx.getSecurity().getUUID(), targetAccount, targetPortfolio,
                        tx.getCurrencyCode(), amount(tx.getAmount()), targetAmount,
                        BigDecimal.valueOf(tx.getShares(), Values.Share.precision()).toPlainString(), "0", "0", "", "",
                        "", tx.getNote(), tx instanceof AccountTransaction a ? a.getExDate() : null, units(tx),
                        targetUnits);
    }

    private static List<UnitDraft> units(Transaction tx)
    {
        return tx.getUnits().map(u -> new UnitDraft(u.getType().name(), amount(u.getAmount().getAmount()),
                        u.getAmount().getCurrencyCode(), u.getForex() == null ? "" : amount(u.getForex().getAmount()),
                        u.getForex() == null ? "" : u.getForex().getCurrencyCode(),
                        u.getExchangeRate() == null ? "" : u.getExchangeRate().toPlainString())).toList();
    }

    static String amount(long amount)
    {
        return BigDecimal.valueOf(amount, Values.Money.precision()).toPlainString();
    }

    static long scaled(String value, int precision, boolean required)
    {
        if (ImportedItemSupport.blank(value))
        {
            if (required)
                throw new IllegalArgumentException("Amount is required");
            return 0;
        }
        try
        {
            long result = new BigDecimal(value).movePointRight(precision).longValueExact();
            if (result < 0)
                throw new IllegalArgumentException("Amounts and shares must not be negative");
            return result;
        }
        catch (ArithmeticException | NumberFormatException e)
        {
            throw new IllegalArgumentException("Value exceeds PP precision or range", e);
        }
    }

    private static BigDecimal decimal(String value)
    {
        try
        {
            var result = new BigDecimal(value);
            if (result.signum() <= 0)
                throw new IllegalArgumentException("Exchange rate must be positive");
            return result;
        }
        catch (NumberFormatException | NullPointerException e)
        {
            throw new IllegalArgumentException("Exchange rate is required", e);
        }
    }

    private static void configureUnits(Transaction tx, Draft d, boolean target)
    {
        tx.clearUnits();
        var supplied = target ? d.targetUnits() : d.units();
        if (supplied != null)
        {
            for (var unit : supplied)
            {
                Money amount = Money.of(unit.currency(), scaled(unit.amount(), Values.Money.precision(), true));
                var kind = Transaction.Unit.Type.valueOf(unit.type());
                tx.addUnit(ImportedItemSupport.blank(unit.forexCurrency()) ? new Transaction.Unit(kind, amount)
                                : new Transaction.Unit(kind, amount,
                                                Money.of(unit.forexCurrency(), scaled(unit.forexAmount(),
                                                                Values.Money.precision(), true)),
                                                decimal(unit.exchangeRate())));
            }
            return;
        }
        if (target)
            return;
        for (var kind : List.of(Transaction.Unit.Type.FEE, Transaction.Unit.Type.TAX))
        {
            long amount = scaled(kind == Transaction.Unit.Type.FEE ? d.fees() : d.taxes(), Values.Money.precision(),
                            false);
            if (amount != 0)
                tx.addUnit(new Transaction.Unit(kind, Money.of(tx.getCurrencyCode(), amount)));
        }
        if (!ImportedItemSupport.blank(d.forexCurrency()) && !d.type().equals("ACCOUNT_TRANSFER"))
            tx.addUnit(new Transaction.Unit(Transaction.Unit.Type.GROSS_VALUE, tx.getGrossValue(),
                            Money.of(d.forexCurrency(), scaled(d.forexGross(), Values.Money.precision(), true)),
                            decimal(d.exchangeRate())));
    }
}
