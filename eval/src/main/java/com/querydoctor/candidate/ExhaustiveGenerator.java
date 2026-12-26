package com.querydoctor.candidate;

import com.querydoctor.candidate.TableKeys.Key;
import com.querydoctor.model.index.CandidateSet;
import com.querydoctor.model.index.IndexCandidate;
import com.querydoctor.model.plan.PlanFinding;
import com.querydoctor.model.query.QueryFeatures;
import com.querydoctor.model.schema.IndexMetadata;
import com.querydoctor.model.schema.SchemaMetadata;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The references of RQ2 (Table 3.13): every ordered key of up to {@code maxWidth} different usable
 * columns of each table, as counted by Equation 2.4. With width 1 these are the single-column
 * candidates. An ORDER BY column keeps its direction, as in the beam search. Keys that an existing
 * index already serves are left out, as in {@link CandidatePruner}. Not used in analysis.
 */
public final class ExhaustiveGenerator implements IndexCandidateGenerator {

    private final int maxWidth;

    public ExhaustiveGenerator(int maxWidth) {
        if (maxWidth < 1) {
            throw new IllegalArgumentException("the width must be at least 1");
        }
        this.maxWidth = maxWidth;
    }

    /** The most usable columns of any table in the statement: m in Equation 2.4. */
    public static int usableColumns(QueryFeatures features, SchemaMetadata metadata) {
        return TableKeys.of(features, metadata).stream().mapToInt(t -> t.usableKeys().size()).max().orElse(0);
    }

    @Override
    public CandidateSet generate(QueryFeatures features, List<PlanFinding> findings, SchemaMetadata metadata) {
        Map<String, IndexCandidate> pool = new LinkedHashMap<>();
        for (TableKeys table : TableKeys.of(features, metadata)) {
            extend(table, new ArrayList<>(), table.usableKeys(), findings, metadata.indexes(), pool);
        }
        return new CandidateSet(List.copyOf(pool.values()), List.of());
    }

    private void extend(TableKeys table, List<Key> prefix, List<Key> usable, List<PlanFinding> findings,
            List<IndexMetadata> existing, Map<String, IndexCandidate> pool) {
        if (prefix.size() == maxWidth) {
            return;
        }
        for (Key key : usable) {
            if (prefix.stream().anyMatch(k -> k.column().equals(key.column()))) {
                continue;
            }
            List<Key> keys = TableKeys.append(prefix, List.of(key));
            List<Key> canonical = table.canonical(keys);
            // As in CandidatePruner: an index that exists already is no suggestion. A hypothetical copy
            // of it can look cheaper than the real one, which would inflate the reference.
            if (canonical.isEmpty() || table.coveredBy(canonical, existing).isEmpty()) {
                pool.putIfAbsent(table.signature(keys), CandidateFactory.create(table, keys, findings));
            }
            extend(table, keys, usable, findings, existing, pool);
        }
    }
}
