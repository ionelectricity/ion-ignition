package com.ionelectricity.ignition.lan;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * A stub relay for what the simulator can't do on cue: answers that stall, that are too large, or
 * records that fail at one index. Plain HTTP on a free local port, with the JDK's own HTTP server.
 */
final class StubRelay implements AutoCloseable {

    /** Answers one request: its path and body are given; write the answer with {@link #reply}. */
    interface Handler {
        void handle(HttpExchange exchange, String path, String body) throws IOException, InterruptedException;
    }

    private final HttpServer server;
    private final ExecutorService threads = Executors.newCachedThreadPool(run -> {
        Thread thread = new Thread(run, "stub-relay");
        thread.setDaemon(true);
        return thread;
    });

    StubRelay(Handler handler) throws IOException {
        server = HttpServer.create(new InetSocketAddress(Simulator.HOST, 0), 0);
        server.setExecutor(threads);
        server.createContext("/", exchange -> {
            String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            try {
                handler.handle(exchange, exchange.getRequestURI().getPath(), body);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } finally {
                exchange.close();
            }
        });
        server.start();
    }

    int port() {
        return server.getAddress().getPort();
    }

    CircuitsClient.Builder client() {
        return CircuitsClient.builder(Simulator.HOST).port(port()).https(HttpsMode.OFF);
    }

    static void reply(HttpExchange exchange, int status, String json) throws IOException {
        byte[] data = json.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, data.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(data);
        }
    }

    @Override
    public void close() {
        server.stop(0);
        threads.shutdownNow();
    }
}
