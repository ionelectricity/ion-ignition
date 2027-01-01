package com.ionelectricity.ignition.lan;

/**
 * Not a channel id. The channels are {@code "channel1"} to {@code "channel4"} ({@link
 * ChannelId#CHANNEL1} to {@link ChannelId#CHANNEL4}): named, never numbered, so {@code "2"} is refused
 * too. The message says which id to write.
 */
public class ChannelIdException extends IonLanException {
    private static final long serialVersionUID = 1L;

    public ChannelIdException(String message) {
        super(message);
    }
}
