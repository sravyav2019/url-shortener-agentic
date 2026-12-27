package dev.sravyav.shortener;

import java.util.ArrayDeque;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.LongSupplier;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/** Sliding-log limiter: at most maxRequests per key within any 60-second window, held in memory. */
@Component
public class RateLimiter {
    static final long WINDOW_MILLIS = 60_000L;
    private static final long SWEEP_EVERY = 1000L;

    private final int maxRequests;
    private final LongSupplier clock;
    private final ConcurrentHashMap<String, ArrayDeque<Long>> logs = new ConcurrentHashMap<>();
    private final AtomicLong calls = new AtomicLong();

    @Autowired
    public RateLimiter(@Value("${app.rate-limit.max-creates:60}") int maxRequests) {
        this(maxRequests, System::currentTimeMillis);
    }

    public RateLimiter(int maxRequests, LongSupplier clock) {
        this.maxRequests = maxRequests;
        this.clock = clock;
    }

    /** Records an attempt for the key and returns true if it is within the limit. */
    public boolean tryAcquire(String key) {
        long now = clock.getAsLong();
        boolean[] allowed = new boolean[1];
        logs.compute(key, (k, existing) -> {
            ArrayDeque<Long> log = existing == null ? new ArrayDeque<Long>() : existing;
            prune(log, now);
            if (log.size() < maxRequests) {
                log.addLast(now);
                allowed[0] = true;
            }
            return log;
        });
        if (calls.incrementAndGet() % SWEEP_EVERY == 0) {
            sweep(now);
        }
        return allowed[0];
    }

    private static void prune(ArrayDeque<Long> log, long now) {
        long cutoff = now - WINDOW_MILLIS;
        while (!log.isEmpty() && log.peekFirst() <= cutoff) {
            log.pollFirst();
        }
    }

    private void sweep(long now) {
        for (String key : logs.keySet()) {
            logs.computeIfPresent(key, (k, log) -> {
                prune(log, now);
                return log.isEmpty() ? null : log;
            });
        }
    }
}
