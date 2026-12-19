package name.abuchen.portfolio.headless;

import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import org.springframework.stereotype.Component;
import org.springframework.beans.factory.annotation.Autowired;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

@Component
class YahooIsinSymbolResolver
{
    private static final String SEARCH_URL = "https://query1.finance.yahoo.com/v1/finance/search"; //$NON-NLS-1$
    private static final Set<String> TYPES = Set.of("EQUITY", "ETF", "MUTUALFUND", "CRYPTOCURRENCY"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
    private static final Set<String> DERIVATIVE_WORDS = Set.of("call", "put", "long", "short", "faktor", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$
                    "optionsschein", "warrant", "knock out", "turbo"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
    private final BoundedHttpClient http;
    private final ObjectMapper json;
    private final OpenFigiIsinResolver openFigi;

    @Autowired
    YahooIsinSymbolResolver(BoundedHttpClient http, ObjectMapper json, OpenFigiIsinResolver openFigi)
    {
        this.http = http;
        this.json = json;
        this.openFigi = openFigi;
    }

    YahooIsinSymbolResolver(BoundedHttpClient http, ObjectMapper json)
    {
        this(http, json, null);
    }

    boolean supports(ClassificationSecurity security)
    {
        return validIsin(security.isin()) && !looksLikeDerivative(security.name());
    }

    List<String> resolve(ClassificationSecurity security) throws ClassificationProviderException
    {
        if (!supports(security))
            return List.of();
        String isin = security.isin().strip().toUpperCase(Locale.ROOT);
        ClassificationProviderException exactFailure = null;
        try
        {
            return parse(security, search(isin));
        }
        catch (ClassificationProviderException e)
        {
            if (e.kind() != ClassificationProviderException.Kind.UNSUPPORTED || openFigi == null)
                throw e;
            exactFailure = e;
        }
        catch (Exception e)
        {
            throw new ClassificationProviderException(ClassificationProviderException.Kind.REMOTE_ERROR,
                            "Yahoo ISIN resolution failed: " + safe(e.getMessage()), e); //$NON-NLS-1$
        }

        List<Candidate> candidates = new ArrayList<>();
        ClassificationProviderException last = exactFailure;
        for (OpenFigiIsinResolver.Mapping mapping : openFigi.resolve(security))
        {
            for (String query : List.of(mapping.ticker(), mapping.name() == null ? mapping.ticker() : mapping.name()))
                try
                {
                    candidates.addAll(candidates(security, search(query), mapping));
                }
                catch (ClassificationProviderException e)
                {
                    last = e;
                }
                catch (Exception e)
                {
                    last = new ClassificationProviderException(ClassificationProviderException.Kind.REMOTE_ERROR,
                                    "Yahoo lookup for OpenFIGI candidate failed: " + safe(e.getMessage()), e); //$NON-NLS-1$
                }
        }
        if (candidates.isEmpty())
        {
            if (last != null && last.kind() != ClassificationProviderException.Kind.UNSUPPORTED)
                throw last;
            throw new ClassificationProviderException(ClassificationProviderException.Kind.UNSUPPORTED,
                            "DELISTED_OR_NO_CURRENT_METADATA: no verified current Yahoo instrument for ISIN " //$NON-NLS-1$
                                            + security.isin());
        }
        return symbols(candidates);
    }

    List<String> parse(ClassificationSecurity security, JsonNode response) throws ClassificationProviderException
    {
        if (!validIsin(security.isin()))
            throw new ClassificationProviderException(ClassificationProviderException.Kind.UNSUPPORTED,
                            "Security has no valid ISIN for exact resolution"); //$NON-NLS-1$
        List<Candidate> candidates = candidates(security, response, null);
        if (candidates.isEmpty())
            throw new ClassificationProviderException(ClassificationProviderException.Kind.UNSUPPORTED,
                            "Yahoo found no exact name-compatible instrument for ISIN " + security.isin()); //$NON-NLS-1$
        return symbols(candidates);
    }

    private JsonNode search(String query) throws Exception
    {
        URI uri = URI.create(SEARCH_URL + "?q=" + URLEncoder.encode(query, StandardCharsets.UTF_8) //$NON-NLS-1$
                        + "&quotesCount=10&newsCount=0&listsCount=0"); //$NON-NLS-1$
        return json.readTree(http.get(uri));
    }

    private List<Candidate> candidates(ClassificationSecurity security, JsonNode response,
                    OpenFigiIsinResolver.Mapping mapping)
    {
        String configuredName = key(security.name());
        String mappedName = key(mapping == null ? null : mapping.name());
        String mappedTicker = mapping == null ? null : symbolKey(mapping.ticker());
        List<Candidate> candidates = new ArrayList<>();
        JsonNode quotes = response.path("quotes"); //$NON-NLS-1$
        if (quotes.isArray())
            quotes.forEach(quote -> {
                String symbol = text(quote, "symbol"); //$NON-NLS-1$
                String type = text(quote, "quoteType"); //$NON-NLS-1$
                String name = first(text(quote, "longname"), text(quote, "shortname")); //$NON-NLS-1$ //$NON-NLS-2$
                boolean verifiedName = compatible(configuredName, key(name)) || compatible(mappedName, key(name));
                boolean verifiedTicker = mappedTicker != null && mappedTicker.equals(symbolKey(symbol));
                if (symbol != null && type != null && TYPES.contains(type.toUpperCase(Locale.ROOT))
                                && (verifiedName || verifiedTicker))
                    candidates.add(new Candidate(symbol, primaryExchangeRank(text(quote, "exchange")) //$NON-NLS-1$
                                    + instrumentTypeRank(mapping, type)));
            });
        return candidates;
    }

    private static int instrumentTypeRank(OpenFigiIsinResolver.Mapping mapping, String yahooType)
    {
        if (mapping == null || mapping.securityType() == null) return 0;
        String expected = mapping.securityType().toLowerCase(Locale.ROOT);
        boolean expectedFund = expected.contains("fund") || expected.contains("etf"); //$NON-NLS-1$ //$NON-NLS-2$
        boolean yahooFund = "ETF".equalsIgnoreCase(yahooType) || "MUTUALFUND".equalsIgnoreCase(yahooType); //$NON-NLS-1$ //$NON-NLS-2$
        return expectedFund == yahooFund ? 0 : 10;
    }

    private static List<String> symbols(List<Candidate> candidates)
    {
        return candidates.stream().sorted(Comparator.comparingInt(Candidate::rank))
                        .map(Candidate::symbol).distinct().limit(5).toList();
    }

    static boolean validIsin(String raw)
    {
        if (raw == null) return false;
        String isin = raw.strip().toUpperCase(Locale.ROOT);
        if (!isin.matches("[A-Z]{2}[A-Z0-9]{9}[0-9]")) return false; //$NON-NLS-1$
        StringBuilder digits = new StringBuilder();
        isin.chars().forEach(character -> {
            if (Character.isDigit(character)) digits.append((char) character);
            else digits.append(character - 'A' + 10);
        });
        int sum = 0;
        boolean doubleDigit = false;
        for (int index = digits.length() - 1; index >= 0; index--)
        {
            int value = digits.charAt(index) - '0';
            if (doubleDigit) value *= 2;
            sum += value / 10 + value % 10;
            doubleDigit = !doubleDigit;
        }
        return sum % 10 == 0;
    }

    private static boolean compatible(String configured, String candidate)
    {
        if (configured.isEmpty() || candidate.isEmpty()) return false;
        if (configured.contains(candidate) || candidate.contains(configured)) return true;
        Set<String> configuredTokens = meaningfulTokens(configured);
        Set<String> candidateTokens = meaningfulTokens(candidate);
        return configuredTokens.stream().anyMatch(candidateTokens::contains);
    }

    private static Set<String> meaningfulTokens(String value)
    {
        return java.util.Arrays.stream(value.split(" ")).filter(token -> token.length() >= 3) //$NON-NLS-1$
                        .filter(token -> !Set.of("company", "limited", "inc", "corp", "class", "holding", "holdings") //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$ //$NON-NLS-7$
                                        .contains(token)).collect(java.util.stream.Collectors.toSet());
    }

    static boolean looksLikeDerivative(String name)
    {
        String value = key(name);
        return DERIVATIVE_WORDS.stream().anyMatch(word -> value.equals(word) || value.startsWith(word + " ") //$NON-NLS-1$
                        || value.contains(" " + word + " ")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    private static int primaryExchangeRank(String exchange)
    {
        if (exchange == null) return 2;
        return switch (exchange.toUpperCase(Locale.ROOT))
        {
            case "HKG", "NYQ", "NMS", "NGM", "LSE", "PAR", "AMS", "SWX", "CPH", "STO", "TOR" -> 0; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$ //$NON-NLS-7$ //$NON-NLS-8$ //$NON-NLS-9$ //$NON-NLS-10$ //$NON-NLS-11$
            case "GER", "FRA", "DUS", "MUN", "STU", "BER" -> 3; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$
            default -> 1;
        };
    }

    private static String key(String raw)
    {
        return Normalizer.normalize(raw == null ? "" : raw, Normalizer.Form.NFD).replaceAll("\\p{M}", "") //$NON-NLS-1$ //$NON-NLS-2$
                        .toLowerCase(Locale.ROOT).replace('&', ' ').replaceAll("[^a-z0-9]+", " ").strip(); //$NON-NLS-1$ //$NON-NLS-2$
    }

    private static String symbolKey(String raw)
    {
        if (raw == null) return null;
        String value = raw.strip().toUpperCase(Locale.ROOT);
        int separator = value.indexOf('.');
        return separator < 0 ? value : value.substring(0, separator);
    }

    private static String text(JsonNode node, String field)
    {
        JsonNode value = node.path(field);
        return value.isTextual() && !value.textValue().isBlank() ? value.textValue().strip() : null;
    }

    private static String first(String first, String second) { return first != null ? first : second; }
    private static String safe(String value) { return value == null || value.isBlank() ? "provider error" : value.replaceAll("[\\r\\n]", " "); } //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
    private record Candidate(String symbol, int rank) {}
}
