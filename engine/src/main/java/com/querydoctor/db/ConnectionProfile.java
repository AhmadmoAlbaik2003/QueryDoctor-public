package com.querydoctor.db;

import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Where and how to connect.
 *
 * @param schema          schema in which table names without a schema are looked up
 * @param rootCertificate file with the certificate authority of a remote server; without it, the
 *                        server needs a certificate from a public authority
 */
public record ConnectionProfile(
        String id, String host, int port, String database, String user, String password, String schema,
        Optional<String> rootCertificate) {

    private static final Set<String> THIS_COMPUTER = Set.of("localhost", "127.0.0.1", "::1");

    /** A host name or address. The driver puts it into a URL, where more could change the settings. */
    private static final Pattern HOST = Pattern.compile("[A-Za-z0-9._:-]{1,255}");

    public ConnectionProfile {
        if (!HOST.matcher(host).matches()) {
            throw new IllegalArgumentException("The host must be a plain host name or IP address.");
        }
    }

    public ConnectionProfile(
            String id, String host, int port, String database, String user, String password, String schema) {
        this(id, host, port, database, user, password, schema, Optional.empty());
    }

    /** A remote server must prove its identity (Section 3.9). */
    boolean isRemote() {
        return !THIS_COMPUTER.contains(host.toLowerCase(Locale.ROOT));
    }

    /** Leaves out the password and everything that tells where the database is. */
    @Override
    public String toString() {
        return "ConnectionProfile[id=" + id + "]";
    }
}
