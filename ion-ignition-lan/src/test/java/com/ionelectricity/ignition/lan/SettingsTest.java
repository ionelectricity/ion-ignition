package com.ionelectricity.ignition.lan;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/** The builder's settings, addresses, and certificates and keys that can't be used. No simulator needed. */
class SettingsTest {
    private static final String HOST = Simulator.HOST;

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
    void aPasscodeTheHeaderCantCarryIsRefusedWithoutShowingIt() {
        for (String passcode : List.of("01234567\n", "0123 4567", "0123456\u00e9", "\t")) {
            IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                    () -> CircuitsClient.builder(HOST).passcode(passcode));
            assertFalse(error.getMessage().contains("0123"), error.getMessage());
        }
        CircuitsClient.builder(HOST).passcode("").passcode(null).passcode("01234567").build().close();
    }

    @Test
    void aClosedClientRefusesRequests() throws Exception {
        CircuitsClient client = CircuitsClient.builder(HOST).https(HttpsMode.OFF).build();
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
