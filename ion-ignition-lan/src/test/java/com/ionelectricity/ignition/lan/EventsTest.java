package com.ionelectricity.ignition.lan;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.sun.net.httpserver.HttpServer;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/** readEvents() against the simulator, as ion-lan's test_relay_streams.py tests events(). */
class EventsTest {

    private static CircuitsClient connect(Simulator simulator) {
        CircuitsClient client = ClientTest.connect(simulator);
        client.modeChangeGap = Duration.ofMillis(100);
        client.recordRetryDelay = Duration.ofMillis(10);
        return client;
    }

    private static List<String> where(List<RelayEvent> events) {
        return events.stream().map(e -> e.log() + " " + e.index()).toList();
    }

    @Test
    void eventsFromNowOn() throws Exception {
        try (Simulator simulator = Simulator.relay(); CircuitsClient relay = connect(simulator)) {
            simulator.control("{\"pq_event\": {\"channel\": 1, \"type\": \"SWELL\"}}"); // earlier: not reported
            EventCursor now = relay.readEventCursor();
            assertEquals(new EventCursor(2, 1), now); // a power-up and a clock synchronisation, and the swell
            assertEquals(List.of(), relay.readEvents(now).events());
            simulator.control("{\"pq_event\": {\"channel\": 2, \"type\": \"DIP\", \"duration\": 80, \"value\": 190.5}}");
            EventBatch batch = relay.readEvents(now);
            assertEquals(1, batch.events().size());
            PowerQualityEvent dip = assertInstanceOf(PowerQualityEvent.class, batch.events().get(0));
            assertEquals(ChannelId.CHANNEL2, dip.channel());
            assertEquals(PowerQualityKind.DIP, dip.kind());
            assertEquals(0.08, dip.duration());
            assertEquals(190.5, dip.voltage());
            assertEquals(Optional.of(new EventCursor(2, 2)), dip.cursor());
            assertEquals(new EventCursor(2, 2), batch.cursor());
            assertFalse(batch.more());
            assertEquals(List.of(), batch.warnings());
        }
    }

    @Test
    void eventsFromBothLogsInOrderAndResumable() throws Exception {
        try (Simulator simulator = Simulator.relay(); CircuitsClient relay = connect(simulator)) {
            relay.setMode(RelayMode.MANUAL_OVERRIDE, GroupId.GROUP3);
            simulator.control("{\"pq_event\": {\"channel\": 1, \"type\": \"INTERRUPT\", \"duration\": 1500, \"value\": 0.0}}");
            Thread.sleep(20);
            relay.turnOn(GroupId.GROUP3);
            Thread.sleep(20);
            simulator.control("{\"system_event\": \"TIMECHANGED\"}");
            Thread.sleep(20);
            simulator.control("{\"pq_event\": {\"channel\": 4, \"type\": \"SWELL\", \"value\": 255.0}}");

            EventBatch batch = relay.readEvents(EventCursor.OLDEST);
            List<RelayEvent> events = batch.events();
            assertEquals(6, events.size());
            List<Instant> times = events.stream().map(RelayEvent::time).toList();
            assertEquals(times.stream().sorted().toList(), times);
            assertEquals(Set.of("power_quality 0", "power_quality 1", "system 0", "system 1", "system 2", "system 3"),
                    Set.copyOf(where(events)));
            RelayChanged change = (RelayChanged) events.stream().filter(e -> e instanceof RelayChanged).findFirst().orElseThrow();
            assertEquals(List.of(new RelayChange(ChannelId.CHANNEL3, true)), change.changes());
            assertEquals(Map.of(ChannelId.CHANNEL1, true, ChannelId.CHANNEL2, true, ChannelId.CHANNEL3, false,
                    ChannelId.CHANNEL4, false), change.before());
            assertEquals(Map.of(ChannelId.CHANNEL1, true, ChannelId.CHANNEL2, true, ChannelId.CHANNEL3, true,
                    ChannelId.CHANNEL4, false), change.after());
            assertEquals(List.of(ChannelId.values()), List.copyOf(change.after().keySet()));
            JsonObject json = JsonParser.parseString(change.toJson()).getAsJsonObject();
            assertEquals(List.of("channel1", "channel2", "channel3", "channel4"), List.copyOf(json.getAsJsonObject("after").keySet()));
            assertEquals(List.of("type", "log", "index", "time", "before", "after", "changes", "cursor"), List.copyOf(json.keySet()));
            PowerQualityEvent swell = assertInstanceOf(PowerQualityEvent.class, events.get(5));
            assertEquals(ChannelId.CHANNEL4, swell.channel());
            assertEquals("channel4", JsonParser.parseString(swell.toJson()).getAsJsonObject().get("channel").getAsString());
            assertEquals(List.of(DeviceEventKind.POWER_UP, DeviceEventKind.CLOCK_SYNCHRONIZED, DeviceEventKind.CLOCK_CHANGED),
                    events.stream().filter(e -> e instanceof DeviceEvent).map(e -> ((DeviceEvent) e).kind()).toList());
            assertEquals(Optional.of(new EventCursor(4, 2)), events.get(5).cursor());
            assertEquals(new EventCursor(4, 2), batch.cursor());

            EventBatch resumed = relay.readEvents(events.get(2).cursor().orElseThrow()); // as after a restart
            assertEquals(where(events.subList(3, 6)), where(resumed.events()));
        }
    }

