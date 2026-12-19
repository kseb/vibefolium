package name.abuchen.portfolio.headless;

import java.util.Optional;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;

import name.abuchen.portfolio.headless.ApiDtos.AuthenticatedUser;

@Service
class UserAccessService
{
    private final UserAccountRepository users;
    private final PocketIdAccessService pocketId;
    private final String statusAdminGroupId;

    UserAccessService(UserAccountRepository users, PocketIdAccessService pocketId,
                    @Value("${portfolio.access.status-admin-group-id}") String statusAdminGroupId) //$NON-NLS-1$
    {
        this.users = users;
        this.pocketId = pocketId;
        this.statusAdminGroupId = statusAdminGroupId.trim();
    }

    Optional<AuthenticatedUser> current(Authentication authentication)
    {
        if (authentication == null || !authentication.isAuthenticated()
                        || !(authentication.getPrincipal() instanceof PortfolioOidcPrincipal principal))
            return Optional.empty();

        return users.find(principal.localUserId()).map(user -> {
            var membership = pocketId.membership(user.oidcIssuer(), user.oidcSubject(), false);
            boolean allowed = membership.access() == PocketIdDirectory.Access.ALLOWED;
            return new AuthenticatedUser(user.id(), user.email(), user.displayName(), allowed,
                            allowed && !statusAdminGroupId.isEmpty() && membership.groups().contains(statusAdminGroupId));
        });
    }
}
