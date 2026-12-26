package com.querydoctor.eval;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.querydoctor.parse.SqlFeatureExtractor;
import com.querydoctor.parse.UnsupportedSqlException;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** Which TPC-H statements the supported subset covers, as {@code eval/tpch/README.md} says. */
class TpchStatementsTest {

    private static List<Path> files(String folder) throws IOException {
        return FindingsCollector.statements(Path.of("tpch", folder));
    }

    @Test
    void everyOfficialQueryIsRefusedWithAReason() throws Exception {
        assertEquals(22, files("official").size());
        for (Path file : files("official")) {
            String sql = Files.readString(file);
            UnsupportedSqlException e = assertThrows(UnsupportedSqlException.class,
                    () -> new SqlFeatureExtractor().extract(sql, List.of()), file.toString());
            assertFalse(e.getMessage().isBlank(), file.toString());
        }
    }

    @ParameterizedTest
    @CsvSource({"templates,36", "reduced,16", "reduced-large,3"})
    void everyOtherStatementIsSupported(String folder, int count) throws Exception {
        assertEquals(count, files(folder).size());
        for (Path file : files(folder)) {
            String sql = Files.readString(file);
            assertDoesNotThrow(() -> new SqlFeatureExtractor().extract(sql, List.of()), file.toString());
        }
    }
}
