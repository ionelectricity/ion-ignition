package com.ionelectricity.ignition;

import com.inductiveautomation.ignition.gateway.config.ValidationErrors.Builder;
import com.inductiveautomation.ignition.gateway.dataroutes.openapi.SchemaUtil;
import com.inductiveautomation.ignition.gateway.opcua.server.api.Device;
import com.inductiveautomation.ignition.gateway.opcua.server.api.DeviceContext;
import com.inductiveautomation.ignition.gateway.opcua.server.api.DeviceExtensionPoint;
import com.inductiveautomation.ignition.gateway.opcua.server.api.DeviceProfileConfig;
import com.inductiveautomation.ignition.gateway.web.nav.ExtensionPointResourceForm;
import com.inductiveautomation.ignition.gateway.web.nav.WebUiComponent;
import java.util.Optional;
import java.util.Set;

public class CircuitsDeviceExtensionPoint extends DeviceExtensionPoint<CircuitsDeviceConfig> {

    public static final String TYPE_ID = "com.ionelectricity.circuits";

    public CircuitsDeviceExtensionPoint() {
        super(
            TYPE_ID,
            "CircuitsDevice.Meta.DisplayName",
            "CircuitsDevice.Meta.Description",
            CircuitsDeviceConfig.class
        );
    }

    @Override
    protected Device createDevice(
            DeviceContext context, DeviceProfileConfig profileConfig, CircuitsDeviceConfig deviceConfig) {
        return new CircuitsDevice(context, deviceConfig);
    }

    @Override
    public Optional<WebUiComponent> getWebUiComponent(ComponentType type) {
        return Optional.of(
            new ExtensionPointResourceForm(
                DeviceExtensionPoint.DEVICE_RESOURCE_TYPE,
                "Device Connection",
                TYPE_ID,
                SchemaUtil.fromType(DeviceProfileConfig.class),
                SchemaUtil.fromType(CircuitsDeviceConfig.class),
                Set.of()
            )
        );
    }

    @Override
    protected void validate(CircuitsDeviceConfig config, Builder errors) {
        errors.check(config.general().pollRateMs() >= 1000, "Polling Rate must be at least 1000 ms.");
        errors.check(config.general().ipAddress() != null && !config.general().ipAddress().isBlank(), "IP Address is required.");
    }
}