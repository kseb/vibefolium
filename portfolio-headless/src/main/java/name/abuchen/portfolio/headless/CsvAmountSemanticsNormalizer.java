package name.abuchen.portfolio.headless;

import java.math.BigDecimal;
import java.text.ParseException;
import java.util.List;
import java.util.Set;

import name.abuchen.portfolio.datatransfer.Extractor;
import name.abuchen.portfolio.datatransfer.Extractor.Item;
import name.abuchen.portfolio.datatransfer.ExtractorUtils;
import name.abuchen.portfolio.datatransfer.csv.CSVImporter;
import name.abuchen.portfolio.headless.ApiDtos.CsvAmountSemantics;
import name.abuchen.portfolio.model.AccountTransaction;
import name.abuchen.portfolio.model.BuySellEntry;
import name.abuchen.portfolio.model.Transaction;
import name.abuchen.portfolio.model.Transaction.Unit;
import name.abuchen.portfolio.money.Money;
import name.abuchen.portfolio.money.Values;

/**
 * Applies the user-selected meaning of the mapped CSV amount column after the
 * Portfolio Performance {@link CSVImporter} has created its regular domain
 * items. The booked amount and fee, tax and FX units stay on the original
 * transaction, as in the PP CSV extractors. When the mapped amount excludes
 * charges, convert it to the booked amount using the PP transaction direction.
 */
final class CsvAmountSemanticsNormalizer
{
    private static final String FEES = "fees"; //$NON-NLS-1$
    private static final String TAXES = "taxes"; //$NON-NLS-1$

    private CsvAmountSemanticsNormalizer()
    {
    }

    /** Capture mapped charges while source rows still use the PP parser's numbering. */
    static void attachMappedCharges(CSVImporter importer, List<Item> items)
    {
        for (Item item : items)
        {
            if (item instanceof Extractor.SecurityItem)
                continue;
            try
            {
                Charges mapped = charges(importer, item);
                if (hasMappedValue(importer, item, TAXES))
                    item.setData("headless.csv.mappedTax", mapped.taxes());
                if (hasMappedValue(importer, item, FEES))
                    item.setData("headless.csv.mappedFee", mapped.fees());
                if (mapped.total() == 0)
                    continue;
                Transaction transaction = item.getSubject() instanceof BuySellEntry entry ? entry.getPortfolioTransaction()
                                : item.getSubject() instanceof Transaction value ? value : null;
                if (transaction == null)
                {
                    item.setFailureMessage("A transfer with charges requires an explicit fee or tax transaction");
                    continue;
                }
                if (transaction instanceof AccountTransaction account && switch (account.getType())
                {
                    case FEES, FEES_REFUND, TAXES, TAX_REFUND -> true;
                    default -> false;
                })
                {
                    item.setFailureMessage("Fee and tax transactions cannot contain additional fee or tax components");
                    continue;
                }
                if (mapped.fees() > 0 && transaction.getUnitSum(Unit.Type.FEE).isZero())
                    transaction.addUnit(new Unit(Unit.Type.FEE, Money.of(transaction.getCurrencyCode(), mapped.fees())));
                if (mapped.taxes() > 0 && transaction.getUnitSum(Unit.Type.TAX).isZero())
                    transaction.addUnit(new Unit(Unit.Type.TAX, Money.of(transaction.getCurrencyCode(), mapped.taxes())));
            }
            catch (ParseException e)
            {
                item.setFailureMessage(e.getMessage());
            }
        }
    }

    static void normalizeEmbedded(List<Item> extracted, CsvAmountSemantics semantics, Set<Item> inferredGross)
    {
        for (Item item : extracted)
        {
            if (item.getFailureMessage() != null)
                continue;
            Transaction transaction = switch (item.getSubject())
            {
                case BuySellEntry entry -> entry.getPortfolioTransaction();
                case Transaction value -> value;
                case null, default -> null;
            };
            if (transaction == null)
                continue;
            long charges = transaction.getUnitSum(Unit.Type.FEE, Unit.Type.TAX).getAmount();
            if (charges == 0)
                continue;

            boolean debit = CsvTextIncome.isCashDebit(transaction);
            long amount = transaction.getAmount();
            if (semantics == CsvAmountSemantics.AMOUNT_EXCLUDES_CHARGES || inferredGross.contains(item))
            {
                if (!debit && charges > amount)
                {
                    item.setFailureMessage("Charges exceed the gross credit amount");
                    continue;
                }
                long bookedAmount = Math.addExact(amount, debit ? charges : -charges);
                if (item.getSubject() instanceof BuySellEntry entry)
                    entry.setAmount(bookedAmount);
                else
                    transaction.setAmount(bookedAmount);
                ExtractorUtils.fixGrossValue().accept(transaction);
            }
            else if (debit && charges > amount)
            {
                item.setFailureMessage("Charges exceed the final debit amount");
            }
        }
    }

    private static Charges charges(CSVImporter importer, Item item) throws ParseException
    {
        Object value = item.getData(CSVImporter.SOURCE_ROW_DATA_KEY);
        if (!(value instanceof Integer sourceRow))
            return Charges.NONE;
        int index = sourceRow - importer.getSkipLines() - (importer.isFirstLineHeader() ? 2 : 1);
        if (index < 0 || index >= importer.getRawValues().size())
            return Charges.NONE;
        String[] raw = importer.getRawValues().get(index);
        return new Charges(mappedAmount(importer, raw, FEES), mappedAmount(importer, raw, TAXES));
    }

    private static boolean hasMappedValue(CSVImporter importer, Item item, String field)
    {
        if (!(item.getData(CSVImporter.SOURCE_ROW_DATA_KEY) instanceof Integer sourceRow))
            return false;
        int index = sourceRow - importer.getSkipLines() - (importer.isFirstLineHeader() ? 2 : 1);
        if (index < 0 || index >= importer.getRawValues().size())
            return false;
        String[] raw = importer.getRawValues().get(index);
        for (CSVImporter.Column column : importer.getColumns())
            if (column.getField() != null && field.equals(column.getField().getCode())
                            && column.getColumnIndex() < raw.length && raw[column.getColumnIndex()] != null
                            && !raw[column.getColumnIndex()].isBlank())
                return true;
        return false;
    }

    private static long mappedAmount(CSVImporter importer, String[] raw, String fieldCode) throws ParseException
    {
        for (CSVImporter.Column column : importer.getColumns())
        {
            if (column.getField() == null || !fieldCode.equals(column.getField().getCode()))
                continue;
            if (column.getColumnIndex() >= raw.length || raw[column.getColumnIndex()] == null
                            || raw[column.getColumnIndex()].isBlank())
                return 0;
            if (column.getFormat() == null || column.getFormat().getFormat() == null)
                throw new ParseException("No numeric format is configured for " + fieldCode, 0);
            try
            {
                Number parsed = (Number) column.getFormat().getFormat().parseObject(raw[column.getColumnIndex()]);
                return Math.abs(Math.round(parsed.doubleValue() * Values.Amount.factor()));
            }
            catch (ParseException | ClassCastException e)
            {
                throw new ParseException("Unable to parse " + fieldCode + " amount", 0);
            }
        }
        return 0;
    }

    private record Charges(long fees, long taxes)
    {
        private static final Charges NONE = new Charges(0, 0);

        long total()
        {
            return Math.addExact(fees, taxes);
        }
    }
}
