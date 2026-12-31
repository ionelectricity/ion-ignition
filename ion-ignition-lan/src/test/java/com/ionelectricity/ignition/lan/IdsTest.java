package com.ionelectricity.ignition.lan;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonParser;
import java.time.Instant;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/**
 * Channels and relay groups are named, never numbered (ion-lan#7): the ids, what refuses anything
 * else, and the read-only maps keyed by id. No simulator needed.
 */
class IdsTest {

    @Test
    void theIds() {
        assertEquals(List.of("channel1", "channel2", "channel3", "channel4"),
                List.of(ChannelId.values()).stream().map(ChannelId::id).toList());
        assertEquals(List.of("group1", "group2", "group3", "group4"),
                List.of(GroupId.values()).stream().map(GroupId::id).toList());
        assertSame(GroupId.GROUP2, GroupId.parse("group2"));
        assertSame(ChannelId.CHANNEL4, ChannelId.parse("channel4"));
        assertEquals("group2", GroupId.GROUP2.toString());
        assertEquals("channel3", ChannelId.CHANNEL3.toString());
    }

    @Test
    void numbersAreRefusedWithTheIdToWrite() {
        assertEquals("Relay groups are named, not numbered: write \"group2\" or GroupId.GROUP2, not 2.",
                assertThrows(GroupIdException.class, () -> GroupId.parse("2")).getMessage());
        assertEquals("Channels are named, not numbered: write \"channel3\" or ChannelId.CHANNEL3, not 3.",
                assertThrows(ChannelIdException.class, () -> ChannelId.parse("3")).getMessage());
        assertEquals("Relay groups are named, not numbered: write \"group1\" or GroupId.GROUP1, not 1.",
                assertThrows(GroupIdException.class, () -> GroupId.parse(" 1 ")).getMessage());
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
        "group_2|There is no group \"group_2\": write \"group2\" or GroupId.GROUP2.",
        "Group2|There is no group \"Group2\": write \"group2\" or GroupId.GROUP2.",
        "GROUP2|There is no group \"GROUP2\": write \"group2\" or GroupId.GROUP2.",
        "GroupId.GROUP2|There is no group \"GroupId.GROUP2\": write \"group2\" or GroupId.GROUP2.",
        "group 4|There is no group \"group 4\": write \"group4\" or GroupId.GROUP4.",
        "5|There is no group \"5\": the relay groups are group1 to group4 (GroupId.GROUP1 to GroupId.GROUP4).",
        "0|There is no group \"0\": the relay groups are group1 to group4 (GroupId.GROUP1 to GroupId.GROUP4).",
        "group5|There is no group \"group5\": the relay groups are group1 to group4 (GroupId.GROUP1 to GroupId.GROUP4).",
        "channel1|There is no group \"channel1\": the relay groups are group1 to group4 (GroupId.GROUP1 to GroupId.GROUP4).",
        "''|There is no group \"\": the relay groups are group1 to group4 (GroupId.GROUP1 to GroupId.GROUP4).",
    })
    void notAGroup(String value, String message) {
        assertEquals(message, assertThrows(GroupIdException.class, () -> GroupId.parse(value)).getMessage());
    }

    @Test
    void nothingGiven() {
        assertEquals("No relay group given: the relay groups are group1 to group4 (GroupId.GROUP1 to GroupId.GROUP4).",
                assertThrows(GroupIdException.class, () -> GroupId.parse(null)).getMessage());
        assertEquals("No channel given: the channels are channel1 to channel4 (ChannelId.CHANNEL1 to ChannelId.CHANNEL4).",
                assertThrows(ChannelIdException.class, () -> ChannelId.parse(null)).getMessage());
        assertEquals("There is no channel \"channel_2\": write \"channel2\" or ChannelId.CHANNEL2.",
                assertThrows(ChannelIdException.class, () -> ChannelId.parse("channel_2")).getMessage());
    }

    @Test
    void modes() {
        assertEquals(List.of("schedule", "manual_override", "managed", "schedule_override", "local_control", "timetable",
                "fault", "unknown"), List.of(RelayMode.values()).stream().map(RelayMode::id).toList());
        assertSame(RelayMode.MANUAL_OVERRIDE, RelayMode.parse("manual_override"));
        assertEquals(List.of(RelayMode.SCHEDULE, RelayMode.MANUAL_OVERRIDE, RelayMode.MANAGED), List.copyOf(RelayMode.COMMANDABLE));
        assertTrue(RelayMode.MANAGED.isCommandable());
        assertFalse(RelayMode.FAULT.isCommandable());
        for (String name : new String[] {"automatic", "MANAGED", "managed_demandcontrol", "", null}) {
            IllegalArgumentException error = assertThrows(IllegalArgumentException.class, () -> RelayMode.parse(name));
            assertTrue(error.getMessage().startsWith("There is no relay mode "), error.getMessage());
        }
        assertThrows(UnsupportedOperationException.class, () -> RelayMode.COMMANDABLE.add(RelayMode.FAULT));
    }

    private static ChannelReading channel(ChannelId id, GroupId group) {
        return new ChannelReading(id, group, true, 230, 1, 230, 230, 1, 50, 0, 0, 0, 0);
    }

    private static RelayGroup group(GroupId id, RelayMode mode, ChannelId... channels) {
        return new RelayGroup(id, List.of(channels), true, Optional.empty(), mode, Optional.empty(), Optional.empty());
    }

    @Test
    void readingsHoldAllFourChannelsAndOnlyTheGroupsThatExist() {
        Map<ChannelId, ChannelReading> channels = new EnumMap<>(ChannelId.class);
        for (ChannelId id : ChannelId.values()) {
            channels.put(id, channel(id, id.ordinal() < 2 ? GroupId.GROUP1 : GroupId.GROUP2));
        }
        Map<GroupId, RelayGroup> groups = Map.of( // any map; the reading keeps them in id order
                GroupId.GROUP2, group(GroupId.GROUP2, RelayMode.SCHEDULE, ChannelId.CHANNEL3, ChannelId.CHANNEL4),
                GroupId.GROUP1, group(GroupId.GROUP1, RelayMode.MANUAL_OVERRIDE, ChannelId.CHANNEL1, ChannelId.CHANNEL2));
        RelayReading reading = new RelayReading(Instant.EPOCH, false, channels, groups, 920, 0, 0);
        assertEquals(List.of(GroupId.GROUP1, GroupId.GROUP2), List.copyOf(reading.groups().keySet()));
        assertEquals(List.of(ChannelId.values()), List.copyOf(reading.channels().keySet()));
        assertThrows(UnsupportedOperationException.class, () -> reading.groups().clear());
        channels.clear(); // the reading took a copy
        assertEquals(4, reading.channels().size());
        GroupIdException missing = assertThrows(GroupIdException.class, () -> reading.group(GroupId.GROUP3));
        assertEquals("group3 has no channels, so it doesn't exist. The relay's groups: group1, group2.", missing.getMessage());
        Map<ChannelId, ChannelReading> three = new EnumMap<>(reading.channels());
        three.remove(ChannelId.CHANNEL4);
        assertThrows(IllegalArgumentException.class, () -> new RelayReading(Instant.EPOCH, false, three, groups, 0, 0, 0));
        assertEquals(List.of("channel1", "channel2", "channel3", "channel4"),
                List.copyOf(JsonParser.parseString(reading.toJson()).getAsJsonObject().getAsJsonObject("channels").keySet()));
    }

    @Test
    void lockedAndSwitchable() {
        for (RelayMode mode : RelayMode.values()) {
            RelayGroup group = group(GroupId.GROUP1, mode, ChannelId.CHANNEL1);
            assertEquals(mode == RelayMode.FAULT || mode == RelayMode.LOCAL_CONTROL, group.locked(), mode.id());
            assertEquals(mode == RelayMode.MANUAL_OVERRIDE || mode == RelayMode.SCHEDULE_OVERRIDE, group.switchable(), mode.id());
        }
        String json = group(GroupId.GROUP1, RelayMode.FAULT, ChannelId.CHANNEL1, ChannelId.CHANNEL2).toJson();
        assertEquals("{\"group\":\"group1\",\"channels\":[\"channel1\",\"channel2\"],\"on\":true,\"pending\":null,"
                + "\"mode\":\"fault\",\"mode_cause\":null,\"mode_pending\":null,\"locked\":true,\"switchable\":false}", json);
    }
}