    @Test
    void aBatchStopsAtItsSizeAndSaysThereIsMore() throws Exception {
        try (Simulator simulator = Simulator.relay(); CircuitsClient relay = connect(simulator)) {
            EventBatch first = relay.readEvents(EventCursor.OLDEST, 1);
            assertEquals(List.of("system 0"), where(first.events()));
            assertTrue(first.more());
            assertEquals(new EventCursor(1, 0), first.cursor());
            EventBatch rest = relay.readEvents(first.cursor(), 5);
            assertEquals(List.of("system 1"), where(rest.events()));
            assertFalse(rest.more());
            assertEquals(new EventCursor(2, 0), rest.cursor());
            assertThrows(IllegalArgumentException.class, () -> relay.readEvents(EventCursor.OLDEST, 0));
        }
    }

    @Test
    void eventsResumeAfterAnOutageWithoutRepeats() throws Exception {
        try (Simulator simulator = Simulator.relay(); CircuitsClient relay = connect(simulator)) {
            EventBatch first = relay.readEvents(EventCursor.OLDEST, 1);
            simulator.control("{\"drop\": 2, \"system_event\": \"TIMECHANGED\"}"); // the next call fails
            assertThrows(DeviceConnectionException.class, () -> relay.readEvents(first.cursor()));
            EventBatch rest = relay.readEvents(first.cursor()); // the cursor from before the outage
            assertEquals(List.of("system 0", "system 1", "system 2"),
                    where(Stream.concat(first.events().stream(), rest.events().stream()).toList()));
        }
    }

    @Test
    void aRecordForAChannelTheRelayDoesNotHaveIsSkipped() throws Exception {
        try (Simulator simulator = Simulator.relay(); CircuitsClient relay = connect(simulator)) {
            // The simulator takes channels from 1 and logs them from 0, as the relay does: 5 is logged as 4.
            simulator.control("{\"pq_event\": [{\"channel\": 5, \"type\": \"DIP\"}, {\"channel\": 2, \"type\": \"SWELL\"}]}");
            EventBatch batch = relay.readEvents(new EventCursor(2, 0));
            assertEquals(List.of("power_quality 1"), where(batch.events()));
            assertEquals(ChannelId.CHANNEL2, ((PowerQualityEvent) batch.events().get(0)).channel());
            assertEquals(1, batch.warnings().size());
            String warning = batch.warnings().get(0);
            assertTrue(warning.startsWith("Skipped record 0 of the power-quality log") && warning.contains("has 4 for 'channel', not 0 to 3"),
                    warning);
        }
    }

    @Test
    void unreadableRecordsAreSkipped() throws Exception {
        try (Simulator simulator = Simulator.relay(); CircuitsClient relay = connect(simulator)) {
            simulator.control("{\"damage\": [{\"log\": \"EVENTS\", \"index\": 1}], \"system_event\": \"TIMECHANGED\"}");
            EventBatch batch = relay.readEvents(EventCursor.OLDEST);
            assertEquals(List.of("system 0", "system 2"), where(batch.events()));
            assertEquals(Optional.of(new EventCursor(3, 0)), batch.events().get(1).cursor());
            assertEquals(new EventCursor(3, 0), batch.cursor());
            assertTrue(batch.warnings().stream().anyMatch(w -> w.startsWith("Skipped record 1 of the system event log")),
                    batch.warnings().toString());
        }
    }

