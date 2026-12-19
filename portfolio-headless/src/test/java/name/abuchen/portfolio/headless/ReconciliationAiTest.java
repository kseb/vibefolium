package name.abuchen.portfolio.headless;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

class ReconciliationAiTest
{
    private final ObjectMapper json = new ObjectMapper();

    @Test
    void usesMistralChatCompletionParametersForTheConfiguredRecipient() throws Exception
    {
        var ai = new ReconciliationAi(json, true, "https://api.mistral.ai/v1", "test-key", "mistral-small-latest");
        var request = ai.requestBody(Map.of("documentType", "CSV"));

        assertThat(ai.provider().recipient()).isEqualTo("https://api.mistral.ai/v1/chat/completions");
        assertThat(request).containsEntry("model", "mistral-small-latest").containsEntry("max_tokens", 5500)
                        .containsEntry("temperature", 0).doesNotContainKeys("max_completion_tokens", "reasoning_effort");
    }

    @Test
    void buildsAnOpenAiCompatibleRequestForTheConfiguredRecipient() throws Exception
    {
        var ai = new ReconciliationAi(json, true, "https://gateway.example/v1/", "test-key", "gpt-5-mini");
        var input = Map.of("documentType", "PDF", "excerpts", List.of("Closing balance 75.35 EUR"));
        JsonNode request = json.valueToTree(ai.requestBody(input));

        assertThat(ai.provider().recipient()).isEqualTo("https://gateway.example/v1/chat/completions");
        assertThat(request.path("model").asText()).isEqualTo("gpt-5-mini");
        assertThat(request.path("max_completion_tokens").asInt()).isEqualTo(5500);
        assertThat(request.has("max_tokens")).isFalse();
        assertThat(request.path("response_format").path("type").asText()).isEqualTo("json_schema");
        assertThat(request.at("/response_format/json_schema/strict").asBoolean()).isTrue();
        assertThat(request.at("/messages/1/role").asText()).isEqualTo("user");
        assertThat(json.readTree(request.at("/messages/1/content").asText())).isEqualTo(json.valueToTree(input));
    }

    @ParameterizedTest
    @CsvSource({ "' ', test-key, model", "https://gateway.example/v1, ' ', model",
                    "https://gateway.example/v1, test-key, ' '" })
    void disablesAiWhenProviderSettingsAreIncomplete(String url, String key, String model)
    {
        var ai = new ReconciliationAi(json, true, url, key, model);

        assertThat(ai.provider().enabled()).isFalse();
        assertThat(ai.provider().recipient()).isNull();
    }

    @Test
    void readsTheStructuredAnswerFromPlainTextOrReasoningChunks() throws Exception
    {
        String answer = "{\"suggestions\":[{\"kind\":\"COLUMN\"}]}";
        var chunks = List.of(Map.of("type", "thinking", "text", "{\"suggestions\":[]}"),
                        Map.of("type", "text", "text", answer.substring(0, 16)),
                        Map.of("type", "text", "text", answer.substring(16)));
        assertThat(ReconciliationAi.suggestions(json, response(chunks, "stop")))
                        .isEqualTo(ReconciliationAi.suggestions(json, response(answer, "stop")));
        assertThat(ReconciliationAi.suggestions(json, response(chunks, "stop"))).hasSize(1);
    }

    @Test
    void rejectsTruncatedAnswers()
    {
        assertThatThrownBy(() -> ReconciliationAi.suggestions(json, response("{\"suggestions\":[]}", "length")))
                        .isInstanceOf(IOException.class).hasMessageContaining("output limit");
    }

    private JsonNode response(Object content, String finish)
    {
        return json.valueToTree(Map.of("choices", List.of(Map.of("message", Map.of("content", content),
                        "finish_reason", finish))));
    }
}
