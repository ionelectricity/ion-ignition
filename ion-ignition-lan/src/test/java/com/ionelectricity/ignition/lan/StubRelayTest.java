package com.ionelectricity.ignition.lan;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.OutputStream;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

/**
 * The client against a stub relay, for answers the simulator can't give on cue: a relay that stalls
 * in the middle of an answer, answers too large or too deep to be a relay's, and the event logs'
 * order when two records have the same time. No simulator needed.
 */
class StubRelayTest {
    private static final String INFO_PAGE = "{\"serial_number\":\"STUB\",\"index\":[0,0,0,0,0,0,%d,%d,0,0,0,0,0,0,0,0]}";

    /** Sends the headers and a few bytes of a longer answer, then nothing for 20 seconds. */
    private static StubRelay stalling() throws Exception {
        return new StubRelay((exchange, path, body) -> {
            exchange.sendResponseHeaders(200, 1000);
            OutputStream out = exchange.getResponseBody();
            out.write("{\"index\":".getBytes());
            out.flush();
            Thread.sleep(20_000);
        });
    }

    @Test
    void aRelayThatStallsInTheMiddleOfAnAnswerTimesOut() throws Exception {
        try (StubRelay stub = stalling(); CircuitsClient relay = stub.client().timeout(Duration.ofMillis(500)).build()) {
            long started = System.nanoTime();
            DeviceConnectionException error = assertThrows(DeviceConnectionException.class, relay::readEventCursor);
            long took = System.nanoTime() - started;
            assertEquals("The device at " + Simulator.HOST + ":" + stub.port() + " didn't answer within 0.5 s.",
                    error.getMessage());
            assertTrue(took < TimeUnit.SECONDS.toNanos(3), "took " + took / 1_000_000 + " ms");
        }
    }

    @Test
    void closingTheClientCancelsARequestUnderWay() throws Exception {
        try (StubRelay stub = stalling()) {
            CircuitsClient relay = stub.client().timeout(Duration.ofSeconds(30)).build();
            CompletableFuture<EventCursor> call = CompletableFuture.supplyAsync(() -> {
                try {
                    return relay.readEventCursor();
                } catch (InterruptedException e) {
                    throw new IllegalStateException(e);
                }
            });
            Thread.sleep(300); // the request is under way, its answer stalled
            relay.close();
            ExecutionException error = assertThrows(ExecutionException.class, () -> call.get(3, TimeUnit.SECONDS));
            assertInstanceOf(IllegalStateException.class, error.getCause());
            assertThrows(IllegalStateException.class, relay::readEventCursor);
        }
    }

    @Test
    void anAnswerTooLargeForARelayIsRefused() throws Exception {
        try (StubRelay stub = new StubRelay((exchange, path, body) ->
                StubRelay.reply(exchange, 200, "{\"padding\":\"" + "x".repeat(2 << 20) + "\"}"));
                CircuitsClient relay = stub.client().build()) {
            DeviceException error = assertThrows(DeviceException.class, relay::readEventCursor);
            assertTrue(error.getMessage().contains("larger than 1024 KiB"), error.getMessage());
        }
    }

    @Test
    void jsonTooDeepForARelayIsRefused() throws Exception {
        try (StubRelay stub = new StubRelay((exchange, path, body) ->
                StubRelay.reply(exchange, 200, "[".repeat(100_000) + "]".repeat(100_000)));
                CircuitsClient relay = stub.client().build()) {
            DeviceException error = assertThrows(DeviceException.class, relay::readEventCursor);
            assertTrue(error.getMessage().contains("not valid JSON"), error.getMessage());
        }
    }

    /** Two records with the same time, one in each log: the system event comes first, as in ion-lan. */
    @Test
    void onATieTheSystemEventComesFirst() throws Exception {
        long utc = 1793383525000L;
        try (StubRelay stub = new StubRelay((exchange, path, body) -> {
            if (path.equals("/api/readInfo")) {
                StubRelay.reply(exchange, 200, String.format(INFO_PAGE, 1, 1));
            } else if (body.contains("EVEPQI")) {
                StubRelay.reply(exchange, 200, "{\"logevepqi\":{\"index\":0,\"utc\":" + utc
                        + ",\"duration\":80,\"channel\":1,\"type\":\"DIP\",\"value\":190.5,\"dvss\":3.1}}");
            } else {
                StubRelay.reply(exchange, 200, "{\"logevents\":{\"index\":0,\"utc\":" + utc
                        + ",\"type\":\"POWERUP\",\"state\":0,\"newvalue\":\"\",\"oldvalue\":\"\"}}");
            }
        }); CircuitsClient relay = stub.client().build()) {
            EventBatch batch = relay.readEvents(EventCursor.OLDEST);
            assertEquals(List.of(EventLog.SYSTEM, EventLog.POWER_QUALITY), batch.events().stream().map(RelayEvent::log).toList());
            assertEquals(new EventCursor(1, 0), batch.events().get(0).cursor().orElseThrow());
            assertEquals(new EventCursor(1, 1), batch.events().get(1).cursor().orElseThrow());
            assertFalse(batch.more());
        }
    }

    /**
     * A relay that fails after some records were read: the batch keeps them, and the next call starts
     * after them. The second of three system records never answers.
     */
    @Test
    void aBatchKeepsTheEventsReadBeforeAFailure() throws Exception {
        try (StubRelay stub = new StubRelay((exchange, path, body) -> {
            if (path.equals("/api/readInfo")) {
                StubRelay.reply(exchange, 200, String.format(INFO_PAGE, 0, 3));
            } else if (body.contains("\"index\":1")) {
                StubRelay.reply(exchange, 500, "{\"error\":{\"code\":\"ERROR\",\"message\":\"ERROR\"}}");
            } else {
                int index = body.contains("\"index\":0") ? 0 : 2;
                StubRelay.reply(exchange, 200, "{\"logevents\":{\"index\":" + index + ",\"utc\":" + (1793383525000L + index)
                        + ",\"type\":\"POWERUP\",\"state\":0,\"newvalue\":\"\",\"oldvalue\":\"\"}}");
            }
        }); CircuitsClient relay = stub.client().build()) {
            relay.recordRetryDelay = Duration.ofMillis(10);
            EventBatch batch = relay.readEvents(EventCursor.OLDEST);
            assertEquals(List.of(0L), batch.events().stream().map(RelayEvent::index).toList());
            assertEquals(new EventCursor(1, 0), batch.cursor());
            assertFalse(batch.more());
            assertEquals(List.of("Stopped after 1 event: The relay couldn't read record 1 of its system event log just now."),
                    batch.warnings());
            assertThrows(DeviceBusyException.class, () -> relay.readEvents(batch.cursor()));
        }
    }
}
