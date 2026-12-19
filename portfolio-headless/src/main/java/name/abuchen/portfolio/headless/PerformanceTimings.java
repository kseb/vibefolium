package name.abuchen.portfolio.headless;

import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Operational timings only; never log holdings, values, identifiers or user data. */
final class PerformanceTimings
{
    private static final Logger LOG = LoggerFactory.getLogger(PerformanceTimings.class);

    private PerformanceTimings() {}

    static <T> T measure(String phase, Supplier<T> action)
    {
        long started = System.nanoTime();
        try { return action.get(); }
        finally { record(phase, started); }
    }

    static void record(String phase, long started)
    {
        LOG.debug("Performance phase={} durationMs={}", phase, (System.nanoTime() - started) / 1_000_000.0); //$NON-NLS-1$
    }
}
