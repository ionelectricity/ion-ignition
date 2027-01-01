package com.ionelectricity.ignition.lan;

/**
 * One of the relay's four channels, by its id: {@code "channel1"} to {@code "channel4"}.
 *
 * <p>Channels are named, never numbered (ion-lan#7). The relay measures each channel; its relay
 * switches with the other channels of its relay group ({@link GroupId}).
 */
public enum ChannelId {
    CHANNEL1("channel1"),
    CHANNEL2("channel2"),
    CHANNEL3("channel3"),
    CHANNEL4("channel4");

    private final String id;

    ChannelId(String id) {
        this.id = id;
    }

    /** The id, {@code "channel1"} to {@code "channel4"}. */
    public String id() {
        return id;
    }

    /** The id, as {@link #id()}. */
    @Override
    public String toString() {
        return id;
    }

    /**
     * The channel with this id: {@code parse("channel2")} is {@link #CHANNEL2}.
     *
     * @throws ChannelIdException for anything else, such as {@code "2"} or {@code "channel5"}; the
     *     message says which id to write
     */
    public static ChannelId parse(String id) {
        for (ChannelId channel : values()) {
            if (channel.id.equals(id)) {
                return channel;
            }
        }
        throw new ChannelIdException(Ids.notAnId("channel", id));
    }
}
