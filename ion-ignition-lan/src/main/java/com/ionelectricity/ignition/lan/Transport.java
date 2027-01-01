package com.ionelectricity.ignition.lan;

import com.google.gson.JsonElement;
import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.math.BigDecimal;
import java.net.ConnectException;
import java.net.NoRouteToHostException;
import java.net.URI;
import java.net.UnknownHostException;
import java.net.http.HttpClient;
import java.net.http.HttpConnectTimeoutException;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.ByteBuffer;
import java.nio.channels.ClosedChannelException;
import java.nio.channels.UnresolvedAddressException;
import java.security.cert.CertPathValidatorException;
import java.security.cert.CertificateException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Flow;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.locks.ReentrantLock;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLException;
import javax.net.ssl.SSLHandshakeException;
import javax.net.ssl.SSLParameters;

/**
 * HTTP or HTTPS to one relay, as ion-lan's {@code _transport.py} does it: it finds out whether the
 * relay uses HTTPS, adds the passcode, sends one request at a time, asks again when the relay is
 * busy, starting or drops a connection it had kept open, and turns every failure into one of this
 * client's exceptions.
 */
final class Transport implements AutoCloseable {
    // The jar's version, from its manifest; "dev" when the classes don't come from the jar (tests).
    static final String USER_AGENT = "ion-ignition-lan/" + Optional.ofNullable(
            Transport.class.getPackage().getImplementationVersion()).orElse("dev");
    // The relay's answers are a few kilobytes; a device that sends more than this isn't one.
    static final int MAX_ANSWER = 1 << 20;
    // How much longer than the timeout an attempt may take as a whole, so that the JDK's own
    // connect and header timeouts, which say more, come first.
    private static final Duration SLACK = Duration.ofMillis(500);

    /** Why a request failed, in one word the transport acts on. */
    enum Kind { CONNECT_TIMEOUT, TIMEOUT, UNTRUSTED, NOT_TLS, CERT_REQUIRED, CERT_REFUSED, TLS, DNS, REFUSED, UNREACHABLE, CLOSED, OTHER }

    // The alerts a relay sends when it refuses the client certificate it got.
    private static final Set<String> CERT_REFUSED = Set.of(
            "unknown_ca", "access_denied", "bad_certificate", "certificate_unknown", "certificate_expired",
            "certificate_revoked", "unsupported_certificate");
    private static final String ALERT = "Received fatal alert: ";

    private final String host;
    private final HttpsMode https;
    private final String passcode;
    private final boolean clientCertificate;
    private final Duration timeout;
    private final HttpClient http;
    private final Tls.Handshake handshake;
    private final boolean httpsForCertificates; // AUTO became ON because certificates were given
    private final ReentrantLock lock = new ReentrantLock();
    private volatile boolean closed;
    private volatile CompletableFuture<HttpResponse<byte[]>> inFlight; // for close()

    /** Where requests go: "https" or "http", and the port. */
    private record Endpoint(String scheme, int port) {}

    // What the first request found out (with AUTO), or what the settings say; null until known.
    // Written under the lock, read without it, so that url() never waits for a request.
    private volatile Endpoint endpoint;

    // The ports AUTO tries: HTTPS on 443 (or the port given), then plain HTTP on 80 (or that port).
    int tlsPort;
    int plainPort;
    int busyRetries = 3;
    Duration busyDelay = Duration.ofMillis(250);
    Duration notReadyDelay = Duration.ofMillis(500); // 0.5, 1 and 2 s: a relay takes seconds to start

