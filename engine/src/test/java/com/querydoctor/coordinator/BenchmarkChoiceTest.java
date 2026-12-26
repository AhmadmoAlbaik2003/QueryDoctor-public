package com.querydoctor.coordinator;

import static com.querydoctor.model.SampleReports.tested;
import static org.junit.jupiter.api.Assertions.assertEquals;

import com.querydoctor.model.index.EvidenceLevel;
import com.querydoctor.model.index.IndexCandidate;
import com.querydoctor.model.index.Recommendation;
import com.querydoctor.model.index.Recommendation.Confidence;
import com.querydoctor.model.schema.IndexKey;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/** Which recommendations a benchmark measures. */
class BenchmarkChoiceTest {

    private static final Recommendation ORDERS = tested();
    /** The same keys on another table. */
    private static final Recommendation ARCHIVE = new Recommendation(new IndexCandidate(2, "archive", "btree",
            ORDERS.candidate().keys(), List.of(), Optional.empty(), "x", ""),
            Optional.empty(), EvidenceLevel.E1_HEURISTIC, Confidence.LOW, List.of());
    private static final Recommendation SINGLE = new Recommendation(new IndexCandidate(1, "orders", "btree",
            List.of(IndexKey.column("status", false)), List.of(), Optional.empty(), "y", ""),
            Optional.empty(), EvidenceLevel.E1_HEURISTIC, Confidence.LOW, List.of());
    private static final List<Recommendation> ALL = List.of(ORDERS, ARCHIVE, SINGLE);

    private final List<String> limitations = new ArrayList<>();

    private List<Recommendation> choose(String... keys) {
        return BenchmarkChoice.choose(ALL, List.of(keys), limitations);
    }

    @Test
    void withoutANameAllAreMeasured() {
        assertEquals(ALL, choose());
    }

    @Test
    void theKeysAloneMeanTheBestIndexWithThem() {
        assertEquals(List.of(ORDERS), choose("(customer_id, status, created_at DESC)"));
        assertEquals(List.of(ORDERS), choose("( customer_id,status,\n created_at  DESC )"));
    }

    @Test
    void theTableTellsEqualKeysApart() {
        assertEquals(List.of(ARCHIVE), choose("archive (customer_id, status, created_at DESC)"));
    }

    @Test
    void theOrderOfTheRequestCounts() {
        assertEquals(List.of(SINGLE, ORDERS), choose("(status)", "orders (customer_id, status, created_at DESC)"));
        assertEquals(List.of(), limitations);
    }

    @Test
    void anIndexThatIsNotRecommendedIsNamed() {
        assertEquals(List.of(SINGLE), choose("(status DESC)", "(status)"));
        assertEquals(1, limitations.size());
        assertEquals("The index (status DESC) is not recommended on the benchmark database, so it was not measured.",
                limitations.get(0));
    }
}
