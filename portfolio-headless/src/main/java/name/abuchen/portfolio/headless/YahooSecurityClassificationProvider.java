package name.abuchen.portfolio.headless;

import java.io.IOException;
import java.net.CookieManager;
import java.net.CookiePolicy;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.Map;

import org.springframework.stereotype.Component;
import org.springframework.core.annotation.Order;
import org.springframework.beans.factory.annotation.Autowired;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

@Component
@Order(20)
class YahooSecurityClassificationProvider implements SecurityClassificationProvider
{
    private static final String BASE_URL = "https://query2.finance.yahoo.com/v10/finance/quoteSummary/"; //$NON-NLS-1$
    private static final String USER_AGENT = "Mozilla/5.0 PortfolioPerformanceWeb/0.86"; //$NON-NLS-1$
    private static final Map<String, String> CRYPTO_SYMBOLS = Map.of("BTC", "BTC-EUR", "ETH", "ETH-EUR", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
                    "SOL", "SOL-EUR"); //$NON-NLS-1$ //$NON-NLS-2$
    private final PortfolioProperties properties;
    private final ObjectMapper json;
    private final YahooIsinSymbolResolver isinResolver;
    private final CookieManager cookies = new CookieManager(null, CookiePolicy.ACCEPT_ALL);
    private final HttpClient http;
    private volatile String crumb;
    private volatile Instant crumbExpiresAt = Instant.EPOCH;

    @Autowired
    YahooSecurityClassificationProvider(PortfolioProperties properties, ObjectMapper json,
                    YahooIsinSymbolResolver isinResolver)
    {
        this.properties = properties;
        this.json = json;
        this.isinResolver = isinResolver;
        this.http = HttpClient.newBuilder().cookieHandler(cookies).followRedirects(HttpClient.Redirect.NORMAL)
                        .connectTimeout(Duration.ofSeconds(8)).build();
    }

    YahooSecurityClassificationProvider(PortfolioProperties properties, ObjectMapper json)
    {
        this(properties, json, null);
    }

    @Override public String id() { return "YAHOO"; } //$NON-NLS-1$
    @Override public String version() { return "quote-summary-v1"; } //$NON-NLS-1$
    @Override public boolean supports(ClassificationSecurity security)
    {
        return security.ticker() != null && !security.ticker().isBlank()
                        || isinResolver != null && isinResolver.supports(security);
    }

    @Override
    public ClassificationSnapshot fetchClassification(ClassificationSecurity security) throws Exception
    {
        ClassificationProviderException configuredFailure = null;
        if (security.ticker() != null && !security.ticker().isBlank())
        {
            String ticker = requestTicker(security);
            try
            {
                ClassificationSnapshot snapshot = parse(ticker, json.readTree(fetch(ticker, false)));
                ensureInstrumentType(security, snapshot);
                return snapshot;
            }
            catch (ClassificationProviderException e)
            {
                if (e.kind() != ClassificationProviderException.Kind.UNSUPPORTED || isinResolver == null)
                    throw e;
                configuredFailure = e;
            }
            catch (Exception e)
            {
                if (isinResolver == null)
                    throw new ClassificationProviderException(ClassificationProviderException.Kind.REMOTE_ERROR,
                                    "Yahoo metadata request failed", e); //$NON-NLS-1$
                // A stale secondary-listing ticker must not prevent a safe exact-ISIN
                // resolution (for example APLS after its Milan listing disappeared).
                configuredFailure = new ClassificationProviderException(ClassificationProviderException.Kind.REMOTE_ERROR,
                                "Configured Yahoo ticker is unavailable", e); //$NON-NLS-1$
            }
        }
        if (isinResolver == null)
            throw configuredFailure != null ? configuredFailure : new ClassificationProviderException(
                            ClassificationProviderException.Kind.UNSUPPORTED, "Yahoo classification requires a ticker"); //$NON-NLS-1$
        ClassificationProviderException last = configuredFailure;
        for (String resolvedTicker : isinResolver.resolve(security))
            try
            {
                return resolvedByIsin(security, resolvedTicker, parse(resolvedTicker,
                                json.readTree(fetch(resolvedTicker, false))));
            }
            catch (ClassificationProviderException e)
            {
                last = e;
            }
        throw last != null ? last : new ClassificationProviderException(ClassificationProviderException.Kind.UNSUPPORTED,
                        "Yahoo ISIN resolution returned no usable classification"); //$NON-NLS-1$
    }

