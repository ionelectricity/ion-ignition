package com.ionelectricity.ignition.lan;

import com.google.gson.JsonObject;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * What a relay says about itself.
 *
 * @param serialNumber as printed on the device
 * @param firmwareVersion the version of the firmware that runs the network side (the LAN API), or
 *     "" if the relay doesn't say
 * @param controllerVersion the version of the measuring chip's firmware
 * @param interfaces the network interfaces the firmware supports: "ethernet", "wifi"
 * @param passcodeRequired whether requests need the relay's passcode
 * @param clock the relay's clock when it answered, if it is set
 */
public record RelayInfo(
        String serialNumber,
        String firmwareVersion,
        String controllerVersion,
        List<String> interfaces,
        boolean passcodeRequired,
        Optional<Instant> clock) {

    public RelayInfo {
        Objects.requireNonNull(serialNumber, "serialNumber");
        Objects.requireNonNull(firmwareVersion, "firmwareVersion");
        Objects.requireNonNull(controllerVersion, "controllerVersion");
        interfaces = List.copyOf(interfaces);
        Objects.requireNonNull(clock, "clock");
    }

    /** The fields as JSON, with the keys and values of ion-lan's {@code to_dict()}. */
    public String toJson() {
        return Json.write(json());
    }

    JsonObject json() {
        JsonObject out = new JsonObject();
        out.addProperty("serial_number", serialNumber);
        out.addProperty("firmware_version", firmwareVersion);
        out.addProperty("controller_version", controllerVersion);
        out.add("interfaces", Json.strings(interfaces));
        out.addProperty("passcode_required", passcodeRequired);
        out.add("clock", Json.time(clock));
        return out;
    }
}
