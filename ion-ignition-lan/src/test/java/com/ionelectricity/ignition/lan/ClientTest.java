package com.ionelectricity.ignition.lan;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.io.IOException;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/**
 * The client against the simulated relay: readings, relay groups, modes, switching and its rules,
 * as ion-lan's test_relay.py tests them.
 */
class ClientTest {
    private static final Duration GAP = Duration.ofMillis(300); // the pause after a mode change, shortened from 3 s

    static CircuitsClient connect(Simulator simulator) {
        return connect(simulator, CircuitsClient.DEFAULT_COMMAND_TIMEOUT);
    }

    static CircuitsClient connect(Simulator simulator, Duration commandTimeout) {
        CircuitsClient client = CircuitsClient.builder(Simulator.HOST).port(simulator.port).https(HttpsMode.OFF)
                .commandTimeout(commandTimeout).build();
        client.confirmInterval = Duration.ofMillis(50);
        client.modeChangeGap = GAP;
        client.transport().notReadyDelay = Duration.ofMillis(50);
        return client;
    }

    private static List<Boolean> relays(RelayReading reading) {
        return reading.channels().values().stream().map(ChannelReading::relayOn).toList();
    }

    /** The "at" of the last command the relay got, on the simulator's clock. */
    private static double lastCommandAt(Simulator simulator) throws IOException, InterruptedException {
        JsonArray commands = simulator.state().getAsJsonArray("commands");
        return commands.get(commands.size() - 1).getAsJsonObject().get("at").getAsDouble();
    }

    @Test
    void infoAndReading() throws Exception {
        try (Simulator simulator = Simulator.relay(); CircuitsClient relay = connect(simulator)) {
            RelayInfo info = relay.info();
            assertEquals("SIM00001", info.serialNumber());
            assertEquals("2.3.0", info.firmwareVersion());
            assertEquals("1.4.2", info.controllerVersion());
            assertEquals(List.of("ethernet", "wifi"), info.interfaces());
            assertTrue(info.clock().isPresent());
            assertFalse(info.passcodeRequired());
            RelayReading reading = relay.read();
            assertEquals(List.of(ChannelId.values()), List.copyOf(reading.channels().keySet()));
            assertEquals(List.of(true, true, false, false), relays(reading));
            assertEquals(List.of(GroupId.GROUP1, GroupId.GROUP2, GroupId.GROUP3, GroupId.GROUP4),
                    reading.channels().values().stream().map(ChannelReading::group).toList());
            assertEquals(List.of(GroupId.values()), List.copyOf(reading.groups().keySet()));
            for (int n = 0; n < 4; n++) {
                RelayGroup group = reading.groups().get(GroupId.values()[n]);
                assertEquals(List.of(ChannelId.values()[n]), group.channels());
                assertEquals(n < 2, group.on());
                assertEquals(RelayMode.SCHEDULE, group.mode());
                assertEquals(Optional.empty(), group.pending());
            }
            assertTrue(reading.channel(ChannelId.CHANNEL2).activePower() < 0); // the simulated inverter exports
            double sum = reading.channels().values().stream().mapToDouble(ChannelReading::activePower).sum();
            assertEquals(sum, reading.activePower(), 1e-9);
            assertFalse(reading.stale());
            assertEquals(reading.groups(), relay.readGroups());
            assertThrows(UnsupportedOperationException.class, () -> reading.channels().clear());
            assertThrows(UnsupportedOperationException.class, () -> reading.groups().remove(GroupId.GROUP1));
        }
    }

