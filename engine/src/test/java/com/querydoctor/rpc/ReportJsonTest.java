package com.querydoctor.rpc;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.querydoctor.model.SampleReports;
import com.querydoctor.model.analysis.AnalysisProblem;
import com.querydoctor.model.analysis.AnalysisReport;
import com.querydoctor.model.analysis.AnalysisStage;
import com.querydoctor.model.analysis.AnalysisStatus;
import com.querydoctor.model.index.EvidenceLevel;
import com.querydoctor.model.index.Recommendation.Confidence;
import com.querydoctor.model.plan.EvidenceKind;
import com.querydoctor.model.plan.FindingSeverity;
import com.querydoctor.model.schema.DatabaseInfo;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/**
 * The messages that the extension reads. They are compared with the files in {@code resources/protocol},
 * which {@code extension/test/unit/contract.test.ts} reads too, so that neither side can change alone.
 *
 * <p>After an intended change of the protocol, run {@code mvn test -Dquerydoctor.updateProtocol=true},
 * check the difference in Git and run the tests of the extension.
 */
class ReportJsonTest {

    private static final ObjectMapper JSON = new ObjectMapper().enable(SerializationFeature.INDENT_OUTPUT);
    private static final Path FOLDER = Path.of("src/test/resources/protocol");

    private static void assertMatches(String file, JsonNode message) throws IOException {
        String text = JSON.writeValueAsString(message).replace("\r\n", "\n") + "\n";
        if (Boolean.getBoolean("querydoctor.updateProtocol")) {
            Files.createDirectories(FOLDER);
            Files.writeString(FOLDER.resolve(file), text);
        }
        assertEquals(Files.readString(FOLDER.resolve(file)).replace("\r\n", "\n"), text);
    }

    @Test
    void aReportWithEveryField() throws IOException {
        AnalysisReport everything = SampleReports.with(SampleReports.completed(), AnalysisStatus.PARTIAL,
                new AnalysisProblem("Stopped early.", Optional.of(SampleReports.range("status = 'PAID'"))));
        assertMatches("report-full.json", ReportJson.report(everything));
    }

    @Test
    void aReportWithoutOptionalFields() throws IOException {
        ObjectNode json = ReportJson.report(
                SampleReports.ended(AnalysisStatus.FAILED, "No connection.", Optional.empty()));
        assertMatches("report-minimal.json", json);
        assertFalse(json.toString().contains("null"), "a missing value is left out");
    }

    @Test
    void aBenchmarkWithEveryField() throws IOException {
        assertMatches("benchmark-full.json", ReportJson.benchmark(SampleReports.benchmark(
                SampleReports.measured(1.0, true, SampleReports.tested().evaluation()))));
    }

    @Test
    void aBenchmarkWithoutOptionalFields() throws IOException {
        assertMatches("benchmark-minimal.json", ReportJson.benchmark(SampleReports.refused()));
        assertFalse(ReportJson.benchmark(SampleReports.benchmark(SampleReports.measured(1.0, true, Optional.empty())))
                .at("/results/0").has("directionAgrees"), "nothing was predicted, so nothing can agree");
    }

    @Test
    void theSqlIsNotRepeated() {
        String json = ReportJson.report(SampleReports.completed()).toString();
        assertFalse(json.contains("PAID"), json);
    }

    @Test
    void aDatabaseWithAndWithoutHypoPg() {
        assertEquals("{\"serverVersion\":\"18.7\",\"hypoPgVersion\":\"1.4.6\"}",
                ReportJson.database(new DatabaseInfo("18.7", Optional.of("1.4.6"))).toString());
        assertEquals("{\"serverVersion\":\"18.7\"}",
                ReportJson.database(new DatabaseInfo("18.7", Optional.empty())).toString());
    }

    /** The extension refuses a report with a value that it does not know. */
    @Test
    void theNamesOfAllValues() throws IOException {
        ObjectNode json = JSON.createObjectNode();
        for (Enum<?>[] values : new Enum<?>[][] {AnalysisStatus.values(), FindingSeverity.values(),
                EvidenceLevel.values(), Confidence.values(), EvidenceKind.values(), AnalysisStage.values()}) {
            json.set(values[0].getDeclaringClass().getSimpleName(),
                    JSON.valueToTree(Arrays.stream(values).map(Enum::name).toList()));
        }
        assertMatches("values.json", json);
    }
}
