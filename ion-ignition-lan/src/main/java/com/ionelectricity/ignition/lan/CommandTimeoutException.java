package com.ionelectricity.ignition.lan;

import java.util.List;

/**
 * The relay accepted a command but didn't report the change in time. The relay keeps the command
 * and may still carry it out.
 */
public class CommandTimeoutException extends IonLanException {
    private static final long serialVersionUID = 1L;

    private final List<GroupId> groups;

    public CommandTimeoutException(String message, List<GroupId> groups) {
        super(message);
        this.groups = List.copyOf(groups);
    }

    /** The ids of the groups that didn't get there, in id order. */
    public List<GroupId> groups() {
        return groups;
    }
}
