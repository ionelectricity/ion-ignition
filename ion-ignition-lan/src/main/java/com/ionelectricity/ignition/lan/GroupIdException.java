package com.ionelectricity.ignition.lan;

/**
 * Not a relay group id, or a group that doesn't exist. The groups are {@code "group1"} to {@code
 * "group4"} ({@link GroupId#GROUP1} to {@link GroupId#GROUP4}): named, never numbered, so {@code "2"}
 * is refused too. A group exists while at least one channel is in it.
 */
public class GroupIdException extends IonLanException {
    private static final long serialVersionUID = 1L;

    public GroupIdException(String message) {
        super(message);
    }
}
