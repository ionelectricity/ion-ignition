package com.ionelectricity.ignition.lan;

import com.google.gson.JsonObject;
import java.util.Objects;

/**
 * One channel's relay switching.
 *
 * @param channel the channel's id
 * @param on the relay's new state (true is on)
 */
public record RelayChange(ChannelId channel, boolean on) {

    public RelayChange {
        Objects.requireNonNull(channel, "channel");
    }

    /** As JSON: {@code {"channel": "channel3", "on": true}}. */
    public String toJson() {
        return Json.write(json());
    }

    JsonObject json() {
        JsonObject out = new JsonObject();
        out.addProperty("channel", channel.id());
        out.addProperty("on", on);
        return out;
    }
}
