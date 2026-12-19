package name.abuchen.portfolio.headless;

import java.time.Instant;
import java.util.Arrays;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

import org.springframework.stereotype.Component;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;

@Component
@SuppressWarnings("nls")
class CleanupJobs
{
    enum Job
    {
        CSV_SESSIONS, CSV_BATCHES, PDF_SESSIONS, RECONCILIATION, POCKET_ID_ACCOUNTS
    }

    enum State
    {
        WAITING, RUNNING, SUCCESS, FAILED
    }

    record Status(Job job, State state, Instant lastStartedAt, Instant lastFinishedAt, Instant lastSuccessAt,
                    Long durationMs, Long removed, Long errors)
    {
    }

    static final class Progress
    {
        private long removed;
        private long errors;

        void removed()
        {
            removed++;
        }

        void failed()
        {
            errors++;
        }
    }

    private record Tracked(AtomicReference<Status> status, Timer duration, Counter succeeded, Counter failed,
                    Counter removed, Counter errors)
    {
    }

    private final Map<Job, Tracked> jobs = new EnumMap<>(Job.class);

    CleanupJobs(MeterRegistry registry)
    {
        for (Job job : Job.values())
        {
            String name = job.name().toLowerCase(java.util.Locale.ROOT);
            var status = new AtomicReference<>(new Status(job, State.WAITING, null, null, null, null, null, null));
            jobs.put(job, new Tracked(status, registry.timer("portfolio.cleanup.duration", "job", name),
                            registry.counter("portfolio.cleanup.runs", "job", name, "result", "success"),
                            registry.counter("portfolio.cleanup.runs", "job", name, "result", "failed"),
                            registry.counter("portfolio.cleanup.removed", "job", name),
                            registry.counter("portfolio.cleanup.errors", "job", name)));
            Gauge.builder("portfolio.cleanup.running", status, value -> value.get().state() == State.RUNNING ? 1 : 0)
                            .tag("job", name).register(registry);
            Gauge.builder("portfolio.cleanup.last.success.timestamp", status, value -> {
                Instant time = value.get().lastSuccessAt();
                return time == null ? Double.NaN : time.getEpochSecond();
            }).tag("job", name).baseUnit("seconds").register(registry);
        }
    }

    List<Status> status()
    {
        return Arrays.stream(Job.values()).map(job -> jobs.get(job).status().get()).toList();
    }

    void run(Job job, Consumer<Progress> cleanup)
    {
        var tracked = jobs.get(job);
        var previous = tracked.status().get();
        var started = Instant.now();
        var running = new Status(job, State.RUNNING, started, previous.lastFinishedAt(), previous.lastSuccessAt(),
                        previous.durationMs(), previous.removed(), previous.errors());
        if (previous.state() == State.RUNNING || !tracked.status().compareAndSet(previous, running))
            return;

        long startNanos = System.nanoTime();
        var progress = new Progress();
        try
        {
            cleanup.accept(progress);
        }
        catch (RuntimeException | Error e)
        {
            progress.failed();
            throw e;
        }
        finally
        {
            Instant finished = Instant.now();
            long elapsed = System.nanoTime() - startNanos;
            boolean success = progress.errors == 0;
            (success ? tracked.succeeded() : tracked.failed()).increment();
            tracked.removed().increment(progress.removed);
            tracked.errors().increment(progress.errors);
            tracked.duration().record(elapsed, TimeUnit.NANOSECONDS);
            tracked.status().set(new Status(job, success ? State.SUCCESS : State.FAILED, started, finished,
                            success ? finished : previous.lastSuccessAt(), TimeUnit.NANOSECONDS.toMillis(elapsed),
                            progress.removed, progress.errors));
        }
    }
}
