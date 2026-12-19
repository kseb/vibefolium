package name.abuchen.portfolio.headless;

import java.io.IOException;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.fasterxml.jackson.databind.ObjectMapper;

import name.abuchen.portfolio.model.LatestSecurityPrice;
import name.abuchen.portfolio.model.Security;
import name.abuchen.portfolio.money.CurrencyUnit;
import name.abuchen.portfolio.online.QuoteFeedData;
import name.abuchen.portfolio.online.impl.YahooFinanceQuoteFeed;

/** Headless Yahoo transport with PP's existing response parser. */
final class HeadlessYahooFinanceFeed
{
    private static final Method EXTRACT_QUOTES = extractQuotesMethod();
    private static final ObjectMapper JSON = new ObjectMapper();
    private final YahooFinanceSessionClient session;
    private final YahooFinanceQuoteFeed parser = new YahooFinanceQuoteFeed();

    HeadlessYahooFinanceFeed(YahooFinanceSessionClient session)
    {
        this.session = session;
    }

    LatestSecurityPrice latest(Security security) throws IOException
    {
        Map<String, String> parameters = new LinkedHashMap<>();
        parameters.put("range", "5d"); //$NON-NLS-1$ //$NON-NLS-2$
        parameters.put("interval", "1d"); //$NON-NLS-1$ //$NON-NLS-2$
        String json = session.chart(security.getTickerSymbol(), parameters);
        return quotes(json, security).stream().max(Comparator.comparing(LatestSecurityPrice::getDate))
                        .orElseThrow(() -> new IOException("Yahoo returned no usable quote")); //$NON-NLS-1$
    }

    List<LatestSecurityPrice> historical(Security security, LocalDate from, LocalDate to) throws IOException
    {
        return filter(quotes(historicalResponse(security.getTickerSymbol(), from, to), security), from, to);
    }

    MarketDataProviderGateway.ListingHistory historicalListing(String symbol, LocalDate from, LocalDate to)
                    throws IOException
    {
        String json = historicalResponse(symbol, from, to);
        var result = JSON.readTree(json).path("chart").path("result").path(0);
        var meta = result.path("meta");
        if (!symbol.equalsIgnoreCase(meta.path("symbol").asText()))
            throw new IOException("Yahoo did not confirm the requested listing");
        String quotedCurrency = meta.path("currency").asText();
        String currency = "GBp".equals(quotedCurrency) ? "GBP" : quotedCurrency;
        if (CurrencyUnit.getInstance(currency) == null)
            throw new IOException("Unsupported benchmark trading currency");
        String name = meta.path("longName").asText(meta.path("shortName").asText(symbol));
        String exchange = meta.path("fullExchangeName").asText(meta.path("exchangeName").asText(null));
        var listing = new MarketDataProviderGateway.Listing(symbol, name, exchange, currency);
        var prices = result.path("timestamp").isEmpty() ? List.<LatestSecurityPrice>of()
                        : filter(quotes(json, new Security(name, currency)), from, to);
        return new MarketDataProviderGateway.ListingHistory(listing, prices, YahooFinanceQuoteFeed.ID);
    }

    private String historicalResponse(String symbol, LocalDate from, LocalDate to) throws IOException
    {
        Map<String, String> parameters = new LinkedHashMap<>();
        parameters.put("period1", Long.toString(from.atStartOfDay(ZoneOffset.UTC).toEpochSecond())); //$NON-NLS-1$
        parameters.put("period2", Long.toString(to.plusDays(1).atStartOfDay(ZoneOffset.UTC).toEpochSecond())); //$NON-NLS-1$
        parameters.put("interval", "1d"); //$NON-NLS-1$ //$NON-NLS-2$
        parameters.put("events", "history"); //$NON-NLS-1$ //$NON-NLS-2$
        return session.chart(symbol, parameters);
    }

    private static List<LatestSecurityPrice> filter(List<LatestSecurityPrice> prices, LocalDate from, LocalDate to)
    {
        return prices.stream().filter(price -> !price.getDate().isBefore(from))
                        .filter(price -> !price.getDate().isAfter(to)).toList();
    }

    private List<LatestSecurityPrice> quotes(String json, Security security) throws IOException
    {
        QuoteFeedData data;
        try
        {
            data = (QuoteFeedData) EXTRACT_QUOTES.invoke(parser, json, security.getCurrencyCode());
        }
        catch (IllegalAccessException e)
        {
            throw new IOException("Unable to access Portfolio Performance's Yahoo parser", e); //$NON-NLS-1$
        }
        catch (InvocationTargetException e)
        {
            Throwable cause = e.getCause();
            if (cause instanceof IOException ioException)
                throw ioException;
            throw new IOException("Portfolio Performance's Yahoo parser failed", cause); //$NON-NLS-1$
        }
        if (!data.getErrors().isEmpty())
            throw new IOException("Unable to parse Yahoo chart response", data.getErrors().getFirst()); //$NON-NLS-1$
        return data.getLatestPrices();
    }

    private static Method extractQuotesMethod()
    {
        try
        {
            Method method = YahooFinanceQuoteFeed.class.getDeclaredMethod("extractQuotes", String.class, //$NON-NLS-1$
                            String.class);
            method.setAccessible(true);
            return method;
        }
        catch (NoSuchMethodException e)
        {
            throw new ExceptionInInitializerError(e);
        }
    }
}
