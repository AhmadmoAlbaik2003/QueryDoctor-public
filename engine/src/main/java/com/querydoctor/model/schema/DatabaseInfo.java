package com.querydoctor.model.schema;

import java.util.Optional;

/** What the engine connected to (FR-02). */
public record DatabaseInfo(String serverVersion, Optional<String> hypoPgVersion) {

    /** The only major version that the rules and tests cover (NFR-04). */
    private static final int SUPPORTED_MAJOR = 18;

    /** A note for the user when the server has another major version. */
    public Optional<String> versionWarning() {
        if (serverVersion.matches(SUPPORTED_MAJOR + "(\\D.*)?")) {
            return Optional.empty();
        }
        return Optional.of("This server runs PostgreSQL " + serverVersion.split(" ")[0]
                + ". QueryDoctor was tested only with PostgreSQL " + SUPPORTED_MAJOR
                + ", so its findings and suggestions may be less reliable here.");
    }
}
