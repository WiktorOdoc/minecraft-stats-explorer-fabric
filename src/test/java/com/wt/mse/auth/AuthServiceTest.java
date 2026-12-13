package com.wt.mse.auth;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AuthServiceTest {
    private static final int FAST_ITERATIONS = 1_000; // the real 600 000 would make the tests slow

    @TempDir
    Path dir;

    private final AtomicLong clock = new AtomicLong(1_000_000_000L);

    private AuthService create(PasswordStore passwords, SessionStore sessions) {
        return new AuthService(passwords, sessions, new LoginRateLimiter(3, 10_000, 3_600_000), clock::get, FAST_ITERATIONS);
    }

    private SessionStore sessions() {
        return new SessionStore(dir.resolve("sessions.json"), TimeUnit.DAYS.toMillis(90), clock::get);
    }

    @Test
    void noPasswordMeansPublic() {
        AuthService auth = create(new PasswordStore(dir.resolve("auth.properties")), sessions());
        assertFalse(auth.isPasswordSet());
        assertTrue(auth.isAuthorized(null));
        assertInstanceOf(AuthService.NotRequired.class, auth.login("1.2.3.4", "anything"));
    }

    @Test
    void correctPasswordGivesASessionThatWorksUntilLogout() throws Exception {
        AuthService auth = create(new PasswordStore(dir.resolve("auth.properties")), sessions());
        auth.setPassword("hunter2");

        assertFalse(auth.isAuthorized(null));
        assertFalse(auth.isAuthorized("made-up-token"));

        var result = assertInstanceOf(AuthService.Success.class, auth.login("1.2.3.4", "hunter2"));
        String token = result.session().token();
        assertTrue(auth.isAuthorized(token));

        auth.logout(token);
        assertFalse(auth.isAuthorized(token));
    }

    @Test
    void sessionsExpireAfter90Days() throws Exception {
        AuthService auth = create(new PasswordStore(dir.resolve("auth.properties")), sessions());
        auth.setPassword("pw");
        String token = ((AuthService.Success) auth.login("ip", "pw")).session().token();

        clock.addAndGet(TimeUnit.DAYS.toMillis(89));
        assertTrue(auth.isAuthorized(token));
        clock.addAndGet(TimeUnit.DAYS.toMillis(2));
        assertFalse(auth.isAuthorized(token));
    }

    @Test
    void passwordAndSessionsSurviveRestartAndAreNotStoredInPlainText() throws Exception {
        Path authFile = dir.resolve("auth.properties");
        AuthService auth = create(new PasswordStore(authFile), sessions());
        auth.setPassword("secret-password");
        String token = ((AuthService.Success) auth.login("ip", "secret-password")).session().token();

        assertFalse(Files.readString(authFile).contains("secret-password"));
        assertFalse(Files.readString(dir.resolve("sessions.json")).contains(token));

        PasswordStore passwords = new PasswordStore(authFile);
        passwords.load();
        SessionStore sessions = sessions();
        sessions.load();
        AuthService restarted = create(passwords, sessions);
        assertTrue(restarted.isAuthorized(token));
        assertInstanceOf(AuthService.Success.class, restarted.login("ip", "secret-password"));
    }

    @Test
    void changingOrRemovingThePasswordLogsEveryoneOut() throws Exception {
        AuthService auth = create(new PasswordStore(dir.resolve("auth.properties")), sessions());
        auth.setPassword("one");
        String token = ((AuthService.Success) auth.login("ip", "one")).session().token();

        auth.setPassword("two");
        assertFalse(auth.isAuthorized(token));
        assertInstanceOf(AuthService.WrongPassword.class, auth.login("ip", "one"));

        auth.setPassword("");
        assertFalse(auth.isPasswordSet());
        assertFalse(Files.exists(dir.resolve("auth.properties")));
        assertTrue(auth.isAuthorized(null));
    }

    @Test
    void locksOutExponentiallyAfterThreeWrongPasswords() throws Exception {
        AuthService auth = create(new PasswordStore(dir.resolve("auth.properties")), sessions());
        auth.setPassword("right");

        assertEquals(0, ((AuthService.WrongPassword) auth.login("ip", "a")).retryAfterMs());
        assertEquals(0, ((AuthService.WrongPassword) auth.login("ip", "b")).retryAfterMs());
        assertEquals(10_000, ((AuthService.WrongPassword) auth.login("ip", "c")).retryAfterMs());

        // Even the right password is refused while locked out, and other IPs are not affected.
        assertInstanceOf(AuthService.LockedOut.class, auth.login("ip", "right"));
        assertInstanceOf(AuthService.Success.class, auth.login("other-ip", "right"));

        clock.addAndGet(10_000);
        assertEquals(20_000, ((AuthService.WrongPassword) auth.login("ip", "d")).retryAfterMs());
        clock.addAndGet(20_000);
        assertEquals(40_000, ((AuthService.WrongPassword) auth.login("ip", "e")).retryAfterMs());

        clock.addAndGet(40_000);
        assertInstanceOf(AuthService.Success.class, auth.login("ip", "right"));
        assertEquals(0, ((AuthService.WrongPassword) auth.login("ip", "f")).retryAfterMs()); // counter was reset
    }

    @Test
    void lockoutIsCappedAtOneHour() {
        LoginRateLimiter limiter = new LoginRateLimiter(3, 10_000, 3_600_000);
        assertEquals(0, limiter.lockDuration(2));
        assertEquals(10_000, limiter.lockDuration(3));
        assertEquals(3_600_000, limiter.lockDuration(20));
        assertEquals(3_600_000, limiter.lockDuration(1000));
    }

    @Test
    void brokenPasswordFileFailsClosed() throws Exception {
        Path authFile = dir.resolve("auth.properties");
        Files.writeString(authFile, "algorithm=PBKDF2WithHmacSHA256\niterations=oops\n");
        assertThrows(IllegalStateException.class, () -> new PasswordStore(authFile).load());
    }

    @Test
    void hasherVerifiesOnlyTheRightPassword() {
        PasswordHasher.PasswordHash hash = PasswordHasher.create("correct horse", FAST_ITERATIONS);
        assertTrue(PasswordHasher.verify("correct horse", hash));
        assertFalse(PasswordHasher.verify("correct horsE", hash));
        assertFalse(PasswordHasher.verify("", hash));
    }
}
