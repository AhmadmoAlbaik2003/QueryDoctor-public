package com.querydoctor.candidate;

import com.querydoctor.candidate.TableKeys.Key;
import com.querydoctor.model.analysis.AnalysisOptions;
import com.querydoctor.model.index.CandidateEvaluation;
import com.querydoctor.model.index.CandidateSet;
import com.querydoctor.model.index.DroppedCandidate;
import com.querydoctor.model.index.DroppedCandidate.Reason;
import com.querydoctor.model.index.EvaluationStatus;
import com.querydoctor.model.index.IndexCandidate;
import com.querydoctor.model.query.QueryFeatures;
import com.querydoctor.model.schema.IndexMetadata;
import com.querydoctor.model.schema.SchemaMetadata;
import com.querydoctor.model.schema.TableMetadata;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * The second part of Listing 3.2: removes candidates that an existing index already covers and
 * fills the planner-call budget P. An index can save at most the reading of its own table, so the
 * tables take turns, the largest first. Each table offers its required patterns first, then the best
 * candidate of each family (same leading column), then the best of the rest.
 */
public final class CandidatePruner {

    private final AnalysisOptions options;

    public CandidatePruner(AnalysisOptions options) {
        this.options = options;
    }

    private record Scored(IndexCandidate candidate, double score, boolean required) {

        String family() {
            return candidate.keys().get(0).expression();
        }
    }

    public CandidateSet shortlist(CandidateSet pool, QueryFeatures features, SchemaMetadata metadata) {
        List<TableKeys> tables = TableKeys.of(features, metadata);
        List<DroppedCandidate> dropped = new ArrayList<>(pool.dropped());
        List<Scored> open = new ArrayList<>();
        for (IndexCandidate candidate : pool.kept()) {
            Optional<IndexMetadata> covering = covering(candidate, tables, metadata);
            if (covering.isPresent()) {
                dropped.add(new DroppedCandidate(candidate, Reason.ALREADY_COVERED,
                        "The existing index " + covering.get().name() + " already does this job."));
            } else {
                open.add(score(candidate, tables, metadata));
            }
        }
        open.sort(Comparator.comparingDouble((Scored s) -> -s.score())
                .thenComparing(s -> s.candidate().signature()));

        List<Scored> inTurn = takeTurns(open, tables);
        int budget = Math.min(options.plannerCallBudget(), inTurn.size());
        for (Scored scored : inTurn.subList(budget, inTurn.size())) {
            dropped.add(new DroppedCandidate(scored.candidate(), Reason.BUDGET,
                    "Not tested, because the limit of " + options.plannerCallBudget() + " indexes per query was reached.",
                    Optional.of(CandidateEvaluation.notEvaluated(scored.candidate(), EvaluationStatus.SKIPPED_BUDGET))));
        }
        return new CandidateSet(inTurn.subList(0, budget).stream().map(Scored::candidate).toList(), dropped);
    }

    /** @param open best score first */
    private static List<Scored> takeTurns(List<Scored> open, List<TableKeys> tables) {
        List<Deque<Scored>> queues = tables.stream().map(TableKeys::table).distinct()
                .sorted(Comparator.comparingLong(CandidatePruner::rows).reversed())
                .map(table -> inOrder(open.stream()
                        .filter(s -> s.candidate().relationOid() == table.oid()).toList()))
                .toList();
        List<Scored> result = new ArrayList<>();
        while (result.size() < open.size()) {
            queues.stream().filter(queue -> !queue.isEmpty()).forEach(queue -> result.add(queue.poll()));
        }
        return result;
    }

    /** A table that was never analyzed may be large, so it does not have to wait. */
    private static long rows(TableMetadata table) {
        return table.estimatedRows().orElse(Long.MAX_VALUE);
    }

    /** The candidates of one table: required patterns, then one of each family, then the rest. */
    private static Deque<Scored> inOrder(List<Scored> ofTable) {
        Set<Scored> order = new LinkedHashSet<>(ofTable.stream().filter(Scored::required).toList());
        Set<String> families = new HashSet<>();
        ofTable.stream().filter(s -> !order.contains(s)).toList().stream()
                .filter(s -> families.add(s.family())).forEach(order::add);
        order.addAll(ofTable);
        return new ArrayDeque<>(order);
    }

    /** In a self-join the same index can serve two aliases, so the better score counts. */
    private Scored score(IndexCandidate candidate, List<TableKeys> tables, SchemaMetadata metadata) {
        double best = Double.NEGATIVE_INFINITY;
        boolean required = false;
        for (TableKeys table : tables) {
            if (table.isTableOf(candidate)) {
                List<Key> keys = table.keysOf(candidate);
                best = Math.max(best, KeyScore.of(table, keys, options.maxKeyColumns(), metadata.indexes()));
                required |= table.requiredPatterns().stream().map(table::canonical).anyMatch(keys::equals);
            }
        }
        return new Scored(candidate, best, required);
    }

    private static Optional<IndexMetadata> covering(
            IndexCandidate candidate, List<TableKeys> tables, SchemaMetadata metadata) {
        return tables.stream().filter(table -> table.isTableOf(candidate))
                .flatMap(table -> table.coveredBy(table.keysOf(candidate), metadata.indexes()).stream())
                .findFirst();
    }
}
