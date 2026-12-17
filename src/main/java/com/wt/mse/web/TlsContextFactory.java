package com.wt.mse.web;

import com.wt.mse.util.AtomicFiles;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.KeyStore;
import java.security.PrivateKey;
import java.security.SecureRandom;
import java.security.cert.Certificate;
import java.security.cert.CertificateFactory;
import java.security.spec.InvalidKeySpecException;
import java.security.spec.PKCS8EncodedKeySpec;
import java.util.Base64;
import java.util.Collection;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Builds the TLS context for HTTPS, from PEM files or from a self-signed certificate generated on first use. */
public final class TlsContextFactory
{
    private static final Logger LOGGER = LoggerFactory.getLogger("stats-explorer");
    private static final Pattern PKCS8_KEY = Pattern.compile(
            "-----BEGIN PRIVATE KEY-----(.+?)-----END PRIVATE KEY-----", Pattern.DOTALL);

    private TlsContextFactory()
    {
    }

    public static SSLContext fromPem(Path certificateFile, Path privateKeyFile) throws IOException, GeneralSecurityException
    {
        Collection<? extends Certificate> chain;
        try(InputStream in = Files.newInputStream(certificateFile))
        {
            chain = CertificateFactory.getInstance("X.509").generateCertificates(in);
        }
        if(chain.isEmpty())
        {
            throw new IOException("No certificate found in " + certificateFile);
        }

        PrivateKey key = readPrivateKey(privateKeyFile);
        char[] password = randomPassword().toCharArray();
        KeyStore keyStore = KeyStore.getInstance("PKCS12");
        keyStore.load(null, null);
        keyStore.setKeyEntry("stats-explorer", key, password, chain.toArray(new Certificate[0]));
        return createContext(keyStore, password);
    }

    /**
     * Uses {@code <directory>/self-signed.p12}, generating it with the JDK's keytool on first use. The certificate is
     * kept across restarts, so browsers only warn about it once.
     */
    public static SSLContext selfSigned(Path directory) throws IOException, GeneralSecurityException
    {
        Path keyStoreFile = directory.resolve("self-signed.p12");
        Path passwordFile = directory.resolve("self-signed.password");

        if(!Files.isRegularFile(keyStoreFile) || !Files.isRegularFile(passwordFile))
        {
            generateSelfSigned(directory, keyStoreFile, passwordFile);
        }

        char[] password = Files.readString(passwordFile, StandardCharsets.UTF_8).strip().toCharArray();
        KeyStore keyStore = KeyStore.getInstance("PKCS12");
        try(InputStream in = Files.newInputStream(keyStoreFile))
        {
            keyStore.load(in, password);
        }
        return createContext(keyStore, password);
    }

    private static void generateSelfSigned(Path directory, Path keyStoreFile, Path passwordFile) throws IOException
    {
        boolean windows = System.getProperty("os.name", "").toLowerCase().contains("win");
        Path keytool = Path.of(System.getProperty("java.home"), "bin", windows ? "keytool.exe" : "keytool");
        if(!Files.isExecutable(keytool))
        {
            throw new IOException("Cannot generate a self-signed certificate: " + keytool + " not found. "
                    + "Set https.certificate and https.private-key in the config instead.");
        }

        Files.createDirectories(directory);
        Files.deleteIfExists(keyStoreFile);
        String password = randomPassword();

        ProcessBuilder builder = new ProcessBuilder(
                keytool.toString(), "-genkeypair",
                "-alias", "stats-explorer",
                "-keyalg", "EC", "-groupname", "secp256r1", "-sigalg", "SHA256withECDSA",
                "-validity", "3650",
                "-dname", "CN=Stats Explorer",
                "-ext", "SAN=dns:localhost,ip:127.0.0.1",
                "-keystore", keyStoreFile.toString(),
                "-storetype", "PKCS12",
                "-storepass:env", "MSE_KEYSTORE_PASSWORD", // keeps the password off the command line
                "-noprompt");
        builder.environment().put("MSE_KEYSTORE_PASSWORD", password);
        builder.redirectErrorStream(true);

        Process process = builder.start();
        String output;
        try(InputStream in = process.getInputStream())
        {
            output = new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
        try
        {
            if(!process.waitFor(60, TimeUnit.SECONDS))
            {
                process.destroyForcibly();
                throw new IOException("keytool did not finish within 60 seconds");
            }
        }
        catch(InterruptedException e)
        {
            Thread.currentThread().interrupt();
            process.destroyForcibly();
            throw new IOException("Interrupted while generating the certificate", e);
        }
        if(process.exitValue() != 0 || !Files.isRegularFile(keyStoreFile))
        {
            throw new IOException("keytool failed (exit code " + process.exitValue() + "): " + output.strip());
        }

        AtomicFiles.writeString(passwordFile, password, true);
        LOGGER.info("[stats-explorer] Generated a self-signed HTTPS certificate in {}", keyStoreFile);
    }

    private static PrivateKey readPrivateKey(Path file) throws IOException, GeneralSecurityException
    {
        String pem = Files.readString(file, StandardCharsets.US_ASCII);
        Matcher matcher = PKCS8_KEY.matcher(pem);
        if(!matcher.find())
        {
            throw new IOException(file + " is not an unencrypted PKCS#8 key (\"-----BEGIN PRIVATE KEY-----\"). "
                    + "Convert it with: openssl pkcs8 -topk8 -nocrypt -in " + file.getFileName() + " -out key8.pem");
        }

        PKCS8EncodedKeySpec spec = new PKCS8EncodedKeySpec(Base64.getMimeDecoder().decode(matcher.group(1)));
        for(String algorithm : new String[]{"RSA", "EC", "Ed25519"})
        {
            try
            {
                return KeyFactory.getInstance(algorithm).generatePrivate(spec);
            }
            catch(InvalidKeySpecException e)
            {
                // try the next algorithm
            }
        }
        throw new IOException("Unsupported private key type in " + file);
    }

    private static SSLContext createContext(KeyStore keyStore, char[] password) throws GeneralSecurityException
    {
        KeyManagerFactory keyManagers = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        keyManagers.init(keyStore, password);
        SSLContext context = SSLContext.getInstance("TLS");
        context.init(keyManagers.getKeyManagers(), null, null);
        return context;
    }

    private static String randomPassword()
    {
        byte[] bytes = new byte[24];
        new SecureRandom().nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }
}
