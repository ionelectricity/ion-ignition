package com.ionelectricity.ignition.lan;

/**
 * A relay's address, as ion-lan reads it: "host", "host:port", "[IPv6]:port" or
 * "http(s)://host:port".
 *
 * @param scheme "http" or "https", or null when the address doesn't say
 * @param host the host name or IP address, without brackets
 * @param port the port, or 0 when the address doesn't say
 */
record Address(String scheme, String host, int port) {

    static Address parse(String address) {
        if (address == null || address.isBlank()) {
            throw new IllegalArgumentException("Give the relay's address, for example \"192.168.1.50\".");
        }
        String text = address.strip();
        String scheme = null;
        for (String name : new String[] {"https", "http"}) {
            if (text.regionMatches(true, 0, name + "://", 0, name.length() + 3)) {
                scheme = name;
                text = text.substring(name.length() + 3);
                break;
            }
        }
        while (text.endsWith("/")) {
            text = text.substring(0, text.length() - 1);
        }
        String shown = "\"" + address + "\"";
        if (text.chars().anyMatch(c -> "/?#@".indexOf(c) >= 0)) {
            throw new IllegalArgumentException(shown + ": give only the relay's address, without a path.");
        }
        String host;
        int port = 0;
        if (text.startsWith("[")) { // [IPv6] or [IPv6]:port
            int end = text.indexOf(']');
            String rest = end < 0 ? "" : text.substring(end + 1);
            if (end < 0 || (!rest.isEmpty() && !rest.startsWith(":"))) {
                throw new IllegalArgumentException(shown + " is not a valid address.");
            }
            host = text.substring(1, end);
            if (!rest.isEmpty()) {
                port = port(rest.substring(1), shown);
            }
        } else if (text.chars().filter(c -> c == ':').count() == 1) { // host:port
            int colon = text.indexOf(':');
            host = text.substring(0, colon);
            port = port(text.substring(colon + 1), shown);
        } else { // a name, an IPv4 address, or an IPv6 address without brackets
            host = text;
        }
        if (host.isEmpty()) {
            throw new IllegalArgumentException(shown + " has no host.");
        }
        return new Address(scheme, host, port);
    }

    private static int port(String text, String shown) {
        if (!text.matches("[0-9]{1,5}") || Integer.parseInt(text) < 1 || Integer.parseInt(text) > 65535) {
            throw new IllegalArgumentException(shown + " has no valid port number.");
        }
        return Integer.parseInt(text);
    }

    /** The host as it goes in a URL: an IPv6 address in brackets. */
    static String urlHost(String host) {
        return host.indexOf(':') >= 0 ? "[" + host + "]" : host;
    }
}
