package com.wt.mse.web;

import java.util.LinkedHashSet;
import java.util.SequencedSet;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/**
 * Runs each request on its own virtual thread with a time limit, so slow or stalled connections cannot block the page.
 *
 * <p>The JDK's HTTP server hands a connection over as soon as its first bytes arrive, so the limit covers everything
 * after that: TLS handshake, headers, body, waiting for stats and sending the response. When time is up the thread is
 * interrupted, which closes the socket it is blocked on. This needs none of the {@code sun.net.httpserver} system
 * properties, which would apply to every HTTP server in the JVM.
 *
 * <p>At most {@code maxRequests} run at once, because each can buffer a few hundred KB of headers. Beyond that the
 * oldest is dropped, so new visitors still get through while someone opens connections in bulk.
 */
final class RequestExecutor implements Executor
{
    private final long timeoutMs;
    private final int maxRequests;
    private final ExecutorService threads =
            Executors.newThreadPerTaskExecutor(Thread.ofVirtual().name("stats-explorer-web-", 1).factory());
    private final ScheduledThreadPoolExecutor timer;
    private final SequencedSet<Thread> running = new LinkedHashSet<>(); // oldest first; guarded by itself

    RequestExecutor(long timeoutMs, int maxRequests)
    {
        this.timeoutMs = timeoutMs;
        this.maxRequests = maxRequests;
        this.timer = new ScheduledThreadPoolExecutor(1,
                Thread.ofPlatform().daemon().name("stats-explorer-web-timeout").factory());
        timer.setRemoveOnCancelPolicy(true); // nearly every request finishes long before its timeout
    }

    @Override
    public void execute(Runnable request)
    {
        threads.execute(() -> runWithTimeout(request));
    }

    private void runWithTimeout(Runnable request)
    {
        Thread current = Thread.currentThread(); // never reused, so a late interrupt cannot hit another request
        ScheduledFuture<?> timeout = timer.schedule(current::interrupt, timeoutMs, TimeUnit.MILLISECONDS);
        try
        {
            Thread oldest = null;
            synchronized(running)
            {
                running.add(current);
                if(running.size() > maxRequests)
                {
                    oldest = running.removeFirst();
                }
            }
            if(oldest != null)
            {
                oldest.interrupt(); // outside the lock: it closes a socket
            }
            request.run();
        }
        finally
        {
            timeout.cancel(false);
            synchronized(running)
            {
                running.remove(current);
            }
        }
    }

    void shutdown()
    {
        threads.shutdownNow();
        try
        {
            threads.awaitTermination(2, TimeUnit.SECONDS);
        }
        catch(InterruptedException e)
        {
            Thread.currentThread().interrupt();
        }
        timer.shutdownNow();
    }
}
