package name.abuchen.portfolio.headless;

import java.time.Duration;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.atomic.LongAdder;
import java.util.function.LongSupplier;
import java.util.function.Predicate;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Bounded LRU of read-only results. Authorization belongs to the caller, before every lookup. */
final class PerformanceResultCache<K, V>
{
    private record Entry<V>(long expiresAt, V value) {}
    record Diagnostics(long hits, long misses, long coalesced) {}
    private static final Logger LOG = LoggerFactory.getLogger(PerformanceResultCache.class);
    private final Map<K, Entry<V>> values = new LinkedHashMap<>(64, 0.75f, true);
    private final Map<K, CompletableFuture<V>> running = new HashMap<>();
    private final int capacity;
    private final long ttl;
    private final LongSupplier clock;
    private final LongAdder hits = new LongAdder();
    private final LongAdder misses = new LongAdder();
    private final LongAdder coalesced = new LongAdder();

    PerformanceResultCache() { this(64, Duration.ofMinutes(5), System::nanoTime); }

    PerformanceResultCache(int capacity, Duration ttl, LongSupplier clock)
    {
        this.capacity = capacity;
        this.ttl = ttl.toNanos();
        this.clock = clock;
    }

    V get(K key, Supplier<V> calculate)
    {
        CompletableFuture<V> future;
        boolean owner;
        synchronized (this)
        {
            var cached = values.get(key);
            if (cached != null && clock.getAsLong() - cached.expiresAt() < 0)
            {
                hits.increment();
                LOG.debug("Performance cache=hit"); //$NON-NLS-1$
                return cached.value();
            }
            values.remove(key);
            future = running.get(key);
            owner = future == null;
            if (owner)
            {
                future = new CompletableFuture<>();
                running.put(key, future);
                misses.increment();
                LOG.debug("Performance cache=miss"); //$NON-NLS-1$
            }
            else
            {
                coalesced.increment();
                LOG.debug("Performance cache=coalesced"); //$NON-NLS-1$
            }
        }
        if (owner)
        {
            try
            {
                V value = calculate.get();
                synchronized (this)
                {
                    values.put(key, new Entry<>(clock.getAsLong() + ttl, value));
                    while (values.size() > capacity) values.remove(values.keySet().iterator().next());
                }
                future.complete(value);
            }
            catch (Throwable error) { future.completeExceptionally(error); }
            finally { synchronized (this) { running.remove(key); } }
        }
        try { return future.join(); }
        catch (CompletionException error)
        {
            if (error.getCause() instanceof RuntimeException cause) throw cause;
            if (error.getCause() instanceof Error cause) throw cause;
            throw error;
        }
    }

    synchronized void evict(Predicate<K> matches)
    {
        values.keySet().removeIf(matches);
    }

    Diagnostics diagnostics() { return new Diagnostics(hits.sum(), misses.sum(), coalesced.sum()); }
}
