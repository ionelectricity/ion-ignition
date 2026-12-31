package com.ionelectricity.ignition.lan;

import java.util.List;

/**
 * The groups' modes don't allow the command: a group that follows its schedule or demand management
 * ignores switch commands, a mode change is still under way, or the relay refused a mode change.
 * Nothing was sent, or the relay refused it.
 */
public class RelayModeException extends IonLanException {
    private static final long serialVersionUID = 1L;

    private final List<GroupId> groups;

    public RelayModeException(String message, List<GroupId> groups) {
        super(message);
        this.groups = List.copyOf(groups);
    }

    /** The ids of the groups concerned, in id order. */
    public List<GroupId> groups() {
        return groups;
    }
}
