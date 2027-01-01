package com.ionelectricity.ignition.lan;

import com.google.gson.JsonObject;
import java.util.Map;
import java.util.Objects;

/**
 * The harmonics of each channel, from the relay's latest spectrum.
 *
 * @param stale true when the relay's measurements are more than 30 seconds old, which points to a
 *     fault inside the relay
 * @param channels the four channels by id, channel1 to channel4 in that order (read-only)
 */
public record RelayHarmonics(boolean stale, Map<ChannelId, ChannelHarmonics> channels) {

    public RelayHarmonics {
        channels = Ids.allChannels(channels, "channels");
    }

    /** The harmonics of a channel. */
    public ChannelHarmonics channel(ChannelId channel) {
        return channels.get(Objects.requireNonNull(channel, "channel"));
    }

    /** The fields as JSON, with the keys and values of ion-lan's {@code to_dict()}. */
    public String toJson() {
        return Json.write(json());
    }

    JsonObject json() {
        JsonObject out = new JsonObject();
        out.addProperty("stale", stale);
        out.add("channels", Json.byId(channels, ChannelHarmonics::json));
        return out;
    }
}
