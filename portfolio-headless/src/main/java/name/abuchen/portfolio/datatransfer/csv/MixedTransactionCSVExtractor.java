package name.abuchen.portfolio.datatransfer.csv;

import java.text.MessageFormat;
import java.text.ParseException;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.StringJoiner;

import name.abuchen.portfolio.Messages;
import name.abuchen.portfolio.datatransfer.Extractor;
import name.abuchen.portfolio.datatransfer.ExtractorUtils;
import name.abuchen.portfolio.datatransfer.csv.CSVImporter.AmountField;
import name.abuchen.portfolio.datatransfer.csv.CSVImporter.Column;
import name.abuchen.portfolio.datatransfer.csv.CSVImporter.DateField;
import name.abuchen.portfolio.datatransfer.csv.CSVImporter.EnumField;
import name.abuchen.portfolio.datatransfer.csv.CSVImporter.EnumMapFormat;
import name.abuchen.portfolio.datatransfer.csv.CSVImporter.Field;
import name.abuchen.portfolio.datatransfer.csv.CSVImporter.FieldFormat;
import name.abuchen.portfolio.datatransfer.csv.CSVImporter.ISINField;
import name.abuchen.portfolio.model.AccountTransaction;
import name.abuchen.portfolio.model.AccountTransferEntry;
import name.abuchen.portfolio.model.BuySellEntry;
import name.abuchen.portfolio.model.Client;
import name.abuchen.portfolio.model.PortfolioTransaction;
import name.abuchen.portfolio.model.PortfolioTransferEntry;
import name.abuchen.portfolio.model.Security;
import name.abuchen.portfolio.model.Transaction.Unit;
import name.abuchen.portfolio.money.CurrencyUnit;
import name.abuchen.portfolio.money.Money;

/**
 * Unified CSV transaction extractor that maps source rows to the full set of
 * supported Portfolio Performance transaction types - both portfolio/security
 * transactions and account/cash transactions - in a single import batch.
 */
