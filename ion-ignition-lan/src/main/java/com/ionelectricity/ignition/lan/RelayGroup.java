package com.ionelectricity.ignition.lan;

import com.google.gson.JsonElement;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * A relay group: channels whose relays switch together, with one mode.
 *
 * <p>Each channel is in one group, and a group exists while a channel is in it. An installer sets
 * the groups up; as the relay leaves the factory, each channel is a group of its own.
 *
 * @param group its id
 * @param channels the ids of the channels in the group, in id order
 * @param on whether the group's relays are on (closed), as the relay reports them
 * @param pending the state a switch command is still moving the relays to, if one is under way
 * @param mode what drives the group
 * @param modeCause why demand management acted or a protection tripped, as the relay names it
 *     ("demandcontrol", "overvoltage", ...), if it says
 * @param modePending the mode a mode change is still on its way to, if one is under way
 */
public record RelayGroup(
        GroupId group,
        List<ChannelId> channels,
        boolean on,
        Optional<Boolean> pending,
        RelayMode mode,
        Optional<String> modeCause,
        Optional<RelayMode> modePending) {

    public RelayGroup {
        Objects.requireNonNull(group, "group");
        channels = List.copyOf(channels);
        Objects.requireNonNull(pending, "pending");
        Objects.requireNonNull(mode, "mode");
        Objects.requireNonNull(modeCause, "modeCause");
        Objects.requireNonNull(modePending, "modePending");
    }

    /**
     * True while a protection trip or a switch on the panel holds the group ({@link RelayMode#FAULT},
     * {@link RelayMode#LOCAL_CONTROL}): it takes no command until it is released with {@code
     * setMode(RelayMode.MANUAL_OVERRIDE, group)}.
     */
    public boolean locked() {
        return mode == RelayMode.FAULT || mode == RelayMode.LOCAL_CONTROL;
    }

    /**
     * True when switch commands switch the group ({@link RelayMode#MANUAL_OVERRIDE}, {@link
     * RelayMode#SCHEDULE_OVERRIDE}).
     */
    public boolean switchable() {
        return mode == RelayMode.MANUAL_OVERRIDE || mode == RelayMode.SCHEDULE_OVERRIDE;
    }

    /**
     * The fields, plus {@code locked} and {@code switchable}, as JSON, with the keys and values of
     * ion-lan's {@code to_dict()}.
     */
    public String toJson() {
        return Json.write(json());
    }

    JsonObject json() {
        JsonObject out = new JsonObject();
        out.addProperty("group", group.id());
        out.add("channels", Json.strings(channels));
        out.addProperty("on", on);
        out.add("pending", pending.<JsonElement>map(JsonPrimitive::new).orElse(JsonNull.INSTANCE));
        out.addProperty("mode", mode.id());
        out.add("mode_cause", Json.text(modeCause));
        out.add("mode_pending", Json.text(modePending.map(RelayMode::id)));
        out.addProperty("locked", locked());
        out.addProperty("switchable", switchable());
        return out;
    }
}
