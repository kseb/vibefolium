package name.abuchen.portfolio.headless;

import java.time.OffsetDateTime;
import java.util.UUID;

record UserAccount(UUID id, String oidcIssuer, String oidcSubject, String email, String displayName,
                OffsetDateTime lastLoginAt, long version)
{
}