/* package */ class MixedTransactionCSVExtractor extends BaseCSVExtractor
{
    /**
     * Unified target-type catalog. Each constant maps to a concrete, existing
     * Portfolio Performance transaction type. The enum name is the stable
     * target-type code persisted in profiles and exchanged with the web UI.
     */
    enum Type
    {
        // Trading (portfolio / security)
        BUY(PortfolioTransaction.Type.BUY), SELL(PortfolioTransaction.Type.SELL),
        // Security movements
        DELIVERY_INBOUND(PortfolioTransaction.Type.DELIVERY_INBOUND),
        DELIVERY_OUTBOUND(PortfolioTransaction.Type.DELIVERY_OUTBOUND),
        PORTFOLIO_TRANSFER_IN(PortfolioTransaction.Type.TRANSFER_IN),
        PORTFOLIO_TRANSFER_OUT(PortfolioTransaction.Type.TRANSFER_OUT),
        // Cash (account)
        DEPOSIT(AccountTransaction.Type.DEPOSIT), REMOVAL(AccountTransaction.Type.REMOVAL),
        DIVIDENDS(AccountTransaction.Type.DIVIDENDS), INTEREST(AccountTransaction.Type.INTEREST),
        INTEREST_CHARGE(AccountTransaction.Type.INTEREST_CHARGE), FEES(AccountTransaction.Type.FEES),
        FEES_REFUND(AccountTransaction.Type.FEES_REFUND), TAXES(AccountTransaction.Type.TAXES),
        TAX_REFUND(AccountTransaction.Type.TAX_REFUND),
        // Transfers (cash)
        TRANSFER_IN(AccountTransaction.Type.TRANSFER_IN), TRANSFER_OUT(AccountTransaction.Type.TRANSFER_OUT);

        private final Enum<?> delegate;

        Type(Enum<?> delegate)
        {
            this.delegate = delegate;
        }

        @Override
        public String toString()
        {
            return delegate.toString();
        }

        String defaultPattern()
        {
            // Preserve the historical "Withdrawal|Removal" default so that CSV
            // files exported before the label change continue to be matched.
            return this == REMOVAL ? "Withdrawal|Removal" : toString(); //$NON-NLS-1$
        }
    }

    private static final class TypeField extends EnumField<Type>
    {
        /* package */ TypeField()
        {
            super(FieldCode.TYPE, Messages.CSVColumn_Type, Type.class);
        }

        @Override
        public FieldFormat guessFormat(Client client, String value)
        {
            var format = new EnumMapFormat<>(Type.class);
            format.map().clear();
            for (Type type : Type.values())
                format.map().put(type, type.defaultPattern());
            return new FieldFormat(null, format);
        }
    }

    /* package */ MixedTransactionCSVExtractor(Client client)
    {
        super(client, "Transactions"); //$NON-NLS-1$

        var fields = getFields();
        fields.add(new DateField(FieldCode.DATE, Messages.CSVColumn_Date));
        fields.add(new Field(FieldCode.TIME, Messages.CSVColumn_Time).setOptional(true));
        fields.add(new ISINField(FieldCode.ISIN, Messages.CSVColumn_ISIN).setOptional(true));
        fields.add(new Field(FieldCode.TICKER, Messages.CSVColumn_TickerSymbol).setOptional(true));
        fields.add(new Field(FieldCode.WKN, Messages.CSVColumn_WKN).setOptional(true));
        fields.add(new Field(FieldCode.NAME, Messages.CSVColumn_SecurityName).setOptional(true));
        fields.add(new AmountField(FieldCode.VALUE, Messages.CSVColumn_Value));
        fields.add(new Field(FieldCode.CURRENCY, Messages.CSVColumn_TransactionCurrency).setOptional(true));
        fields.add(new TypeField().setOptional(true));
        fields.add(new AmountField(FieldCode.SHARES, Messages.CSVColumn_Shares).setOptional(true));
        fields.add(new Field(FieldCode.NOTE, Messages.CSVColumn_Note).setOptional(true));
        fields.add(new AmountField(FieldCode.TAXES, Messages.CSVColumn_Taxes).setOptional(true));
        fields.add(new AmountField(FieldCode.FEES, Messages.CSVColumn_Fees).setOptional(true));
        fields.add(new AmountField(FieldCode.GROSS, Messages.CSVColumn_GrossAmount).setOptional(true));
        fields.add(new Field(FieldCode.CURRENCY_GROSS, Messages.CSVColumn_CurrencyGrossAmount).setOptional(true));
        fields.add(new AmountField(FieldCode.EXCHANGE_RATE, Messages.CSVColumn_ExchangeRate).setOptional(true));
        fields.add(new Field(FieldCode.ACCOUNT, Messages.CSVColumn_AccountName).setOptional(true));
        fields.add(new Field(FieldCode.ACCOUNT_2ND, Messages.CSVColumn_AccountName2nd).setOptional(true));
        fields.add(new Field(FieldCode.PORTFOLIO, Messages.CSVColumn_PortfolioName).setOptional(true));
        fields.add(new Field(FieldCode.PORTFOLIO_2ND, Messages.CSVColumn_PortfolioName2nd).setOptional(true));
    }

    @Override
    public String getCode()
    {
        return "transaction"; //$NON-NLS-1$
    }

    @Override
    void extract(List<Item> items, String[] rawValues, Map<String, Column> field2column) throws ParseException
    {
        var amount = getMoney(rawValues, field2column);

        var date = getDate(FieldCode.DATE, FieldCode.TIME, rawValues, field2column);
        if (date == null)
            throw new ParseException(MessageFormat.format(Messages.CSVImportMissingField, Messages.CSVColumn_Date), 0);

        var note = getText(FieldCode.NOTE, rawValues, field2column);

        var type = resolveType(rawValues, field2column, amount);

        var shares = getShares(FieldCode.SHARES, rawValues, field2column);
        var taxes = getAmount(FieldCode.TAXES, rawValues, field2column);
        var fees = getAmount(FieldCode.FEES, rawValues, field2column);

        Optional<Unit> grossAmount = extractGrossAmount(rawValues, field2column, amount);

        var account = getAccount(getClient(), rawValues, field2column);
        var account2nd = getAccount(getClient(), rawValues, field2column, true);
        var portfolio = getPortfolio(getClient(), rawValues, field2column);
        var portfolio2nd = getPortfolio(getClient(), rawValues, field2column, true);

        Item item = switch (type)
        {
            case BUY, SELL -> createBuySell(rawValues, field2column, type, amount, date, note, shares, taxes, fees,
                            grossAmount);
            case DELIVERY_INBOUND, DELIVERY_OUTBOUND -> createDelivery(rawValues, field2column, type, amount, date,
                            note, shares, taxes, fees, grossAmount);
            case PORTFOLIO_TRANSFER_IN, PORTFOLIO_TRANSFER_OUT -> createPortfolioTransfer(rawValues, field2column, type,
                            amount, date, note, shares);
            case TRANSFER_IN, TRANSFER_OUT -> createAccountTransfer(type, amount, date, note, grossAmount);
            default -> createAccountTransaction(rawValues, field2column, type, amount, date, note, shares, taxes, fees,
                            grossAmount);
        };

        item.setAccountPrimary(account);
        item.setAccountSecondary(account2nd);
        item.setPortfolioPrimary(portfolio);
        item.setPortfolioSecondary(portfolio2nd);

        items.add(item);
    }

    private Type resolveType(String[] rawValues, Map<String, Column> field2column, Money amount) throws ParseException
    {
        String rawType = getText(FieldCode.TYPE, rawValues, field2column);
        if (rawType != null)
        {
            Type type = null;
            try
            {
                type = getEnum(FieldCode.TYPE, Type.class, rawValues, field2column);
            }
            catch (ParseException e)
            {
                // the source value did not match any configured mapping rule
            }
            if (type == null)
                type = resolveLegacyAlias(rawType);
            if (type == null)
                throw new ParseException("Unmapped transaction type: " + rawType, 0); //$NON-NLS-1$
            return type;
        }

        // No transaction-type information in the row: keep the legacy
        // sign-based inference for plain single-family files.
        return amount.isNegative() ? Type.REMOVAL : hasSecurityInfo(rawValues, field2column) ? Type.DIVIDENDS
                        : Type.DEPOSIT;
    }

    private static Type resolveLegacyAlias(String rawType)
    {
        if (rawType.equalsIgnoreCase("WITHDRAWAL")) //$NON-NLS-1$
            return Type.REMOVAL;
        return null;
    }

    private boolean hasSecurityInfo(String[] rawValues, Map<String, Column> field2column)
    {
        return getText(FieldCode.ISIN, rawValues, field2column) != null
                        || getText(FieldCode.TICKER, rawValues, field2column) != null
                        || getText(FieldCode.WKN, rawValues, field2column) != null
                        || getText(FieldCode.NAME, rawValues, field2column) != null;
    }

    private Item createBuySell(String[] rawValues, Map<String, Column> field2column, Type type, Money amount,
                    LocalDateTime date, String note, Long shares, Long taxes, Long fees, Optional<Unit> grossAmount)
                    throws ParseException
    {
        var security = requireSecurity(rawValues, field2column);
        requireShares(shares);

        var buySellEntry = new BuySellEntry();
        buySellEntry.setType(PortfolioTransaction.Type.valueOf(type.name()));
        buySellEntry.setAmount(Math.abs(amount.getAmount()));
        buySellEntry.setShares(Math.abs(shares));
        buySellEntry.setCurrencyCode(amount.getCurrencyCode());
        buySellEntry.setSecurity(security);
        buySellEntry.setDate(date);
        buySellEntry.setNote(note);

        if (grossAmount.isPresent())
            buySellEntry.getPortfolioTransaction().addUnit(grossAmount.get());

        if (taxes != null && taxes.longValue() != 0)
            buySellEntry.getPortfolioTransaction().addUnit(new Unit(Unit.Type.TAX,
                            Money.of(buySellEntry.getPortfolioTransaction().getCurrencyCode(), Math.abs(taxes))));

        if (fees != null && fees.longValue() != 0)
            buySellEntry.getPortfolioTransaction().addUnit(new Unit(Unit.Type.FEE,
                            Money.of(buySellEntry.getPortfolioTransaction().getCurrencyCode(), Math.abs(fees))));

        if (!grossAmount.isPresent())
            createGrossValueIfNecessary(rawValues, field2column, buySellEntry.getPortfolioTransaction());

        ExtractorUtils.fixGrossValueBuySell().accept(buySellEntry);

        if (buySellEntry.getPortfolioTransaction().getAmount() == 0L
                        && buySellEntry.getPortfolioTransaction().getType() == PortfolioTransaction.Type.SELL)
        {
            var tx = buySellEntry.getPortfolioTransaction();
            return new TransactionItem(convertToOutboundDelivery(tx));
        }

        return new BuySellEntryItem(buySellEntry);
    }

    private Item createDelivery(String[] rawValues, Map<String, Column> field2column, Type type, Money amount,
                    LocalDateTime date, String note, Long shares, Long taxes, Long fees, Optional<Unit> grossAmount)
                    throws ParseException
    {
        var security = requireSecurity(rawValues, field2column);
        requireShares(shares);

        var t = new PortfolioTransaction();
        t.setType(PortfolioTransaction.Type.valueOf(type.name()));
        t.setSecurity(security);
        t.setDateTime(date);
        t.setAmount(Math.abs(amount.getAmount()));
        t.setCurrencyCode(amount.getCurrencyCode());
        t.setShares(shares);
        t.setNote(note);

        if (grossAmount.isPresent())
            t.addUnit(grossAmount.get());

        if (fees != null && fees.longValue() != 0)
            t.addUnit(new Unit(Unit.Type.FEE, Money.of(amount.getCurrencyCode(), Math.abs(fees))));

        if (taxes != null && taxes.longValue() != 0)
            t.addUnit(new Unit(Unit.Type.TAX, Money.of(amount.getCurrencyCode(), Math.abs(taxes))));

        if (!grossAmount.isPresent())
            createGrossValueIfNecessary(rawValues, field2column, t);

        ExtractorUtils.fixGrossValue().accept(t);

        return new TransactionItem(t);
    }

    private Item createPortfolioTransfer(String[] rawValues, Map<String, Column> field2column, Type type,
                    Money amount, LocalDateTime date, String note, Long shares) throws ParseException
    {
        var security = requireSecurity(rawValues, field2column);
        requireShares(shares);

        var entry = new PortfolioTransferEntry();
        entry.setSecurity(security);
        entry.setDate(date);
        entry.setAmount(Math.abs(amount.getAmount()));
        entry.setCurrencyCode(amount.getCurrencyCode());
        entry.setShares(shares);
        entry.setNote(note);

        return new PortfolioTransferItem(entry);
    }

    private Item createAccountTransfer(Type type, Money amount, LocalDateTime date, String note,
                    Optional<Unit> grossAmount)
    {
        var entry = new AccountTransferEntry();
        if (grossAmount.isPresent())
        {
            var grossAmountUnit = grossAmount.get();
            entry.getSourceTransaction().setMonetaryAmount(grossAmountUnit.getAmount());
            entry.getTargetTransaction().setMonetaryAmount(grossAmountUnit.getForex());
            entry.getSourceTransaction().addUnit(grossAmountUnit);
        }
        else
        {
            entry.setAmount(Math.abs(amount.getAmount()));
            entry.setCurrencyCode(amount.getCurrencyCode());
        }
        entry.setDate(date);
        entry.setNote(note);
        return new AccountTransferItem(entry, type == Type.TRANSFER_OUT);
    }

    private Item createAccountTransaction(String[] rawValues, Map<String, Column> field2column, Type type,
                    Money amount, LocalDateTime date, String note, Long shares, Long taxes, Long fees,
                    Optional<Unit> grossAmount) throws ParseException
    {
        Security security = null;
        if (type == Type.DIVIDENDS)
        {
            security = resolveSecurity(rawValues, field2column);
            if (security == null)
                throw new ParseException(MessageFormat.format(Messages.CSVImportMissingSecurity,
                                new StringJoiner(", ").add(Messages.CSVColumn_ISIN) //$NON-NLS-1$
                                                .add(Messages.CSVColumn_TickerSymbol).add(Messages.CSVColumn_WKN)
                                                .toString()),
                                0);
        }
        else if (type == Type.TAXES || type == Type.TAX_REFUND || type == Type.FEES || type == Type.FEES_REFUND)
        {
            security = resolveSecurity(rawValues, field2column);
        }

        var t = new AccountTransaction();
        t.setType(AccountTransaction.Type.valueOf(type.name()));
        t.setAmount(Math.abs(amount.getAmount()));
        t.setCurrencyCode(amount.getCurrencyCode());
        if (type == Type.DIVIDENDS || type == Type.TAXES || type == Type.TAX_REFUND || type == Type.FEES
                        || type == Type.FEES_REFUND)
            t.setSecurity(security);
        t.setDateTime(date);
        t.setNote(note);

        if (type == Type.DIVIDENDS)
        {
            if (shares != null)
                t.setShares(Math.abs(shares));

            if (taxes != null && taxes.longValue() != 0)
                t.addUnit(new Unit(Unit.Type.TAX, Money.of(t.getCurrencyCode(), Math.abs(taxes))));

            if (fees != null && fees.longValue() != 0)
                t.addUnit(new Unit(Unit.Type.FEE, Money.of(t.getCurrencyCode(), Math.abs(fees))));
        }

        if (type == Type.INTEREST && taxes != null && taxes.longValue() != 0)
            t.addUnit(new Unit(Unit.Type.TAX, Money.of(t.getCurrencyCode(), Math.abs(taxes))));

        if (security != null && grossAmount.isPresent())
            t.addUnit(grossAmount.get());

        return new TransactionItem(t);
    }

    private Security requireSecurity(String[] rawValues, Map<String, Column> field2column) throws ParseException
    {
        var security = resolveSecurity(rawValues, field2column);
        if (security == null)
            throw new ParseException(MessageFormat.format(Messages.CSVImportMissingSecurity,
                            new StringJoiner(", ").add(Messages.CSVColumn_ISIN) //$NON-NLS-1$
                                            .add(Messages.CSVColumn_TickerSymbol).add(Messages.CSVColumn_WKN)
                                            .toString()),
                            0);
        return security;
    }

    private Security resolveSecurity(String[] rawValues, Map<String, Column> field2column)
    {
        return getSecurity(rawValues, field2column, s -> {
            var currency = getText(FieldCode.CURRENCY_GROSS, rawValues, field2column);
            if (currency == null || currency.isEmpty())
                currency = getText(FieldCode.CURRENCY, rawValues, field2column);

            if (currency != null)
            {
                var unit = CurrencyUnit.getInstance(currency.trim());
                s.setCurrencyCode(unit == null ? getClient().getBaseCurrency() : unit.getCurrencyCode());
            }
        });
    }

    private static void requireShares(Long shares) throws ParseException
    {
        if (shares == null || shares.longValue() == 0)
            throw new ParseException(MessageFormat.format(Messages.CSVImportMissingField, Messages.CSVColumn_Shares), 0);
    }

    private PortfolioTransaction convertToOutboundDelivery(PortfolioTransaction tx)
    {
        var delivery = new PortfolioTransaction();
        delivery.setType(PortfolioTransaction.Type.DELIVERY_OUTBOUND);
        delivery.setDateTime(tx.getDateTime());
        delivery.setAmount(tx.getAmount());
        delivery.setCurrencyCode(tx.getCurrencyCode());
        delivery.setShares(tx.getShares());
        delivery.setSecurity(tx.getSecurity());
        delivery.setNote(tx.getNote());
        delivery.addUnits(tx.getUnits());
        return delivery;
    }
}
