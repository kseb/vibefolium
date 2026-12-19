package name.abuchen.portfolio.headless;

import static name.abuchen.portfolio.headless.PocketIdDirectory.Access.ALLOWED;
import static name.abuchen.portfolio.headless.PocketIdDirectory.Access.DENIED;
import static name.abuchen.portfolio.headless.PocketIdDirectory.Access.MISSING;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.io.IOException;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.Set;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import com.fasterxml.jackson.databind.ObjectMapper;

@SuppressWarnings("nls")
class PocketIdDirectoryTest
{
    private static final String ISSUER = "https://pocket-id.example.test";
    private static final String SUBJECT = "3c669df7-c051-4804-bba5-dc753de6f4a0";
    private final HttpClient http = mock(HttpClient.class);
    private final PocketIdDirectory directory = new PocketIdDirectory(new ObjectMapper(),
                    "test-key", http);

    @Test
    void requiresAnApiKey()
    {
        assertThatThrownBy(() -> new PocketIdDirectory(new ObjectMapper(), " ", http))
                        .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("PORTFOLIO_POCKET_ID_API_KEY");
    }

    @Test
    void checksTheConfiguredClientWithAnAuthenticatedGet() throws Exception
    {
        respond(200, """
                        {"id":"client","isGroupRestricted":true,"allowedUserGroups":[{"id":"group-id"}]}
                        """);
        assertThat(directory.allowedGroups(ISSUER, "client")).containsExactly("group-id");
        var request = ArgumentCaptor.forClass(HttpRequest.class);
        verify(http).send(request.capture(), any());
        assertThat(request.getValue().uri().toString()).isEqualTo(ISSUER + "/api/oidc/clients/client");
        assertThat(request.getValue().method()).isEqualTo("GET");
        assertThat(request.getValue().headers().firstValue("X-API-KEY")).contains("test-key");

        respond(200, """
                        {"id":"client","isGroupRestricted":false,"allowedUserGroups":[{"id":"group-id"}]}
                        """);
        assertThat(directory.allowedGroups(ISSUER, "client")).isEmpty();
    }

    @Test
    void requiresAnEnabledAccountAndACommonAllowedGroup() throws Exception
    {
        respond(200, """
                        {"id":"%s","disabled":false,"userGroups":[{"id":"group-id"}],"isAdmin":true}
                        """.formatted(SUBJECT));
        var membership = directory.access(ISSUER, SUBJECT, Set.of("group-id"));
        assertThat(membership.access()).isEqualTo(ALLOWED);
        assertThat(membership.groups()).containsExactly("group-id");
        assertThat(directory.access(ISSUER, SUBJECT, Set.of("other-group")).access()).isEqualTo(DENIED);

        respond(200, """
                        {"id":"%s","disabled":true,"userGroups":[{"id":"group-id"}]}
                        """.formatted(SUBJECT));
        assertThat(directory.access(ISSUER, SUBJECT, Set.of("group-id")).access()).isEqualTo(DENIED);
    }

    @Test
    void trustsOnlyThePocketIdUserNotFoundResponse()
                    throws Exception
    {
        assertThat(directory.access(ISSUER, "me", Set.of("group-id")).access()).isEqualTo(DENIED);
        verifyNoInteractions(http);

        respond(404, """
                        {"error":"User not found","code":"user_not_found"}
                        """);
        assertThat(directory.access(ISSUER, SUBJECT, Set.of("group-id")).access()).isEqualTo(MISSING);
        var request = ArgumentCaptor.forClass(HttpRequest.class);
        verify(http).send(request.capture(), any());
        assertThat(request.getValue().uri().toString()).isEqualTo(ISSUER + "/api/users/" + SUBJECT);

        respond(404, """
                        {"code":"route_not_found"}
                        """);
        assertThatThrownBy(() -> directory.access(ISSUER, SUBJECT, Set.of("group-id"))).isInstanceOf(IOException.class);
        respond(403, """
                        {"code":"user_not_found"}
                        """);
        assertThatThrownBy(() -> directory.access(ISSUER, SUBJECT, Set.of("group-id"))).isInstanceOf(IOException.class);
    }

    @SuppressWarnings("unchecked")
    private void respond(int status, String json) throws IOException, InterruptedException
    {
        HttpResponse<String> response = mock(HttpResponse.class);
        when(response.statusCode()).thenReturn(status);
        when(response.body()).thenReturn(json);
        when(http.<String> send(any(), any())).thenReturn(response);
    }
}