    @Test
    void harmonics() throws Exception {
        try (Simulator simulator = Simulator.relay(); CircuitsClient relay = connect(simulator)) {
            RelayHarmonics harmonics = relay.readHarmonics();
            assertFalse(harmonics.stale());
            assertEquals(List.of(ChannelId.values()), List.copyOf(harmonics.channels().keySet()));
            for (ChannelHarmonics channel : harmonics.channels().values()) {
                assertEquals(51, channel.voltage().size());
                assertEquals(51, channel.current().size());
                assertEquals(0.0, channel.voltage().get(0)); // DC, then the fundamental
                assertTrue(0.3 < channel.voltage().get(1) && channel.voltage().get(1) < 0.4);
                assertTrue(channel.voltage().stream().allMatch(v -> v >= 0 && v < 1));
            }
            // Channels 3 and 4 carry no current, so their current spectrum is empty.
            assertEquals(List.of(true, true, false, false), harmonics.channels().values().stream()
                    .map(h -> h.current().stream().anyMatch(v -> v != 0)).toList());
            assertSame(harmonics.channel(ChannelId.CHANNEL1), harmonics.channels().get(ChannelId.CHANNEL1));
        }
    }

    @Test
    void switchingAGroupOnItsScheduleSendsNothing() throws Exception {
        try (Simulator simulator = Simulator.relay(); CircuitsClient relay = connect(simulator)) {
            RelayModeException error = assertThrows(RelayModeException.class, () -> relay.turnOn(GroupId.GROUP3));
            assertEquals(RelayModeException.class, error.getClass());
            assertEquals(List.of(GroupId.GROUP3), error.groups());
            assertEquals("The relay would ignore a switch command for group3 (schedule): it switches only groups in "
                    + "manual override. Put it in manual override first.", error.getMessage());
            assertEquals(List.of(), simulator.commands());
        }
    }

    @Test
    void manualOverrideThenSwitchWithThePauseBetween() throws Exception {
        try (Simulator simulator = Simulator.relay(); CircuitsClient relay = connect(simulator)) {
            RelayReading reading = relay.setMode(RelayMode.MANUAL_OVERRIDE, GroupId.GROUP3);
            RelayGroup overridden = reading.group(GroupId.GROUP3);
            assertEquals(RelayMode.MANUAL_OVERRIDE, overridden.mode());
            assertTrue(overridden.switchable());
            assertEquals(RelayMode.SCHEDULE, reading.group(GroupId.GROUP4).mode()); // untouched
            long started = System.nanoTime();
            reading = relay.turnOn(GroupId.GROUP3);
            assertTrue(System.nanoTime() - started >= GAP.toNanos() * 9 / 10);
            RelayGroup group = reading.group(GroupId.GROUP3);
            assertTrue(reading.channel(ChannelId.CHANNEL3).relayOn() && group.on() && group.pending().isEmpty());
            assertFalse(reading.channel(ChannelId.CHANNEL4).relayOn()); // untouched
            assertEquals(List.of(
                    "PATCH /api/relays/modes {\"group_3\":\"manual_override\"}",
                    "PATCH /api/relays {\"desired\":{\"group_3\":true}}"), simulator.commands());
            JsonArray sent = simulator.state().getAsJsonArray("commands");
            double gap = sent.get(1).getAsJsonObject().get("at").getAsDouble() - sent.get(0).getAsJsonObject().get("at").getAsDouble();
            assertTrue(gap >= GAP.toMillis() / 1000.0 * 0.9, "the pause was " + gap + " s");
        }
    }

