package com.ionelectricity.ignition.lan;

import com.google.gson.JsonObject;
import java.util.Objects;

/**
 * One channel of a relay reading. Units are SI, with energy in watt-hours.
 *
 * @param channel its id
 * @param group the id of the relay group the channel is in
 * @param relayOn whether the channel's relay is closed (power flows)
 * @param voltage V RMS
 * @param current A RMS
 * @param activePower W, negative while the channel exports (behind a solar inverter, say)
 * @param apparentPower VA
 * @param powerFactor -1 to 1, negative while exporting
 * @param frequency Hz
 * @param energyImported Wh, the relay's import counter
 * @param energyExported Wh, the relay's export counter
 * @param voltageThd the total harmonic distortion of the voltage, as a ratio (0.03 is 3 %)
 * @param currentThd the total harmonic distortion of the current, as a ratio
 */
public record ChannelReading(
        ChannelId channel,
        GroupId group,
        boolean relayOn,
        double voltage,
        double current,
        double activePower,
        double apparentPower,
        double powerFactor,
        double frequency,
        double energyImported,
        double energyExported,
        double voltageThd,
        double currentThd) {

    public ChannelReading {
        Objects.requireNonNull(channel, "channel");
        Objects.requireNonNull(group, "group");
    }

    /** The fields as JSON, with the keys and values of ion-lan's {@code to_dict()}. */
    public String toJson() {
        return Json.write(json());
    }

    JsonObject json() {
        JsonObject out = new JsonObject();
        out.addProperty("channel", channel.id());
        out.addProperty("group", group.id());
        out.addProperty("relay_on", relayOn);
        out.addProperty("voltage", voltage);
        out.addProperty("current", current);
        out.addProperty("active_power", activePower);
        out.addProperty("apparent_power", apparentPower);
        out.addProperty("power_factor", powerFactor);
        out.addProperty("frequency", frequency);
        out.addProperty("energy_imported", energyImported);
        out.addProperty("energy_exported", energyExported);
        out.addProperty("voltage_thd", voltageThd);
        out.addProperty("current_thd", currentThd);
        return out;
    }
}
