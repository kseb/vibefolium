package name.abuchen.portfolio.headless;

import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;
import java.math.BigDecimal;
import java.util.LinkedHashMap;

import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.beans.factory.annotation.Autowired;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

@Component
@Order(5)
class OfficialFundFactsheetClassificationProvider implements SecurityClassificationProvider
{
    private static final Pattern DWS_DOCUMENT = Pattern.compile("href=[\\\"'](/download/asset/[0-9a-f-]{36})[\\\"']", //$NON-NLS-1$
                    Pattern.CASE_INSENSITIVE);

    private final BoundedHttpClient http;
    private final OfficialFundFactsheetParser parser;
    private final FundIdentityResolver identities;
    private final ObjectMapper json;
    private final PortfolioProperties properties;

    @Autowired
    OfficialFundFactsheetClassificationProvider(BoundedHttpClient http, OfficialFundFactsheetParser parser,
                    FundIdentityResolver identities, ObjectMapper json, PortfolioProperties properties)
    {
        this.http = http;
        this.parser = parser;
        this.identities = identities;
        this.json = json;
        this.properties = properties;
    }

    OfficialFundFactsheetClassificationProvider(BoundedHttpClient http, OfficialFundFactsheetParser parser,
                    OpenFigiIsinResolver instruments)
    {
        this(http, parser, new FundIdentityResolver(instruments), new ObjectMapper(),
                        new PortfolioProperties(null, null, null));
    }

    OfficialFundFactsheetClassificationProvider(BoundedHttpClient http, OfficialFundFactsheetParser parser,
                    FundIdentityResolver identities, ObjectMapper json)
    {
        this(http, parser, identities, json, new PortfolioProperties(null, null, null));
    }

    @Override public String id() { return "OFFICIAL_ISSUER"; } //$NON-NLS-1$
    @Override public String version() { return "official-factsheet-v1"; } //$NON-NLS-1$

    @Override
    public boolean supports(ClassificationSecurity security)
    {
        return (properties.classificationSettings().providerEnabled("AMUNDI") //$NON-NLS-1$
                        || properties.classificationSettings().providerEnabled("XTRACKERS")) //$NON-NLS-1$
                        && identities.isEligibleFund(security);
    }

    @Override
    public ClassificationSnapshot fetchClassification(ClassificationSecurity security) throws Exception
    {
        String isin = security.isin().strip().toUpperCase(Locale.ROOT);
        ClassificationSnapshot snapshot = properties.classificationSettings().providerEnabled("XTRACKERS") //$NON-NLS-1$
                        ? dws(isin) : null;
        if (snapshot != null) return snapshot;
        snapshot = properties.classificationSettings().providerEnabled("AMUNDI") ? amundi(isin) : null; //$NON-NLS-1$
        if (snapshot != null) return snapshot;

        throw new ClassificationProviderException(ClassificationProviderException.Kind.UNSUPPORTED,
                        "No exact official issuer factsheet was found for the ISIN"); //$NON-NLS-1$
    }

    private ClassificationSnapshot amundi(String isin) throws Exception
    {
        // The country site serves the same official document store with a complete
        // public certificate chain; the global host currently omits an intermediate CA.
        URI uri = URI.create("https://www.amundietf.co.uk/pdfDocuments/monthly-factsheet/" + isin //$NON-NLS-1$
                        + "/ENG/GBR/INSTITUTIONNEL/ETF"); //$NON-NLS-1$
        try
        {
            return parser.parse("AMUNDI", isin, version(), "AMUNDI", //$NON-NLS-1$ //$NON-NLS-2$
                            http.getWithTrustAnchor(uri, "/sectigo-public-server-authentication-root-r46.pem")) //$NON-NLS-1$
                            .withSources(ClassificationSources.combine(
                                            ClassificationSources.of(ClassificationSourceQuality.OFFICIAL_FUND_EXPOSURE,
                                                            ClassificationExposureBasis.FUND_ALLOCATION,
                                                            AutomaticTaxonomy.ASSET_CLASS),
                                            ClassificationSources.of(ClassificationSourceQuality.OFFICIAL_BENCHMARK_EXPOSURE,
                                                            ClassificationExposureBasis.BENCHMARK,
                                                            AutomaticTaxonomy.COUNTRY, AutomaticTaxonomy.REGION,
                                                            AutomaticTaxonomy.SECTOR)));
        }
        catch (IOException e)
        {
            throw new ClassificationProviderException(ClassificationProviderException.Kind.REMOTE_ERROR,
                            "Official Amundi factsheet request failed: " + e.getMessage(), e); //$NON-NLS-1$
        }
    }