    @Test
    void aGroupSwitchesAllItsChannels() throws Exception {
        try (Simulator simulator = Simulator.relay("--groups", "1,1,1,2"); CircuitsClient relay = connect(simulator)) {
            RelayReading reading = relay.setMode(RelayMode.MANUAL_OVERRIDE); // every group
            assertEquals(List.of(GroupId.GROUP1, GroupId.GROUP2), List.copyOf(reading.groups().keySet()));
            assertEquals(List.of(ChannelId.CHANNEL1, ChannelId.CHANNEL2, ChannelId.CHANNEL3), reading.group(GroupId.GROUP1).channels());
            reading = relay.turnOff(GroupId.GROUP1);
            assertEquals(List.of(false, false, false, false), relays(reading));
            reading = relay.turnOn(); // every group
            assertEquals(List.of(true, true, true, true), relays(reading));
            List<String> commands = simulator.commands();
            assertEquals("PATCH /api/relays {\"desired\":{\"group_1\":true,\"group_2\":true}}", commands.get(commands.size() - 1));
            GroupIdException missing = assertThrows(GroupIdException.class, () -> relay.turnOn(GroupId.GROUP3));
            assertEquals("group3 has no channels, so it doesn't exist. The relay's groups: group1, group2.", missing.getMessage());
            missing = assertThrows(GroupIdException.class,
                    () -> relay.switchGroups(Map.of(GroupId.GROUP1, false, GroupId.GROUP4, true)));
            assertTrue(missing.getMessage().startsWith("group4 has no channels, so it doesn't exist"), missing.getMessage());
            missing = assertThrows(GroupIdException.class, () -> relay.setMode(RelayMode.SCHEDULE, GroupId.GROUP3));
            assertTrue(missing.getMessage().startsWith("group3 has no channels"), missing.getMessage());
            assertEquals(commands.size(), simulator.commands().size());
        }
    }

    @Test
    void severalGroupsAtOnceAndNoPauseLongAfterAModeChange() throws Exception {
        try (Simulator simulator = Simulator.relay(); CircuitsClient relay = connect(simulator)) {
            relay.setMode(RelayMode.MANUAL_OVERRIDE);
            relay.setMode(RelayMode.MANUAL_OVERRIDE); // already in manual override: nothing sent
            assertEquals(1, simulator.commands().size());
            RelayReading reading = relay.switchGroups(Map.of(GroupId.GROUP3, true, GroupId.GROUP1, false));
            assertEquals(List.of(false, true, true, false), relays(reading));
            assertEquals("PATCH /api/relays {\"desired\":{\"group_1\":false,\"group_3\":true}}", simulator.commands().get(1));
            double before = simulator.state().get("now").getAsDouble();
            relay.turnOff(GroupId.GROUP3); // long after the mode change, so the command goes out at once
            assertTrue(lastCommandAt(simulator) - before < GAP.toMillis() / 2000.0);
        }
    }

    @Test
    void aRelayThatDoesNotSwitch() throws Exception {
        try (Simulator simulator = Simulator.relay();
                CircuitsClient relay = connect(simulator, Duration.ofMillis(500))) {
            relay.setMode(RelayMode.MANUAL_OVERRIDE, GroupId.GROUP2);
            simulator.control("{\"stuck\": [2]}"); // the measuring chip ignores every command for group 2
            CommandTimeoutException error = assertThrows(CommandTimeoutException.class, () -> relay.turnOff(GroupId.GROUP2));
            assertTrue(error.getMessage().startsWith("group2 didn't switch off within 0.5 s. The relay keeps the command"),
                    error.getMessage());
            assertEquals(List.of(GroupId.GROUP2), error.groups());
        }
    }

    @Test
    void backToTheSchedule() throws Exception {
        try (Simulator simulator = Simulator.relay(); CircuitsClient relay = connect(simulator)) {
            relay.setMode(RelayMode.MANUAL_OVERRIDE, GroupId.GROUP1);
            simulator.control("{\"timetable\": {\"1\": false}}"); // the schedule now wants group 1 off
            assertTrue(relay.read().channel(ChannelId.CHANNEL1).relayOn()); // manual override ignores it
            RelayReading reading = relay.setMode(RelayMode.SCHEDULE, GroupId.GROUP1);
            assertEquals(RelayMode.SCHEDULE, reading.group(GroupId.GROUP1).mode());
            Thread.sleep(400);
            assertFalse(relay.read().group(GroupId.GROUP1).on());
        }
    }

