package name.abuchen.portfolio.headless;

import java.math.BigDecimal;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

@Component
@Order(8)
class VanguardSecurityClassificationProvider implements SecurityClassificationProvider
{
    private static final URI PRODUCTS = URI.create("https://www.ie.vanguard/products"); //$NON-NLS-1$
    private static final URI GRAPHQL = URI.create("https://www.ie.vanguard/gpx/graphql"); //$NON-NLS-1$
    private static final Pattern PORT_IDS = Pattern.compile("\\\"portIds\\\":\\\"([^\\\"]+)\\\""); //$NON-NLS-1$
    private static final Duration CATALOG_AGE = Duration.ofHours(24);
    private static final String CATALOG_QUERY = """
                    query($portIds:[String!]!){funds(portIds:$portIds){profile{portId fundFullName
                    identifiers(altIds:[\"ISIN\"]){altId altIdValue altIdCode}}}}
                    """;
    private static final String EXPOSURE_QUERY = """
                    query($portIds:[String!]!){funds(portIds:$portIds){profile{portId fundFullName
                    identifiers(altIds:[\"ISIN\"]){altId altIdValue altIdCode}} marketAllocation{portId date
                    countryCode countryName fundMktPercent holdingStatCode benchmarkMktPercent regionCode regionName}}}
                    """;

    private final BoundedHttpClient http;
    private final ObjectMapper json;
    private final FundIdentityResolver identities;
    private volatile Catalog catalog;

    VanguardSecurityClassificationProvider(BoundedHttpClient http, ObjectMapper json, FundIdentityResolver identities)
    {
        this.http = http;
        this.json = json;
        this.identities = identities;
    }

    @Override public String id() { return "VANGUARD"; } //$NON-NLS-1$
    @Override public String version() { return "official-gpx-v2"; } //$NON-NLS-1$
    @Override public boolean supports(ClassificationSecurity security) { return identities.isEligibleFund(security); }

    @Override
    public ClassificationSnapshot fetchClassification(ClassificationSecurity security) throws Exception
    {
        String isin = security.isin().strip().toUpperCase(Locale.ROOT);
        Fund fund = catalog().byIsin.get(isin);
        if (fund == null)
            throw new ClassificationProviderException(ClassificationProviderException.Kind.UNSUPPORTED,
                            "Official Vanguard catalog contains no exact product for this ISIN"); //$NON-NLS-1$

        JsonNode response = request(EXPOSURE_QUERY, List.of(fund.portId));
        JsonNode product = response.path("data").path("funds").path(0); //$NON-NLS-1$ //$NON-NLS-2$
        return parseAllocation(isin, product);
    }

    ClassificationSnapshot parseAllocation(String isin, JsonNode product) throws ClassificationProviderException
    {
        if (!isin.equals(exactIsin(product.path("profile"))))
            throw new ClassificationProviderException(ClassificationProviderException.Kind.AMBIGUOUS,
                            "Official Vanguard response does not confirm the requested ISIN");
        // GPX returns parallel complete geographic schemes (FT and MSCI), plus
        // non-country statistics. Choose one explicit scheme, never add them.
        List<JsonNode> rows = new ArrayList<>();
        product.path("marketAllocation").forEach(rows::add);
        String scheme = List.of("FTCTYATPCS", "MSCTYATPCS").stream()
                        .filter(code -> rows.stream().anyMatch(row -> code.equals(text(row, "holdingStatCode"))))
                        .findFirst().orElseThrow(() -> new ClassificationProviderException(
                                        ClassificationProviderException.Kind.INVALID_RESPONSE,
                                        "Vanguard response contains no supported country allocation scheme"));
        LocalDate asOf;
        try
        {
            asOf = rows.stream().filter(row -> scheme.equals(text(row, "holdingStatCode")))
                            .map(row -> LocalDate.parse(row.path("date").asText())).max(LocalDate::compareTo).orElseThrow();
        }
        catch (RuntimeException e)
        {
            throw new ClassificationProviderException(ClassificationProviderException.Kind.INVALID_RESPONSE,
                            "Vanguard country allocation date is missing or invalid", e);
        }
        Map<String, BigDecimal> countries = new LinkedHashMap<>();
        for (JsonNode row : rows)
        {
            if (!scheme.equals(text(row, "holdingStatCode")) || !asOf.toString().equals(text(row, "date"))) continue;
            // Country codes disambiguate labels such as 'Korea'. Benchmark weights
            // are a different exposure basis and must not fill missing fund rows.
            String country = text(row, "countryCode");
            if (country == null || "OT".equals(country)) country = text(row, "countryName");
            BigDecimal weight = decimal(row, "fundMktPercent");
            if (country == null || weight == null) continue;
            if (weight.signum() < 0)
                throw new ClassificationProviderException(ClassificationProviderException.Kind.INVALID_RESPONSE,
                                "Vanguard country allocation contains a negative weight");
            BigDecimal previous = countries.putIfAbsent(country, weight);
            if (previous != null && previous.compareTo(weight) != 0)
                throw new ClassificationProviderException(ClassificationProviderException.Kind.INVALID_RESPONSE,
                                "Conflicting Vanguard country rows in the same scheme and date: " + country);
        }
        if (countries.isEmpty() || countries.values().stream().reduce(BigDecimal.ZERO, BigDecimal::add).signum() <= 0)
            throw new ClassificationProviderException(ClassificationProviderException.Kind.INVALID_RESPONSE,
                            "Official Vanguard response contains no fund country allocation");
        return new ClassificationSnapshot(id(), isin, version(), asOf, "Equity", Map.copyOf(countries), Map.of(),
                        null, Map.of("resolvedBy", "exact-ISIN", "issuer", "VANGUARD", "exposure", "FUND",
                                        "holdingStatCode", scheme),
                        ClassificationSources.of(ClassificationSourceQuality.OFFICIAL_FUND_EXPOSURE,
                                        ClassificationExposureBasis.FUND_ALLOCATION, AutomaticTaxonomy.ASSET_CLASS,
                                        AutomaticTaxonomy.COUNTRY, AutomaticTaxonomy.REGION), null);
    }

