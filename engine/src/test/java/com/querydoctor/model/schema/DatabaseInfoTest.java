package com.querydoctor.model.schema;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Optional;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** Only PostgreSQL 18 is supported (Section 3.4.2, NFR-04), so any other version needs a warning. */
class DatabaseInfoTest {

    private static Optional<String> warning(String version) {
        return new DatabaseInfo(version, Optional.empty()).versionWarning();
    }

    @ParameterizedTest
    @ValueSource(strings = {"18", "18.7", "18.7 (Debian 18.7-1.pgdg12+1)", "18beta1"})
    void theSupportedVersionNeedsNoWarning(String version) {
        assertEquals(Optional.empty(), warning(version));
    }

    @ParameterizedTest
    @ValueSource(strings = {"17.6", "16.10 (Ubuntu 16.10-1)", "19beta1", "9.18", "180.1", "1.18", "unknown", ""})
    void everyOtherVersionIsNamed(String version) {
        String text = warning(version).orElseThrow();
        assertTrue(text.contains("PostgreSQL " + version.split(" ")[0]), text);
        assertTrue(text.contains("only with PostgreSQL 18"), text);
    }
}
