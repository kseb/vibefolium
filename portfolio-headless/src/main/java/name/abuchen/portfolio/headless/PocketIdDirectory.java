package name.abuchen.portfolio.headless;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.web.util.UriComponentsBuilder;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

@Component
@SuppressWarnings("nls")
class PocketIdDirectory
{
    enum Access
    {
        ALLOWED, DENIED, MISSING, UNAVAILABLE
    }

    record Membership(Access access, Set<String> groups)
    {
        Membership(Access access)
        {
            this(access, Set.of());
        }
    }

    private static final Duration TIMEOUT = Duration.ofSeconds(4);

    private final HttpClient http;
    private final ObjectMapper json;
    private final String apiKey;

    @Autowired
    PocketIdDirectory(ObjectMapper json, @Value("${portfolio.access.pocket-id-api-key}") String apiKey)
    {
        this(json, apiKey, HttpClient.newBuilder().connectTimeout(TIMEOUT).build());
    }

    PocketIdDirectory(ObjectMapper json, String apiKey, HttpClient http)
    {
        this.json = json;
        if (apiKey.isBlank())
            throw new IllegalArgumentException("PORTFOLIO_POCKET_ID_API_KEY is required");
        this.apiKey = apiKey;
        this.http = http;
    }

    Set<String> allowedGroups(String issuer, String clientId) throws IOException
    {
        var response = get(issuer, "oidc/clients", clientId);
        if (response.statusCode() != 200)
            throw new IOException("Pocket ID client lookup failed");
        JsonNode client = json.readTree(response.body());
        if (!clientId.equals(client.path("id").asText()) || !client.path("isGroupRestricted").isBoolean())
            throw new IOException("Invalid Pocket ID client response");

        if (!client.path("isGroupRestricted").booleanValue() || client.path("disabled").asBoolean())
            return Set.of();
        return groupIds(client.path("allowedUserGroups"));
    }

    Membership access(String issuer, String subject, Set<String> allowedGroups) throws IOException
    {
        // Pocket ID uses its user UUID as the OIDC subject. In particular, never query the /users/me route.
        if (!isPocketIdSubject(subject))
            return new Membership(Access.DENIED);

        var response = get(issuer, "users", subject);
        if (response.statusCode() == 404 && "user_not_found".equals(json.readTree(response.body()).path("code").asText()))
            return new Membership(Access.MISSING);
        if (response.statusCode() != 200)
            throw new IOException("Pocket ID user lookup failed");
        JsonNode user = json.readTree(response.body());
        if (!subject.equals(user.path("id").asText()) || !user.path("disabled").isBoolean())
            throw new IOException("Invalid Pocket ID user response");

        if (user.path("disabled").booleanValue())
            return new Membership(Access.DENIED);

        var groups = groupIds(user.path("userGroups"));
        return Collections.disjoint(allowedGroups, groups) ? new Membership(Access.DENIED)
                        : new Membership(Access.ALLOWED, groups);
    }

    private static boolean isPocketIdSubject(String subject)
    {
        try
        {
            return UUID.fromString(subject).toString().equals(subject);
        }
        catch (IllegalArgumentException e)
        {
            return false;
        }
    }

    private static Set<String> groupIds(JsonNode groups) throws IOException
    {
        if (groups.isNull())
            return Set.of();
        if (!groups.isArray())
            throw new IOException("Invalid Pocket ID group list");

        Set<String> ids = new HashSet<>();
        for (var group : groups)
        {
            var id = group.path("id");
            if (!id.isTextual() || id.asText().isBlank())
                throw new IOException("Invalid Pocket ID group ID");
            ids.add(id.asText());
        }
        return Set.copyOf(ids);
    }

    private HttpResponse<String> get(String issuer, String resource, String id) throws IOException
    {
        URI uri = UriComponentsBuilder.fromUriString(issuer).path("/api/" + resource).pathSegment("{id}")
                        .encode().buildAndExpand(id).toUri();
        var request = HttpRequest.newBuilder(uri).timeout(TIMEOUT).header("X-API-KEY", apiKey)
                        .header("Accept", "application/json").GET().build();
        try
        {
            // Never forward the administrative key to a redirect target.
            return http.send(request, HttpResponse.BodyHandlers.ofString());
        }
        catch (InterruptedException e)
        {
            Thread.currentThread().interrupt();
            throw new IOException("Pocket ID lookup interrupted", e);
        }
    }
}
