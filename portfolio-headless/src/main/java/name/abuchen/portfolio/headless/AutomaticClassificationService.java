package name.abuchen.portfolio.headless;

import static name.abuchen.portfolio.headless.db.tables.Workspaces.WORKSPACES;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;

import org.jooq.DSLContext;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.task.TaskExecutor;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

/**
 * Demand-driven coordinator for automatic classifications, mirroring
 * {@link MarketDataDemandService}. Managed classifications are served from
 * persisted state immediately; missing or stale AUTO classifications are
 * refreshed in the background using the {@code applicationTaskExecutor}, with
 * per-security deduplication and a minimal failure backoff. MANUAL assignments
 * are never touched by this service.
 */
@Service
class AutomaticClassificationService
{
    private final List<SecurityClassificationProvider> providers;
    private final ClassificationPersistenceService persistence;
    private final PortfolioProperties properties;
    private final DSLContext database;
    private final TaskExecutor tasks;
    private final Clock clock;
    private final Duration retryBackoff;
    private final ClassificationNormalization normalization = new ClassificationNormalization();
    private final Map<UUID, CompletableFuture<Void>> inFlight = new ConcurrentHashMap<>();
    private final Map<UUID, Instant> retryBackoffUntil = new ConcurrentHashMap<>();

    @Autowired
    AutomaticClassificationService(List<SecurityClassificationProvider> providers,
                    ClassificationPersistenceService persistence, PortfolioProperties properties, DSLContext database,
                    @Qualifier("applicationTaskExecutor") TaskExecutor tasks,
                    @Value("${portfolio.classification.retry-backoff:1h}") Duration retryBackoff)
    {
        this(providers, persistence, properties, database, tasks, retryBackoff, Clock.systemUTC());
    }

    AutomaticClassificationService(List<SecurityClassificationProvider> providers,
                    ClassificationPersistenceService persistence, PortfolioProperties properties, DSLContext database,
                    TaskExecutor tasks, Duration retryBackoff, Clock clock)
    {
        this.providers = providers;
        this.persistence = persistence;
        this.properties = properties;
        this.database = database;
        this.tasks = tasks;
        this.retryBackoff = retryBackoff == null || retryBackoff.isNegative() ? Duration.ZERO : retryBackoff;
        this.clock = clock;
    }

    /**
     * Demand-driven refresh for the current (non-zero) holdings of a workspace.
     * Returns immediately; provider calls run in the background. Ownership must
     * already have been verified by the caller.
     */
    void ensureFresh(UUID workspaceId)
    {
        ensureFresh(workspaceId, null);
    }

    /**
     * Demand-driven refresh for a single security (security detail views).
     * Returns immediately; provider calls run in the background. Ownership must
     * already have been verified by the caller.
     */
    void ensureFresh(UUID workspaceId, UUID securityId)
    {
        if (!properties.classificationSettings().automaticEnabled())
            return;
        List<ClassificationPersistenceService.Candidate> due;
        try
        {
            OffsetDateTime staleBefore = OffsetDateTime.now(clock).minus(properties.classificationSettings().staleAge());
            due = persistence.staleCandidates(workspaceId, securityId, staleBefore);
        }
        catch (RuntimeException ignored)
        {
            // Staleness discovery must never break the view response.
            return;
        }
        for (var candidate : due)
            schedule(candidate);
    }

    @Scheduled(initialDelayString = "${portfolio.classification.scheduler-initial-delay:1m}", //$NON-NLS-1$
                    fixedDelayString = "${portfolio.classification.refresh-interval:7d}") //$NON-NLS-1$
    void scheduledRefresh()
    {
        if (!properties.classificationSettings().schedulerEnabled())
            return;
        for (UUID workspaceId : database.select(WORKSPACES.ID).from(WORKSPACES).fetch(WORKSPACES.ID))
        {
            try
            {
                scheduledRefreshWorkspace(workspaceId);
            }
            catch (RuntimeException ignored)
            {
                // A scheduled refresh of one workspace must not stop the others.
            }
        }
    }

    void scheduledRefreshWorkspace(UUID workspaceId)
    {
        ensureFresh(workspaceId);
    }

    private void schedule(ClassificationPersistenceService.Candidate candidate)
    {
        UUID key = candidate.security().id();
        Instant now = clock.instant();
        Instant backoffUntil = retryBackoffUntil.get(key);
        if (backoffUntil != null && now.isBefore(backoffUntil))
            return;
        CompletableFuture<Void> created = new CompletableFuture<>();
        CompletableFuture<Void> existing = inFlight.putIfAbsent(key, created);
        if (existing != null)
            return;
        tasks.execute(() -> {
            try
            {
                refresh(candidate);
                retryBackoffUntil.remove(key);
                created.complete(null);
            }
            catch (RuntimeException ignored)
            {
                // Failure is recorded by refresh(); remember the backoff so a
                // repeatedly failing security is not retried on every request.
                retryBackoffUntil.put(key, now.plus(retryBackoff));
                created.complete(null);
            }
            finally
            {
                inFlight.remove(key, created);
            }
        });
    }

    private void refresh(ClassificationPersistenceService.Candidate candidate)
    {
        try
        {
            process(candidate);
        }
        catch (RuntimeException e)
        {
            // A single security with invalid provider data (for example an
            // allocation materially above 100%) must not abort the refresh of
            // every other security. Record the failure and continue so that each
            // security converges independently.
            recordFailureSafely(candidate, safe(e.getMessage()));
            throw e;
        }
    }

