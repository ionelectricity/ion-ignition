package com.ionelectricity.ignition.lan;

/**
 * The relay reported an error or sent an answer this client can't read, or the device isn't an iON
 * Circuits relay.
 */
public class DeviceException extends IonLanException {
    private static final long serialVersionUID = 1L;

    // The error code and message in the device's answer, when it sent them, and the answer's HTTP
    // status (0 when the error isn't about an answer's status).
    private final String reportedCode;
    private final String reportedMessage;
    private final int status;

    public DeviceException(String message) {
        this(message, null, null, 0);
    }

    DeviceException(String message, String reportedCode, String reportedMessage, int status) {
        super(message);
        this.reportedCode = reportedCode;
        this.reportedMessage = reportedMessage;
        this.status = status;
    }

    String reportedCode() {
        return reportedCode;
    }

    String reportedMessage() {
        return reportedMessage;
    }

    int status() {
        return status;
    }
}