    private ClassificationSnapshot dws(String isin) throws Exception
    {
        URI product = URI.create("https://etf.dws.com/api/pdp/en-gb/etf/" + isin + "/pdpMetaTagsTealium"); //$NON-NLS-1$ //$NON-NLS-2$
        byte[] response = http.getOrNull(product);
        if (response == null) return null;
        JsonNode document = json.readTree(response);
        if (!containsExactIsin(document, isin)) return null;

        // The index portfolio is the correct exposure for synthetic funds and is
        // also the issuer's stated benchmark exposure for physical index funds.
        JsonNode cards = document.path("pdpResult").path("pageSections").path("indexPortfolio") //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                        .path("charts").path("cards"); //$NON-NLS-1$ //$NON-NLS-2$
        var countries = allocation(cards, "country"); //$NON-NLS-1$
        var sectors = allocation(cards, "sector"); //$NON-NLS-1$
        if (!countries.isEmpty() || !sectors.isEmpty())
            return new ClassificationSnapshot("XTRACKERS", isin, "dws-structured-v2", null, "Equity", countries, sectors, //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                            null, java.util.Map.of("resolvedBy", "exact-ISIN", "issuer", "DWS_XTRACKERS", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
                                            "exposure", "BENCHMARK"), //$NON-NLS-1$ //$NON-NLS-2$
                            ClassificationSources.combine(
                                            ClassificationSources.of(ClassificationSourceQuality.OFFICIAL_FUND_EXPOSURE,
                                                            ClassificationExposureBasis.FUND_ALLOCATION,
                                                            AutomaticTaxonomy.ASSET_CLASS),
                                            ClassificationSources.of(ClassificationSourceQuality.OFFICIAL_BENCHMARK_EXPOSURE,
                                                            ClassificationExposureBasis.BENCHMARK,
                                                            AutomaticTaxonomy.COUNTRY, AutomaticTaxonomy.REGION,
                                                            AutomaticTaxonomy.SECTOR)), null);

        URI catalog = URI.create("https://etf.dws.com/download/asset/product/" + isin //$NON-NLS-1$
                        + "/audience/Institutional/Factsheets/gb"); //$NON-NLS-1$
        try
        {
            String html = new String(http.get(catalog), StandardCharsets.UTF_8);
            var matcher = DWS_DOCUMENT.matcher(html);
            if (!matcher.find()) return null;
            byte[] pdf = http.get(URI.create("https://etf.dws.com" + matcher.group(1))); //$NON-NLS-1$
            return parser.parse("XTRACKERS", isin, version(), "DWS_XTRACKERS", pdf) //$NON-NLS-1$ //$NON-NLS-2$
                            .withSources(ClassificationSources.combine(
                                            ClassificationSources.of(ClassificationSourceQuality.OFFICIAL_FUND_EXPOSURE,
                                                            ClassificationExposureBasis.FUND_ALLOCATION,
                                                            AutomaticTaxonomy.ASSET_CLASS),
                                            ClassificationSources.of(ClassificationSourceQuality.OFFICIAL_BENCHMARK_EXPOSURE,
                                                            ClassificationExposureBasis.BENCHMARK,
                                                            AutomaticTaxonomy.COUNTRY, AutomaticTaxonomy.REGION,
                                                            AutomaticTaxonomy.SECTOR)));
        }
        catch (IOException e)
        {
            throw new ClassificationProviderException(ClassificationProviderException.Kind.REMOTE_ERROR,
                            "Official DWS factsheet request failed: " + e.getMessage(), e); //$NON-NLS-1$
        }
    }

    private static boolean containsExactIsin(JsonNode document, String isin)
    {
        if (document.isObject() && "ISIN".equalsIgnoreCase(document.path("key").asText()) //$NON-NLS-1$ //$NON-NLS-2$
                        && isin.equalsIgnoreCase(document.path("value").asText())) return true; //$NON-NLS-1$
        for (JsonNode child : document) if (containsExactIsin(child, isin)) return true;
        return false;
    }

    private static java.util.Map<String, BigDecimal> allocation(JsonNode cards, String titlePart)
    {
        var answer = new LinkedHashMap<String, BigDecimal>();
        if (!cards.isArray()) return answer;
        for (JsonNode card : cards)
        {
            if (!card.path("title").asText().toLowerCase(Locale.ROOT).contains(titlePart)) continue; //$NON-NLS-1$
            for (JsonNode row : card.path("data")) //$NON-NLS-1$
            {
                String name = row.path("allocationName").asText().strip(); //$NON-NLS-1$
                BigDecimal fraction = row.path("weighting").decimalValue(); //$NON-NLS-1$
                if (!name.isBlank() && fraction.signum() > 0)
                    answer.merge(name, fraction.movePointRight(2), BigDecimal::add);
            }
            break;
        }
        return answer;
    }

    static boolean looksLikeFund(ClassificationSecurity security)
    {
        String value = ((security.name() == null ? "" : security.name()) + " " //$NON-NLS-1$ //$NON-NLS-2$
                        + (security.ticker() == null ? "" : security.ticker())).toLowerCase(Locale.ROOT) //$NON-NLS-1$
                                        .replaceAll("[^a-z0-9&+]+", " "); //$NON-NLS-1$ //$NON-NLS-2$
        return List.of(" etf", "ucits", "msci", "s p", "ftse", "xtrack", "ishs", "isiv", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$ //$NON-NLS-7$
                        "amundi", "lyxor", "vanguard", "ubsmsci", "l+g", "global clean energy", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$
                        "automation & robotics", "defense usd").stream().anyMatch(value::contains); //$NON-NLS-1$ //$NON-NLS-2$
    }
}