    private void process(ClassificationPersistenceService.Candidate candidate)
    {
        if (candidate.manualOnly())
            return;
        ProviderResult result = fetch(candidate.security());
        if (!result.snapshots.isEmpty())
        {
            Map<AutomaticTaxonomy, ClassificationPersistenceService.Dimension> dimensions = new LinkedHashMap<>();
            for (ClassificationSnapshot snapshot : result.snapshots)
            {
                var normalized = normalization.normalize(snapshot);
                normalized.assignments().forEach((taxonomy, assignments) -> dimensions.merge(taxonomy,
                                new ClassificationPersistenceService.Dimension(snapshot, assignments,
                                                normalized.warnings(taxonomy), snapshot.source(taxonomy)),
                                AutomaticClassificationService::better));
            }
            if (dimensions.isEmpty())
                persistence.recordFailure(candidate, "UNSUPPORTED", "Provider returned no supported dimensions"); //$NON-NLS-1$ //$NON-NLS-2$
            else
                persistence.storeRefresh(candidate, dimensions);
        }
        else
        {
            String status = result.kind == ClassificationProviderException.Kind.AMBIGUOUS ? "AMBIGUOUS" //$NON-NLS-1$
                            : result.kind == ClassificationProviderException.Kind.UNSUPPORTED ? "UNSUPPORTED" : "FAILED"; //$NON-NLS-1$ //$NON-NLS-2$
            persistence.recordFailure(candidate, status, result.message);
        }
    }

    private void recordFailureSafely(ClassificationPersistenceService.Candidate candidate, String message)
    {
        try
        {
            persistence.recordFailure(candidate, "FAILED", message); //$NON-NLS-1$
        }
        catch (RuntimeException ignored)
        {
            // Recording the failure must not itself abort the refresh of other securities.
        }
    }

    private ProviderResult fetch(ClassificationSecurity security)
    {
        boolean supported = false;
        ClassificationProviderOutcome.Kind lastKind = null;
        String lastMessage = null;
        List<ClassificationSnapshot> snapshots = new ArrayList<>();
        List<String> diagnostics = new ArrayList<>();
        for (SecurityClassificationProvider provider : providers)
        {
            if (!providerEnabled(provider.id())) continue;
            if (!provider.supports(security)) continue;
            supported = true;
            ClassificationProviderOutcome outcome = provider.classify(security);
            if (outcome.kind() == ClassificationProviderOutcome.Kind.SUCCESS)
            {
                snapshots.add(outcome.snapshot());
                if (outcome.diagnostic() != null) diagnostics.add(provider.id() + ": " + safe(outcome.diagnostic())); //$NON-NLS-1$
            }
            else
            {
                lastKind = outcome.kind();
                lastMessage = outcome.diagnostic();
                diagnostics.add(provider.id() + ": " + safe(outcome.diagnostic())); //$NON-NLS-1$
            }
        }
        if (!snapshots.isEmpty())
            return new ProviderResult(List.copyOf(snapshots), null,
                            diagnostics.isEmpty() ? null : String.join("; ", diagnostics)); //$NON-NLS-1$
        if (lastKind != null) return new ProviderResult(List.of(), failureKind(lastKind), safe(lastMessage));
        return new ProviderResult(List.of(), ClassificationProviderException.Kind.UNSUPPORTED,
                        supported ? "No provider returned usable metadata" : "No classification provider supports these identifiers"); //$NON-NLS-1$ //$NON-NLS-2$
    }

    private boolean providerEnabled(String provider)
    {
        var settings = properties.classificationSettings();
        return switch (provider)
        {
            case "OFFICIAL_ISSUER" -> settings.providerEnabled("AMUNDI") || settings.providerEnabled("XTRACKERS"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            default -> settings.providerEnabled(provider);
        };
    }

    private static ClassificationProviderException.Kind failureKind(ClassificationProviderOutcome.Kind kind)
    {
        return switch (kind)
        {
            case AMBIGUOUS -> ClassificationProviderException.Kind.AMBIGUOUS;
            case TEMPORARY_FAILURE -> ClassificationProviderException.Kind.REMOTE_ERROR;
            case INVALID_RESPONSE -> ClassificationProviderException.Kind.INVALID_RESPONSE;
            default -> ClassificationProviderException.Kind.UNSUPPORTED;
        };
    }

    private static ClassificationPersistenceService.Dimension better(ClassificationPersistenceService.Dimension first,
                    ClassificationPersistenceService.Dimension second)
    {
        int quality = Integer.compare(first.source().quality().rank, second.source().quality().rank);
        if (quality != 0) return quality > 0 ? first : second;
        if (first.snapshot().asOfDate() == null) return second.snapshot().asOfDate() == null ? first : second;
        if (second.snapshot().asOfDate() == null) return first;
        return first.snapshot().asOfDate().isBefore(second.snapshot().asOfDate()) ? second : first;
    }

    private static String safe(String message)
    {
        if (message == null || message.isBlank()) return "Provider error"; //$NON-NLS-1$
        String clean = message.replaceAll("[\\r\\n]", " "); //$NON-NLS-1$ //$NON-NLS-2$
        return clean.length() <= 300 ? clean : clean.substring(0, 300);
    }

    private record ProviderResult(List<ClassificationSnapshot> snapshots, ClassificationProviderException.Kind kind,
                    String message) {}
}
