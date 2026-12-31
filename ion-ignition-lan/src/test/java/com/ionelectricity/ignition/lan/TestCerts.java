package com.ionelectricity.ignition.lan;

import java.io.IOException;
import java.io.OutputStream;
import java.io.StringWriter;
import java.io.UncheckedIOException;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.KeyStore;
import java.security.PrivateKey;
import java.security.cert.X509Certificate;
import java.security.spec.ECGenParameterSpec;
import java.util.Date;
import java.util.concurrent.atomic.AtomicLong;
import org.bouncycastle.asn1.DERBitString;
import org.bouncycastle.asn1.sec.ECPrivateKey;
import org.bouncycastle.asn1.sec.SECObjectIdentifiers;
import org.bouncycastle.asn1.x500.X500Name;
import org.bouncycastle.asn1.x509.BasicConstraints;
import org.bouncycastle.asn1.x509.ExtendedKeyUsage;
import org.bouncycastle.asn1.x509.Extension;
import org.bouncycastle.asn1.x509.GeneralName;
import org.bouncycastle.asn1.x509.GeneralNames;
import org.bouncycastle.asn1.x509.KeyPurposeId;
import org.bouncycastle.asn1.x509.KeyUsage;
import org.bouncycastle.asn1.x509.SubjectPublicKeyInfo;
import org.bouncycastle.asn1.x9.X962Parameters;
import org.bouncycastle.cert.X509v3CertificateBuilder;
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter;
import org.bouncycastle.cert.jcajce.JcaX509ExtensionUtils;
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder;
import org.bouncycastle.jce.provider.BouncyCastleProvider;
import org.bouncycastle.openssl.PKCS8Generator;
import org.bouncycastle.openssl.jcajce.JcaPEMWriter;
import org.bouncycastle.openssl.jcajce.JcaPKCS8Generator;
import org.bouncycastle.openssl.jcajce.JceOpenSSLPKCS8EncryptorBuilder;
import org.bouncycastle.openssl.jcajce.JcePEMEncryptorBuilder;
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder;
import org.bouncycastle.util.io.pem.PemObject;
import org.bouncycastle.util.io.pem.PemWriter;

/**
 * Throwaway certificates for the HTTPS tests, made once per test run under target/test-certs. The
 * simulator's make_certs.py needs the openssl command or Python's cryptography package; these need
 * neither.
 *
 * <p>ca.pem signs server.pem, whose only name is the wildcard *.ion.local, as on the relays: no
 * address matches it, so a host name check would refuse it. client.pem (EC) and client-rsa.pem
 * (RSA) are client certificates from the same CA, with their keys in every format the client reads,
 * and stranger.pem is a client certificate the CA didn't sign. server-other-ca.pem is the relay's
 * key signed by another CA, server-expired.pem has expired, server-localhost.pem names only
 * localhost, and truststore.p12 (password changeit) holds ca.pem, as a JVM trust store.
 */
final class TestCerts {
    private TestCerts() {}

    private static final AtomicLong SERIAL = new AtomicLong(System.currentTimeMillis());
    private static final BouncyCastleProvider BC = new BouncyCastleProvider();
    private static Path folder;

    static synchronized Path folder() {
        if (folder == null) {
            try {
                folder = make(Path.of("target", "test-certs").toAbsolutePath());
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            } catch (GeneralSecurityException | org.bouncycastle.operator.OperatorCreationException e) {
                throw new IllegalStateException(e);
            }
        }
        return folder;
    }

    static Path file(String name) {
        return folder().resolve(name);
    }

