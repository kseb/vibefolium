package name.abuchen.portfolio.headless;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import org.springframework.stereotype.Component;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

@Component
class OpenFigiIsinResolver
{
    private static final URI MAPPING_URL = URI.create("https://api.openfigi.com/v3/mapping"); //$NON-NLS-1$
    private static final Duration CACHE_AGE = Duration.ofDays(7);

    private final BoundedHttpClient http;
    private final ObjectMapper json;
    private final PortfolioProperties properties;
    private final Map<String, Cached> cache = new ConcurrentHashMap<>();
    private Instant nextAnonymousRequest = Instant.EPOCH;

    OpenFigiIsinResolver(BoundedHttpClient http, ObjectMapper json, PortfolioProperties properties)
    {
        this.http = http;
        this.json = json;
        this.properties = properties;
    }

    List<Mapping> resolve(ClassificationSecurity security) throws ClassificationProviderException
    {
        if (!properties.classificationSettings().providerEnabled("OPENFIGI")) //$NON-NLS-1$
            return List.of();
        if (!YahooIsinSymbolResolver.validIsin(security.isin())
                        || YahooIsinSymbolResolver.looksLikeDerivative(security.name()))
            return List.of();
        String isin = security.isin().strip().toUpperCase(Locale.ROOT);
        Cached cached = cache.get(isin);
        if (cached != null && Instant.now().isBefore(cached.expiresAt()))
            return cached.mappings();
        try
        {
            String apiKey = properties.classificationSettings().openfigiApiKey();
            respectAnonymousRateLimit(apiKey);
            byte[] request = json.writeValueAsBytes(List.of(Map.of("idType", "ID_ISIN", "idValue", isin))); //$NON-NLS-1$ //$NON-NLS-2$
            Map<String, String> headers = apiKey == null || apiKey.isBlank() ? Map.of()
                            : Map.of("X-OPENFIGI-APIKEY", apiKey.strip()); //$NON-NLS-1$
            List<Mapping> mappings = parse(json.readTree(http.postJson(MAPPING_URL, request, headers)));
            cache.put(isin, new Cached(mappings, Instant.now().plus(CACHE_AGE)));
            return mappings;
        }
        catch (ClassificationProviderException e)
        {
            throw e;
        }
        catch (Exception e)
        {
            throw new ClassificationProviderException(ClassificationProviderException.Kind.REMOTE_ERROR,
                            "OpenFIGI ISIN mapping failed: " + safe(e.getMessage()), e); //$NON-NLS-1$
        }
    }

    List<Mapping> parse(JsonNode response) throws ClassificationProviderException
    {
        if (!response.isArray() || response.size() != 1)
            throw new ClassificationProviderException(ClassificationProviderException.Kind.INVALID_RESPONSE,
                            "OpenFIGI returned an invalid mapping response"); //$NON-NLS-1$
        JsonNode result = response.get(0);
        if (result.hasNonNull("error")) //$NON-NLS-1$
            throw new ClassificationProviderException(ClassificationProviderException.Kind.REMOTE_ERROR,
                            "OpenFIGI mapping error: " + safe(result.path("error").asText())); //$NON-NLS-1$ //$NON-NLS-2$
        JsonNode data = result.path("data"); //$NON-NLS-1$
        if (!data.isArray()) return List.of();
        List<Mapping> answer = new ArrayList<>();
        data.forEach(item -> {
            String ticker = text(item, "ticker"); //$NON-NLS-1$
            String name = text(item, "name"); //$NON-NLS-1$
            String market = text(item, "marketSector"); //$NON-NLS-1$
            String type = first(text(item, "securityType2"), text(item, "securityType")); //$NON-NLS-1$ //$NON-NLS-2$
            if (ticker != null && "Equity".equalsIgnoreCase(market) && supportedType(type) //$NON-NLS-1$
                            && !YahooIsinSymbolResolver.looksLikeDerivative(name))
                answer.add(new Mapping(ticker, name, text(item, "exchCode"), type)); //$NON-NLS-1$
        });
        return answer.stream().distinct().sorted(java.util.Comparator.comparingInt(OpenFigiIsinResolver::rank))
                        .limit(20).toList();
    }

    private synchronized void respectAnonymousRateLimit(String apiKey) throws InterruptedException
    {
        if (apiKey != null && !apiKey.isBlank()) return;
        Instant now = Instant.now();
        if (now.isBefore(nextAnonymousRequest))
            Thread.sleep(Duration.between(now, nextAnonymousRequest).toMillis());
        nextAnonymousRequest = Instant.now().plusMillis(2_500);
    }

    private static int rank(Mapping mapping)
    {
        String type = mapping.securityType() == null ? "" : mapping.securityType().toLowerCase(Locale.ROOT); //$NON-NLS-1$
        int typeRank = type.contains("common stock") || type.contains("fund") || type.contains("etf") ? 0 : 2; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        String exchange = mapping.exchange() == null ? "" : mapping.exchange().toUpperCase(Locale.ROOT); //$NON-NLS-1$
        int exchangeRank = switch (exchange)
        {
            case "US", "UN", "UW", "UR", "LN", "HK", "FP", "NA", "SW", "GY", "GR" -> 0; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$ //$NON-NLS-7$ //$NON-NLS-8$ //$NON-NLS-9$ //$NON-NLS-10$ //$NON-NLS-11$
            default -> 1;
        };
        return typeRank + exchangeRank;
    }

    private static boolean supportedType(String raw)
    {
        if (raw == null) return false;
        String type = raw.toLowerCase(Locale.ROOT);
        return type.contains("common stock") || type.equals("equity") || type.contains("fund") //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                        || type.contains("etf") || type.contains("depositary receipt"); //$NON-NLS-1$ //$NON-NLS-2$
    }

    private static String text(JsonNode node, String field)
    {
        JsonNode value = node.path(field);
        return value.isTextual() && !value.textValue().isBlank() ? value.textValue().strip() : null;
    }

    private static String first(String first, String second) { return first != null ? first : second; }
    private static String safe(String value) { return value == null || value.isBlank() ? "provider error" : value.replaceAll("[\\r\\n]", " "); } //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$

    record Mapping(String ticker, String name, String exchange, String securityType) {}
    private record Cached(List<Mapping> mappings, Instant expiresAt) {}
}
