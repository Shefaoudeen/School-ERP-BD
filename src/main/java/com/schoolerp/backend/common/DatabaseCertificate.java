package com.schoolerp.backend.common;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.security.cert.CertificateFactory;
import java.util.UUID;

/**
 * Turns the ca.pem file from Aiven into the trust store the MySQL driver needs.
 * With the file present the server's identity is checked; without it the connection is only encrypted.
 */
public final class DatabaseCertificate {
    /** Call before Spring starts. Sets DB_TLS, which application.properties puts in the database URL. */
    public static void prepare() {
        for (Path pem : new Path[]{Path.of("ca.pem"), Path.of("backend", "ca.pem")}) {
            if (!Files.isRegularFile(pem)) continue;
            try {
                System.setProperty("DB_TLS", options(pem));
                return;
            } catch (IOException | GeneralSecurityException e) {
                throw new IllegalStateException("Cannot read " + pem.toAbsolutePath() + ". Download the CA certificate from Aiven again", e);
            }
        }
    }

    private static String options(Path pem) throws IOException, GeneralSecurityException {
        KeyStore store = KeyStore.getInstance("PKCS12");
        store.load(null, null);
        try (InputStream in = Files.newInputStream(pem)) {
            int n = 0;
            for (var c : CertificateFactory.getInstance("X.509").generateCertificates(in)) store.setCertificateEntry("ca" + n++, c);
            if (n == 0) throw new GeneralSecurityException("No certificate in the file");
        }
        String password = UUID.randomUUID().toString(); // protects a temporary file that holds only a public certificate
        Path file = Files.createTempFile("school-erp-ca", ".p12");
        file.toFile().deleteOnExit();
        try (var out = Files.newOutputStream(file)) { store.store(out, password.toCharArray()); }
        return "sslMode=VERIFY_IDENTITY&trustCertificateKeyStoreType=PKCS12&trustCertificateKeyStoreUrl=" + file.toUri().toString().replace("///", "/")
            + "&trustCertificateKeyStorePassword=" + password;
    }

    private DatabaseCertificate() { }
}
