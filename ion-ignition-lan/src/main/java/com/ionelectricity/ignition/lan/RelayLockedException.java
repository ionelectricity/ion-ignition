package com.ionelectricity.ignition.lan;

import java.util.List;

/**
 * A group is locked: a protection tripped ({@link RelayMode#FAULT}), or someone switched it by hand
 * on the panel ({@link RelayMode#LOCAL_CONTROL}). It takes no command until it is released with
 * {@code setMode(RelayMode.MANUAL_OVERRIDE, group)}. Nothing was sent.
 */
public class RelayLockedException extends RelayModeException {
    private static final long serialVersionUID = 1L;

    public RelayLockedException(String message, List<GroupId> groups) {
        super(message, groups);
    }
}
