package name.abuchen.portfolio.datatransfer.csv;

import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.CoreMatchers.nullValue;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.collection.IsEmptyCollection.empty;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.HashMap;
import java.util.Map;

import org.junit.jupiter.api.Test;

import name.abuchen.portfolio.datatransfer.Extractor.Item;
import name.abuchen.portfolio.datatransfer.Extractor.TransactionItem;
import name.abuchen.portfolio.model.AccountTransaction;
import name.abuchen.portfolio.model.BuySellEntry;
import name.abuchen.portfolio.model.Client;
import name.abuchen.portfolio.model.PortfolioTransaction;
import name.abuchen.portfolio.model.Security;
import name.abuchen.portfolio.money.CurrencyUnit;
import name.abuchen.portfolio.money.Money;
import name.abuchen.portfolio.money.Values;

@SuppressWarnings("nls")
public class MixedTransactionCSVExtractorTest
{
    @Test
    public void testMixedBuyAndDepositInOneBatch()
    {
        Client client = new Client();
        client.setBaseCurrency(CurrencyUnit.EUR);
        Security security = new Security("SAP SE", "DE0007164600", "SAP.DE", null);
        security.setCurrencyCode(CurrencyUnit.EUR);
        client.addSecurity(security);

        CSVExtractor extractor = new MixedTransactionCSVExtractor(client);
        var field2Column = buildField2Column(extractor,
                        new String[] { "date", "value", "currency", "type", "shares", "isin" });

        List<Exception> errors = new ArrayList<>();
        List<Item> results = extractor.extract(0,
                        Arrays.asList(new String[] { "2026-08-01", "100.00", "EUR", "BUY", "2", "DE0007164600" },
                                        new String[] { "2026-08-02", "50.00", "EUR", "DEPOSIT", "", "" }),
                        field2Column, errors);

        assertThat(errors, empty());
        assertThat(results.size(), is(2));

        BuySellEntry buy = (BuySellEntry) results.get(0).getSubject();
        assertThat(buy.getPortfolioTransaction().getType(), is(PortfolioTransaction.Type.BUY));
        assertThat(buy.getPortfolioTransaction().getShares(), is(Values.Share.factorize(2)));

        AccountTransaction deposit = (AccountTransaction) results.get(1).getSubject();
        assertThat(deposit.getType(), is(AccountTransaction.Type.DEPOSIT));
        assertThat(deposit.getMonetaryAmount(), is(Money.of(CurrencyUnit.EUR, 50_00)));
        assertThat(deposit.getShares(), is(0L));
        assertThat(deposit.getSecurity(), is(nullValue()));
    }

    @Test
    public void testDepositDoesNotRequireShares()
    {
        Client client = new Client();
        client.setBaseCurrency(CurrencyUnit.EUR);

        CSVExtractor extractor = new MixedTransactionCSVExtractor(client);
        var field2Column = buildField2Column(extractor, new String[] { "date", "value", "currency", "type" });

        List<Exception> errors = new ArrayList<>();
        List<Item> results = extractor.extract(0,
                        Arrays.<String[]>asList(new String[] { "2026-08-02", "12.34", "EUR", "DEPOSIT" }), field2Column, errors);

        assertThat(errors, empty());
        assertThat(results.size(), is(1));
        AccountTransaction deposit = (AccountTransaction) results.get(0).getSubject();
        assertThat(deposit.getType(), is(AccountTransaction.Type.DEPOSIT));
        assertThat(deposit.getMonetaryAmount(), is(Money.of(CurrencyUnit.EUR, 12_34)));
    }

    @Test
    public void testDeliveryOutboundCreatesNoCashBooking()
    {
        Client client = new Client();
        client.setBaseCurrency(CurrencyUnit.EUR);
        Security security = new Security("Bed Bath & Beyond", "US0758961009", null, null);
        security.setCurrencyCode(CurrencyUnit.EUR);
        client.addSecurity(security);

        CSVExtractor extractor = new MixedTransactionCSVExtractor(client);
        var field2Column = buildField2Column(extractor,
                        new String[] { "date", "value", "currency", "type", "shares", "isin" });

        List<Exception> errors = new ArrayList<>();
        List<Item> results = extractor.extract(0,
                        Arrays.<String[]>asList(new String[] { "2026-08-03", "0", "EUR", "DELIVERY_OUTBOUND", "4", "US0758961009" }),
                        field2Column, errors);

        assertThat(errors, empty());
        assertThat(results.size(), is(1));
        PortfolioTransaction delivery = (PortfolioTransaction) results.get(0).getSubject();
        assertThat(delivery.getType(), is(PortfolioTransaction.Type.DELIVERY_OUTBOUND));
        assertThat(delivery.getShares(), is(Values.Share.factorize(4)));
        assertThat(results.stream().filter(item -> item.getSubject() instanceof AccountTransaction).count(), is(0L));
    }

