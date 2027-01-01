package com.ionelectricity.ignition.lan;

import com.google.gson.JsonObject;
import java.util.List;
import java.util.Objects;

/**
 * The spectrum of one channel's voltage and current.
 *
 * <p>Each is 51 numbers: index 0 is the DC component and index n the nth harmonic, so index 1 is
 * the fundamental. A spectrum is a list because its index is the harmonic's order. The values are
 * magnitudes on the relay's own scale, from 0 to 1, as the relay reports them; divide by index 1 to
 * get each harmonic as a share of the fundamental.
 *
 * @param channel its id
 * @param voltage the voltage's spectrum (read-only)
 * @param current the current's spectrum (read-only)
 */
public record ChannelHarmonics(ChannelId channel, List<Double> voltage, List<Double> current) {

    public ChannelHarmonics {
        Objects.requireNonNull(channel, "channel");
        voltage = List.copyOf(voltage);
        current = List.copyOf(current);
    }

    /** The fields as JSON, with the keys and values of ion-lan's {@code to_dict()}. */
    public String toJson() {
        return Json.write(json());
    }

    JsonObject json() {
        JsonObject out = new JsonObject();
        out.addProperty("channel", channel.id());
        out.add("voltage", Json.numbers(voltage));
        out.add("current", Json.numbers(current));
        return out;
    }
}
