package com.ionelectricity.ignition.lan;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/**
 * A simulated device: ion-lan-simulator's {@code ion_sim.py}, run as a child process on a free
 * local port. Over plain HTTP its test routes change the simulated relay: {@link #control} posts to
 * /__sim/control, and {@link #state} reads /__sim/state.
 */
final class Simulator implements AutoCloseable {
    static final String HOST = "127.0.0.1";
    private static final Set<Process> RUNNING = ConcurrentHashMap.newKeySet();
    private static final HttpClient HTTP = HttpClient.newBuilder().proxy(HttpClient.Builder.NO_PROXY).build();

    static {
        Runtime.getRuntime().addShutdownHook(new Thread(() -> RUNNING.forEach(Process::destroyForcibly)));
    }

    private final Process process;
    private final StringBuffer errors = new StringBuffer();
    final int port;
    final boolean tls;

    private Simulator(Process process, int port, boolean tls) {
        this.process = process;
        this.port = port;
        this.tls = tls;
    }

    /** A simulated relay that refreshes its readings every 0.1 s and moves 0.2 s after a command. */
    static Simulator relay(String... options) throws IOException {
        List<String> all = new ArrayList<>(List.of("--refresh", "0.1", "--apply-delay", "0.2"));
        all.addAll(List.of(options));
        return start("relay", all);
    }

    /** ion_sim.py with these arguments after the device ("relay" or "hanblue"). */
    static Simulator start(String device, List<String> options) throws IOException {
        List<String> command = new ArrayList<>(List.of(Env.PYTHON,
                Env.simulator().resolve("simulator").resolve("ion_sim.py").toString(), device, "--host", HOST,
                "--port", "0"));
        command.addAll(options);
        Process process = new ProcessBuilder(command).start();
        RUNNING.add(process);
        StringBuffer errors = new StringBuffer();
        Thread drain = new Thread(() -> {
            try (BufferedReader err = new BufferedReader(
                    new InputStreamReader(process.getErrorStream(), StandardCharsets.UTF_8))) {
                for (String line; (line = err.readLine()) != null; ) {
                    if (errors.length() < 20_000) {
                        errors.append(line).append('\n');
                    }
                }
            } catch (IOException e) {
                // the process ended
            }
        });
        drain.setDaemon(true);
        drain.start();
        BufferedReader out = new BufferedReader(new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8));
        String line;
        try { // the simulator prints {"ready": true, "port": ...} once it listens
            line = CompletableFuture.supplyAsync(() -> {
                try {
                    return out.readLine();
                } catch (IOException e) {
                    return null;
                }
            }).get(20, TimeUnit.SECONDS);
        } catch (Exception e) {
            line = null;
        }
        if (line == null) {
            process.destroyForcibly();
            RUNNING.remove(process);
            throw new IOException("The simulator didn't start: " + command + "\n" + errors);
        }
        JsonObject ready = JsonParser.parseString(line).getAsJsonObject();
        Simulator simulator = new Simulator(process, ready.get("port").getAsInt(), options.contains("--cert"));
        simulator.errors.append(errors);
        return simulator;
    }

    /** A local port nothing listens on. */
    static int freePort() throws IOException {
        try (ServerSocket socket = new ServerSocket(0, 1, java.net.InetAddress.getByName(HOST))) {
            return socket.getLocalPort();
        }
    }

    /** Changes the simulated device: a JSON object of actions (see ion_sim.py's control() methods). */
    JsonObject control(String actions) throws IOException, InterruptedException {
        return call("POST", "/__sim/control", actions);
    }

    JsonObject state() throws IOException, InterruptedException {
        return call("GET", "/__sim/state", null);
    }

    /** The commands the relay received: method, path and body, in order. */
    List<String> commands() throws IOException, InterruptedException {
        List<String> found = new ArrayList<>();
        for (JsonElement command : state().getAsJsonArray("commands")) {
            JsonObject c = command.getAsJsonObject();
            found.add(c.get("method").getAsString() + " " + c.get("path").getAsString() + " " + c.get("body"));
        }
        return found;
    }

    /** How many of this request ("PATCH /api/relays") the device got. */
    int requests(String request) throws IOException, InterruptedException {
        JsonElement count = state().getAsJsonObject("requests").get(request);
        return count == null ? 0 : count.getAsInt();
    }

    /** A request from outside the client, as another app would send it. */
    JsonObject send(String method, String path, String body) throws IOException, InterruptedException {
        return call(method, path, body);
    }

    private JsonObject call(String method, String path, String body) throws IOException, InterruptedException {
        if (tls) {
            throw new IllegalStateException("The tests control simulators over plain HTTP only.");
        }
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create("http://" + HOST + ":" + port + path))
                .timeout(Duration.ofSeconds(10))
                .method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body));
        if (body != null) {
            request.header("Content-Type", "application/json");
        }
        HttpResponse<String> response = HTTP.send(request.build(), HttpResponse.BodyHandlers.ofString());
        return JsonParser.parseString(response.body()).getAsJsonObject();
    }

    @Override
    public void close() {
        process.destroy(); // SIGTERM: the simulator stops serving and exits
        try {
            if (!process.waitFor(5, TimeUnit.SECONDS)) {
                process.destroyForcibly();
                process.waitFor(5, TimeUnit.SECONDS);
            }
        } catch (InterruptedException e) {
            process.destroyForcibly();
            Thread.currentThread().interrupt();
        }
        RUNNING.remove(process);
    }

    String errors() {
        return errors.toString();
    }
}