    private static void ensureInstrumentType(ClassificationSecurity security, ClassificationSnapshot snapshot)
                    throws ClassificationProviderException
    {
        boolean expectedFund = OfficialFundFactsheetClassificationProvider.looksLikeFund(security);
        boolean returnedFund = "ETF".equalsIgnoreCase(snapshot.providerMetadata().get("quoteType")) //$NON-NLS-1$ //$NON-NLS-2$
                        || "MUTUALFUND".equalsIgnoreCase(snapshot.providerMetadata().get("quoteType")); //$NON-NLS-1$ //$NON-NLS-2$
        if (expectedFund != returnedFund && YahooIsinSymbolResolver.validIsin(security.isin()))
            throw new ClassificationProviderException(ClassificationProviderException.Kind.UNSUPPORTED,
                            "Configured Yahoo ticker now resolves to a different instrument type"); //$NON-NLS-1$
    }

    private static ClassificationSnapshot resolvedByIsin(ClassificationSecurity security, String ticker,
                    ClassificationSnapshot snapshot)
    {
        Map<String, String> metadata = new java.util.LinkedHashMap<>(snapshot.providerMetadata());
        metadata.put("resolvedBy", "ISIN"); //$NON-NLS-1$ //$NON-NLS-2$
        metadata.put("isin", security.isin()); //$NON-NLS-1$
        if (security.ticker() != null) metadata.put("configuredTicker", security.ticker()); //$NON-NLS-1$
        metadata.put("resolvedTicker", ticker); //$NON-NLS-1$
        return new ClassificationSnapshot(snapshot.provider(), ticker, snapshot.providerVersion(), snapshot.asOfDate(),
                        snapshot.assetClass(), snapshot.countryWeights(), snapshot.sectorWeights(), snapshot.industry(),
                        Map.copyOf(metadata));
    }

    String requestTicker(ClassificationSecurity security)
    {
        String ticker = security.ticker().strip();
        if (security.isin() == null || security.isin().isBlank())
            return CRYPTO_SYMBOLS.getOrDefault(ticker.toUpperCase(java.util.Locale.ROOT), ticker);
        return ticker;
    }

