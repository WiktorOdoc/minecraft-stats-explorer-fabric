package com.wt.mse.auth;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

/**
 * Per-IP lockout: the first {@code freeAttempts} wrong passwords in a row cost nothing, then every further one locks
 * the IP out for {@code baseLockMs}, doubling each time (10 s, 20 s, 40 s, ...) up to {@code maxLockMs}.
 * A correct password resets the counter.
 */
public class LoginRateLimiter
{
    private static final long FORGET_AFTER_MS = TimeUnit.HOURS.toMillis(24);
    private static final int CLEANUP_THRESHOLD = 10_000;

    private record State(int failures, long lockedUntil, long lastFailure) {}

    private final int freeAttempts;
    private final long baseLockMs;
    private final long maxLockMs;
    private final Map<String, State> states = new ConcurrentHashMap<>();

    public LoginRateLimiter(int freeAttempts, long baseLockMs, long maxLockMs)
    {
        this.freeAttempts = freeAttempts;
        this.baseLockMs = baseLockMs;
        this.maxLockMs = maxLockMs;
    }

    /** How many more milliseconds this IP has to wait before it may try again; 0 if it may try now. */
    public long remainingLockMs(String ip, long now)
    {
        State state = states.get(ip);
        return state == null ? 0 : Math.max(0, state.lockedUntil() - now);
    }

    /** Records a wrong password and returns the resulting lock duration in milliseconds (0 if none). */
    public long recordFailure(String ip, long now)
    {
        if(states.size() > CLEANUP_THRESHOLD)
        {
            states.values().removeIf(state -> now - state.lastFailure() > FORGET_AFTER_MS && state.lockedUntil() < now);
        }

        State updated = states.compute(ip, (key, previous) ->
        {
            int failures = previous == null || now - previous.lastFailure() > FORGET_AFTER_MS ? 1 : previous.failures() + 1;
            long lockMs = lockDuration(failures);
            return new State(failures, now + lockMs, now);
        });
        return updated.lockedUntil() - now;
    }

    public void recordSuccess(String ip)
    {
        states.remove(ip);
    }

    long lockDuration(int failures)
    {
        if(failures < freeAttempts)
        {
            return 0;
        }
        int doublings = Math.min(failures - freeAttempts, 30);
        return Math.min(maxLockMs, baseLockMs << doublings);
    }
}
