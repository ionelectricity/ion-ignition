package com.ionelectricity.ignition.lan;

import java.io.IOException;
import java.net.Socket;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.security.Principal;
import java.security.PrivateKey;
import java.security.cert.CertificateException;
import java.security.cert.X509Certificate;
import java.util.ArrayList;
import java.util.List;
import javax.net.ssl.KeyManager;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLEngine;
import javax.net.ssl.TrustManager;
import javax.net.ssl.TrustManagerFactory;
import javax.net.ssl.X509ExtendedKeyManager;
import javax.net.ssl.X509ExtendedTrustManager;
import javax.net.ssl.X509TrustManager;

/**
 * TLS settings for a relay, as ion-lan sets them up: what to trust, and the client certificate for
 * mutual TLS.
 *
 * <p>With a CA certificate, the relay's certificate must be signed by that CA, and its host name
 * isn't checked: relays are reached by IP address, and their certificates name a .local wildcard
 * that no address matches. The check is skipped by this client's own trust manager, for its
 * connections only.
 */
final class Tls {
    private Tls() {}

    /** A certificate or key: PEM text, and where it came from, for messages. */
    record Source(String pem, String name) {

        static Source file(Path path, String what) {
            try {
                return new Source(Pem.text(Files.readAllBytes(path)), path.toString());
            } catch (IOException e) {
                String why = e instanceof NoSuchFileException ? "no such file" : e.toString();
                throw new TlsException("Can't load the " + what + ": can't read " + path + " (" + why + ").", e);
            }
        }

        static Source text(String pem) {
            return new Source(pem, "the PEM text");
        }

        /** Where it came from: never the PEM text, which may hold a private key. */
        @Override
        public String toString() {
            return name;
        }
    }

    /**
     * What the last TLS handshake of one client got to, as its trust and key managers saw it. JSSE
     * doesn't always read the alert a relay sends before it hangs up (OpenSSL does): this tells a
     * relay that refused the handshake from a port that doesn't speak TLS. The transport resets it
     * before each attempt; a client sends one request at a time.
     */
    static final class Handshake {
        volatile boolean serverCertificate; // the relay showed its certificate: it speaks TLS
        volatile boolean certificateRequested; // the relay asked for a client certificate

        void reset() {
            serverCertificate = false;
            certificateRequested = false;
        }
    }

    /** The SSL context for one relay's connections. */
    static SSLContext context(Source ca, boolean verify, Source clientCertificate, Source clientKey, Handshake handshake) {
        X509ExtendedTrustManager checks;
        if (ca != null) {
            checks = new CaTrustManager(pkix(ca));
        } else if (!verify) {
            checks = new TrustAll();
        } else {
            checks = systemTrust(); // the certificate authorities this computer trusts, and the host name check
        }
        TrustManager[] trust = {new Recording(checks, handshake)};
        KeyManager[] keys = {clientCertificate == null ? new NoClientCertificate(handshake)
                : clientKeyManager(clientCertificate, clientKey, handshake)};
        try {
            SSLContext context = SSLContext.getInstance("TLS");
            context.init(keys, trust, null);
            return context;
        } catch (GeneralSecurityException e) {
            throw new TlsException("Can't set up TLS: " + e.getMessage(), e);
        }
    }

    private static X509TrustManager pkix(Source ca) {
        try {
            List<X509Certificate> certificates = Pem.certificates(ca.pem());
            KeyStore store = KeyStore.getInstance(KeyStore.getDefaultType());
            store.load(null, null);
            for (int i = 0; i < certificates.size(); i++) {
                store.setCertificateEntry("ca" + i, certificates.get(i));
            }
            TrustManagerFactory factory = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
            factory.init(store);
            for (TrustManager manager : factory.getTrustManagers()) {
                if (manager instanceof X509TrustManager x509) {
                    return x509;
                }
            }
            throw new TlsException("Can't load the CA certificate (" + ca.name() + "): the JVM has no X.509 trust manager.");
        } catch (Pem.Problem e) {
            throw new TlsException("Can't load the CA certificate (" + ca.name() + "): " + e.getMessage() + ".");
        } catch (GeneralSecurityException | IOException e) {
            throw new TlsException("Can't load the CA certificate (" + ca.name() + "): " + e.getMessage(), e);
        }
    }

