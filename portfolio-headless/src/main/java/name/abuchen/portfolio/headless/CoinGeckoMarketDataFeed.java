package name.abuchen.portfolio.headless;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import name.abuchen.portfolio.model.LatestSecurityPrice;
import name.abuchen.portfolio.model.Security;
import name.abuchen.portfolio.model.SecurityProperty;
import name.abuchen.portfolio.money.Values;
import name.abuchen.portfolio.online.impl.CoinGeckoQuoteFeed;

/** Small non-retrying CoinGecko transport for safely identified crypto assets. */
final class CoinGeckoMarketDataFeed
{
    static final String ID = CoinGeckoQuoteFeed.ID;
    private static final Map<String, String> KNOWN_COINS = Map.of("BTC", "bitcoin", "ETH", "ethereum", "SOL", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$
                    "solana"); //$NON-NLS-1$

    private final HttpClient client;
    private final ObjectMapper json = new ObjectMapper();
    private final String demoApiKey;
    private final String apiKey;

    CoinGeckoMarketDataFeed(Duration timeout, String demoApiKey, String apiKey)
    {
        this.client = HttpClient.newBuilder().connectTimeout(timeout).followRedirects(HttpClient.Redirect.NORMAL)
                        .build();
        this.demoApiKey = demoApiKey == null ? "" : demoApiKey.trim(); //$NON-NLS-1$
        this.apiKey = apiKey == null ? "" : apiKey.trim(); //$NON-NLS-1$
    }

    boolean supports(Security security)
    {
        return coinId(security).isPresent();
    }

    LatestSecurityPrice latest(Security security) throws IOException
    {
        String id = coinId(security).orElseThrow();
        String currency = security.getCurrencyCode().toLowerCase(Locale.ROOT);
        JsonNode root = get("/simple/price?ids=" + encode(id) + "&vs_currencies=" + encode(currency) //$NON-NLS-1$ //$NON-NLS-2$
                        + "&include_last_updated_at=true"); //$NON-NLS-1$
        JsonNode value = root.path(id).path(currency);
        if (!value.isNumber() || value.doubleValue() <= 0)
            throw new IOException("CoinGecko returned no usable current price"); //$NON-NLS-1$
        long epoch = root.path(id).path("last_updated_at").asLong(Instant.now().getEpochSecond()); //$NON-NLS-1$
        LatestSecurityPrice price = new LatestSecurityPrice();
        price.setDate(Instant.ofEpochSecond(epoch).atZone(ZoneId.systemDefault()).toLocalDate());
        price.setValue(Values.Quote.factorize(value.doubleValue()));
        price.setHigh(LatestSecurityPrice.NOT_AVAILABLE);
        price.setLow(LatestSecurityPrice.NOT_AVAILABLE);
        price.setVolume(LatestSecurityPrice.NOT_AVAILABLE);
        return price;
    }

    List<LatestSecurityPrice> historical(Security security, LocalDate from, LocalDate to) throws IOException
    {
        String id = coinId(security).orElseThrow();
        String currency = security.getCurrencyCode().toLowerCase(Locale.ROOT);
        long fromEpoch = from.atStartOfDay(ZoneOffset.UTC).toEpochSecond();
        long toEpoch = to.plusDays(1).atStartOfDay(ZoneOffset.UTC).toEpochSecond();
        JsonNode prices = get("/coins/" + encode(id) + "/market_chart/range?vs_currency=" + encode(currency) //$NON-NLS-1$ //$NON-NLS-2$
                        + "&from=" + fromEpoch + "&to=" + toEpoch).path("prices"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        if (!prices.isArray())
            throw new IOException("CoinGecko returned no usable history"); //$NON-NLS-1$
        List<LatestSecurityPrice> answer = new ArrayList<>();
        for (JsonNode item : prices)
        {
            if (!item.isArray() || item.size() < 2 || !item.get(0).isNumber() || !item.get(1).isNumber()
                            || item.get(1).doubleValue() <= 0)
                continue;
            var instant = Instant.ofEpochMilli(item.get(0).longValue());
            var utc = instant.atZone(ZoneOffset.UTC);
            LocalDate date = utc.toLocalDate();
            if (utc.toLocalTime().equals(java.time.LocalTime.MIDNIGHT))
                date = date.minusDays(1);
            if (date.isBefore(from) || date.isAfter(to))
                continue;
            LatestSecurityPrice price = new LatestSecurityPrice(date, Values.Quote.factorize(item.get(1).doubleValue()));
            answer.add(price);
        }
        answer.sort(Comparator.comparing(LatestSecurityPrice::getDate));
        if (answer.isEmpty())
            throw new IOException("CoinGecko returned no usable history"); //$NON-NLS-1$
        return answer;
    }

    private Optional<String> coinId(Security security)
    {
        Optional<String> configured = security.getPropertyValue(SecurityProperty.Type.FEED,
                        CoinGeckoQuoteFeed.COINGECKO_COIN_ID).filter(value -> value.matches("[a-z0-9-]+")); //$NON-NLS-1$
        if (configured.isPresent())
            return configured;
        String ticker = security.getTickerSymbol() == null ? "" : security.getTickerSymbol().trim().toUpperCase(); //$NON-NLS-1$
        String name = security.getName() == null ? "" : security.getName().toLowerCase(Locale.ROOT); //$NON-NLS-1$
        String id = KNOWN_COINS.get(ticker);
        return id != null && name.contains(id) ? Optional.of(id) : Optional.empty();
    }

    private JsonNode get(String path) throws IOException
    {
        String host = apiKey.isBlank() ? "api.coingecko.com" : "pro-api.coingecko.com"; //$NON-NLS-1$ //$NON-NLS-2$
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create("https://" + host + "/api/v3" + path)) //$NON-NLS-1$ //$NON-NLS-2$
                        .timeout(Duration.ofSeconds(12)).header("Accept", "application/json").GET(); //$NON-NLS-1$ //$NON-NLS-2$
        if (!apiKey.isBlank())
            request.header("x-cg-pro-api-key", apiKey); //$NON-NLS-1$
        else if (!demoApiKey.isBlank())
            request.header("x-cg-demo-api-key", demoApiKey); //$NON-NLS-1$
        try
        {
            HttpResponse<String> response = client.send(request.build(),
                            HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (response.statusCode() != 200)
                throw new IOException("CoinGecko request failed with HTTP " + response.statusCode()); //$NON-NLS-1$
            return json.readTree(response.body());
        }
        catch (InterruptedException e)
        {
            Thread.currentThread().interrupt();
            throw new IOException("CoinGecko request interrupted", e); //$NON-NLS-1$
        }
    }

    private static String encode(String value)
    {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }
}
