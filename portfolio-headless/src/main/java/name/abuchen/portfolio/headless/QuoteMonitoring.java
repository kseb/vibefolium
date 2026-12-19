package name.abuchen.portfolio.headless;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionalEventListener;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import name.abuchen.portfolio.model.Security;
import name.abuchen.portfolio.model.SecurityPrice;

@Component
@SuppressWarnings("nls")
class QuoteMonitoring
{
    private static final Duration ISSUE_AGE = Duration.ofHours(24);
    private static final int ISSUE_LIMIT = 100;

    enum Kind { LATEST, HISTORICAL }
    enum Source { SCHEDULED, DEMAND, MANUAL }
    enum Problem { PROVIDER_ERROR, NO_DATA, INVALID_DATA, AUTHENTICATION, RATE_LIMITED }

    record Stored(int latest, int historical) {}
    record Activity(Kind kind, long stored, long succeeded, long failed, Instant lastAttemptAt, Instant lastStoredAt) {}
    record Issue(String workspace, String security, String ticker, Kind kind, Source source, Problem problem,
                    LocalDate lastPriceDate, Instant failedAt) {}
    record Status(List<Activity> activity, Instant lastScheduledRunAt, long affectedSecurities, int issueCount,
                    List<Issue> issues) {}

    private record SecurityKey(UUID workspaceId, String externalId) {}
    private record Key(SecurityKey security, Kind kind) {}
    private record Failure(String name, String ticker, Source source, Problem problem, LocalDate lastPriceDate,
                    Instant at) {}
    private record Meters(Counter stored, Map<Source, Counter> succeeded, Map<Source, Counter> failed,
                    AtomicReference<Instant> lastAttempt, AtomicReference<Instant> lastStored) {}

    private final Clock clock;
    private final Map<Key, Failure> failures = new ConcurrentHashMap<>();
    private final Map<Kind, Meters> meters = new EnumMap<>(Kind.class);
    private final AtomicReference<Instant> lastScheduledRunAt = new AtomicReference<>();

    @Autowired
    QuoteMonitoring(MeterRegistry registry)
    {
        this(registry, Clock.systemUTC());
    }

    QuoteMonitoring(MeterRegistry registry, Clock clock)
    {
        this.clock = clock;
        for (var kind : Kind.values())
        {
            var latestAttempt = new AtomicReference<Instant>();
            var latestStored = new AtomicReference<Instant>();
            var succeeded = new EnumMap<Source, Counter>(Source.class);
            var failed = new EnumMap<Source, Counter>(Source.class);
            for (var source : Source.values())
            {
                String[] tags = { "kind", label(kind), "source", label(source), "result", "success" };
                succeeded.put(source, registry.counter("portfolio.quotes.requests", tags));
                failed.put(source, registry.counter("portfolio.quotes.requests",
                                "kind", label(kind), "source", label(source), "result", "failed"));
            }
            meters.put(kind, new Meters(registry.counter("portfolio.quotes.stored", "kind", label(kind)), succeeded,
                            failed, latestAttempt, latestStored));
            timestamp("portfolio.quotes.last.attempt.timestamp", latestAttempt)
                            .tag("kind", label(kind)).register(registry);
            timestamp("portfolio.quotes.last.stored.timestamp", latestStored)
                            .tag("kind", label(kind)).register(registry);
            Gauge.builder("portfolio.quotes.active.issues", this, monitor -> monitor.activeIssues(kind))
                            .tag("kind", label(kind)).register(registry);
        }
        timestamp("portfolio.quotes.last.scheduled.run.timestamp", lastScheduledRunAt).register(registry);
        Gauge.builder("portfolio.quotes.affected.securities", this, QuoteMonitoring::affectedSecurities)
                        .register(registry);
    }

    void attempted(UUID workspaceId, Security security, Kind kind, Source source, Problem problem)
    {
        var now = clock.instant();
        var key = new Key(new SecurityKey(workspaceId, security.getUUID()), kind);
        var kindMetrics = meters.get(kind);
        markLatest(kindMetrics.lastAttempt(), now);
        if (problem == null)
        {
            kindMetrics.succeeded().get(source).increment();
            failures.computeIfPresent(key, (ignored, failure) -> failure.at().isAfter(now) ? failure : null);
        }
        else
        {
            kindMetrics.failed().get(source).increment();
            var date = security.getPrices().stream().map(SecurityPrice::getDate).max(Comparator.naturalOrder()).orElse(null);
            var latest = security.getLatest();
            if (latest != null && latest.getDate() != null && (date == null || latest.getDate().isAfter(date)))
                date = latest.getDate();
            var failure = new Failure(security.getName(), security.getTickerSymbol(), source, problem, date, now);
            failures.compute(key, (ignored, previous) -> previous == null || !previous.at().isAfter(now) ? failure : previous);
        }
    }