    @Test
    void demandManagementAndItsTransition() throws Exception {
        try (Simulator simulator = Simulator.relay(); CircuitsClient relay = connect(simulator)) {
            long started = System.nanoTime();
            RelayReading reading = relay.setMode(RelayMode.MANAGED, GroupId.GROUP2); // settles once the chip takes it
            assertTrue(System.nanoTime() - started >= 150_000_000L);
            RelayGroup managed = reading.group(GroupId.GROUP2);
            assertEquals(RelayMode.MANAGED, managed.mode());
            assertEquals(Optional.empty(), managed.modePending());
            simulator.control("{\"chip_mode\": {\"2\": \"managed_demandcontrol\"}}");
            RelayGroup group = relay.read().group(GroupId.GROUP2);
            assertEquals(RelayMode.MANAGED, group.mode());
            assertEquals(Optional.of("demandcontrol"), group.modeCause());
            assertFalse(group.switchable());
            relay.setMode(RelayMode.MANAGED, GroupId.GROUP2); // managed with a cause counts: nothing sent
            assertEquals(1, simulator.commands().size());
            RelayModeException error = assertThrows(RelayModeException.class, () -> relay.turnOff(GroupId.GROUP2));
            assertTrue(error.getMessage().contains("group2 (managed_demandcontrol)"), error.getMessage());
        }
    }

    @Test
    void aModeChangeThatDoesNotSettle() throws Exception {
        try (Simulator simulator = Simulator.relay();
                CircuitsClient relay = connect(simulator, Duration.ofMillis(500))) {
            relay.setMode(RelayMode.MANUAL_OVERRIDE, GroupId.GROUP1);
            simulator.control("{\"stuck\": [1]}");
            CommandTimeoutException timeout = assertThrows(CommandTimeoutException.class,
                    () -> relay.setMode(RelayMode.MANAGED, GroupId.GROUP1));
            assertEquals("group1 didn't reach the mode managed within 0.5 s.", timeout.getMessage());
            // Still in manual override, but on its way to managed: no switch command until it gets there.
            RelayModeException underWay = assertThrows(RelayModeException.class, () -> relay.turnOn(GroupId.GROUP1));
            assertTrue(underWay.getMessage().startsWith("A mode change is still under way for group1 (to managed)"),
                    underWay.getMessage());
            // The relay still has the change on its way, so another mode is refused, with its reason.
            RelayModeException refused = assertThrows(RelayModeException.class,
                    () -> relay.setMode(RelayMode.MANUAL_OVERRIDE, GroupId.GROUP1));
            assertEquals(RelayModeException.class, refused.getClass());
            assertTrue(refused.getMessage().matches(
                    "The relay refused the mode manual_override for group1: .*pending transition to 'managed'.*"),
                    refused.getMessage());
            assertEquals(List.of(GroupId.GROUP1), refused.groups());
        }
    }

    @Test
    void aSwitchWaitsForACommandTheOtherWay() throws Exception {
        try (Simulator simulator = Simulator.relay(); CircuitsClient relay = connect(simulator)) {
            relay.setMode(RelayMode.MANUAL_OVERRIDE, GroupId.GROUP1); // group 1 is on
            simulator.send("PATCH", "/api/relays", "{\"desired\": {\"group_1\": false}}"); // another app switches it off
            RelayReading reading = relay.turnOn(GroupId.GROUP1); // waits for that, then switches it on again
            assertTrue(reading.group(GroupId.GROUP1).on());
            Thread.sleep(400);
            assertTrue(relay.read().group(GroupId.GROUP1).on()); // and on it stays
        }
    }

