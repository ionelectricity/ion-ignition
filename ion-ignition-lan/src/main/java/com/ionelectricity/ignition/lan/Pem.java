package com.ionelectricity.ignition.lan;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.PrivateKey;
import java.security.SecureRandom;
import java.security.Signature;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.security.spec.PKCS8EncodedKeySpec;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * PEM certificates and private keys, without a library: what OpenSSL writes. Keys may be PKCS#8
 * ("PRIVATE KEY"), PKCS#1 RSA ("RSA PRIVATE KEY") or SEC1 EC ("EC PRIVATE KEY"), unencrypted.
 */
final class Pem {
    private Pem() {}

    /** Why a certificate or key can't be used, in words for the person who chose the file. */
    static final class Problem extends Exception {
        private static final long serialVersionUID = 1L;

        Problem(String message) {
            super(message);
        }
    }

    private record Block(String label, boolean encrypted, byte[] der) {}

    private static final Pattern BLOCK =
            Pattern.compile("-----BEGIN ([A-Z0-9 ]+)-----(.*?)-----END \\1-----", Pattern.DOTALL);
    private static final String CONVERT =
            "Convert it to an unencrypted PKCS#8 key with: openssl pkcs8 -topk8 -nocrypt -in KEY -out KEY.pk8.";
    // DER: rsaEncryption (1.2.840.113549.1.1.1) and id-ecPublicKey (1.2.840.10045.2.1).
    private static final byte[] RSA_OID = {0x06, 0x09, 0x2A, (byte) 0x86, 0x48, (byte) 0x86, (byte) 0xF7, 0x0D, 0x01, 0x01, 0x01};
    private static final byte[] EC_OID = {0x06, 0x07, 0x2A, (byte) 0x86, 0x48, (byte) 0xCE, 0x3D, 0x02, 0x01};
    private static final String[] KEY_ALGORITHMS = {"RSA", "EC", "EdDSA", "RSASSA-PSS", "DSA"};

    private static List<Block> blocks(String text) throws Problem {
        List<Block> found = new ArrayList<>();
        Matcher matcher = BLOCK.matcher(text);
        while (matcher.find()) {
            String label = matcher.group(1);
            StringBuilder base64 = new StringBuilder();
            boolean encrypted = false;
            for (String line : matcher.group(2).split("\r?\n|\r")) {
                if (line.contains(":")) { // an RFC 1421 header, such as Proc-Type: 4,ENCRYPTED
                    encrypted |= line.startsWith("Proc-Type:") && line.contains("ENCRYPTED");
                    continue;
                }
                base64.append(line.strip());
            }
            try {
                found.add(new Block(label, encrypted, Base64.getDecoder().decode(base64.toString())));
            } catch (IllegalArgumentException e) {
                throw new Problem("its " + label + " block isn't valid base64");
            }
        }
        return found;
    }

    /** The certificates in PEM text, in the order they come. */
    static List<X509Certificate> certificates(String text) throws Problem {
        List<X509Certificate> found = new ArrayList<>();
        try {
            CertificateFactory factory = CertificateFactory.getInstance("X.509");
            for (Block block : blocks(text)) {
                if (block.label().equals("CERTIFICATE")) {
                    found.add((X509Certificate) factory.generateCertificate(new ByteArrayInputStream(block.der())));
                }
            }
        } catch (GeneralSecurityException e) {
            throw new Problem("a certificate in it can't be read (" + e.getMessage() + ")");
        }
        if (found.isEmpty()) {
            throw new Problem("it holds no PEM certificate (-----BEGIN CERTIFICATE-----)");
        }
        return found;
    }

    /** True when the PEM text has a private key block of any kind. */
    static boolean hasPrivateKey(String text) {
        Matcher matcher = BLOCK.matcher(text);
        while (matcher.find()) {
            if (matcher.group(1).endsWith("PRIVATE KEY")) {
                return true;
            }
        }
        return false;
    }

    /** The private key in PEM text. */
    static PrivateKey privateKey(String text) throws Problem {
        for (Block block : blocks(text)) {
            String label = block.label();
            if (!label.endsWith("PRIVATE KEY")) {
                continue; // a certificate in the same file, or EC PARAMETERS before an EC key
            }
            if (block.encrypted() || label.equals("ENCRYPTED PRIVATE KEY")) {
                throw new Problem("its private key is encrypted, and this client takes no password. " + CONVERT);
            }
            switch (label) {
                case "PRIVATE KEY":
                    return pkcs8(block.der());
                case "RSA PRIVATE KEY":
                    return pkcs8(sequence(integer0(), sequence(RSA_OID, new byte[] {0x05, 0x00}), octets(block.der())));
                case "EC PRIVATE KEY":
                    return pkcs8(sequence(integer0(), sequence(EC_OID, curve(block.der())), octets(block.der())));
                default:
                    throw new Problem("its key is a " + label + ", which this client can't read. " + CONVERT);
            }
        }
        throw new Problem("it holds no PEM private key (-----BEGIN PRIVATE KEY-----)");
    }

