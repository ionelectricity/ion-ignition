/**
 * The LAN API of the iON 4-Circuit Smart Relay (iON Circuits), as ion-lan 0.3 speaks it, for the
 * Ignition module: {@link com.ionelectricity.ignition.lan.CircuitsClient} and what it returns.
 *
 * <p>Channels and relay groups are named, never numbered: {@link
 * com.ionelectricity.ignition.lan.ChannelId} and {@link com.ionelectricity.ignition.lan.GroupId},
 * and maps keyed by them. Plain Java 17, with Gson; no Ignition classes.
 */
package com.ionelectricity.ignition.lan;
