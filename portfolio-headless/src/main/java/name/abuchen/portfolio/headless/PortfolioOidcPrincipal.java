package name.abuchen.portfolio.headless;

import java.util.Collection;
import java.util.Map;
import java.util.UUID;

import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.oauth2.core.oidc.OidcIdToken;
import org.springframework.security.oauth2.core.oidc.OidcUserInfo;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;

record PortfolioOidcPrincipal(UserAccount localUser, OidcUser delegate) implements OidcUser
{
    UUID localUserId()
    {
        return localUser.id();
    }

    @Override
    public Map<String, Object> getClaims()
    {
        return delegate.getClaims();
    }

    @Override
    public OidcUserInfo getUserInfo()
    {
        return delegate.getUserInfo();
    }

    @Override
    public OidcIdToken getIdToken()
    {
        return delegate.getIdToken();
    }

    @Override
    public Map<String, Object> getAttributes()
    {
        return delegate.getAttributes();
    }

    @Override
    public Collection<? extends GrantedAuthority> getAuthorities()
    {
        return delegate.getAuthorities();
    }

    @Override
    public String getName()
    {
        return delegate.getName();
    }
}
