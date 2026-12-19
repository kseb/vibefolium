package name.abuchen.portfolio.headless;

import static org.mockito.ArgumentMatchers.anySet;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.io.IOException;
import java.util.Set;

import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.security.oauth2.client.registration.ClientRegistration;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.security.oauth2.client.registration.InMemoryClientRegistrationRepository;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.core.ClientAuthenticationMethod;

@TestConfiguration(proxyBeanMethods = false)
@Import(OidcTestConfiguration.Registration.class)
final class OidcTestConfiguration
{
    static final String ISSUER = "https://id.example.test"; //$NON-NLS-1$

    @Bean
    @Primary
    @SuppressWarnings("nls")
    PocketIdDirectory testPocketIdDirectory() throws IOException
    {
        var directory = mock(PocketIdDirectory.class);
        when(directory.allowedGroups(ISSUER, "test-client")).thenReturn(Set.of("test-group"));
        when(directory.access(eq(ISSUER), anyString(), anySet()))
                        .thenReturn(new PocketIdDirectory.Membership(PocketIdDirectory.Access.ALLOWED,
                                        Set.of("test-group")));
        return directory;
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class Registration
    {
        @Bean
        @SuppressWarnings("nls")
        ClientRegistrationRepository clientRegistrationRepository()
        {
            ClientRegistration registration = ClientRegistration.withRegistrationId("pocket-id")
                            .clientId("test-client").clientSecret("test-secret")
                            .clientAuthenticationMethod(ClientAuthenticationMethod.CLIENT_SECRET_BASIC)
                            .authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE)
                            .redirectUri("{baseUrl}/login/oauth2/code/{registrationId}")
                            .scope("openid", "profile", "email")
                            .authorizationUri("https://pocket-id.example.test/authorize")
                            .tokenUri("https://pocket-id.example.test/token")
                            .jwkSetUri("https://pocket-id.example.test/jwks")
                            .issuerUri(ISSUER)
                            .userInfoUri("https://pocket-id.example.test/userinfo").userNameAttributeName("sub")
                            .clientName("Pocket ID test").build();
            return new InMemoryClientRegistrationRepository(registration);
        }
    }
}
