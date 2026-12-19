package name.abuchen.portfolio.headless;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayDeque;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.jooq.DSLContext;
import org.junit.jupiter.api.Test;
import org.springframework.core.task.TaskExecutor;

class AutomaticClassificationServiceTest
{
    private static final Instant NOW = Instant.parse("2026-08-14T10:00:00Z"); //$NON-NLS-1$

    @Test
    void freshClassificationTriggersNoRefresh()
    {
        Fixture fixture = new Fixture();
        when(fixture.persistence.staleCandidates(eq(fixture.workspaceId), eq(null), any())).thenReturn(List.of());

        fixture.service.ensureFresh(fixture.workspaceId);
        fixture.executor.runAll();

        verify(fixture.provider, never()).classify(any());
    }

    @Test
    void staleClassificationTriggersBackgroundRefresh()
    {
        Fixture fixture = new Fixture();
        when(fixture.persistence.staleCandidates(eq(fixture.workspaceId), eq(null), any()))
                        .thenReturn(List.of(fixture.candidate));

        fixture.service.ensureFresh(fixture.workspaceId);
        fixture.executor.runAll();

        verify(fixture.provider).classify(fixture.security);
        verify(fixture.persistence).storeRefresh(eq(fixture.candidate), any());
    }

    @Test
    void missingClassificationTriggersBackgroundRefresh()
    {
        Fixture fixture = new Fixture(false);
        when(fixture.persistence.staleCandidates(eq(fixture.workspaceId), eq(null), any()))
                        .thenReturn(List.of(fixture.candidate));

        fixture.service.ensureFresh(fixture.workspaceId);
        fixture.executor.runAll();

        verify(fixture.provider).classify(fixture.security);
        verify(fixture.persistence).storeRefresh(eq(fixture.candidate), any());
    }

    @Test
    void viewReturnsWithoutWaitingForProviderCompletion()
    {
        Fixture fixture = new Fixture();
        when(fixture.persistence.staleCandidates(eq(fixture.workspaceId), eq(null), any()))
                        .thenReturn(List.of(fixture.candidate));

        fixture.service.ensureFresh(fixture.workspaceId);

        verify(fixture.provider, never()).classify(any());
        fixture.executor.runAll();
        verify(fixture.provider).classify(fixture.security);
    }

    @Test
    void concurrentRequestsDeduplicateRefresh()
    {
        Fixture fixture = new Fixture();
        when(fixture.persistence.staleCandidates(eq(fixture.workspaceId), eq(null), any()))
                        .thenReturn(List.of(fixture.candidate));

        fixture.service.ensureFresh(fixture.workspaceId);
        fixture.service.ensureFresh(fixture.workspaceId);
        fixture.executor.runAll();

        verify(fixture.provider, org.mockito.Mockito.times(1)).classify(fixture.security);
        verify(fixture.persistence, org.mockito.Mockito.times(1)).storeRefresh(eq(fixture.candidate), any());
    }

    @Test
    void schedulerAndDemandDrivenRefreshDoNotDuplicateWork()
    {
        Fixture fixture = new Fixture();
        when(fixture.persistence.staleCandidates(eq(fixture.workspaceId), eq(null), any()))
                        .thenReturn(List.of(fixture.candidate));

        // Both the periodic scheduler and a demand-driven view converge on the
        // same per-security schedule; only one provider request may be issued.
        fixture.service.scheduledRefreshWorkspace(fixture.workspaceId);
        fixture.service.ensureFresh(fixture.workspaceId);
        fixture.executor.runAll();

        verify(fixture.provider, org.mockito.Mockito.times(1)).classify(fixture.security);
    }

