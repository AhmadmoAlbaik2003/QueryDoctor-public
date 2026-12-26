package com.querydoctor.candidate;

import com.querydoctor.candidate.TableKeys.Key;
import com.querydoctor.model.analysis.AnalysisOptions;
import com.querydoctor.model.index.CandidateSet;
import com.querydoctor.model.index.DroppedCandidate;
import com.querydoctor.model.index.DroppedCandidate.Reason;
import com.querydoctor.model.index.IndexCandidate;
import com.querydoctor.model.plan.PlanFinding;
import com.querydoctor.model.query.QueryFeatures;
import com.querydoctor.model.schema.IndexMetadata;
import com.querydoctor.model.schema.SchemaMetadata;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The search of Listing 3.2, up to the point where the pool is complete. It runs once per
 * table. {@link CandidatePruner} does the rest.
 */
public final class BeamSearchGenerator implements IndexCandidateGenerator {

    private final AnalysisOptions options;

    public BeamSearchGenerator(AnalysisOptions options) {
        this.options = options;
    }

    @Override
    public CandidateSet generate(QueryFeatures features, List<PlanFinding> findings, SchemaMetadata metadata) {
        Map<String, IndexCandidate> pool = new LinkedHashMap<>();
        List<DroppedCandidate> dropped = new ArrayList<>();
        for (TableKeys table : TableKeys.of(features, metadata)) {
            Search search = new Search(table, findings, metadata.indexes());
            search.run();
            search.pool.values().forEach(keys -> pool.putIfAbsent(
                    table.signature(keys), CandidateFactory.create(table, keys, findings)));
            dropped.addAll(search.dropped.values());
        }
        dropped.removeIf(d -> d.reason() == Reason.SEARCH_LIMIT && pool.containsKey(d.candidate().signature()));
        return new CandidateSet(List.copyOf(pool.values()), dropped);
    }

    private final class Search {

        private final TableKeys table;
        private final List<PlanFinding> findings;
        private final List<IndexMetadata> existing;
        /** Canonical keys by signature. */
        private final Map<String, List<Key>> pool = new LinkedHashMap<>();
        private final Map<String, DroppedCandidate> dropped = new LinkedHashMap<>();

        Search(TableKeys table, List<PlanFinding> findings, List<IndexMetadata> existing) {
            this.table = table;
            this.findings = findings;
            this.existing = existing;
        }

        void run() {
            for (String column : table.unsupportedColumns()) {
                drop(List.of(new Key(column, false)), Reason.UNSUPPORTED_COLUMN,
                        "The column is unknown or its type cannot be a B-tree key.");
            }
            Map<String, List<Key>> required = new LinkedHashMap<>();
            table.requiredPatterns().forEach(keys -> addCanonical(keys, required));
            pool.putAll(required);

            Map<String, List<Key>> expanded = new LinkedHashMap<>();
            table.usableKeys().forEach(key -> addCanonical(List.of(key), expanded));
            List<List<Key>> beam = selectDiverseTop(expanded);

            for (int depth = 2; depth <= options.maxKeyColumns(); depth++) {
                expanded.clear();
                for (List<Key> state : beam) {
                    for (Key key : table.usableKeys()) {
                        if (state.stream().noneMatch(k -> k.column().equals(key.column()))) {
                            addCanonical(TableKeys.append(state, List.of(key)), expanded);
                        }
                    }
                }
                expanded.keySet().removeAll(pool.keySet());
                if (expanded.isEmpty()) {
                    break;
                }
                beam = selectDiverseTop(expanded);
            }
        }

        private void addCanonical(List<Key> keys, Map<String, List<Key>> target) {
            List<Key> canonical = table.canonical(keys);
            if (canonical.isEmpty()) {
                return; // For example, a later ORDER BY column alone.
            }
            target.putIfAbsent(table.signature(canonical), canonical);
            if (!canonical.equals(keys) && canonical.size() == keys.size()) {
                drop(keys, Reason.DUPLICATE,
                        "Works the same for this query as " + TableKeys.describe(canonical) + ".");
            }
        }

        /** The best β new states, at most half of them (rounded up) with the same leading key. */
        private List<List<Key>> selectDiverseTop(Map<String, List<Key>> states) {
            List<List<Key>> ordered = new ArrayList<>(states.values());
            ordered.sort(Comparator.<List<Key>>comparingDouble(
                            keys -> -KeyScore.of(table, keys, options.maxKeyColumns(), existing))
                    .thenComparing(table::signature));
            int sameLeader = (options.beamWidth() + 1) / 2;
            Map<String, Integer> leaders = new HashMap<>();
            List<List<Key>> beam = new ArrayList<>();
            for (List<Key> keys : ordered) {
                if (beam.size() < options.beamWidth()
                        && leaders.merge(keys.get(0).column(), 1, Integer::sum) <= sameLeader) {
                    beam.add(keys);
                    pool.put(table.signature(keys), keys);
                } else {
                    drop(keys, Reason.SEARCH_LIMIT, "Other keys with as many columns fit the query better.");
                }
            }
            return beam;
        }

        private void drop(List<Key> keys, Reason reason, String detail) {
            dropped.putIfAbsent(reason + table.signature(keys),
                    new DroppedCandidate(CandidateFactory.create(table, keys, findings), reason, detail));
        }
    }
}