    @Test
    public void testRegexMappingAcrossTargetFamilies()
    {
        Client client = new Client();
        client.setBaseCurrency(CurrencyUnit.EUR);

        CSVExtractor extractor = new MixedTransactionCSVExtractor(client);
        var field2Column = buildField2Column(extractor, new String[] { "date", "value", "currency", "type" });
        var typeField = extractor.getField("type");
        field2Column.get("type").setFormat(typeField.textToFormat("DEPOSIT=COMPENSATION|TILG"));

        List<Exception> errors = new ArrayList<>();
        List<Item> results = extractor.extract(0,
                        Arrays.asList(new String[] { "2026-08-02", "7.74", "EUR", "COMPENSATION" },
                                        new String[] { "2026-08-03", "8.60", "EUR", "TILG" }),
                        field2Column, errors);

        assertThat(errors, empty());
        assertThat(results.size(), is(2));
        assertThat(((AccountTransaction) results.get(0).getSubject()).getType(), is(AccountTransaction.Type.DEPOSIT));
        assertThat(((AccountTransaction) results.get(1).getSubject()).getType(), is(AccountTransaction.Type.DEPOSIT));
    }

    @Test
    public void testBuyRequiresSecurity()
    {
        Client client = new Client();
        client.setBaseCurrency(CurrencyUnit.EUR);

        CSVExtractor extractor = new MixedTransactionCSVExtractor(client);
        var field2Column = buildField2Column(extractor, new String[] { "date", "value", "currency", "type", "shares" });

        List<Exception> errors = new ArrayList<>();
        List<Item> results = extractor.extract(0,
                        Arrays.<String[]>asList(new String[] { "2026-08-01", "100.00", "EUR", "BUY", "2" }), field2Column, errors);

        assertThat(errors.isEmpty(), is(false));
        assertThat(results.stream().anyMatch(TransactionItem.class::isInstance), is(false));
    }

    @Test
    public void testUnmappedTypeIsReported()
    {
        Client client = new Client();
        client.setBaseCurrency(CurrencyUnit.EUR);

        CSVExtractor extractor = new MixedTransactionCSVExtractor(client);
        var field2Column = buildField2Column(extractor, new String[] { "date", "value", "currency", "type" });
        var typeField = extractor.getField("type");
        field2Column.get("type").setFormat(typeField.textToFormat("DEPOSIT=COMPENSATION|TILG"));

        List<Exception> errors = new ArrayList<>();
        List<Item> results = extractor.extract(0,
                        Arrays.<String[]>asList(new String[] { "2026-08-02", "7.74", "EUR", "UNKNOWN_KIND" }), field2Column,
                        errors);

        assertThat(errors.isEmpty(), is(false));
        assertThat(results.isEmpty(), is(true));
    }

    @Test
    public void testAllTargetTypesAreExposed()
    {
        Client client = new Client();
        CSVExtractor extractor = new MixedTransactionCSVExtractor(client);
        var typeField = (CSVImporter.EnumField<?>) extractor.getField("type");
        var format = (CSVImporter.EnumMapFormat<?>) typeField.guessFormat(client, null).getFormat();

        assertThat(format.map().size(), is(17));
        for (String target : new String[] { "BUY", "SELL", "DELIVERY_INBOUND", "DELIVERY_OUTBOUND",
                        "PORTFOLIO_TRANSFER_IN", "PORTFOLIO_TRANSFER_OUT", "DEPOSIT", "REMOVAL", "DIVIDENDS",
                        "INTEREST", "INTEREST_CHARGE", "FEES", "FEES_REFUND", "TAXES", "TAX_REFUND", "TRANSFER_IN",
                        "TRANSFER_OUT" })
        {
            assertThat(target + " must exist",
                            format.map().keySet().stream().anyMatch(key -> key.name().equals(target)), is(true));
        }
    }
    private static Map<String, CSVImporter.Column> buildField2Column(CSVExtractor extractor, String[] headers)
    {
        var result = new HashMap<String, CSVImporter.Column>();
        for (int i = 0; i < headers.length; i++)
        {
            var field = extractor.getField(headers[i]);
            var column = new CSVImporter.Column(i, field.getName());
            column.setField(field);
            if (field instanceof CSVImporter.DateField)
                column.setFormat(field.textToFormat("yyyy-MM-dd"));
            if (field instanceof CSVImporter.AmountField)
                column.setFormat(field.textToFormat("0,000.00"));
            result.put(field.getCode(), column);
        }
        return result;
    }
}