    ClassificationSnapshot parse(String ticker, JsonNode document) throws ClassificationProviderException
    {
        JsonNode root = document.path("quoteSummary"); //$NON-NLS-1$
        JsonNode error = root.path("error"); //$NON-NLS-1$
        if (!error.isMissingNode() && !error.isNull())
            throw new ClassificationProviderException(ClassificationProviderException.Kind.UNSUPPORTED,
                            "Yahoo has no unambiguous metadata for ticker " + ticker); //$NON-NLS-1$
        JsonNode results = root.path("result"); //$NON-NLS-1$
        if (!results.isArray() || results.size() != 1)
            throw new ClassificationProviderException(results.isArray() && results.size() > 1
                            ? ClassificationProviderException.Kind.AMBIGUOUS
                            : ClassificationProviderException.Kind.UNSUPPORTED,
                            "Yahoo metadata lookup did not resolve exactly one instrument"); //$NON-NLS-1$
        JsonNode result = results.get(0);
        String quoteType = text(result.path("quoteType"), "quoteType"); //$NON-NLS-1$ //$NON-NLS-2$
        if ("ETF".equalsIgnoreCase(quoteType) || "MUTUALFUND".equalsIgnoreCase(quoteType)) //$NON-NLS-1$ //$NON-NLS-2$
            return fund(ticker, result);
        if ("CRYPTOCURRENCY".equalsIgnoreCase(quoteType)) //$NON-NLS-1$
            return new ClassificationSnapshot(id(), ticker, version(), LocalDate.now(), "Crypto", Map.of(), Map.of(), //$NON-NLS-1$
                            null, Map.of("resolvedBy", "ticker", "quoteType", quoteType)); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        if (!"EQUITY".equalsIgnoreCase(quoteType)) //$NON-NLS-1$
            throw new ClassificationProviderException(ClassificationProviderException.Kind.UNSUPPORTED,
                            "Yahoo instrument type is " + (quoteType == null ? "unknown" : quoteType)); //$NON-NLS-1$ //$NON-NLS-2$
        JsonNode profile = result.path("assetProfile"); //$NON-NLS-1$
        String country = text(profile, "country"); //$NON-NLS-1$
        String sector = text(profile, "sector"); //$NON-NLS-1$
        if (country == null && sector == null)
            throw new ClassificationProviderException(ClassificationProviderException.Kind.UNSUPPORTED,
                            "Yahoo returned no country or sector metadata"); //$NON-NLS-1$
        return new ClassificationSnapshot(id(), ticker, version(), LocalDate.now(), "Equity", //$NON-NLS-1$
                        country == null ? Map.of() : Map.of(country, new java.math.BigDecimal("100")), //$NON-NLS-1$
                        sector == null ? Map.of() : Map.of(sector, new java.math.BigDecimal("100")), //$NON-NLS-1$
                        text(profile, "industry"), Map.of("resolvedBy", "ticker")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
    }

    private ClassificationSnapshot fund(String ticker, JsonNode result) throws ClassificationProviderException
    {
        JsonNode holdings = result.path("topHoldings"); //$NON-NLS-1$
        Map<String, java.math.BigDecimal> sectors = new LinkedHashMap<>();
        JsonNode weightings = holdings.path("sectorWeightings"); //$NON-NLS-1$
        if (weightings.isArray())
            weightings.forEach(weighting -> weighting.fields().forEachRemaining(entry -> {
                java.math.BigDecimal weight = percentage(entry.getValue());
                if (weight != null && weight.signum() > 0)
                    sectors.merge(entry.getKey(), weight, java.math.BigDecimal::add);
            }));

        String assetClass = dominantFundAssetClass(result.path("fundProfile"), holdings, !sectors.isEmpty()); //$NON-NLS-1$
        if (assetClass == null && sectors.isEmpty())
            throw new ClassificationProviderException(ClassificationProviderException.Kind.UNSUPPORTED,
                            "Yahoo returned no usable fund allocation metadata"); //$NON-NLS-1$
        return new ClassificationSnapshot(id(), ticker, version(), LocalDate.now(), assetClass, Map.of(), sectors,
                        null, Map.of("resolvedBy", "ticker", "quoteType", text(result.path("quoteType"), "quoteType"))); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
    }

    private static String dominantFundAssetClass(JsonNode profile, JsonNode holdings, boolean hasSectors)
    {
        String category = text(profile, "categoryName"); //$NON-NLS-1$
        String normalized = category == null ? "" : category.toLowerCase(java.util.Locale.ROOT); //$NON-NLS-1$
        if (normalized.contains("bond") || normalized.contains("fixed income")) return "Fixed Income"; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        if (normalized.contains("commodity") || normalized.contains("gold") || normalized.contains("silver")) return "Commodity"; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        if (normalized.contains("real estate")) return "Real Estate"; //$NON-NLS-1$ //$NON-NLS-2$
        if (normalized.contains("money market")) return "Cash"; //$NON-NLS-1$ //$NON-NLS-2$
        if (atLeastHalf(holdings.path("stockPosition")) || hasSectors) return "Equity"; //$NON-NLS-1$ //$NON-NLS-2$
        if (atLeastHalf(holdings.path("bondPosition"))) return "Fixed Income"; //$NON-NLS-1$ //$NON-NLS-2$
        if (atLeastHalf(holdings.path("cashPosition"))) return "Cash"; //$NON-NLS-1$ //$NON-NLS-2$
        return null;
    }

    private static boolean atLeastHalf(JsonNode value)
    {
        java.math.BigDecimal percentage = percentage(value);
        return percentage != null && percentage.compareTo(new java.math.BigDecimal("50")) >= 0; //$NON-NLS-1$
    }

    private static java.math.BigDecimal percentage(JsonNode value)
    {
        JsonNode raw = value.path("raw"); //$NON-NLS-1$
        if (raw.isNumber())
        {
            java.math.BigDecimal number = raw.decimalValue();
            return number.abs().compareTo(java.math.BigDecimal.ONE) <= 0 ? number.movePointRight(2) : number;
        }
        if (value.isNumber())
        {
            java.math.BigDecimal number = value.decimalValue();
            return number.abs().compareTo(java.math.BigDecimal.ONE) <= 0 ? number.movePointRight(2) : number;
        }
        JsonNode formatted = value.path("fmt"); //$NON-NLS-1$
        if (formatted.isTextual())
            try { return new java.math.BigDecimal(formatted.textValue().replace("%", "").strip()); } //$NON-NLS-1$ //$NON-NLS-2$
            catch (NumberFormatException ignored) { return null; }
        return null;
    }

    private byte[] fetch(String ticker, boolean retried) throws IOException, InterruptedException
    {
        String currentCrumb = crumb();
        URI uri = URI.create(BASE_URL + URLEncoder.encode(ticker, StandardCharsets.UTF_8)
                        + "?modules=assetProfile%2CquoteType%2CfundProfile%2CtopHoldings&crumb=" //$NON-NLS-1$
                        + URLEncoder.encode(currentCrumb, StandardCharsets.UTF_8));
        HttpResponse<byte[]> response = send(uri);
        if ((response.statusCode() == 401 || response.statusCode() == 403) && !retried)
        {
            clearSession();
            return fetch(ticker, true);
        }
        return checked(response, "Yahoo metadata"); //$NON-NLS-1$
    }

    private synchronized String crumb() throws IOException, InterruptedException
    {
        if (crumb != null && Instant.now().isBefore(crumbExpiresAt))
            return crumb;

        // Yahoo's structured quote-summary endpoint requires its short-lived cookie/crumb session.
        // Both bootstrap URLs are provider-controlled constants; no user supplied URL is fetched.
        send(URI.create("https://fc.yahoo.com/")); //$NON-NLS-1$
        HttpResponse<byte[]> response = send(URI.create("https://query1.finance.yahoo.com/v1/test/getcrumb")); //$NON-NLS-1$
        String value = new String(checked(response, "Yahoo session"), StandardCharsets.UTF_8).strip(); //$NON-NLS-1$
        if (value.isEmpty() || value.length() > 200 || value.contains("<")) //$NON-NLS-1$
            throw new IOException("Yahoo returned an invalid session token"); //$NON-NLS-1$
        crumb = value;
        crumbExpiresAt = Instant.now().plus(Duration.ofHours(6));
        return value;
    }

    private synchronized void clearSession()
    {
        crumb = null;
        crumbExpiresAt = Instant.EPOCH;
        cookies.getCookieStore().removeAll();
    }

    private HttpResponse<byte[]> send(URI uri) throws IOException, InterruptedException
    {
        HttpRequest request = HttpRequest.newBuilder(uri).timeout(properties.classificationSettings().timeout())
                        .header("Accept", "application/json,*/*;q=0.5") //$NON-NLS-1$ //$NON-NLS-2$
                        .header("User-Agent", USER_AGENT).GET().build(); //$NON-NLS-1$
        return http.send(request, HttpResponse.BodyHandlers.ofByteArray());
    }

    private byte[] checked(HttpResponse<byte[]> response, String operation) throws IOException
    {
        if (response.statusCode() < 200 || response.statusCode() >= 300)
            throw new IOException(operation + " returned HTTP " + response.statusCode()); //$NON-NLS-1$
        if (response.body().length > properties.classificationSettings().responseLimit())
            throw new IOException(operation + " response exceeds configured size limit"); //$NON-NLS-1$
        return response.body();
    }

    private static String text(JsonNode node, String field)
    {
        JsonNode value = node.path(field);
        return value.isTextual() && !value.textValue().isBlank() ? value.textValue().strip() : null;
    }
}
