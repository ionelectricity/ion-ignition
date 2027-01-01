package com.ionelectricity.ignition.lan;

/**
 * One of the relay's relay groups, by its id: {@code "group1"} to {@code "group4"}.
 *
 * <p>Groups are named, never numbered (ion-lan#7). Each channel is in one group, the relays of a
 * group's channels switch together, and each group has one mode ({@link RelayMode}). A group exists
 * while at least one channel is in it.
 */
public enum GroupId {
    GROUP1("group1"),
    GROUP2("group2"),
    GROUP3("group3"),
    GROUP4("group4");

    private final String id;

    GroupId(String id) {
        this.id = id;
    }

    /** The id, {@code "group1"} to {@code "group4"}. */
    public String id() {
        return id;
    }

    /** The id, as {@link #id()}. */
    @Override
    public String toString() {
        return id;
    }

    /**
     * The group with this id: {@code parse("group2")} is {@link #GROUP2}.
     *
     * @throws GroupIdException for anything else, such as {@code "2"} or {@code "group5"}; the
     *     message says which id to write: {@code Relay groups are named, not numbered: write "group2"
     *     or GroupId.GROUP2, not 2.}
     */
    public static GroupId parse(String id) {
        for (GroupId group : values()) {
            if (group.id.equals(id)) {
                return group;
            }
        }
        throw new GroupIdException(Ids.notAnId("group", id));
    }
}
