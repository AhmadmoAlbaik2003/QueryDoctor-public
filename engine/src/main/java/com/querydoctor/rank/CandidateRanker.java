package com.querydoctor.rank;

import com.querydoctor.model.index.CandidateEvaluation;
import com.querydoctor.model.index.DroppedCandidate;
import com.querydoctor.model.index.DroppedCandidate.Reason;
import com.querydoctor.model.index.EvaluationStatus;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

/**
 * Orders the tested candidates by gain (Section 3.7.5). Two gains that differ by at most the
 * noise threshold count as equal, and then the order of the shortlist decides. Otherwise a tiny
 * cost difference could put an index that suits only the given values above one that covers all
 * conditions of the query.
 */
public final class CandidateRanker {

    private final double noise;

    /** @param noiseThreshold ε, as a share of the baseline cost */
    public CandidateRanker(double noiseThreshold) {
        this.noise = noiseThreshold;
    }

    /**
     * @param ranked  best first; candidates without a trial result come last
     * @param dropped tested candidates that are not worth recommending
     */
    public record Ranking(List<CandidateEvaluation> ranked, List<DroppedCandidate> dropped) {

        public Ranking {
            ranked = List.copyOf(ranked);
            dropped = List.copyOf(dropped);
        }
    }

    /** @param evaluations in the order of the shortlist */
    public Ranking rank(List<CandidateEvaluation> evaluations) {
        List<CandidateEvaluation> useful = new ArrayList<>();
        List<CandidateEvaluation> untested = new ArrayList<>();
        List<DroppedCandidate> dropped = new ArrayList<>();
        for (CandidateEvaluation evaluation : evaluations) {
            if (evaluation.status() != EvaluationStatus.EVALUATED) {
                untested.add(evaluation);
            } else if (gain(evaluation) < noise) {
                dropped.add(drop(evaluation, Reason.NO_SHOWN_BENEFIT, evaluation.candidateUsedInPlan()
                        ? "Tested, but the estimated gain is too small to count."
                        : "Tested, but the planner would not use it."));
            } else {
                useful.add(evaluation);
            }
        }

        List<CandidateEvaluation> remaining = new ArrayList<>();
        for (CandidateEvaluation evaluation : useful) {
            Optional<CandidateEvaluation> better = useful.stream()
                    .filter(other -> dominates(other, evaluation))
                    .max(Comparator.comparingDouble(CandidateRanker::gain));
            if (better.isPresent()) {
                dropped.add(drop(evaluation, Reason.DOMINATED, String.format(Locale.ROOT,
                        "Tested at %.1f%% lower cost, but %s reaches %.1f%% and is not larger.",
                        100 * gain(evaluation), better.get().candidate().keyList(), 100 * gain(better.get()))));
            } else {
                remaining.add(evaluation);
            }
        }

        List<CandidateEvaluation> ranked = new ArrayList<>();
        while (!remaining.isEmpty()) {
            double best = remaining.stream().mapToDouble(CandidateRanker::gain).max().orElseThrow();
            List<CandidateEvaluation> equal = remaining.stream().filter(e -> gain(e) >= best - noise).toList();
            ranked.addAll(equal);
            remaining.removeAll(equal);
        }
        ranked.addAll(untested);
        return new Ranking(ranked, dropped);
    }

    private static double gain(CandidateEvaluation evaluation) {
        return evaluation.reduction().orElse(0);
    }

    /** The Pareto filter of Section 2.10.6, for gains that differ by more than the noise. */
    private boolean dominates(CandidateEvaluation a, CandidateEvaluation b) {
        return gain(a) > gain(b) + noise && a.estimatedSizeBytes().isPresent() && b.estimatedSizeBytes().isPresent()
                && a.estimatedSizeBytes().get() <= b.estimatedSizeBytes().get();
    }

    private static DroppedCandidate drop(CandidateEvaluation evaluation, Reason reason, String detail) {
        return new DroppedCandidate(evaluation.candidate(), reason, detail, Optional.of(evaluation));
    }
}