    private static X509ExtendedTrustManager systemTrust() {
        try {
            TrustManagerFactory factory = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
            factory.init((KeyStore) null);
            for (TrustManager manager : factory.getTrustManagers()) {
                if (manager instanceof X509ExtendedTrustManager x509) {
                    return x509;
                }
            }
        } catch (GeneralSecurityException e) {
            throw new TlsException("Can't load the certificate authorities this computer trusts: " + e.getMessage(), e);
        }
        throw new TlsException("Can't load the certificate authorities this computer trusts: the JVM has no X.509 trust manager.");
    }

    private static ClientKeyManager clientKeyManager(Source certificate, Source key, Handshake handshake) {
        Source keySource = key != null ? key : certificate; // the key in the certificate's file
        String names = key != null ? certificate.name() + ", " + key.name() : certificate.name();
        String failed = "Can't load the client certificate or its key (" + names + "): ";
        try {
            List<X509Certificate> chain = Pem.certificates(certificate.pem());
            if (key == null && !Pem.hasPrivateKey(certificate.pem())) {
                throw new TlsException(failed + "the certificate's file holds no private key: give the key's file too.");
            }
            PrivateKey privateKey = Pem.privateKey(keySource.pem());
            // The client's own certificate goes first, then the rest of its chain, as the file has them.
            X509Certificate leaf = chain.stream().filter(c -> Pem.matches(privateKey, c)).findFirst()
                    .orElseThrow(() -> new TlsException(failed + "the key doesn't belong to the certificate."));
            List<X509Certificate> ordered = new ArrayList<>(List.of(leaf));
            chain.stream().filter(c -> c != leaf).forEach(ordered::add);
            return new ClientKeyManager(privateKey, ordered.toArray(new X509Certificate[0]), handshake);
        } catch (Pem.Problem e) {
            throw new TlsException(failed + e.getMessage() + ".");
        }
    }

    /** Notes that the relay showed a certificate, then lets the real checks decide. */
    private static final class Recording extends X509ExtendedTrustManager {
        private final X509ExtendedTrustManager checks;
        private final Handshake handshake;

        Recording(X509ExtendedTrustManager checks, Handshake handshake) {
            this.checks = checks;
            this.handshake = handshake;
        }

        @Override
        public void checkServerTrusted(X509Certificate[] chain, String authType) throws CertificateException {
            handshake.serverCertificate = true;
            checks.checkServerTrusted(chain, authType);
        }

        @Override
        public void checkServerTrusted(X509Certificate[] chain, String authType, Socket socket)
                throws CertificateException {
            handshake.serverCertificate = true;
            checks.checkServerTrusted(chain, authType, socket);
        }

        @Override
        public void checkServerTrusted(X509Certificate[] chain, String authType, SSLEngine engine)
                throws CertificateException {
            handshake.serverCertificate = true;
            checks.checkServerTrusted(chain, authType, engine); // with the system's trust, the host name check too
        }

        @Override
        public void checkClientTrusted(X509Certificate[] chain, String authType) throws CertificateException {
            throw new CertificateException("This trust manager is for the relay's certificate only.");
        }

        @Override
        public void checkClientTrusted(X509Certificate[] chain, String authType, Socket socket)
                throws CertificateException {
            checkClientTrusted(chain, authType);
        }

        @Override
        public void checkClientTrusted(X509Certificate[] chain, String authType, SSLEngine engine)
                throws CertificateException {
            checkClientTrusted(chain, authType);
        }

        @Override
        public X509Certificate[] getAcceptedIssuers() {
            return checks.getAcceptedIssuers();
        }
    }

    /** Checks the relay's certificate chain against the given CA, without the host name check. */
    private static final class CaTrustManager extends X509ExtendedTrustManager {
        private final X509TrustManager pkix;

        CaTrustManager(X509TrustManager pkix) {
            this.pkix = pkix;
        }

        @Override
        public void checkServerTrusted(X509Certificate[] chain, String authType) throws CertificateException {
            pkix.checkServerTrusted(chain, authType); // the chain and its validity, not the host name
        }

        @Override
        public void checkServerTrusted(X509Certificate[] chain, String authType, Socket socket)
                throws CertificateException {
            checkServerTrusted(chain, authType);
        }

        @Override
        public void checkServerTrusted(X509Certificate[] chain, String authType, SSLEngine engine)
                throws CertificateException {
            checkServerTrusted(chain, authType);
        }

        @Override
        public void checkClientTrusted(X509Certificate[] chain, String authType) throws CertificateException {
            throw new CertificateException("This trust manager is for the relay's certificate only.");
        }

        @Override
        public void checkClientTrusted(X509Certificate[] chain, String authType, Socket socket)
                throws CertificateException {
            checkClientTrusted(chain, authType);
        }

