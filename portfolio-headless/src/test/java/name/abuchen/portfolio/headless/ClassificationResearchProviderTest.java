package name.abuchen.portfolio.headless;

import static name.abuchen.portfolio.headless.AutomaticTaxonomy.ASSET_CLASS;
import static name.abuchen.portfolio.headless.AutomaticTaxonomy.COUNTRY;
import static name.abuchen.portfolio.headless.AutomaticTaxonomy.REGION;
import static name.abuchen.portfolio.headless.AutomaticTaxonomy.SECTOR;
import static name.abuchen.portfolio.headless.ClassificationResearchProvider.FailureKind.HTTP;
import static name.abuchen.portfolio.headless.ClassificationResearchProvider.FailureKind.INVALID_RESPONSE;
import static name.abuchen.portfolio.headless.ClassificationResearchProvider.FailureKind.NO_SEARCH;
import static name.abuchen.portfolio.headless.ClassificationResearchProvider.FailureKind.NO_SOURCES;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.time.LocalDate;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import name.abuchen.portfolio.headless.ClassificationResearchProvider.SearchFailure;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

@SuppressWarnings("nls")
class ClassificationResearchProviderTest
{
    private static final String FACTSHEET = "https://issuer.example/factsheet";
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final Map<String, String> ISIN = Map.of("isin", "IE00B3RBWM25");
    private final ClassificationResearchProvider provider = new ClassificationResearchProvider(JSON, true, "test-key", "test-model", "openai");

    @Test
    void requestsRealSearchWithOnlyDisclosedIdentifiers() throws Exception
    {
        JsonNode request = JSON.valueToTree(provider.requestBody(ISIN));
        assertThat(request.path("tool_choice").asText()).isEqualTo("required");
        assertThat(request.path("tools").path(0).path("type").asText()).isEqualTo("web_search");
        assertThat(request.path("store").booleanValue()).isFalse();
        assertThat(JSON.readTree(request.path("input").textValue())).isEqualTo(JSON.valueToTree(ISIN));
        assertThat(request.path("text").path("format").path("strict").booleanValue()).isTrue();
    }

    @Test
    void preservesDocumentedFundWeightsAndDerivesRegionsWithoutFillingTheRemainder() throws Exception
    {
        var results = provider.parseResponse(envelope(fundAnswer(), FACTSHEET, true), ISIN);

        assertThat(results).containsOnlyKeys(ASSET_CLASS, COUNTRY, REGION, SECTOR);
        assertThat(results.get(COUNTRY).dimension().assignments()).containsExactlyInAnyOrderEntriesOf(
                        Map.of("United States", 6200, "Japan", 550));
        assertThat(results.get(REGION).dimension().assignments()).containsExactlyInAnyOrderEntriesOf(
                        Map.of("North America", 6200, "Asia Pacific", 550));
        assertThat(results.get(COUNTRY).dimension().warnings()).contains("Country leaves 32.50% unclassified");
        assertThat(results.get(COUNTRY).dimension().snapshot().asOfDate()).isEqualTo(LocalDate.of(2026, 6, 30));
        assertThat(results.get(COUNTRY).dimension().source().exposureBasis()).isEqualTo(ClassificationExposureBasis.FUND_ALLOCATION);
        assertThat(results.get(COUNTRY).sources()).singleElement().satisfies(source -> {
            assertThat(source.url()).isEqualTo(FACTSHEET);
            assertThat(source.title()).isEqualTo("Issuer factsheet");
        });
    }

    @Test
    void findsStockByExactTickerAndNameAndRejectsMismatchedOrAmbiguousIdentity() throws Exception
    {
        String stock = fundAnswer().replace("ETF", "STOCK").replace("Example Fund", "Example Stock")
                        .replace("FUND_ALLOCATION", "GENERAL_METADATA")
                        .replace("{\"label\":\"US\",\"weight\":62}, {\"label\":\"JP\",\"weight\":5.5}",
                                        "{\"label\":\"US\",\"weight\":100}")
                        .replace("\"weight\":22.31", "\"weight\":100");
        var identifiers = Map.of("name", "Example Stock", "ticker", "EXAMPLE");
        var response = envelope(stock, FACTSHEET, true);
        assertThat(provider.parseResponse(response, identifiers).get(SECTOR).dimension().assignments())
                        .containsExactlyEntriesOf(Map.of("Information Technology", 10000));
        assertThat(provider.parseResponse(response, Map.of("name", "Another Stock", "ticker", "EXAMPLE"))).isEmpty();
        assertThat(provider.parseResponse(response, Map.of("isin", "WRONG"))).isEmpty();
        assertThat(provider.parseResponse(envelope(stock.replace("STOCK", "UNKNOWN"), FACTSHEET, true), identifiers)).isEmpty();
    }