    private static PrivateKey pkcs8(byte[] der) throws Problem {
        PKCS8EncodedKeySpec spec = new PKCS8EncodedKeySpec(der);
        for (String algorithm : KEY_ALGORITHMS) {
            try {
                return KeyFactory.getInstance(algorithm).generatePrivate(spec);
            } catch (GeneralSecurityException e) {
                // not this algorithm: try the next
            }
        }
        throw new Problem("its private key can't be read: it isn't an RSA, EC, EdDSA or DSA key in PKCS#8. " + CONVERT);
    }

    /** Whether a private key belongs to a certificate: what it signs, the certificate's key verifies. */
    static boolean matches(PrivateKey key, X509Certificate certificate) {
        String algorithm = switch (key.getAlgorithm()) {
            case "RSA" -> "SHA256withRSA";
            case "EC" -> "SHA256withECDSA";
            case "EdDSA", "Ed25519", "Ed448" -> "EdDSA";
            case "DSA" -> "SHA256withDSA";
            default -> null; // RSASSA-PSS needs parameters; the TLS handshake will tell
        };
        if (algorithm == null) {
            return true;
        }
        try {
            byte[] message = new byte[32];
            new SecureRandom().nextBytes(message);
            Signature signer = Signature.getInstance(algorithm);
            signer.initSign(key);
            signer.update(message);
            byte[] signature = signer.sign();
            Signature verifier = Signature.getInstance(algorithm);
            verifier.initVerify(certificate.getPublicKey());
            verifier.update(message);
            return verifier.verify(signature);
        } catch (GeneralSecurityException e) {
            return false; // a key of another type than the certificate's
        }
    }

    // A little DER, enough to wrap PKCS#1 and SEC1 keys in PKCS#8.

    /** The named curve of a SEC1 ECPrivateKey: its [0] parameters, an OID. */
    private static byte[] curve(byte[] sec1) throws Problem {
        int[] at = {0};
        byte[] key = element(sec1, at, 0x30); // ECPrivateKey ::= SEQUENCE
        int[] inner = {0};
        element(key, inner, 0x02); // version
        element(key, inner, 0x04); // privateKey
        while (inner[0] < key.length) {
            int tag = key[inner[0]] & 0xFF;
            byte[] value = element(key, inner, tag);
            if (tag == 0xA0) { // parameters [0]: a named curve's OID
                if (value.length > 0 && value[0] == 0x06) {
                    return value;
                }
                break;
            }
        }
        throw new Problem("its EC private key doesn't name its curve. " + CONVERT);
    }

    /** The content of the DER element with this tag at at[0], moving at[0] past it. */
    private static byte[] element(byte[] der, int[] at, int tag) throws Problem {
        int i = at[0];
        if (i + 2 > der.length || (der[i] & 0xFF) != tag) {
            throw new Problem("its private key isn't valid DER");
        }
        int length = der[i + 1] & 0xFF;
        i += 2;
        if (length > 0x80) {
            int bytes = length - 0x80;
            if (bytes > 3 || i + bytes > der.length) {
                throw new Problem("its private key isn't valid DER");
            }
            length = 0;
            for (int n = 0; n < bytes; n++) {
                length = length << 8 | der[i++] & 0xFF;
            }
        } else if (length == 0x80) {
            throw new Problem("its private key isn't valid DER");
        }
        if (i + length > der.length) {
            throw new Problem("its private key isn't valid DER");
        }
        byte[] value = new byte[length];
        System.arraycopy(der, i, value, 0, length);
        at[0] = i + length;
        return value;
    }

    private static byte[] integer0() {
        return new byte[] {0x02, 0x01, 0x00};
    }

    private static byte[] octets(byte[] content) {
        return tagged(0x04, content);
    }

    private static byte[] sequence(byte[]... items) {
        ByteArrayOutputStream content = new ByteArrayOutputStream();
        for (byte[] item : items) {
            content.writeBytes(item);
        }
        return tagged(0x30, content.toByteArray());
    }

    private static byte[] tagged(int tag, byte[] content) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(tag);
        int length = content.length;
        if (length < 0x80) {
            out.write(length);
        } else if (length < 0x100) {
            out.write(0x81);
            out.write(length);
        } else if (length < 0x10000) {
            out.write(0x82);
            out.write(length >> 8);
            out.write(length & 0xFF);
        } else {
            out.write(0x83);
            out.write(length >> 16);
            out.write(length >> 8 & 0xFF);
            out.write(length & 0xFF);
        }
        out.writeBytes(content);
        return out.toByteArray();
    }

    /** PEM text from bytes read from a file: ASCII, as PEM is. */
    static String text(byte[] data) {
        return new String(data, StandardCharsets.US_ASCII);
    }
}
