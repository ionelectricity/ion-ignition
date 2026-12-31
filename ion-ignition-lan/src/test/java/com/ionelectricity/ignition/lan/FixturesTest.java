package com.ionelectricity.ignition.lan;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import java.util.function.Function;
import java.util.stream.Stream;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;
import org.junit.jupiter.api.function.Executable;

/**
 * Decoding the shared fixtures of ion-lan-simulator ({@code fixtures/*.json}, from commit 9245318):
 * every relay case, so that this client decodes each field, unit and edge case as the Python,
 * JavaScript and Go drivers do. Each case's decoded model, written as JSON by toJson(), must equal
 * its {@code expected} object (numbers within 1e-9), or the answers must raise the exception named by
 * {@code expected_error} (ion-lan's DeviceError is DeviceException here, and so on).
 */
class FixturesTest {

    private static List<JsonObject> cases(String file) throws IOException {
        String text = Files.readString(Env.fixtures().resolve(file), StandardCharsets.UTF_8);
        List<JsonObject> found = new ArrayList<>();
        for (JsonElement item : JsonParser.parseString(text).getAsJsonObject().getAsJsonArray("cases")) {
            found.add(item.getAsJsonObject());
        }
        return found;
    }

    private static Stream<DynamicTest> each(String file, Function<JsonObject, Executable> test) throws IOException {
        return cases(file).stream().map(c -> DynamicTest.dynamicTest(c.get("name").getAsString(), test.apply(c)));
    }

    /** ion-lan's error names as this client's: DeviceError is DeviceException. */
    static String javaName(String pythonName) {
        return pythonName.replace("Error", "Exception");
    }

    private static void assertRaises(String pythonName, Executable call) {
        IonLanException raised = assertThrows(IonLanException.class, call);
        assertEquals(javaName(pythonName), raised.getClass().getSimpleName(), raised.getMessage());
    }

    /** A toJson() result against a fixture: the same keys, the same values, numbers within 1e-9. */
    static void assertSame(JsonElement actual, JsonElement expected, String path) {
        if (expected.isJsonObject()) {
            assertTrue(actual.isJsonObject(), path + ": expected an object, got " + actual);
            JsonObject a = actual.getAsJsonObject();
            JsonObject e = expected.getAsJsonObject();
            assertEquals(new TreeSet<>(e.keySet()), new TreeSet<>(a.keySet()), path + ": keys");
            for (Map.Entry<String, JsonElement> item : e.entrySet()) {
                assertSame(a.get(item.getKey()), item.getValue(), path + "." + item.getKey());
            }
        } else if (expected.isJsonArray()) {
            assertTrue(actual.isJsonArray(), path + ": expected a list, got " + actual);
            JsonArray a = actual.getAsJsonArray();
            JsonArray e = expected.getAsJsonArray();
            assertEquals(e.size(), a.size(), path + ": items");
            for (int i = 0; i < e.size(); i++) {
                assertSame(a.get(i), e.get(i), path + "[" + i + "]");
            }
        } else if (expected.isJsonNull()) {
            assertTrue(actual.isJsonNull(), path + ": " + actual + ", expected null");
        } else if (expected.getAsJsonPrimitive().isBoolean()) {
            assertEquals(expected, actual, path);
        } else if (expected.getAsJsonPrimitive().isNumber()) {
            assertTrue(actual.isJsonPrimitive() && actual.getAsJsonPrimitive().isNumber(), path + ": " + actual + ", expected a number");
            double a = actual.getAsDouble();
            double e = expected.getAsDouble();
            assertTrue(Math.abs(a - e) <= Math.max(1e-9, 1e-12 * Math.abs(e)), path + ": " + a + ", expected " + e);
        } else {
            assertEquals(expected, actual, path);
        }
    }

    private static void assertSameJson(String actual, JsonElement expected) {
        assertSame(JsonParser.parseString(actual), expected, "result");
    }

    @TestFactory
    Stream<DynamicTest> relayInfo() throws IOException {
        return each("relay-info.json", c -> () -> assertSameJson(
                Decode.relayInfo(c.get("device_info"), c.get("page_info")).toJson(), c.get("expected")));
    }

    private static RelayReading decodeReading(JsonObject c) {
        Map<ChannelId, GroupId> groups = Decode.groupMap(c.get("groups"));
        return Decode.relayReading(c.get("page"), groups, c.get("relays"), c.get("modes"));
    }

    @TestFactory
    Stream<DynamicTest> relayReadings() throws IOException {
        return each("relay-readings.json", c -> () -> {
            if (c.has("expected_error")) {
                assertRaises(c.get("expected_error").getAsString(), () -> decodeReading(c));
                return;
            }
            RelayReading reading = decodeReading(c);
            assertSameJson(reading.toJson(), c.get("expected"));
            Map<GroupId, RelayGroup> groups = Decode.relayGroups(Decode.groupMap(c.get("groups")), c.get("relays"), c.get("modes"));
            assertEquals(reading.groups(), groups);
            assertEquals(List.copyOf(reading.groups().keySet()), List.copyOf(groups.keySet()));
        });
    }

    @TestFactory
    Stream<DynamicTest> relayHarmonics() throws IOException {
        return each("relay-harmonics.json", c -> () -> {
            if (c.has("expected_error")) {
                assertRaises(c.get("expected_error").getAsString(), () -> Decode.relayHarmonics(c.get("page")));
                return;
            }
            assertSameJson(Decode.relayHarmonics(c.get("page")).toJson(), c.get("expected"));
        });
    }

    @TestFactory
    Stream<DynamicTest> relayEvents() throws IOException {
        return each("relay-events.json", c -> () -> {
            String file = c.get("log").getAsString();
            EventLog log = file.equals("EVENTS") ? EventLog.SYSTEM : EventLog.POWER_QUALITY;
            assertEquals(file, log.file);
            assertSameJson(Decode.relayEvent(log, c.get("record")).toJson(), c.get("expected"));
        });
    }

    @TestFactory
    Stream<DynamicTest> relayErrors() throws IOException {
        return each("relay-errors.json", c -> () -> {
            int status = c.get("status").getAsInt();
            byte[] body = c.get("body").getAsString().getBytes(StandardCharsets.UTF_8);
            if (c.get("error").isJsonNull()) {
                assertEquals(JsonParser.parseString(c.get("body").getAsString()), Decode.parseAnswer(status, body, "/api/test"));
                return;
            }
            assertRaises(c.get("error").getAsString(), () -> Decode.parseAnswer(status, body, "/api/test"));
        });
    }

    /** The fixture files this suite covers: every relay file there is. */
    @TestFactory
    Stream<DynamicTest> everyRelayFixtureIsCovered() throws IOException {
        List<String> covered = List.of("relay-errors.json", "relay-events.json", "relay-harmonics.json",
                "relay-info.json", "relay-readings.json");
        return Stream.of(DynamicTest.dynamicTest("relay-*.json", () -> {
            List<String> present = new ArrayList<>();
            try (Stream<java.nio.file.Path> files = Files.list(Env.fixtures())) {
                files.map(p -> p.getFileName().toString()).filter(n -> n.startsWith("relay-") && n.endsWith(".json"))
                        .sorted().forEach(present::add);
            }
            if (!present.equals(covered)) {
                fail("The fixtures folder has " + present + "; this suite covers " + covered);
            }
        }));
    }
}