    private Catalog catalog() throws ClassificationProviderException
    {
        Catalog current = catalog;
        if (current != null && Instant.now().isBefore(current.expiresAt)) return current;
        synchronized (this)
        {
            current = catalog;
            if (current != null && Instant.now().isBefore(current.expiresAt)) return current;
            try
            {
                String page = new String(http.get(PRODUCTS), StandardCharsets.UTF_8);
                var matcher = PORT_IDS.matcher(page);
                if (!matcher.find()) throw new IllegalArgumentException("Product IDs are missing"); //$NON-NLS-1$
                List<String> ids = java.util.Arrays.stream(matcher.group(1).split(",")) //$NON-NLS-1$
                                .map(String::strip).filter(value -> !value.isEmpty()).distinct().toList();
                Map<String, Fund> funds = new LinkedHashMap<>();
                for (int start = 0; start < ids.size(); start += 100)
                {
                    JsonNode response = request(CATALOG_QUERY, ids.subList(start, Math.min(start + 100, ids.size())));
                    for (JsonNode item : response.path("data").path("funds")) //$NON-NLS-1$ //$NON-NLS-2$
                    {
                        JsonNode profile = item.path("profile"); //$NON-NLS-1$
                        String isin = exactIsin(profile);
                        String portId = text(profile, "portId"); //$NON-NLS-1$
                        String name = text(profile, "fundFullName"); //$NON-NLS-1$
                        if (isin == null || portId == null) continue;
                        if (funds.putIfAbsent(isin, new Fund(portId, name)) != null)
                            throw new ClassificationProviderException(ClassificationProviderException.Kind.AMBIGUOUS,
                                            "Vanguard catalog contains duplicate exact ISINs"); //$NON-NLS-1$
                    }
                }
                current = new Catalog(Map.copyOf(funds), Instant.now().plus(CATALOG_AGE));
                catalog = current;
                return current;
            }
            catch (ClassificationProviderException e)
            {
                throw e;
            }
            catch (Exception e)
            {
                throw new ClassificationProviderException(ClassificationProviderException.Kind.REMOTE_ERROR,
                                "Official Vanguard product catalog could not be loaded", e); //$NON-NLS-1$
            }
        }
    }

    private JsonNode request(String query, List<String> portIds) throws Exception
    {
        byte[] body = json.writeValueAsBytes(Map.of("query", query, "variables", Map.of("portIds", portIds))); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        return json.readTree(http.postJson(GRAPHQL, body, Map.of("X-Consumer-ID", "b2b"))); //$NON-NLS-1$ //$NON-NLS-2$
    }

    private static String exactIsin(JsonNode profile)
    {
        for (JsonNode identifier : profile.path("identifiers")) //$NON-NLS-1$
            if ("ISIN".equalsIgnoreCase(text(identifier, "altIdCode"))) //$NON-NLS-1$ //$NON-NLS-2$
                return text(identifier, "altIdValue"); //$NON-NLS-1$
        return null;
    }

    private static String text(JsonNode node, String field)
    {
        JsonNode value = node.path(field);
        return value.isTextual() && !value.asText().isBlank() ? value.asText().strip() : null;
    }

    private static BigDecimal decimal(JsonNode node, String field)
    {
        JsonNode value = node.path(field);
        return value.isNumber() ? value.decimalValue() : null;
    }

    private record Fund(String portId, String name) {}
    private record Catalog(Map<String, Fund> byIsin, Instant expiresAt) {}
}
