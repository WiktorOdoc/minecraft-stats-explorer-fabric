package com.wt.mse.auth;

import java.io.IOException;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Semaphore;
import java.util.function.LongSupplier;

/** Ties the password, the sessions and the login lockout together. */
public class AuthService
{
    /** At most this many password checks run at once, so a flood of logins cannot eat the server's CPU. */
    private static final int MAX_CONCURRENT_VERIFICATIONS = 2;
    private static final int MAX_PASSWORD_LENGTH = 1024;

    public sealed interface LoginResult {}
    public record Success(SessionStore.Session session) implements LoginResult {}
    public record WrongPassword(long retryAfterMs) implements LoginResult {}
    public record LockedOut(long retryAfterMs) implements LoginResult {}
    public record Busy() implements LoginResult {}
    public record NotRequired() implements LoginResult {}

    private final PasswordStore passwordStore;
    private final SessionStore sessions;
    private final LoginRateLimiter rateLimiter;
    private final LongSupplier clock;
    private final int iterations;
    private final Semaphore verificationSlots = new Semaphore(MAX_CONCURRENT_VERIFICATIONS);
    private final Set<String> ipsBeingChecked = ConcurrentHashMap.newKeySet();

    public AuthService(PasswordStore passwordStore, SessionStore sessions, LoginRateLimiter rateLimiter,
                       LongSupplier clock, int iterations)
    {
        this.passwordStore = passwordStore;
        this.sessions = sessions;
        this.rateLimiter = rateLimiter;
        this.clock = clock;
        this.iterations = iterations;
    }

    public boolean isPasswordSet()
    {
        return passwordStore.isSet();
    }

    /** True if the page is public, or the token belongs to a live session. */
    public boolean isAuthorized(String sessionToken)
    {
        return !passwordStore.isSet() || sessions.isValid(sessionToken);
    }

    public LoginResult login(String ip, String password)
    {
        PasswordHasher.PasswordHash hash = passwordStore.get();
        if(hash == null)
        {
            return new NotRequired();
        }

        long lockedMs = rateLimiter.remainingLockMs(ip, clock.getAsLong());
        if(lockedMs > 0)
        {
            return new LockedOut(lockedMs);
        }

        // One check per IP at a time, so parallel requests cannot get around the lockout.
        if(!ipsBeingChecked.add(ip))
        {
            return new Busy();
        }
        try
        {
            if(!verificationSlots.tryAcquire())
            {
                return new Busy();
            }
            boolean correct;
            try
            {
                correct = password != null && password.length() <= MAX_PASSWORD_LENGTH
                        && PasswordHasher.verify(password, hash);
            }
            finally
            {
                verificationSlots.release();
            }

            if(correct)
            {
                rateLimiter.recordSuccess(ip);
                SessionStore.Session session = sessions.create();
                if(passwordStore.get() == hash) return new Success(session);
                sessions.remove(session.token()); // the password changed while this one was being checked
                return new Busy();
            }
            return new WrongPassword(rateLimiter.recordFailure(ip, clock.getAsLong()));
        }
        finally
        {
            ipsBeingChecked.remove(ip);
        }
    }

    public void logout(String sessionToken)
    {
        sessions.remove(sessionToken);
    }

    /**
     * Sets a new password, or removes it when {@code password} is empty. Either way every existing session is logged
     * out. Slow (hashing): never call it on the server thread.
     */
    public void setPassword(String password) throws IOException
    {
        if(password == null || password.isEmpty())
        {
            passwordStore.set(null);
        }
        else
        {
            passwordStore.set(PasswordHasher.create(password, iterations));
        }
        sessions.clear();
    }
}
