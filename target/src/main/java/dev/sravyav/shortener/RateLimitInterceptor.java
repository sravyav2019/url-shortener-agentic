package dev.sravyav.shortener;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.ArrayDeque;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;

/**
 * Allows each client 60 POST requests in any 60 second window. It runs before the body is read, so
 * requests with an invalid body count too. State is per application instance.
 */
@Component
public class RateLimitInterceptor implements HandlerInterceptor {
    static final int LIMIT = 60;

    private static final long WINDOW_NANOS = TimeUnit.SECONDS.toNanos(60);

    private final ConcurrentHashMap<String, ArrayDeque<Long>> requestTimes = new ConcurrentHashMap<>();
    private final AtomicLong lastCleanup = new AtomicLong(System.nanoTime());

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler)
            throws IOException {
        if (!"POST".equals(request.getMethod())) {
            return true;
        }
        removeInactiveClients();
        if (tryAcquire(request.getRemoteAddr())) {
            return true;
        }
        response.setStatus(429);
        response.setContentType("application/json");
        response.setCharacterEncoding("UTF-8");
        response.getWriter().write("{\"error\":\"Too many requests, try again later\"}");
        return false;
    }

    private boolean tryAcquire(String clientAddress) {
        boolean[] allowed = {false};
        // compute() is atomic per key, so the deque needs no further locking.
        requestTimes.compute(clientAddress, (key, existing) -> {
            ArrayDeque<Long> times = existing == null ? new ArrayDeque<>() : existing;
            long now = System.nanoTime();
            dropExpired(times, now);
            if (times.size() < LIMIT) {
                times.addLast(now);
                allowed[0] = true;
            }
            return times;
        });
        return allowed[0];
    }

    private void removeInactiveClients() {
        long now = System.nanoTime();
        long last = lastCleanup.get();
        if (now - last < WINDOW_NANOS || !lastCleanup.compareAndSet(last, now)) {
            return;
        }
        for (String client : requestTimes.keySet()) {
            requestTimes.computeIfPresent(client, (key, times) -> {
                dropExpired(times, System.nanoTime());
                return times.isEmpty() ? null : times;
            });
        }
    }

    private static void dropExpired(ArrayDeque<Long> times, long now) {
        while (!times.isEmpty() && now - times.peekFirst() >= WINDOW_NANOS) {
            times.removeFirst();
        }
    }
}
