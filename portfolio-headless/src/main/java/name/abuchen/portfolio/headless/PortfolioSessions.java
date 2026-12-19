package name.abuchen.portfolio.headless;

import java.io.IOException;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantReadWriteLock;
import java.util.stream.IntStream;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import jakarta.servlet.http.HttpSessionBindingEvent;
import jakarta.servlet.http.HttpSessionBindingListener;

import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

@Component
class PortfolioSessions
{
    private static final String TRACKED = PortfolioSessions.class.getName();

    private final List<ReentrantReadWriteLock> locks = IntStream.range(0, 128)
                    .mapToObj(i -> new ReentrantReadWriteLock(true)).toList();
    private final ConcurrentHashMap<HttpSession, UUID> sessions = new ConcurrentHashMap<>();

    ReentrantReadWriteLock lock(String issuer, String subject)
    {
        return locks.get(Math.floorMod(Objects.hash(issuer, subject), locks.size()));
    }

    void remember(HttpSession session, UUID userId)
    {
        if (session == null)
            return;

        synchronized (session)
        {
            try
            {
                if (session.getAttribute(TRACKED) == null)
                    session.setAttribute(TRACKED, new SessionBinding(userId));
            }
            catch (IllegalStateException ignored)
            {
                // The session expired before it could be tracked.
            }
        }
    }

    void invalidate(UUID userId)
    {
        sessions.forEach((session, owner) -> {
            if (owner.equals(userId))
                invalidate(session);
        });
    }

    static void invalidate(HttpSession session)
    {
        if (session != null)
            try
            {
                session.invalidate();
            }
            catch (IllegalStateException ignored)
            {
                // The session already ended.
            }
    }

    OncePerRequestFilter guard()
    {
        return new OncePerRequestFilter()
        {
            @Override
            protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
                            throws ServletException, IOException
            {
                var authentication = SecurityContextHolder.getContext().getAuthentication();
                if (authentication == null || !(authentication.getPrincipal() instanceof PortfolioOidcPrincipal principal))
                {
                    chain.doFilter(request, response);
                    return;
                }

                var account = principal.localUser();
                var identityLock = lock(account.oidcIssuer(), account.oidcSubject());
                var requestLock = "DELETE".equals(request.getMethod()) //$NON-NLS-1$
                                ? identityLock.writeLock() : identityLock.readLock();
                requestLock.lock();
                try
                {
                    remember(request.getSession(false), account.id());
                    chain.doFilter(request, response);
                }
                finally
                {
                    requestLock.unlock();
                }
            }
        };
    }

    private final class SessionBinding implements HttpSessionBindingListener
    {
        private final UUID userId;

        private SessionBinding(UUID userId)
        {
            this.userId = userId;
        }

        @Override
        public void valueBound(HttpSessionBindingEvent event)
        {
            sessions.put(event.getSession(), userId);
        }

        @Override
        public void valueUnbound(HttpSessionBindingEvent event)
        {
            sessions.remove(event.getSession(), userId);
        }
    }
}
