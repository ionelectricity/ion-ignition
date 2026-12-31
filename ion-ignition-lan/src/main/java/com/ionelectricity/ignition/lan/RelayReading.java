package com.ionelectricity.ignition.lan;

import com.google.gson.JsonObject;
import java.time.Instant;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;

/**
 * A relay's live measurements and the state of its relay groups. The relay refreshes its
 * measurements every 3 seconds.
 *
 * @param time when the relay measured
 * @param stale true when the measurements are more than 30 seconds old, which points to a fault
 *     inside the relay
 * @param channels the four channels by id, channel1 to channel4 in that order (read-only)
 * @param groups the relay groups that exist, by id and in id order (read-only)
 * @param activePower W, the sum over the four channels
 * @param energyImported Wh, summed the same way
 * @param energyExported Wh, summed the same way
 */
public record RelayReading(
        Instant time,
        boolean stale,
        Map<ChannelId, ChannelReading> channels,
        Map<GroupId, RelayGroup> groups,
        double activePower,
        double energyImported,
        double energyExported) {

    public RelayReading {
        Objects.requireNonNull(time, "time");
        channels = Ids.allChannels(channels, "channels");
        groups = Ids.groups(groups, "groups");
    }

    /** The reading of a channel. */
    public ChannelReading channel(ChannelId channel) {
        return channels.get(Objects.requireNonNull(channel, "channel"));
    }

    /**
     * A relay group.
     *
     * @throws GroupIdException for a group without channels, which doesn't exist; the message names
     *     the groups that do
     */
    public RelayGroup group(GroupId group) {
        return pick(groups, group);
    }

    /** The group with this id, or GroupIdException naming the groups that exist. */
    static RelayGroup pick(Map<GroupId, RelayGroup> groups, GroupId group) {
        RelayGroup found = groups.get(Objects.requireNonNull(group, "group"));
        if (found == null) {
            String existing = groups.isEmpty()
                    ? "none"
                    : groups.keySet().stream().map(GroupId::id).collect(Collectors.joining(", "));
            throw new GroupIdException(group + " has no channels, so it doesn't exist. The relay's groups: "
                    + existing + ".");
        }
        return found;
    }

    /** The fields as JSON, with the keys and values of ion-lan's {@code to_dict()}. */
    public String toJson() {
        return Json.write(json());
    }

    JsonObject json() {
        JsonObject out = new JsonObject();
        out.addProperty("time", Json.time(time));
        out.addProperty("stale", stale);
        out.add("channels", Json.byId(channels, ChannelReading::json));
        out.add("groups", Json.byId(groups, RelayGroup::json));
        out.addProperty("active_power", activePower);
        out.addProperty("energy_imported", energyImported);
        out.addProperty("energy_exported", energyExported);
        return out;
    }
}
