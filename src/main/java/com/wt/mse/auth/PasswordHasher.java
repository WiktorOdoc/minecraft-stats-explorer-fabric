package com.wt.mse.auth;

import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Arrays;

/**
 * PBKDF2-HMAC-SHA256 with a random salt. It is deliberately slow (about half a second per hash with the default
 * iteration count), so a stolen hash cannot be brute-forced quickly. Never call it on the server thread.
 */
public final class PasswordHasher
{
    public static final String ALGORITHM = "PBKDF2WithHmacSHA256";
    /** OWASP's recommendation for PBKDF2-HMAC-SHA256. */
    public static final int DEFAULT_ITERATIONS = 600_000;
    private static final int SALT_BYTES = 16;
    private static final int HASH_BITS = 256;
    private static final SecureRandom RANDOM = new SecureRandom();

    public record PasswordHash(int iterations, byte[] salt, byte[] hash) {}

    private PasswordHasher()
    {
    }

    public static PasswordHash create(String password)
    {
        return create(password, DEFAULT_ITERATIONS);
    }

    public static PasswordHash create(String password, int iterations)
    {
        byte[] salt = new byte[SALT_BYTES];
        RANDOM.nextBytes(salt);
        return new PasswordHash(iterations, salt, derive(password, salt, iterations));
    }

    public static boolean verify(String password, PasswordHash expected)
    {
        byte[] actual = derive(password, expected.salt(), expected.iterations());
        return MessageDigest.isEqual(actual, expected.hash()); // constant-time comparison
    }

    private static byte[] derive(String password, byte[] salt, int iterations)
    {
        char[] chars = password.toCharArray();
        PBEKeySpec spec = new PBEKeySpec(chars, salt, iterations, HASH_BITS);
        try
        {
            return SecretKeyFactory.getInstance(ALGORITHM).generateSecret(spec).getEncoded();
        }
        catch(GeneralSecurityException e)
        {
            throw new IllegalStateException(ALGORITHM + " is not available", e);
        }
        finally
        {
            spec.clearPassword();
            Arrays.fill(chars, '\0');
        }
    }
}
