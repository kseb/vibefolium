package name.abuchen.portfolio.headless;

import java.io.IOException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClientService;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.stereotype.Service;

import name.abuchen.portfolio.headless.PocketIdDirectory.Access;
import name.abuchen.portfolio.headless.PocketIdDirectory.Membership;

@Service
@SuppressWarnings("nls")
class PocketIdAccessService
{
    private static final Logger LOG = LoggerFactory.getLogger(PocketIdAccessService.class);
    private static final Duration RECHECK = Duration.ofMinutes(1);
    private static final Duration DELETION_DELAY = Duration.ofHours(24);
    private static final String REGISTRATION = "pocket-id";

    private record ClientPolicy(Set<String> allowedGroups, Instant checkedAt)
    {
    }

    private record Check(Membership membership, Instant checkedAt, Set<String> allowedGroups)
    {
    }

    private final String issuer;
    private final String clientId;
    private final PocketIdDirectory directory;
    private final UserAccountRepository users;
    private final WorkspaceRepository workspaces;
    private final WorkspaceArtifacts artifacts;
    private final PortfolioSessions sessions;
    private final OAuth2AuthorizedClientService authorizedClients;
    private final Clock clock;
    private final ConcurrentHashMap<String, Check> checks = new ConcurrentHashMap<>();
    private ClientPolicy policy;

    PocketIdAccessService(ClientRegistrationRepository registrations,
                    PocketIdDirectory directory, UserAccountRepository users, WorkspaceRepository workspaces,
                    WorkspaceArtifacts artifacts, PortfolioSessions sessions, OAuth2AuthorizedClientService authorizedClients,
                    ObjectProvider<Clock> clock)
    {
        var registration = registrations.findByRegistrationId(REGISTRATION);
        this.issuer = registration.getProviderDetails().getIssuerUri();
        this.clientId = registration.getClientId();
        this.directory = directory;
        this.users = users;
        this.workspaces = workspaces;
        this.artifacts = artifacts;
        this.sessions = sessions;
        this.authorizedClients = authorizedClients;
        this.clock = clock.getIfAvailable(Clock::systemUTC);
    }

    boolean allows(String identityIssuer, String subject, boolean signingIn)
    {
        return membership(identityIssuer, subject, signingIn).access() == Access.ALLOWED;
    }

    Membership membership(String identityIssuer, String subject, boolean signingIn)
    {
        if (!issuer.equals(identityIssuer))
            return new Membership(Access.DENIED);
        // Sign-in validates both provider resources even when an earlier session is cached.
        return check(subject, clientPolicy(signingIn), signingIn).membership();
    }

    void reconcile(CleanupJobs.Progress progress)
    {
        var currentPolicy = clientPolicy(true);
        // An unknown client or provider outage must never authorize deletion.
        if (currentPolicy.allowedGroups() == null)
        {
            progress.failed();
            return;
        }

        for (var user : users.findByIssuer(issuer))
        {
            var current = check(user.oidcSubject(), currentPolicy, true);
            if (current.membership().access() == Access.UNAVAILABLE)
                progress.failed();
            else if (current.membership().access() == Access.MISSING
                            && users.missingInPocketIdSince(user.id(), current.checkedAt().minus(DELETION_DELAY)))
                deleteIfStillMissing(user, current, progress);
        }
    }

    private synchronized ClientPolicy clientPolicy(boolean force)
    {
        Instant now = clock.instant();
        if (!force && policy != null && isFresh(policy.checkedAt(), now))
            return policy;

        Set<String> groups = null;
        try
        {
            groups = directory.allowedGroups(issuer, clientId);
        }
        catch (IOException | RuntimeException e)
        {
            LOG.warn("Could not verify the Pocket ID client policy ({})", e.getClass().getSimpleName());
        }
        policy = new ClientPolicy(groups, now);
        return policy;
    }

    private Check check(String subject, ClientPolicy currentPolicy, boolean force)
    {
        return checks.compute(subject, (key, previous) -> {
            Instant now = clock.instant();
            if (!force && previous != null && Objects.equals(previous.allowedGroups(), currentPolicy.allowedGroups())
                            && isFresh(previous.checkedAt(), now))
                return previous;

            Membership membership = new Membership(Access.UNAVAILABLE);
            try
            {
                if (currentPolicy.allowedGroups() != null)
                {
                    membership = directory.access(issuer, subject, currentPolicy.allowedGroups());
                    Access access = membership.access();
                    if (access == Access.MISSING)
                        users.markMissingInPocketId(issuer, subject, clock.instant());
                    else if (access == Access.ALLOWED || access == Access.DENIED)
                        users.clearMissingInPocketId(issuer, subject);
                }
            }
            catch (IOException | RuntimeException e)
            {
                LOG.warn("Could not verify a Pocket ID account ({})", e.getClass().getSimpleName());
                membership = new Membership(Access.UNAVAILABLE);
            }

            return new Check(membership, now, currentPolicy.allowedGroups());
        });
    }

    private static boolean isFresh(Instant checkedAt, Instant now)
    {
        return now.isBefore(checkedAt.plus(RECHECK));
    }

    private void deleteIfStillMissing(UserAccount user, Check observed, CleanupJobs.Progress progress)
    {
        var lock = sessions.lock(issuer, user.oidcSubject()).writeLock();
        // Let in-flight portfolio requests finish. A subsequent sweep can pick up a busy account.
        if (!lock.tryLock())
            return;
        try
        {
            if (checks.get(user.oidcSubject()) != observed || !isFresh(observed.checkedAt(), clock.instant()))
                return;

            sessions.invalidate(user.id());
            authorizedClients.removeAuthorizedClient(REGISTRATION, user.oidcSubject());
            var workspaceIds = Set.copyOf(workspaces.findIdsByOwner(user.id()));
            artifacts.delete(workspaceIds);
            // PostgreSQL cascades this single statement through the workspaces and their data.
            if (users.delete(user))
            {
                progress.removed();
                LOG.info("Deleted portfolio data for a removed Pocket ID account");
            }
            artifacts.invalidate(workspaceIds);
            checks.remove(user.oidcSubject());
        }
        catch (IOException | RuntimeException e)
        {
            progress.failed();
            LOG.warn("Pocket ID account cleanup will be retried ({})", e.getClass().getSimpleName());
        }
        finally
        {
            lock.unlock();
        }
    }
}