        @Override
        public void checkClientTrusted(X509Certificate[] chain, String authType, SSLEngine engine)
                throws CertificateException {
            checkClientTrusted(chain, authType);
        }

        @Override
        public X509Certificate[] getAcceptedIssuers() {
            return pkix.getAcceptedIssuers();
        }
    }

    /** Accepts any certificate: verify off, for a test bench only. */
    private static final class TrustAll extends X509ExtendedTrustManager {
        @Override
        public void checkServerTrusted(X509Certificate[] chain, String authType) {}

        @Override
        public void checkServerTrusted(X509Certificate[] chain, String authType, Socket socket) {}

        @Override
        public void checkServerTrusted(X509Certificate[] chain, String authType, SSLEngine engine) {}

        @Override
        public void checkClientTrusted(X509Certificate[] chain, String authType) throws CertificateException {
            throw new CertificateException("This trust manager is for the relay's certificate only.");
        }

        @Override
        public void checkClientTrusted(X509Certificate[] chain, String authType, Socket socket)
                throws CertificateException {
            checkClientTrusted(chain, authType);
        }

        @Override
        public void checkClientTrusted(X509Certificate[] chain, String authType, SSLEngine engine)
                throws CertificateException {
            checkClientTrusted(chain, authType);
        }

        @Override
        public X509Certificate[] getAcceptedIssuers() {
            return new X509Certificate[0];
        }
    }

    /**
     * Offers the one client certificate whenever the relay asks for one, whatever CAs it names, as
     * OpenSSL does: a relay that refuses it then says so, instead of getting no certificate at all.
     * JSSE itself skips it for a key type the relay didn't ask for.
     */
    private static final class ClientKeyManager extends X509ExtendedKeyManager {
        private static final String ALIAS = "client";
        private final PrivateKey key;
        private final X509Certificate[] chain;
        private final Handshake handshake;

        ClientKeyManager(PrivateKey key, X509Certificate[] chain, Handshake handshake) {
            this.key = key;
            this.chain = chain;
            this.handshake = handshake;
        }

        @Override
        public String[] getClientAliases(String keyType, Principal[] issuers) {
            return new String[] {ALIAS};
        }

        @Override
        public String chooseClientAlias(String[] keyType, Principal[] issuers, Socket socket) {
            handshake.certificateRequested = true;
            return ALIAS;
        }

        @Override
        public String chooseEngineClientAlias(String[] keyType, Principal[] issuers, SSLEngine engine) {
            handshake.certificateRequested = true;
            return ALIAS;
        }

        @Override
        public String[] getServerAliases(String keyType, Principal[] issuers) {
            return null;
        }

        @Override
        public String chooseServerAlias(String keyType, Principal[] issuers, Socket socket) {
            return null;
        }

        @Override
        public String chooseEngineServerAlias(String keyType, Principal[] issuers, SSLEngine engine) {
            return null;
        }

        @Override
        public X509Certificate[] getCertificateChain(String alias) {
            return ALIAS.equals(alias) ? chain.clone() : null;
        }

        @Override
        public PrivateKey getPrivateKey(String alias) {
            return ALIAS.equals(alias) ? key : null;
        }
    }

    /** No client certificate: notes that the relay asked for one, and offers none. */
    private static final class NoClientCertificate extends X509ExtendedKeyManager {
        private final Handshake handshake;

        NoClientCertificate(Handshake handshake) {
            this.handshake = handshake;
        }

        @Override
        public String[] getClientAliases(String keyType, Principal[] issuers) {
            return null;
        }

        @Override
        public String chooseClientAlias(String[] keyType, Principal[] issuers, Socket socket) {
            handshake.certificateRequested = true;
            return null;
        }

        @Override
        public String chooseEngineClientAlias(String[] keyType, Principal[] issuers, SSLEngine engine) {
            handshake.certificateRequested = true;
            return null;
        }

        @Override
        public String[] getServerAliases(String keyType, Principal[] issuers) {
            return null;
        }

        @Override
        public String chooseServerAlias(String keyType, Principal[] issuers, Socket socket) {
            return null;
        }

        @Override
        public String chooseEngineServerAlias(String keyType, Principal[] issuers, SSLEngine engine) {
            return null;
        }

        @Override
        public X509Certificate[] getCertificateChain(String alias) {
            return null;
        }

        @Override
        public PrivateKey getPrivateKey(String alias) {
            return null;
        }
    }
}