    @Test
    void oneProviderFailureDoesNotStopOtherSecurities()
    {
        Fixture fixture = new Fixture();
        ClassificationSecurity bad = new ClassificationSecurity(UUID.randomUUID(), "Over-allocated fund", //$NON-NLS-1$
                        "LU1829220133", "BAD.DE", null); //$NON-NLS-1$ //$NON-NLS-2$
        var badCandidate = new ClassificationPersistenceService.Candidate(fixture.workspaceId, bad, true, false);
        var badSnapshot = new ClassificationSnapshot("YAHOO", "BAD.DE", "v1", LocalDate.of(2026, 8, 14), "Equity", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
                        Map.of("United States", new BigDecimal("120"), "Japan", new BigDecimal("80")), //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                        Map.of(), null, Map.of());
        when(fixture.persistence.staleCandidates(eq(fixture.workspaceId), eq(null), any()))
                        .thenReturn(List.of(badCandidate, fixture.candidate));
        when(fixture.provider.classify(bad)).thenReturn(ClassificationProviderOutcome.success(badSnapshot));

        fixture.service.ensureFresh(fixture.workspaceId);
        fixture.executor.runAll();

        verify(fixture.persistence).recordFailure(eq(badCandidate), eq("FAILED"), any()); //$NON-NLS-1$
        verify(fixture.persistence).storeRefresh(eq(fixture.candidate), any());
    }

    @Test
    void manualAssignmentsRemainProtected()
    {
        Fixture fixture = new Fixture();
        var manualOnly = new ClassificationPersistenceService.Candidate(fixture.workspaceId, fixture.security, true, true);
        when(fixture.persistence.staleCandidates(eq(fixture.workspaceId), eq(null), any()))
                        .thenReturn(List.of(manualOnly));

        fixture.service.ensureFresh(fixture.workspaceId);
        fixture.executor.runAll();

        verify(fixture.provider, never()).classify(any());
        verify(fixture.persistence, never()).storeRefresh(any(), any());
        verify(fixture.persistence, never()).recordFailure(any(), any(), any());
    }

    private static final class Fixture
    {
        final UUID workspaceId = UUID.randomUUID();
        final ClassificationSecurity security = new ClassificationSecurity(UUID.randomUUID(), "Example", //$NON-NLS-1$
                        "US67066G1040", "NVDA", null); //$NON-NLS-1$ //$NON-NLS-2$
        final ClassificationPersistenceService persistence = mock(ClassificationPersistenceService.class);
        final SecurityClassificationProvider provider = mock(SecurityClassificationProvider.class);
        final QueuedExecutor executor = new QueuedExecutor();
        final ClassificationPersistenceService.Candidate candidate;
        final AutomaticClassificationService service;

        Fixture()
        {
            this(true);
        }

        Fixture(boolean current)
        {
            candidate = new ClassificationPersistenceService.Candidate(workspaceId, security, current, false);
            ClassificationSnapshot snapshot = new ClassificationSnapshot("YAHOO", "NVDA", "v1", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                            LocalDate.of(2026, 8, 14), "Equity", Map.of("United States", new BigDecimal("100")), //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                            Map.of("Technology", new BigDecimal("100")), null, Map.of()); //$NON-NLS-1$ //$NON-NLS-2$
            when(provider.id()).thenReturn("YAHOO"); //$NON-NLS-1$
            when(provider.supports(any())).thenReturn(true);
            when(provider.classify(any())).thenReturn(ClassificationProviderOutcome.success(snapshot));
            when(persistence.storeRefresh(any(), any())).thenReturn(1);
            service = new AutomaticClassificationService(List.of(provider), persistence,
                            new PortfolioProperties(null, null, null), mock(DSLContext.class), executor,
                            Duration.ofHours(1), Clock.fixed(NOW, ZoneOffset.UTC));
        }
    }

    /**
     * Executes queued tasks on demand so tests can assert that a view request
     * returned before any provider call was made.
     */
    private static final class QueuedExecutor implements TaskExecutor
    {
        private final ArrayDeque<Runnable> tasks = new ArrayDeque<>();
        @Override public void execute(Runnable command) { tasks.add(command); }
        void runAll() { while (!tasks.isEmpty()) tasks.remove().run(); }
    }
}