    @Test
    void aGroupMapThatCannotBeReadAgain() throws Exception {
        try (Simulator simulator = Simulator.relay()) {
            try (CircuitsClient relay = connect(simulator)) {
                relay.transport().busyDelay = Duration.ofMillis(10);
                relay.readGroups(); // reads the map and keeps it
                relay.groupMapMaxAge = Duration.ZERO; // every reading asks for the map again
                simulator.control("{\"busy\": 4}"); // the map's request and its three retries are refused
                assertEquals(4, relay.readGroups().size()); // with the map it had
                assertEquals(5, simulator.requests("GET /api/relays/groups"));
            }
            try (CircuitsClient fresh = connect(simulator)) { // without a map to fall back on, the error comes through
                fresh.transport().busyDelay = Duration.ofMillis(10);
                simulator.control("{\"busy\": 4}");
                assertThrows(DeviceBusyException.class, fresh::readGroups);
            }
        }
    }

    @Test
    void lockedGroupsAndTheirRelease() throws Exception {
        try (Simulator simulator = Simulator.relay("--groups", "1,1,2,2"); CircuitsClient relay = connect(simulator)) {
            relay.setMode(RelayMode.MANUAL_OVERRIDE);
            simulator.control("{\"fault\": {\"2\": \"overvoltage\"}, \"local_control\": {\"1\": true}}");
            RelayReading reading = relay.read();
            RelayGroup tripped = reading.group(GroupId.GROUP2);
            RelayGroup byHand = reading.group(GroupId.GROUP1);
            assertEquals(RelayMode.FAULT, tripped.mode());
            assertEquals(Optional.of("overvoltage"), tripped.modeCause());
            assertFalse(tripped.on());
            assertTrue(tripped.locked() && byHand.locked());
            assertEquals(RelayMode.LOCAL_CONTROL, byHand.mode());
            int sent = simulator.commands().size();
            RelayLockedException locked = assertThrows(RelayLockedException.class, () -> relay.turnOn(GroupId.GROUP2));
            assertEquals("group2 is locked because a protection tripped (fault_overvoltage). A locked group takes no command "
                    + "until it is released by putting it in manual override (the mode manual_override).", locked.getMessage());
            assertEquals(List.of(GroupId.GROUP2), locked.groups());
            locked = assertThrows(RelayLockedException.class, () -> relay.setMode(RelayMode.SCHEDULE, GroupId.GROUP1));
            assertTrue(locked.getMessage().contains("it was switched by hand on the panel (local_control)"), locked.getMessage());
            locked = assertThrows(RelayLockedException.class, relay::turnOff); // every group
            assertTrue(locked.getMessage().matches("group1 is locked .* and group2 is locked .*"), locked.getMessage());
            assertEquals(List.of(GroupId.GROUP1, GroupId.GROUP2), locked.groups());
            assertEquals(sent, simulator.commands().size()); // nothing sent
            RelayGroup released = relay.setMode(RelayMode.MANUAL_OVERRIDE, GroupId.GROUP2).group(GroupId.GROUP2); // the release
            assertEquals(RelayMode.MANUAL_OVERRIDE, released.mode());
            assertFalse(released.locked());
            assertFalse(released.on()); // released as it was
            assertTrue(relay.turnOn(GroupId.GROUP2).group(GroupId.GROUP2).on());
            List<String> commands = simulator.commands();
            assertEquals("PATCH /api/relays/modes {\"group_2\":\"manual_override\"}", commands.get(commands.size() - 2));
        }
    }

    @Test
    void aScheduleOverrideTakesSwitchCommands() throws Exception {
        try (Simulator simulator = Simulator.relay("--timetable-overrides"); CircuitsClient relay = connect(simulator)) {
            simulator.send("PATCH", "/api/relays", "{\"desired\": {\"group_1\": false}}"); // from another app
            Thread.sleep(400);
            RelayGroup group = relay.read().group(GroupId.GROUP1);
            assertEquals(RelayMode.SCHEDULE_OVERRIDE, group.mode());
            assertFalse(group.on());
            assertTrue(group.switchable());
            assertTrue(relay.turnOn(GroupId.GROUP1).group(GroupId.GROUP1).on());
        }
    }

