package name.abuchen.portfolio.datatransfer.csv;

import java.text.MessageFormat;
import java.text.ParseException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import name.abuchen.portfolio.Messages;
import name.abuchen.portfolio.datatransfer.csv.CSVImporter.Column;
import name.abuchen.portfolio.datatransfer.csv.CSVImporter.EnumField;
import name.abuchen.portfolio.datatransfer.csv.CSVImporter.Field;
import name.abuchen.portfolio.model.AccountTransaction;
import name.abuchen.portfolio.model.Client;
import name.abuchen.portfolio.model.PortfolioTransaction;
import name.abuchen.portfolio.money.Money;

/** Keeps the deposit option of older web portfolio mappings. */
final class LegacyPortfolioCSVExtractor extends CSVPortfolioTransactionExtractor
{
    private enum Type
    {
        BUY(PortfolioTransaction.Type.BUY), SELL(PortfolioTransaction.Type.SELL),
        TRANSFER_IN(PortfolioTransaction.Type.TRANSFER_IN), TRANSFER_OUT(PortfolioTransaction.Type.TRANSFER_OUT),
        DELIVERY_INBOUND(PortfolioTransaction.Type.DELIVERY_INBOUND),
        DELIVERY_OUTBOUND(PortfolioTransaction.Type.DELIVERY_OUTBOUND), DEPOSIT(AccountTransaction.Type.DEPOSIT);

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
    }

    private final Field originalType;

    LegacyPortfolioCSVExtractor(Client client)
    {
        super(client);
        originalType = getField(FieldCode.TYPE);
        var type = new EnumField<>(FieldCode.TYPE, Messages.CSVColumn_Type, Type.class).setOptional(true);
        getFields().set(getFields().indexOf(originalType), type);
    }

    @Override
    void extract(List<Item> items, String[] rawValues, Map<String, Column> columns) throws ParseException
    {
        Type type = getEnum(FieldCode.TYPE, Type.class, rawValues, columns);
        if (type == null)
        {
            super.extract(items, rawValues, columns);
        }
        else if (type == Type.DEPOSIT)
        {
            var amount = getMoney(rawValues, columns);
            var date = getDate(FieldCode.DATE, FieldCode.TIME, rawValues, columns);
            if (date == null)
                throw new ParseException(MessageFormat.format(Messages.CSVImportMissingField, Messages.CSVColumn_Date), 0);

            var transaction = new AccountTransaction(AccountTransaction.Type.DEPOSIT);
            transaction.setMonetaryAmount(Money.of(amount.getCurrencyCode(), Math.abs(amount.getAmount())));
            transaction.setDateTime(date);
            transaction.setNote(getText(FieldCode.NOTE, rawValues, columns));
            var item = new TransactionItem(transaction);
            item.setAccountPrimary(getAccount(getClient(), rawValues, columns));
            items.add(item);
        }
        else
        {
            Column mapped = columns.get(FieldCode.TYPE);
            var column = new Column(mapped.getColumnIndex(), mapped.getLabel());
            column.setField(originalType);
            var originalColumns = new HashMap<>(columns);
            originalColumns.put(FieldCode.TYPE, column);
            var canonical = rawValues.clone();
            canonical[column.getColumnIndex()] = type.name();
            super.extract(items, canonical, originalColumns);
        }
    }
}
