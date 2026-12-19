package name.abuchen.portfolio.headless;

import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.stereotype.Service;

@Service
class OidcUserProvisioningService
{
    private final UserAccountRepository users;
    private final PocketIdAccessService pocketId;
    private final PortfolioSessions sessions;

    OidcUserProvisioningService(UserAccountRepository users, PocketIdAccessService pocketId, PortfolioSessions sessions)
    {
        this.users = users;
        this.pocketId = pocketId;
        this.sessions = sessions;
    }

    UserAccount provision(OidcUser oidcUser)
    {
        String issuer = oidcUser.getIssuer().toString();
        String subject = oidcUser.getSubject();
        String email = oidcUser.getEmail();
        String displayName = firstNonBlank(oidcUser.getFullName(), oidcUser.getPreferredUsername(), email, subject);
        var lock = sessions.lock(issuer, subject).writeLock();
        lock.lock();
        try
        {
            if (!pocketId.allows(issuer, subject, true))
                throw new OAuth2AuthenticationException("access_denied"); //$NON-NLS-1$
            return users.provision(issuer, subject, email, displayName);
        }
        finally
        {
            lock.unlock();
        }
    }

    private static String firstNonBlank(String... values)
    {
        for (String value : values)
            if (value != null && !value.isBlank())
                return value;
        throw new IllegalArgumentException("OIDC identity has no usable display name"); //$NON-NLS-1$
    }
}
