package name.abuchen.portfolio.headless;

import org.springframework.security.oauth2.client.oidc.userinfo.OidcUserRequest;
import org.springframework.security.oauth2.client.oidc.userinfo.OidcUserService;
import org.springframework.security.oauth2.client.userinfo.OAuth2UserService;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.stereotype.Service;

@Service
class PortfolioOidcUserService implements OAuth2UserService<OidcUserRequest, OidcUser>
{
    private final OidcUserService delegate = new OidcUserService();
    private final OidcUserProvisioningService provisioning;

    PortfolioOidcUserService(OidcUserProvisioningService provisioning)
    {
        this.provisioning = provisioning;
    }

    @Override
    public OidcUser loadUser(OidcUserRequest request) throws OAuth2AuthenticationException
    {
        OidcUser oidcUser = delegate.loadUser(request);
        return new PortfolioOidcPrincipal(provisioning.provision(oidcUser), oidcUser);
    }
}
