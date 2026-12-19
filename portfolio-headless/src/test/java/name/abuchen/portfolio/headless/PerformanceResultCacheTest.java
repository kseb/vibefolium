package name.abuchen.portfolio.headless;

import static org.assertj.core.api.Assertions.*;
import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;

class PerformanceResultCacheTest
{
    @Test
    @SuppressWarnings("nls")
    void evictsOnlyMatchingKeys()
    {
        var cache = new PerformanceResultCache<String, Integer>();
        cache.get("removed", () -> 1);
        cache.get("retained", () -> 2);

        cache.evict("removed"::equals);

        assertThat(cache.get("removed", () -> 3)).isEqualTo(3);
        assertThat(cache.get("retained", () -> 4)).isEqualTo(2);
    }

    @Test
    void boundsResultsExpiresEntriesAndNeverCachesFailures()
    {
        var now = new AtomicLong();
        var cache = new PerformanceResultCache<String, Integer>(2, Duration.ofSeconds(1), now::get);
        var calls = new AtomicInteger();
        assertThat(cache.get("one", calls::incrementAndGet)).isEqualTo(1);
        assertThat(cache.get("one", calls::incrementAndGet)).isEqualTo(1);
        cache.get("two", calls::incrementAndGet);
        cache.get("three", calls::incrementAndGet);
        assertThat(cache.get("one", calls::incrementAndGet)).isEqualTo(4);
        now.set(Duration.ofSeconds(2).toNanos());
        assertThat(cache.get("one", calls::incrementAndGet)).isEqualTo(5);
        assertThatThrownBy(() -> cache.get("failure", () -> { throw new IllegalStateException("failed"); }))
                        .isInstanceOf(IllegalStateException.class);
        assertThat(cache.get("failure", () -> 99)).isEqualTo(99);
        assertThat(cache.diagnostics().hits()).isEqualTo(1);
    }

    @Test
    void coalescesIdenticalRequestsWithoutBlockingUnrelatedKeys() throws Exception
    {
        var cache = new PerformanceResultCache<String, Integer>();
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var calls = new AtomicInteger();
        try (var pool = Executors.newFixedThreadPool(3))
        {
            var first = pool.submit(() -> cache.get("same", () -> {
                calls.incrementAndGet(); entered.countDown();
                try { if (!release.await(5, TimeUnit.SECONDS)) throw new IllegalStateException("timeout"); }
                catch (InterruptedException e) { throw new IllegalStateException(e); }
                return 42;
            }));
            assertThat(entered.await(5, TimeUnit.SECONDS)).isTrue();
            var second = pool.submit(() -> cache.get("same", () -> { calls.incrementAndGet(); return 0; }));
            assertThat(pool.submit(() -> cache.get("other", () -> 7)).get(5, TimeUnit.SECONDS)).isEqualTo(7);
            // The independent request completed while the first calculation remained blocked.
            release.countDown();
            assertThat(first.get(5, TimeUnit.SECONDS)).isEqualTo(42);
            assertThat(second.get(5, TimeUnit.SECONDS)).isEqualTo(42);
            assertThat(calls.get()).isEqualTo(1);
        }
        finally { release.countDown(); }
    }
}
