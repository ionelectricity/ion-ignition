package com.ionelectricity.ignition.lan;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.function.Executable;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * The transport against the simulator: plain HTTP, HTTPS, AUTO, mutual TLS and its key formats,
 * passcodes, retries and failures, as ion-lan's test_transport.py tests them.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class TransportTest {
    private static final String HOST = Simulator.HOST;
    private Simulator plain;
    private Simulator tls;
    private Simulator mtls;
    private Simulator mtls13;

    @BeforeAll
    void start() throws IOException {
        String cert = TestCerts.file("server.pem").toString();
        String key = TestCerts.file("server.key").toString();
        String ca = TestCerts.file("ca.pem").toString();
        plain = Simulator.relay();
        tls = Simulator.relay("--cert", cert, "--key", key);
        mtls = Simulator.relay("--cert", cert, "--key", key, "--client-ca", ca);
        mtls13 = Simulator.relay("--cert", cert, "--key", key, "--client-ca", ca, "--tls13");
    }

    @AfterAll
    void stop() throws InterruptedException {
        for (Simulator simulator : new Simulator[] {plain, tls, mtls, mtls13}) {
            if (simulator != null) {
                simulator.close();
            }
        }
    }

    private static CircuitsClient.Builder at(Simulator simulator) {
        return CircuitsClient.builder(HOST).port(simulator.port);
    }

    private static CircuitsClient.Builder withCa(Simulator simulator) {
        return at(simulator).caCertificate(TestCerts.file("ca.pem"));
    }

    @Test
    void plainHttp() throws Exception {
        try (CircuitsClient client = at(plain).https(HttpsMode.OFF).build()) {
            assertEquals("2.3.0", client.info().firmwareVersion());
            assertEquals("http://" + HOST + ":" + plain.port, client.url());
        }
    }

    @Test
    void autoFindsPlainHttp() throws Exception {
        try (CircuitsClient client = at(plain).build()) {
            assertEquals(HOST + ":" + plain.port, client.url()); // unknown until the first request
            assertEquals("SIM00001", client.info().serialNumber());
            assertEquals("http://" + HOST + ":" + plain.port, client.url());
        }
    }

    @Test
    void autoFindsHttpsAndChecksTheCertificateWithoutTheHostName() throws Exception {
        // The relay's certificate names only *.ion.local; the client reaches it at 127.0.0.1.
        try (CircuitsClient client = withCa(tls).build()) {
            assertFalse(client.info().passcodeRequired());
            assertEquals("https://" + HOST + ":" + tls.port, client.url());
        }
        try (CircuitsClient client = CircuitsClient.builder("https://" + HOST + ":" + tls.port)
                .caCertificatePem(TestCerts.text("ca.pem")).build()) { // the CA given as text works too
            assertEquals("SIM00001", client.info().serialNumber());
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"AUTO", "ON"})
    void anUntrustedCertificateIsAnErrorNotAFallback(String mode) throws Exception {
        try (CircuitsClient client = at(tls).https(HttpsMode.valueOf(mode)).build()) {
            TlsException error = assertThrows(TlsException.class, client::info);
            assertTrue(error.getMessage().contains("certificate isn't trusted"), error.getMessage());
            assertTrue(error.getMessage().contains("Give the CA certificate"), error.getMessage());
            assertFalse(client.url().startsWith("http:"), client.url());
        }
    }

    @Test
    void verificationCanBeTurnedOff() throws Exception {
        try (CircuitsClient client = at(tls).verify(false).build()) {
            assertEquals("2.3.0", client.info().firmwareVersion());
        }
    }

    @Test
    void httpsRequiredButTheRelayServesPlainHttp() throws Exception {
        try (CircuitsClient client = at(plain).https(HttpsMode.ON).build()) {
            TlsException error = assertThrows(TlsException.class, client::info);
            assertTrue(error.getMessage().contains("doesn't use HTTPS"), error.getMessage());
        }
    }

    @Test
    void plainHttpToAnHttpsRelay() throws Exception {
        try (CircuitsClient client = at(tls).https(HttpsMode.OFF).build()) {
            DeviceConnectionException error = assertThrows(DeviceConnectionException.class, client::info);
            assertTrue(error.getMessage().contains("closed the connection"), error.getMessage());
        }
    }

    /** Mutual TLS, TLS 1.2 and 1.3, with every key format the client reads. */
    @ParameterizedTest
    @CsvSource({
        "client.pem, client.key", // EC, PKCS#8
        "client.pem, client-sec1.key", // EC, SEC1 (EC PRIVATE KEY)
        "client-rsa.pem, client-rsa.key", // RSA, PKCS#8
        "client-rsa.pem, client-rsa-pkcs1.key", // RSA, PKCS#1 (RSA PRIVATE KEY)
        "client-combined.pem, ''", // the certificate and its key in one file
    })
    void clientCertificate(String certificate, String key) throws Exception {
        for (Simulator simulator : new Simulator[] {mtls, mtls13}) {
            try (CircuitsClient client = withCa(simulator)
                    .clientCertificate(TestCerts.file(certificate), key.isEmpty() ? null : TestCerts.file(key)).build()) {
                assertEquals("SIM00001", client.info().serialNumber());
                assertEquals("https://" + HOST + ":" + simulator.port, client.url());
            }
        }
    }

    @Test
    void clientCertificateAsText() throws Exception {
        try (CircuitsClient client = withCa(mtls).https(HttpsMode.ON)
                .clientCertificatePem(TestCerts.text("client.pem"), TestCerts.text("client.key")).build()) {
            assertEquals("SIM00001", client.info().serialNumber());
        }
    }

    @Test
    void clientCertificateMissingOrRefused() throws Exception {
        for (Simulator simulator : new Simulator[] {mtls, mtls13}) {
            for (HttpsMode mode : new HttpsMode[] {HttpsMode.AUTO, HttpsMode.ON}) {
                try (CircuitsClient client = withCa(simulator).https(mode).build()) {
                    AuthenticationException error = assertThrows(AuthenticationException.class, client::info);
                    assertTrue(error.getMessage().contains("requires a client certificate"), error.getMessage());
                    assertFalse(client.url().startsWith("http:"), client.url()); // no fallback to plain HTTP
                }
            }
            try (CircuitsClient client = withCa(simulator)
                    .clientCertificate(TestCerts.file("stranger.pem"), TestCerts.file("stranger.key")).build()) {
                AuthenticationException error = assertThrows(AuthenticationException.class, client::info);
                assertTrue(error.getMessage().contains("refused the client certificate"), error.getMessage());
            }
        }
    }

    @Test
    void badCertificateSettings() {
        TlsException missing = assertThrows(TlsException.class,
                () -> CircuitsClient.builder(HOST).caCertificate(TestCerts.folder().resolve("missing.pem")).build());
        assertTrue(missing.getMessage().startsWith("Can't load the CA certificate: can't read "), missing.getMessage());
        TlsException notACa = assertThrows(TlsException.class,
                () -> CircuitsClient.builder(HOST).caCertificate(TestCerts.file("client.key")).build());
        assertTrue(notACa.getMessage().contains("holds no PEM certificate"), notACa.getMessage());
        TlsException wrongKey = assertThrows(TlsException.class, () -> CircuitsClient.builder(HOST)
                .clientCertificate(TestCerts.file("client.pem"), TestCerts.file("stranger.key")).build());
        assertTrue(wrongKey.getMessage().contains("the key doesn't belong to the certificate"), wrongKey.getMessage());
        TlsException noKey = assertThrows(TlsException.class, () -> CircuitsClient.builder(HOST)
                .clientCertificate(TestCerts.file("client.pem"), null).build());
        assertTrue(noKey.getMessage().contains("holds no private key"), noKey.getMessage());
        for (String encrypted : List.of("client-encrypted.key", "client-encrypted-legacy.key")) {
            TlsException error = assertThrows(TlsException.class, () -> CircuitsClient.builder(HOST)
                    .clientCertificate(TestCerts.file("client.pem"), TestCerts.file(encrypted)).build());
            assertTrue(error.getMessage().contains("is encrypted"), error.getMessage());
            assertTrue(error.getMessage().contains("openssl pkcs8 -topk8 -nocrypt"), error.getMessage());
        }
        TlsException noCurve = assertThrows(TlsException.class, () -> CircuitsClient.builder(HOST)
                .clientCertificate(TestCerts.file("client.pem"), TestCerts.file("client-sec1-no-curve.key")).build());
        assertTrue(noCurve.getMessage().contains("doesn't name its curve"), noCurve.getMessage());
        assertTrue(noCurve.getMessage().endsWith("KEY.pk8."), noCurve.getMessage());
        TlsException rsaKeyForEcCertificate = assertThrows(TlsException.class, () -> CircuitsClient.builder(HOST)
                .clientCertificate(TestCerts.file("client.pem"), TestCerts.file("client-rsa.key")).build());
        assertTrue(rsaKeyForEcCertificate.getMessage().contains("doesn't belong"), rsaKeyForEcCertificate.getMessage());
        assertThrows(IllegalArgumentException.class,
                () -> CircuitsClient.builder(HOST).caCertificate(TestCerts.file("ca.pem")).verify(false).build());
        TlsException notPem = assertThrows(TlsException.class, () -> CircuitsClient.builder(HOST)
                .clientCertificatePem(TestCerts.text("client.pem"), "-----BEGIN OPENSSH PRIVATE KEY-----\nAAAA\n-----END OPENSSH PRIVATE KEY-----\n")
                .build());
        assertTrue(notPem.getMessage().contains("OPENSSH PRIVATE KEY, which this client can't read"), notPem.getMessage());
    }

    @Test
    void passcode() throws Exception {
        try (Simulator relay = Simulator.relay("--passcode", "01234567")) {
            String[][] wrong = {{null, "requires a passcode"}, {"76543210", "refused the passcode"}};
            for (String[] attempt : wrong) {
                try (CircuitsClient client = at(relay).https(HttpsMode.OFF).passcode(attempt[0]).build()) {
                    for (Executable call : List.<Executable>of(client::info, client::read)) {
                        AuthenticationException error = assertThrows(AuthenticationException.class, call);
                        assertTrue(error.getMessage().contains(attempt[1]), error.getMessage());
                    }
                }
            }
            try (CircuitsClient client = at(relay).https(HttpsMode.OFF).passcode("01234567").build()) {
                assertTrue(client.info().passcodeRequired());
                assertEquals(4, client.read().channels().size());
            }
        }
    }

    @Test
    void aBusyRelayIsAskedAgain() throws Exception {
        try (Simulator relay = Simulator.relay();
                CircuitsClient client = at(relay).https(HttpsMode.OFF).build()) {
            client.transport().busyDelay = Duration.ofMillis(10);
            relay.control("{\"busy\": 3}");
            assertTrue(client.readEventCursor().system() >= 2);
            relay.control("{\"busy\": 10}");
            DeviceBusyException error = assertThrows(DeviceBusyException.class, client::readEventCursor);
            assertEquals("The device was still busy after 4 tries.", error.getMessage());
        }
    }

    @Test
    void aDroppedConnectionIsTriedOnceMore() throws Exception {
        try (Simulator relay = Simulator.relay();
                CircuitsClient client = at(relay).build()) { // also while it looks for HTTPS
            relay.control("{\"drop\": 1}");
            assertTrue(client.readEventCursor().system() >= 2); // a POST, which the JDK itself never retries
            relay.control("{\"drop\": 2}");
            DeviceConnectionException error = assertThrows(DeviceConnectionException.class, client::readEventCursor);
            assertTrue(error.getMessage().contains("closed the connection without answering"), error.getMessage());
            assertTrue(client.readEventCursor().system() >= 2);
        }
    }

    @Test
    void refusedConnections() throws Exception {
        int free = Simulator.freePort();
        try (CircuitsClient client = CircuitsClient.builder(HOST).port(free).https(HttpsMode.OFF).build()) {
            DeviceConnectionException error = assertThrows(DeviceConnectionException.class, client::info);
            assertEquals(HOST + ":" + free + " refused the connection: nothing listens on that port.", error.getMessage());
        }
        try (CircuitsClient client = CircuitsClient.builder(HOST).build()) {
            client.transport().tlsPort = Simulator.freePort();
            client.transport().plainPort = Simulator.freePort();
            DeviceConnectionException error = assertThrows(DeviceConnectionException.class, client::info);
            assertTrue(error.getMessage().matches(".* refused connections on port \\d+ \\(HTTPS\\) and port \\d+ \\(HTTP\\)\\..*"),
                    error.getMessage());
        }
    }

    @Test
    void autoFallsBackFromHttpsOn443ToHttpOn80() throws Exception {
        try (CircuitsClient client = CircuitsClient.builder(HOST).build()) {
            client.transport().tlsPort = Simulator.freePort(); // stand-ins for 443 and 80
            client.transport().plainPort = plain.port;
            assertEquals("SIM00001", client.info().serialNumber());
            assertEquals("http://" + HOST + ":" + plain.port, client.url());
        }
    }

    @Test
    void autoLooksForHttpsAgainAfterARefusal() throws Exception {
        Simulator moved = Simulator.relay();
        try (CircuitsClient client = CircuitsClient.builder(HOST).verify(false).build()) {
            client.transport().tlsPort = Simulator.freePort();
            client.transport().plainPort = moved.port;
            client.info();
            assertEquals("http://" + HOST + ":" + moved.port, client.url());
            moved.close(); // the relay goes away: the next request is refused, and forgets the scheme
            assertThrows(DeviceConnectionException.class, client::info);
            assertEquals(HOST + ":" + client.transport().tlsPort, client.url());
            client.transport().tlsPort = tls.port; // it comes back with HTTPS
            client.info();
            assertEquals("https://" + HOST + ":" + tls.port, client.url());
        } finally {
            moved.close();
        }
    }

    @Test
    void timeout() throws Exception {
        try (Simulator slow = Simulator.relay();
                CircuitsClient client = at(slow).https(HttpsMode.OFF).timeout(Duration.ofMillis(200)).build()) {
            slow.control("{\"delay\": 0.6}");
            DeviceConnectionException error = assertThrows(DeviceConnectionException.class, client::info);
            assertEquals("The device at " + HOST + ":" + slow.port + " didn't answer within 0.2 s.", error.getMessage());
        }
    }

    @Test
    void oneRequestAtATime() throws Exception {
        try (Simulator relay = Simulator.relay();
                CircuitsClient client = at(relay).https(HttpsMode.OFF).build()) {
            relay.control("{\"delay\": 0.03}");
            ExecutorService pool = Executors.newFixedThreadPool(6);
            try {
                List<Future<EventCursor>> answers = new ArrayList<>();
                for (int i = 0; i < 6; i++) {
                    answers.add(pool.submit(client::readEventCursor));
                }
                for (Future<EventCursor> answer : answers) {
                    assertTrue(answer.get().system() >= 2);
                }
            } finally {
                pool.shutdownNow();
            }
            assertEquals(1, relay.state().get("max_in_flight").getAsInt());
        }
    }

    @Test
    void aClosedClientRefusesRequests() throws Exception {
        CircuitsClient client = at(plain).https(HttpsMode.OFF).build();
        client.close();
        assertThrows(IllegalStateException.class, client::info);
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
        "192.168.1.50|  |192.168.1.50|0",
        "192.168.1.50:8080|  |192.168.1.50|8080",
        "https://10.0.0.2|https|10.0.0.2|0",
        "HTTP://device.local:81/|http|device.local|81",
        "[fe80::1]:443|  |fe80::1|443",
        "fe80::1|  |fe80::1|0",
        "'  10.0.0.3  '|  |10.0.0.3|0",
    })
    void addresses(String address, String scheme, String host, int port) {
        assertEquals(new Address(scheme, host, port), Address.parse(address));
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "10.0.0.2:0", "10.0.0.2:http", "http://10.0.0.2/api", "[fe80::1", "[fe80::1]x", ":80",
        "10.0.0.2:65536", "user@10.0.0.2"})
    void badAddresses(String address) {
        assertThrows(IllegalArgumentException.class, () -> Address.parse(address));
    }

    @Test
    void settingsThatDisagree() {
        assertThrows(IllegalArgumentException.class, () -> CircuitsClient.builder("https://10.0.0.2").https(HttpsMode.OFF).build());
        assertThrows(IllegalArgumentException.class, () -> CircuitsClient.builder("http://10.0.0.2").https(HttpsMode.ON).build());
        assertThrows(IllegalArgumentException.class, () -> CircuitsClient.builder("10.0.0.2:80").port(81).build());
        assertThrows(IllegalArgumentException.class, () -> CircuitsClient.builder("10.0.0.2").port(0));
        assertThrows(IllegalArgumentException.class, () -> CircuitsClient.builder("10.0.0.2").timeout(Duration.ZERO));
        assertThrows(IllegalArgumentException.class, () -> CircuitsClient.builder("10.0.0.2").commandTimeout(Duration.ofSeconds(-1)));
        assertThrows(IllegalArgumentException.class, () -> CircuitsClient.builder("bad host name").build());
        try (CircuitsClient client = CircuitsClient.builder("https://10.0.0.2").build()) {
            assertEquals("https://10.0.0.2:443", client.url());
        }
        try (CircuitsClient client = CircuitsClient.builder("10.0.0.2").https(HttpsMode.OFF).build()) {
            assertEquals("http://10.0.0.2:80", client.url());
            assertEquals("CircuitsClient(http://10.0.0.2:80)", client.toString());
        }
        try (CircuitsClient client = CircuitsClient.builder("fe80::1").port(8443).build()) {
            assertEquals("[fe80::1]:8443", client.url());
        }
        try (CircuitsClient client = CircuitsClient.builder("10.0.0.2:80").port(80).passcode("12345678").build()) {
            assertFalse(client.toString().contains("12345678"));
        }
    }
}