    @Test
    void groupsChangedByAnInstaller() throws Exception {
        try (Simulator simulator = Simulator.relay(); CircuitsClient relay = connect(simulator)) {
            assertEquals(4, relay.read().groups().size());
            simulator.control("{\"groups\": [1, 1, 2, 2]}");
            RelayReading reading = relay.read(); // the relay's answers name other groups, so the map is read again
            Map<GroupId, List<ChannelId>> groups = new HashMap<>();
            reading.groups().forEach((id, group) -> groups.put(id, group.channels()));
            assertEquals(Map.of(GroupId.GROUP1, List.of(ChannelId.CHANNEL1, ChannelId.CHANNEL2),
                    GroupId.GROUP2, List.of(ChannelId.CHANNEL3, ChannelId.CHANNEL4)), groups);
            assertEquals(List.of(GroupId.GROUP1, GroupId.GROUP1, GroupId.GROUP2, GroupId.GROUP2),
                    reading.channels().values().stream().map(ChannelReading::group).toList());
        }
    }

    @Test
    void aRelayThatIsStarting() throws Exception {
        try (Simulator simulator = Simulator.relay("--not-ready", "0.25"); CircuitsClient relay = connect(simulator)) {
            assertEquals(4, relay.read().groups().size()); // asked again until it answers
            simulator.control("{\"not_ready\": 30}");
            DeviceNotReadyException error = assertThrows(DeviceNotReadyException.class, relay::readGroups);
            assertTrue(error.getMessage().contains("still starting"), error.getMessage());
        }
    }

    @Test
    void theOldCommandRoutesAreNeverUsed() throws Exception {
        try (Simulator simulator = Simulator.relay(); CircuitsClient relay = connect(simulator)) {
            relay.setMode(RelayMode.MANUAL_OVERRIDE);
            relay.turnOn();
            relay.turnOff(GroupId.GROUP1);
            relay.info();
            JsonObject requests = simulator.state().getAsJsonObject("requests");
            assertTrue(requests.keySet().stream().noneMatch(r -> r.contains("Comand") || r.equals("POST /api/relays")),
                    requests.toString());
            assertEquals(2, requests.get("PATCH /api/relays").getAsInt());
            assertEquals(1, requests.get("PATCH /api/relays/modes").getAsInt());
        }
    }

    @Test
    void badArguments() throws Exception {
        try (Simulator simulator = Simulator.relay(); CircuitsClient relay = connect(simulator)) {
            Map<GroupId, Boolean> unknownState = new HashMap<>();
            unknownState.put(GroupId.GROUP1, null);
            IllegalArgumentException state = assertThrows(IllegalArgumentException.class, () -> relay.switchGroups(unknownState));
            assertEquals("The state of group1 must be true or false, not null.", state.getMessage());
            assertThrows(GroupIdException.class, () -> relay.switchGroups(Map.of()));
            for (RelayMode mode : List.of(RelayMode.FAULT, RelayMode.TIMETABLE, RelayMode.LOCAL_CONTROL,
                    RelayMode.SCHEDULE_OVERRIDE, RelayMode.UNKNOWN)) {
                IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                        () -> relay.setMode(mode, GroupId.GROUP1));
                assertTrue(error.getMessage().startsWith("setMode() takes schedule, manual_override or managed, not "
                        + mode.id() + " (the relay only reports it)"), error.getMessage());
            }
            assertThrows(NullPointerException.class, () -> relay.turnOn((GroupId) null));
            assertThrows(NullPointerException.class, () -> relay.setMode(null));
            assertEquals(List.of(), simulator.commands());
        }
    }

    @Test
    void aDeviceThatIsNotARelay() throws Exception {
        try (Simulator hanblue = Simulator.start("hanblue", List.of());
                CircuitsClient relay = CircuitsClient.builder(Simulator.HOST).port(hanblue.port).https(HttpsMode.OFF).build()) {
            DeviceException error = assertThrows(DeviceException.class, relay::info);
            assertTrue(error.getMessage().contains("redirected"), error.getMessage());
        }
    }
}