    @Test
    void overwrittenRecordsAreReported() throws Exception {
        try (Simulator simulator = Simulator.relay(); CircuitsClient relay = connect(simulator)) {
            relay.logSizes.put(EventLog.POWER_QUALITY, 4L); // a small log, so that it wraps around
            simulator.control("{\"log_sizes\": {\"EVEPQI\": 4}, \"pq_burst\": 10}");
            EventBatch batch = relay.readEvents(new EventCursor(2, 3));
            assertEquals(List.of(6L, 7L, 8L, 9L), batch.events().stream().map(RelayEvent::index).toList());
            assertEquals(List.of("3 records of the power-quality log were overwritten before they were read."), batch.warnings());
            assertEquals(new EventCursor(2, 10), batch.cursor());
        }
    }

    @Test
    void aCursorFromAnotherRelayStartsOver() throws Exception {
        try (Simulator simulator = Simulator.relay(); CircuitsClient relay = connect(simulator)) {
            EventBatch batch = relay.readEvents(new EventCursor(500, 0));
            assertEquals(List.of("system 0", "system 1"), where(batch.events()));
            assertEquals(1, batch.warnings().size());
            assertTrue(batch.warnings().get(0).contains("has 2 records, fewer than the cursor expects (500)"),
                    batch.warnings().get(0));
        }
    }

    @Test
    void aLogThatDoesNotAnswerIsTriedAgainNotSkipped() throws Exception {
        try (Simulator simulator = Simulator.relay(); CircuitsClient relay = connect(simulator)) {
            simulator.control("{\"unanswered\": 4}"); // more failures than one call's three tries
            DeviceBusyException error = assertThrows(DeviceBusyException.class, () -> relay.readEvents(EventCursor.OLDEST));
            assertEquals("The relay couldn't read record 0 of its system event log just now.", error.getMessage());
            EventBatch batch = relay.readEvents(EventCursor.OLDEST);
            assertEquals(List.of("system 0", "system 1"), where(batch.events())); // nothing lost
            assertEquals(List.of(), batch.warnings());
        }
    }

    /**
     * A relay that fails after some records were read: the batch keeps them, and the next call starts
     * after them. The simulator can't fail at one record on cue, so a stub relay serves three system
     * records, of which the second never answers.
     */
    @Test
    void aBatchKeepsTheEventsReadBeforeAFailure() throws Exception {
        HttpServer stub = HttpServer.create(new InetSocketAddress(Simulator.HOST, 0), 0);
        stub.createContext("/", exchange -> {
            String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            String answer;
            int status = 200;
            if (exchange.getRequestURI().getPath().equals("/api/readInfo")) {
                answer = "{\"serial_number\":\"STUB\",\"index\":[0,0,0,0,0,0,0,3,0,0,0,0,0,0,0,0]}";
            } else if (body.contains("\"index\":1")) {
                status = 500;
                answer = "{\"error\":{\"code\":\"ERROR\",\"message\":\"ERROR\"}}";
            } else {
                int index = body.contains("\"index\":0") ? 0 : 2;
                answer = "{\"logevents\":{\"index\":" + index + ",\"utc\":" + (1793383525000L + index)
                        + ",\"type\":\"POWERUP\",\"state\":0,\"newvalue\":\"\",\"oldvalue\":\"\"}}";
            }
            byte[] data = answer.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(status, data.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(data);
            }
        });
        stub.start();
        try (CircuitsClient relay = CircuitsClient.builder(Simulator.HOST).port(stub.getAddress().getPort())
                .https(HttpsMode.OFF).build()) {
            relay.recordRetryDelay = Duration.ofMillis(10);
            EventBatch batch = relay.readEvents(EventCursor.OLDEST);
            assertEquals(List.of("system 0"), where(batch.events()));
            assertEquals(new EventCursor(1, 0), batch.cursor());
            assertFalse(batch.more());
            assertEquals(List.of("Stopped after 1 event: The relay couldn't read record 1 of its system event log just now."),
                    batch.warnings());
            assertThrows(DeviceBusyException.class, () -> relay.readEvents(batch.cursor()));
        } finally {
            stub.stop(0);
        }
    }

    @Test
    void cursorsAndTheirJson() {
        assertThrows(IllegalArgumentException.class, () -> new EventCursor(-1, 0));
        assertEquals("{\"system\":12,\"power_quality\":3}", new EventCursor(12, 3).toJson());
        assertEquals(12, new EventCursor(12, 3).get(EventLog.SYSTEM));
        assertEquals(3, new EventCursor(12, 3).get(EventLog.POWER_QUALITY));
        assertEquals(Set.of("system", "power_quality"),
                Arrays.stream(EventLog.values()).map(EventLog::id).collect(Collectors.toSet()));
    }
}