    Transport(String host, int port, HttpsMode https, boolean httpsForCertificates, String passcode, SSLContext ssl,
            Tls.Handshake handshake, boolean clientCertificate, Duration timeout) {
        this.host = host;
        this.handshake = handshake;
        this.https = https;
        this.httpsForCertificates = httpsForCertificates;
        this.passcode = passcode;
        this.clientCertificate = clientCertificate;
        this.timeout = timeout;
        this.tlsPort = port != 0 ? port : 443;
        this.plainPort = port != 0 ? port : 80;
        if (https == HttpsMode.ON) {
            this.endpoint = new Endpoint("https", tlsPort);
        } else if (https == HttpsMode.OFF) {
            this.endpoint = new Endpoint("http", plainPort);
        }
        SSLParameters parameters = new SSLParameters();
        parameters.setProtocols(new String[] {"TLSv1.3", "TLSv1.2"});
        this.http = HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1)
                .followRedirects(HttpClient.Redirect.NEVER)
                .proxy(HttpClient.Builder.NO_PROXY) // never send LAN traffic to the gateway's proxy
                .connectTimeout(timeout)
                .sslContext(ssl)
                .sslParameters(parameters)
                .build();
    }

    String host() {
        return host;
    }

    /** The relay's base URL; only its address while the scheme is unknown. */
    String url() {
        Endpoint known = endpoint;
        String address = Address.urlHost(host);
        if (known == null) {
            return tlsPort != 443 ? address + ":" + tlsPort : address;
        }
        return known.scheme() + "://" + address + ":" + known.port();
    }

    /** Closes the client: a request under way is cancelled, and later ones throw IllegalStateException. */
    @Override
    public void close() {
        closed = true;
        CompletableFuture<HttpResponse<byte[]>> pending = inFlight;
        if (pending != null) {
            pending.cancel(true); // the JDK aborts the exchange
        }
        if (http instanceof AutoCloseable closeable) { // Java 21 and newer
            try {
                closeable.close();
            } catch (Exception e) {
                // closing is best effort
            }
        }
    }

    /**
     * Sends one request and returns the JSON value the relay answered. A busy relay, and a relay
     * that is still starting, are asked again a few times, with growing pauses.
     */
    JsonElement request(Wire.Request request) throws InterruptedException {
        lock.lockInterruptibly();
        try {
            if (closed) {
                throw new IllegalStateException("This client is closed.");
            }
            int attempt = 0;
            while (true) {
                HttpResponse<byte[]> response = send(request);
                Duration delay;
                try {
                    return parse(response, request.path());
                } catch (DeviceNotReadyException e) { // the relay is starting: its relay routes answer 503 for a while
                    if (attempt >= busyRetries) {
                        throw new DeviceNotReadyException("The relay was still starting after " + (attempt + 1)
                                + " tries: it hasn't read its relays since it powered up. Try again in a few seconds.");
                    }
                    delay = notReadyDelay.multipliedBy(1L << attempt);
                } catch (DeviceBusyException e) {
                    if (attempt >= busyRetries) {
                        throw new DeviceBusyException("The device was still busy after " + (attempt + 1) + " tries.");
                    }
                    delay = busyDelay.multipliedBy(1L << attempt);
                }
                Thread.sleep(delay.toMillis());
                attempt++;
            }
        } finally {
            lock.unlock();
        }
    }

    private JsonElement parse(HttpResponse<byte[]> response, String path) {
        if (response.statusCode() == 401) {
            if (passcode != null) {
                throw new AuthenticationException("The device refused the passcode.");
            }
            throw new AuthenticationException("The device requires a passcode (8 digits), and none was given.");
        }
        return Decode.parseAnswer(response.statusCode(), response.body(), path);
    }

    private HttpResponse<byte[]> send(Wire.Request request) throws InterruptedException {
        for (int attempt = 1; ; attempt++) {
            try {
                return once(request);
            } catch (Failure failure) {
                if (failure.kind == Kind.CLOSED && !failure.connecting && attempt == 1) {
                    continue; // the relay closed a connection it had kept open: try on a new one
                }
                if (failure.kind == Kind.REFUSED && https == HttpsMode.AUTO) {
                    endpoint = null; // look for HTTPS again on the next request
                }
                throw error(failure);
            }
        }
    }

    private HttpResponse<byte[]> once(Wire.Request request) throws Failure, InterruptedException {
        Endpoint known = endpoint;
        if (known != null) {
            return attempt(known.scheme(), known.port(), request);
        }
        Failure earlier;
        try {
            HttpResponse<byte[]> response = attempt("https", tlsPort, request);
            endpoint = new Endpoint("https", tlsPort);
            return response;
        } catch (Failure failure) {
            if (!failure.noTlsServer()) {
                throw failure;
            }
            earlier = failure;
        }
        try {
            HttpResponse<byte[]> response = attempt("http", plainPort, request);
            endpoint = new Endpoint("http", plainPort);
            return response;
        } catch (Failure failure) {
            failure.earlier = earlier;
            throw failure;
        }
    }

    private HttpResponse<byte[]> attempt(String scheme, int port, Wire.Request request)
            throws Failure, InterruptedException {
        URI uri = URI.create(scheme + "://" + Address.urlHost(host) + ":" + port + request.path());
        HttpRequest.Builder builder = HttpRequest.newBuilder(uri)
                .timeout(timeout)
                .header("User-Agent", USER_AGENT)
                .header("Accept", "application/json");
        if (passcode != null) {
            builder.header("X-API-Key", passcode);
        }
        if (request.body() != null) {
            builder.header("Content-Type", "application/json")
                    .method(request.method(), HttpRequest.BodyPublishers.ofString(request.body()));
        } else {
            builder.method(request.method(), HttpRequest.BodyPublishers.noBody());
        }
        if (closed) {
            throw new IllegalStateException("This client is closed.");
        }
        handshake.reset();
        // The JDK's request timeout ends when the headers arrive, so the whole attempt, the answer's
        // body included, gets a deadline of its own: a relay that stalls mid-answer can't hold the client.
        CompletableFuture<HttpResponse<byte[]>> future = http.sendAsync(builder.build(), info -> new Limited());
        inFlight = future;
        if (closed) {
            future.cancel(true); // close() came between the check above and now
        }
        try {
            return future.get(timeout.plus(SLACK).toNanos(), TimeUnit.NANOSECONDS);
        } catch (TimeoutException e) {
            future.cancel(true);
            throw new Failure(new HttpTimeoutException("the answer didn't arrive in time"), scheme, port, handshake,
                    clientCertificate);
        } catch (InterruptedException e) {
            future.cancel(true);
            throw e;
        } catch (CancellationException e) {
            throw new IllegalStateException("This client was closed while a request was under way.");
        } catch (ExecutionException e) {
            Throwable cause = e.getCause();
            if (causes(cause).stream().anyMatch(t -> t instanceof TooLarge)) {
                throw new DeviceException("The device's answer to " + request.path() + " is larger than "
                        + MAX_ANSWER / 1024 + " KiB: it isn't an iON Circuits relay's.");
            }
            if (cause instanceof IOException io) {
                throw new Failure(io, scheme, port, handshake, clientCertificate);
            }
            if (cause instanceof RuntimeException runtime) {
                throw runtime;
            }
            if (cause instanceof Error error) {
                throw error;
            }
            throw new Failure(new IOException(cause), scheme, port, handshake, clientCertificate);
        } finally {
            inFlight = null;
        }
    }

    /** An answer larger than MAX_ANSWER. */
    private static final class TooLarge extends IOException {
        private static final long serialVersionUID = 1L;

        TooLarge() {
            super("the answer is too large");
        }
    }

    /** The answer's body as bytes, up to MAX_ANSWER. */
    private static final class Limited implements HttpResponse.BodySubscriber<byte[]> {
        private final CompletableFuture<byte[]> body = new CompletableFuture<>();
        private final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        private Flow.Subscription subscription;

        @Override
        public CompletionStage<byte[]> getBody() {
            return body;
        }

        @Override
        public void onSubscribe(Flow.Subscription subscription) {
            this.subscription = subscription;
            subscription.request(Long.MAX_VALUE);
        }

        @Override
        public void onNext(List<ByteBuffer> items) {
            for (ByteBuffer item : items) {
                if (body.isDone()) {
                    return;
                }
                if (bytes.size() + item.remaining() > MAX_ANSWER) {
                    subscription.cancel();
                    body.completeExceptionally(new TooLarge());
                    return;
                }
                byte[] chunk = new byte[item.remaining()];
                item.get(chunk);
                bytes.writeBytes(chunk);
            }
        }

        @Override
        public void onError(Throwable error) {
            body.completeExceptionally(error);
        }

        @Override
        public void onComplete() {
            body.complete(bytes.toByteArray());
        }
    }

    /** A failed attempt, before it becomes one of this client's exceptions. */
    static final class Failure extends Exception {
        private static final long serialVersionUID = 1L;
        final transient IOException cause;
        final String scheme;
        final int port;
        final Kind kind;
        final boolean connecting; // failed while connecting or in the TLS handshake: the request never got there
        final String detail;
        Failure earlier; // the HTTPS attempt, when plain HTTP was tried after it

        Failure(IOException cause, String scheme, int port, Tls.Handshake handshake, boolean clientCertificate) {
            super(cause.toString(), cause);
            this.cause = cause;
            this.scheme = scheme;
            this.port = port;
            this.connecting = connecting(cause);
            Kind kind = classify(cause);
            String detail = Transport.detail(cause);
            if (kind == Kind.CLOSED && connecting && handshake.serverCertificate) {
                // The relay speaks TLS, and hung up during the handshake: JSSE missed its alert, which
                // came while it was still writing. What the relay had asked for tells why.
                detail = "it closed the connection during the TLS handshake";
                kind = !handshake.certificateRequested ? Kind.TLS
                        : clientCertificate ? Kind.CERT_REFUSED : Kind.CERT_REQUIRED;
            } else if (kind == Kind.TLS && handshake.certificateRequested && !clientCertificate
                    && detail.equals("handshake failure")) {
                kind = Kind.CERT_REQUIRED; // a TLS 1.2 relay's word for a client certificate it didn't get
            }
            this.kind = kind;
            this.detail = detail;
        }

        /** True when nothing on the port speaks TLS, so plain HTTP is worth a try. */
        boolean noTlsServer() {
            return kind == Kind.REFUSED || kind == Kind.NOT_TLS || (kind == Kind.CLOSED && connecting);
        }
    }

    /** The exception, then what caused it, and so on. */
    static List<Throwable> causes(Throwable error) {
        List<Throwable> found = new ArrayList<>();
        Set<Throwable> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        for (Throwable t = error; t != null && seen.add(t) && found.size() < 32; t = t.getCause()) {
            found.add(t);
        }
        return found;
    }

    private static String message(Throwable t) {
        return t.getMessage() == null ? "" : t.getMessage();
    }

    /** The alert a TLS failure reports, such as "unknown_ca", or null. */
    private static String alert(List<Throwable> chain) {
        for (Throwable t : chain) {
            String text = message(t);
            int at = text.indexOf(ALERT);
            if (t instanceof SSLException && at >= 0) {
                return text.substring(at + ALERT.length()).strip().toLowerCase(Locale.ROOT);
            }
        }
        return null;
    }

    static Kind classify(IOException error) {
        List<Throwable> chain = causes(error);
        if (error instanceof HttpConnectTimeoutException) {
            return Kind.CONNECT_TIMEOUT;
        }
        if (error instanceof HttpTimeoutException) {
            return Kind.TIMEOUT;
        }
        for (Throwable t : chain) {
            if (t instanceof CertificateException || t instanceof CertPathValidatorException) {
                return Kind.UNTRUSTED; // this client's trust manager refused the relay's certificate
            }
        }
        String alert = alert(chain);
        if ("certificate_required".equals(alert)) {
            return Kind.CERT_REQUIRED;
        }
        if (alert != null && CERT_REFUSED.contains(alert)) {
            return Kind.CERT_REFUSED;
        }
        for (Throwable t : chain) {
            if (t instanceof SSLException) {
                String text = message(t).toLowerCase(Locale.ROOT);
                if (text.contains("unrecognized ssl message") || text.contains("plaintext connection")) {
                    return Kind.NOT_TLS; // the port answered, but not in TLS
                }
                if (alert == null && (text.contains("remote host terminated the handshake")
                        || text.contains("closed connection during handshake") || closedCause(t))) {
                    return Kind.CLOSED;
                }
                return Kind.TLS;
            }
        }
        for (Throwable t : chain) {
            String text = message(t).toLowerCase(Locale.ROOT);
            if (t instanceof UnresolvedAddressException || t instanceof UnknownHostException) {
                return Kind.DNS;
            }
            if (t instanceof NoRouteToHostException || text.contains("network is unreachable")
                    || text.contains("host is down") || text.contains("no route to host")
                    || text.contains("cannot assign requested address")) {
                return Kind.UNREACHABLE;
            }
        }
        for (Throwable t : chain) {
            if (t instanceof ConnectException) {
                return Kind.REFUSED; // the JDK reports a refused connection as a ConnectException, at times with no message
            }
        }
        for (Throwable t : chain) {
            if (closed(t)) {
                return Kind.CLOSED;
            }
        }
        return Kind.OTHER;
    }

    /** A connection the other side closed or reset. */
    private static boolean closed(Throwable t) {
        String text = message(t).toLowerCase(Locale.ROOT);
        return t instanceof EOFException || t instanceof ClosedChannelException
                || text.contains("connection reset") || text.contains("broken pipe")
                || text.contains("header parser received no bytes") || text.contains("connection closed");
    }

    private static boolean closedCause(Throwable t) {
        for (Throwable cause = t.getCause(); cause != null && cause != t; cause = cause.getCause()) {
            if (closed(cause)) {
                return true;
            }
        }
        return false;
    }

    private static boolean connecting(IOException error) {
        for (Throwable t : causes(error)) {
            if (t instanceof ConnectException || t instanceof SSLHandshakeException
                    || t instanceof HttpConnectTimeoutException || t instanceof UnresolvedAddressException) {
                return true;
            }
        }
        return false;
    }

    /** The most telling part of a failure, for messages. */
    static String detail(IOException error) {
        List<Throwable> chain = causes(error);
        for (Throwable t : chain) {
            if (t instanceof CertificateException || t instanceof CertPathValidatorException) {
                return message(chain.get(chain.size() - 1)).isEmpty() ? message(t) : message(chain.get(chain.size() - 1));
            }
        }
        String alert = alert(chain);
        if (alert != null) {
            return alert.replace('_', ' ');
        }
        for (int i = chain.size() - 1; i >= 0; i--) {
            if (!message(chain.get(i)).isEmpty()) {
                return message(chain.get(i));
            }
        }
        return error.getClass().getSimpleName();
    }

    /** Seconds as ion-lan writes them: 0.5, 10. */
    static String seconds(Duration duration) {
        return BigDecimal.valueOf(duration.toMillis(), 3).stripTrailingZeros().toPlainString();
    }

    private IonLanException error(Failure failure) {
        Kind kind = failure.kind;
        String detail = failure.detail;
        String address = Address.urlHost(host);
        String where = address + ":" + failure.port;
        IonLanException error;
        switch (kind) {
            case UNTRUSTED:
                error = new TlsException("The device at " + where + " uses HTTPS, but its certificate isn't trusted ("
                        + detail + "). Give the CA certificate (the iON certificate authority file), or turn "
                        + "verify off to skip the check, on a test bench only.");
                break;
            case NOT_TLS:
                error = new TlsException("The device at " + where + " doesn't use HTTPS. " + (httpsForCertificates
                        ? "With a CA certificate or a client certificate, auto means HTTPS only: remove them, or set "
                                + "HTTPS to off."
                        : "Set HTTPS to off or auto."));
                break;
            case CERT_REQUIRED:
                error = new AuthenticationException("The device at " + where
                        + " requires a client certificate: give a client certificate and its key.");
                break;
            case CERT_REFUSED:
                error = new AuthenticationException("The device at " + where + " refused the client certificate ("
                        + detail + ").");
                break;
            case TLS:
                if (!clientCertificate && detail.contains("handshake failure")) {
                    // What a TLS 1.2 server says when it requires a client certificate and got none.
                    error = new AuthenticationException("The device at " + where + " refused the TLS handshake ("
                            + detail + "). It probably requires a client certificate: give a client certificate "
                            + "and its key.");
                } else {
                    error = new TlsException("The HTTPS connection to " + where + " failed (" + detail + ").");
                }
                break;
            case REFUSED:
                Failure earlier = failure.earlier;
                if (earlier != null && earlier.kind == Kind.REFUSED) {
                    error = new DeviceConnectionException(address + " refused connections on port " + earlier.port
                            + " (HTTPS) and port " + failure.port + " (HTTP). Check the address, and that the device is on.");
                } else {
                    error = new DeviceConnectionException(where + " refused the connection: nothing listens on that port.");
                }
                break;
            case DNS:
                error = new DeviceConnectionException("Can't find " + host + ": the name doesn't resolve. Use the "
                        + "device's IP address; .local names don't work on every network.");
                break;
            case UNREACHABLE:
                error = new DeviceConnectionException("Can't reach " + address + " (" + detail
                        + "). Is this computer on its network?");
                break;
            case CONNECT_TIMEOUT:
                error = new DeviceConnectionException("Connecting to " + where + " timed out. Check the address and the power.");
                break;
            case TIMEOUT:
                error = new DeviceConnectionException("The device at " + where + " didn't answer within "
                        + seconds(timeout) + " s.");
                break;
            case CLOSED:
                String hint = "";
                if (failure.scheme.equals("https")) { // TLS 1.3 refuses a client certificate by closing the connection
                    hint = clientCertificate
                            ? " It may have refused the client certificate."
                            : " If it requires a client certificate, give a client certificate and its key.";
                }
                error = new DeviceConnectionException("The device at " + where
                        + " closed the connection without answering." + hint);
                break;
            default:
                error = new DeviceConnectionException("The request to " + where + " failed: " + detail);
        }
        error.initCause(failure.cause);
        return error;
    }
}