    static String text(String name) {
        try {
            return Files.readString(file(name), StandardCharsets.US_ASCII);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static KeyPair ec() throws GeneralSecurityException {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("EC");
        generator.initialize(new ECGenParameterSpec("secp256r1"));
        return generator.generateKeyPair();
    }

    private static KeyPair rsa() throws GeneralSecurityException {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        return generator.generateKeyPair();
    }

    private static X509Certificate certificate(String subject, KeyPair keys, X509Certificate issuer, PrivateKey issuerKey,
            boolean ca, KeyPurposeId purpose, String dnsName)
            throws GeneralSecurityException, IOException, org.bouncycastle.operator.OperatorCreationException {
        return certificate(subject, keys, issuer, issuerKey, ca, purpose, dnsName, false);
    }

    private static X509Certificate certificate(String subject, KeyPair keys, X509Certificate issuer, PrivateKey issuerKey,
            boolean ca, KeyPurposeId purpose, String dnsName, boolean expired)
            throws GeneralSecurityException, IOException, org.bouncycastle.operator.OperatorCreationException {
        long day = 24L * 3600 * 1000;
        long now = System.currentTimeMillis();
        Date from = new Date(expired ? now - 30 * day : now - 300_000);
        Date to = new Date(expired ? now - day : now + 30 * day);
        X500Name name = new X500Name("CN=" + subject);
        X500Name issuerName = issuer == null ? name : X500Name.getInstance(issuer.getSubjectX500Principal().getEncoded());
        X509v3CertificateBuilder builder = new JcaX509v3CertificateBuilder(
                issuerName, BigInteger.valueOf(SERIAL.incrementAndGet()), from, to, name, keys.getPublic());
        JcaX509ExtensionUtils utils = new JcaX509ExtensionUtils();
        builder.addExtension(Extension.basicConstraints, true, new BasicConstraints(ca));
        builder.addExtension(Extension.keyUsage, true, new KeyUsage(ca
                ? KeyUsage.keyCertSign | KeyUsage.cRLSign
                : KeyUsage.digitalSignature | KeyUsage.keyEncipherment));
        builder.addExtension(Extension.subjectKeyIdentifier, false, utils.createSubjectKeyIdentifier(keys.getPublic()));
        if (issuer != null) {
            builder.addExtension(Extension.authorityKeyIdentifier, false, utils.createAuthorityKeyIdentifier(issuer));
        }
        if (purpose != null) {
            builder.addExtension(Extension.extendedKeyUsage, false, new ExtendedKeyUsage(purpose));
        }
        if (dnsName != null) {
            builder.addExtension(Extension.subjectAlternativeName, false,
                    new GeneralNames(new GeneralName(GeneralName.dNSName, dnsName)));
        }
        PrivateKey signer = issuerKey == null ? keys.getPrivate() : issuerKey;
        String algorithm = signer.getAlgorithm().equals("EC") ? "SHA256withECDSA" : "SHA256withRSA";
        return new JcaX509CertificateConverter().getCertificate(builder.build(new JcaContentSignerBuilder(algorithm).build(signer)));
    }

    private static String pem(Object... objects) throws IOException {
        StringWriter text = new StringWriter();
        try (JcaPEMWriter writer = new JcaPEMWriter(text)) {
            for (Object object : objects) {
                writer.writeObject(object instanceof PrivateKey key ? new JcaPKCS8Generator(key, null) : object);
            }
        }
        return text.toString();
    }

    /**
     * An EC key as OpenSSL writes it in its traditional format ("EC PRIVATE KEY", SEC1): with its
     * curve and its public key. Bouncy Castle's own writer leaves the curve out of keys made by the
     * JDK, which {@link #traditional} shows.
     */
    private static String sec1(KeyPair keys) throws IOException {
        java.security.interfaces.ECPrivateKey key = (java.security.interfaces.ECPrivateKey) keys.getPrivate();
        SubjectPublicKeyInfo info = SubjectPublicKeyInfo.getInstance(keys.getPublic().getEncoded());
        ECPrivateKey sec1 = new ECPrivateKey(256, key.getS(), new DERBitString(info.getPublicKeyData().getBytes()),
                new X962Parameters(SECObjectIdentifiers.secp256r1));
        StringWriter text = new StringWriter();
        try (PemWriter writer = new PemWriter(text)) {
            writer.writeObject(new PemObject("EC PRIVATE KEY", sec1.getEncoded()));
        }
        return text.toString();
    }

    /** The key in OpenSSL's traditional format: "RSA PRIVATE KEY" (PKCS#1) or "EC PRIVATE KEY" (SEC1). */
    private static String traditional(PrivateKey key) throws IOException {
        StringWriter text = new StringWriter();
        try (JcaPEMWriter writer = new JcaPEMWriter(text)) {
            writer.writeObject(key);
        }
        return text.toString();
    }

    private static void write(Path folder, String name, String text) throws IOException {
        Files.writeString(folder.resolve(name), text, StandardCharsets.US_ASCII);
    }

    private static Path make(Path folder)
            throws IOException, GeneralSecurityException, org.bouncycastle.operator.OperatorCreationException {
        Files.createDirectories(folder);
        KeyPair caKeys = ec();
        X509Certificate ca = certificate("ion-ignition-lan test CA", caKeys, null, null, true, null, null);
        write(folder, "ca.pem", pem(ca));

        KeyPair serverKeys = ec();
        X509Certificate server = certificate("simulated relay", serverKeys, ca, caKeys.getPrivate(), false,
                KeyPurposeId.id_kp_serverAuth, "*.ion.local");
        write(folder, "server.pem", pem(server));
        write(folder, "server.key", pem(serverKeys.getPrivate()));

        KeyPair clientKeys = ec();
        X509Certificate client = certificate("ion-ignition-lan test client", clientKeys, ca, caKeys.getPrivate(), false,
                KeyPurposeId.id_kp_clientAuth, null);
        write(folder, "client.pem", pem(client));
        write(folder, "client.key", pem(clientKeys.getPrivate())); // PKCS#8
        write(folder, "client-sec1.key", sec1(clientKeys)); // EC PRIVATE KEY, as OpenSSL writes it
        write(folder, "client-sec1-no-curve.key", traditional(clientKeys.getPrivate())); // without its curve
        write(folder, "client-combined.pem", pem(client) + sec1(clientKeys));
        write(folder, "client-chain.pem", pem(ca) + pem(client) + pem(clientKeys.getPrivate())); // the CA first
        JcaPKCS8Generator encrypted = new JcaPKCS8Generator(clientKeys.getPrivate(),
                new JceOpenSSLPKCS8EncryptorBuilder(PKCS8Generator.AES_256_CBC).setProvider(BC)
                        .setPassword("password".toCharArray()).build());
        write(folder, "client-encrypted.key", pem(encrypted));
        StringWriter legacy = new StringWriter();
        try (JcaPEMWriter writer = new JcaPEMWriter(legacy)) {
            writer.writeObject(clientKeys.getPrivate(),
                    new JcePEMEncryptorBuilder("AES-128-CBC").setProvider(BC).build("password".toCharArray()));
        }
        write(folder, "client-encrypted-legacy.key", legacy.toString());

        KeyPair rsaKeys = rsa();
        X509Certificate clientRsa = certificate("ion-ignition-lan test client (RSA)", rsaKeys, ca, caKeys.getPrivate(),
                false, KeyPurposeId.id_kp_clientAuth, null);
        write(folder, "client-rsa.pem", pem(clientRsa));
        write(folder, "client-rsa.key", pem(rsaKeys.getPrivate())); // PKCS#8
        write(folder, "client-rsa-pkcs1.key", traditional(rsaKeys.getPrivate())); // RSA PRIVATE KEY

        // The same relay's certificate signed by another CA, one from the right CA that has expired,
        // and one that names only localhost, for the JVM's own trust and its host name check.
        KeyPair otherCaKeys = ec();
        X509Certificate otherCa = certificate("another CA", otherCaKeys, null, null, true, null, null);
        write(folder, "other-ca.pem", pem(otherCa));
        write(folder, "server-other-ca.pem", pem(certificate("simulated relay", serverKeys, otherCa,
                otherCaKeys.getPrivate(), false, KeyPurposeId.id_kp_serverAuth, "*.ion.local")));
        write(folder, "server-expired.pem", pem(certificate("simulated relay", serverKeys, ca, caKeys.getPrivate(),
                false, KeyPurposeId.id_kp_serverAuth, "*.ion.local", true)));
        write(folder, "server-localhost.pem", pem(certificate("simulated relay", serverKeys, ca, caKeys.getPrivate(),
                false, KeyPurposeId.id_kp_serverAuth, "localhost")));
        KeyStore trust = KeyStore.getInstance("PKCS12");
        trust.load(null, null);
        trust.setCertificateEntry("ca", ca);
        try (OutputStream out = Files.newOutputStream(folder.resolve("truststore.p12"))) {
            trust.store(out, "changeit".toCharArray());
        }

        KeyPair strangerKeys = ec();
        X509Certificate stranger = certificate("stranger", strangerKeys, null, null, false,
                KeyPurposeId.id_kp_clientAuth, null);
        write(folder, "stranger.pem", pem(stranger));
        write(folder, "stranger.key", pem(strangerKeys.getPrivate()));
        return folder;
    }
}