    @TransactionalEventListener
    void stored(Stored changes)
    {
        recordStored(Kind.LATEST, changes.latest());
        recordStored(Kind.HISTORICAL, changes.historical());
    }

    private void recordStored(Kind kind, int count)
    {
        if (count > 0)
        {
            var kindMetrics = meters.get(kind);
            kindMetrics.stored().increment(count);
            markLatest(kindMetrics.lastStored(), clock.instant());
        }
    }

    void scheduledRunFinished()
    {
        markLatest(lastScheduledRunAt, clock.instant());
    }

    void discardWorkspaces(Set<UUID> workspaces)
    {
        failures.keySet().removeIf(key -> workspaces.contains(key.security().workspaceId()));
    }

    @Scheduled(initialDelay = 3_600_000, fixedDelay = 3_600_000)
    void removeExpiredIssues()
    {
        var cutoff = clock.instant().minus(ISSUE_AGE);
        failures.entrySet().removeIf(entry -> !entry.getValue().at().isAfter(cutoff));
    }

    Status status(Map<UUID, String> workspaces)
    {
        var cutoff = clock.instant().minus(ISSUE_AGE);
        var active = failures.entrySet().stream().filter(entry -> entry.getValue().at().isAfter(cutoff)
                        && workspaces.containsKey(entry.getKey().security().workspaceId())).toList();
        long affectedSecurities = active.stream().map(entry -> entry.getKey().security()).distinct().count();
        var issues = active.stream().sorted(Map.Entry.comparingByValue(Comparator.comparing(Failure::at).reversed()))
                        .limit(ISSUE_LIMIT).map(entry -> {
                            var failure = entry.getValue();
                            var key = entry.getKey();
                            return new Issue(workspaces.get(key.security().workspaceId()), failure.name(), failure.ticker(),
                                            key.kind(), failure.source(), failure.problem(), failure.lastPriceDate(),
                                            failure.at());
                        }).toList();
        var activity = meters.entrySet().stream().map(entry -> {
            var values = entry.getValue();
            return new Activity(entry.getKey(), (long) values.stored().count(), total(values.succeeded()),
                            total(values.failed()), values.lastAttempt().get(), values.lastStored().get());
        }).toList();
        return new Status(activity, lastScheduledRunAt.get(), affectedSecurities, active.size(), issues);
    }

    private long activeIssues(Kind kind)
    {
        var cutoff = clock.instant().minus(ISSUE_AGE);
        return failures.entrySet().stream().filter(entry -> entry.getKey().kind() == kind
                        && entry.getValue().at().isAfter(cutoff)).count();
    }

    private long affectedSecurities()
    {
        var cutoff = clock.instant().minus(ISSUE_AGE);
        return failures.entrySet().stream().filter(entry -> entry.getValue().at().isAfter(cutoff))
                        .map(entry -> entry.getKey().security()).distinct().count();
    }

    static Problem providerProblem(String message)
    {
        return message != null && (message.contains("HTTP 429") || message.contains("cooling down after"))
                        ? Problem.RATE_LIMITED : Problem.PROVIDER_ERROR;
    }

    private static long total(Map<Source, Counter> counters)
    {
        return (long) counters.values().stream().mapToDouble(Counter::count).sum();
    }

    private static void markLatest(AtomicReference<Instant> timestamp, Instant now)
    {
        timestamp.accumulateAndGet(now, (previous, current) -> previous == null || current.isAfter(previous) ? current : previous);
    }

    private static Gauge.Builder<AtomicReference<Instant>> timestamp(String name, AtomicReference<Instant> value)
    {
        return Gauge.builder(name, value, reference -> {
            var instant = reference.get();
            return instant == null ? Double.NaN : instant.getEpochSecond();
        }).baseUnit("seconds");
    }

    private static String label(Enum<?> value)
    {
        return value.name().toLowerCase(Locale.ROOT);
    }
}