    @Test
    void dropsUnsupportedEvidenceAndInvalidDimensionsIndependently() throws Exception
    {
        String bad = fundAnswer().replace("\"weight\":62", "\"weight\":99")
                        .replace("\"weight\":5.5", "\"weight\":8")
                        .replace("22.31", "-5");
        assertThat(provider.parseResponse(envelope(bad, FACTSHEET, true), ISIN)).containsOnlyKeys(ASSET_CLASS);

        String invented = fundAnswer().replace(FACTSHEET, "https://unrelated.example/guess");
        assertThat(provider.parseResponse(envelope(invented, FACTSHEET, true), ISIN)).isEmpty();

        String invalidLink = fundAnswer().replace(FACTSHEET, "javascript:alert(1)");
        assertThatThrownBy(() -> provider.parseResponse(envelope(invalidLink, "javascript:alert(1)", true), ISIN))
                        .isInstanceOfSatisfying(SearchFailure.class, error -> assertThat(error.kind()).isEqualTo(NO_SOURCES));

        String indexExposure = fundAnswer().replace("FUND_ALLOCATION", "GENERAL_METADATA");
        assertThat(provider.parseResponse(envelope(indexExposure, FACTSHEET, true), ISIN)).containsOnlyKeys(ASSET_CLASS);
    }

    @Test
    void rejectsAnswersWithoutACompletedSearchOrFinalText() throws Exception
    {
        assertThatThrownBy(() -> provider.parseResponse(envelope(fundAnswer(), FACTSHEET, false), ISIN))
                        .isInstanceOf(IOException.class);
        assertThatThrownBy(() -> provider.parseResponse(JSON.readTree("{\"status\":\"incomplete\"}"), ISIN))
                        .isInstanceOf(IOException.class);
    }

    @Test
    void requestsMistralConversationsWithTheSameSchemaAndIdentifiers() throws Exception
    {
        var mistral = new ClassificationResearchProvider(JSON, true, "test-key", "mistral-medium-latest", "mistral");
        JsonNode request = JSON.valueToTree(mistral.requestBody(ISIN));
        JsonNode openAiRequest = JSON.valueToTree(provider.requestBody(ISIN));
        assertThat(mistral.recipient()).isEqualTo("https://api.mistral.ai/v1/conversations");
        assertThat(request.path("tools").path(0).path("type").asText()).isEqualTo("web_search");
        assertThat(request.path("store").booleanValue()).isFalse();
        assertThat(JSON.readTree(request.path("inputs").textValue())).isEqualTo(JSON.valueToTree(ISIN));
        assertThat(request.at("/completion_args/response_format/json_schema/schema"))
                        .isEqualTo(openAiRequest.at("/text/format/schema"));
    }

    @Test
    void acceptsOnlyMistralWebSearchReferencesFromACompletedSearch() throws Exception
    {
        var mistral = new ClassificationResearchProvider(JSON, true, "test-key", "mistral-medium-latest", "mistral");
        var findings = mistral.parseResponse(mistralEnvelope(fundAnswer(), FACTSHEET, true), ISIN);
        assertThat(findings).containsOnlyKeys(ASSET_CLASS, COUNTRY, REGION, SECTOR);
        assertThat(findings.get(COUNTRY).sources()).singleElement().satisfies(source -> assertThat(source.url()).isEqualTo(FACTSHEET));

        var textOnly = JSON.createObjectNode();
        var outputs = textOnly.putArray("outputs");
        outputs.addObject().put("type", "tool.execution").put("name", "web_search").put("completed_at", "2026-07-01T10:00:00Z");
        outputs.addObject().put("type", "message.output").put("role", "assistant").put("content", fundAnswer());
        assertThatThrownBy(() -> mistral.parseResponse(textOnly, ISIN))
                        .isInstanceOfSatisfying(SearchFailure.class, error -> assertThat(error.kind()).isEqualTo(NO_SOURCES));

        var inventedUrls = mistralEnvelope(fundAnswer(), "https://unrelated.example", true);
        assertThat(mistral.parseResponse(inventedUrls, ISIN)).isEmpty();
        assertThatThrownBy(() -> mistral.parseResponse(mistralEnvelope(fundAnswer(), FACTSHEET, false), ISIN))
                        .isInstanceOf(IOException.class);
    }

    @Test
    void groundsStructuredMistralAnswersInExecutedSearchAndPageReadResults() throws Exception
    {
        var mistral = new ClassificationResearchProvider(JSON, true, "test-key", "mistral-medium-latest", "mistral");
        var root = JSON.createObjectNode();
        var outputs = root.putArray("outputs");
        var search = outputs.addObject().put("type", "tool.execution").put("name", "web_search")
                        .put("completed_at", "2026-07-01T10:00:00Z");
        var pageRead = search.deepCopy();
        var brokenSearch = search.deepCopy();
        var otherTool = search.deepCopy().put("name", "document_library");
        var incompleteSearch = search.deepCopy().putNull("completed_at");
        String page = "https://issuer.example/fund-profile";
        String unverified = "https://issuer.example/unverified";
        search.putObject("info").put("result", JSON.writeValueAsString(Map.of("reference-id",
                        Map.of("url", FACTSHEET, "title", "Issuer factsheet", "description", unverified))));
        pageRead.putObject("info").putArray("result").addObject().put("type", "text").put("text",
                        JSON.writeValueAsString(Map.of("url", page, "content", "See " + unverified)));
        brokenSearch.putObject("info").put("result", "invalid JSON");
        otherTool.putObject("info").put("result", JSON.writeValueAsString(Map.of("url", unverified)));
        incompleteSearch.putObject("info").put("result", JSON.writeValueAsString(Map.of("url", unverified)));
        outputs.add(pageRead).add(brokenSearch).add(otherTool).add(incompleteSearch);
        String answer = fundAnswer().replace(
                        "\"sources\":[\"" + FACTSHEET + "\"]",
                        "\"sources\":[\"" + page + "\",\"" + unverified + "\"]");
        outputs.addObject().put("type", "message.output").put("role", "assistant").put("content", answer);

        var findings = mistral.parseResponse(root, ISIN);
        assertThat(findings).containsOnlyKeys(ASSET_CLASS, COUNTRY, REGION, SECTOR);
        assertThat(findings.get(COUNTRY).sources()).singleElement().satisfies(source -> {
            assertThat(source.url()).isEqualTo(page);
            assertThat(source.title()).isEqualTo("issuer.example");
        });
    }

    @Test
    void distinguishesSkippedSearchFromInvalidClassificationWithoutEchoingTheAnswer()
    {
        var mistral = new ClassificationResearchProvider(JSON, true, "test-key", "mistral-medium-latest", "mistral");
        assertThatThrownBy(() -> mistral.parseResponse(mistralEnvelope(fundAnswer(), FACTSHEET, false), ISIN))
                        .isInstanceOfSatisfying(SearchFailure.class, error -> assertThat(error.kind()).isEqualTo(NO_SEARCH));
        assertThatThrownBy(() -> mistral.parseResponse(mistralEnvelope("private unexpected payload", FACTSHEET, true), ISIN))
                        .isInstanceOfSatisfying(SearchFailure.class, error -> {
                            assertThat(error.kind()).isEqualTo(INVALID_RESPONSE);
                            assertThat(error.getMessage()).doesNotContain("private unexpected payload");
                        });
    }

    @ParameterizedTest
    @CsvSource({ "401, denied access", "403, denied access", "429, usage limit", "404, unavailable", "422, rejected" })
    void explainsUpstreamHttpFailures(int status, String reason)
    {
        assertThat(ClassificationResearchService.failureMessage(new SearchFailure(HTTP, status))).contains(reason);
    }

    static JsonNode mistralEnvelope(String answer, String url, boolean searched)
    {
        var root = JSON.createObjectNode().put("object", "conversation.response");
        var outputs = root.putArray("outputs");
        if (searched)
            outputs.addObject().put("type", "tool.execution").put("name", "web_search")
                            .put("completed_at", "2026-07-01T10:00:00Z");
        var content = outputs.addObject().put("type", "message.output").put("role", "assistant").putArray("content");
        int split = answer.length() / 2;
        content.addObject().put("type", "text").put("text", answer.substring(0, split));
        content.addObject().put("type", "tool_reference").put("tool", "web_search").put("url", url)
                        .put("title", "Issuer factsheet");
        content.addObject().put("type", "text").put("text", answer.substring(split));
        return root;
    }

    static String fundAnswer()
    {
        return """
                        {
                          "instrumentType":"ETF",
                          "identity":{"isin":"IE00B3RBWM25","name":"Example Fund","wkn":null,"ticker":"EXAMPLE"},
                          "identitySources":["https://issuer.example/factsheet"],
                          "assetClass":{"basis":"GENERAL_METADATA","asOfDate":null,
                            "weights":[{"label":"Equity","weight":100}],"sources":["https://issuer.example/factsheet"]},
                          "country":{"basis":"FUND_ALLOCATION","asOfDate":"2026-06-30",
                            "weights":[{"label":"US","weight":62}, {"label":"JP","weight":5.5}],
                            "sources":["https://issuer.example/factsheet"]},
                          "sector":{"basis":"FUND_ALLOCATION","asOfDate":"2026-06-30",
                            "weights":[{"label":"Information Technology","weight":22.31}],
                            "sources":["https://issuer.example/factsheet"]}
                        }
                        """;
    }

    static JsonNode envelope(String answer, String url, boolean searched)
    {
        var root = JSON.createObjectNode().put("status", "completed");
        var items = root.putArray("output");
        if (searched)
            items.addObject().put("type", "web_search_call").put("status", "completed")
                            .putObject("action").putArray("sources").addObject().put("type", "url").put("url", url);
        items.addObject().put("type", "message").putArray("content").addObject().put("type", "output_text")
                        .put("text", answer).putArray("annotations").addObject().put("type", "url_citation")
                        .put("url", url).put("title", "Issuer factsheet");
        return root;
    }
}
