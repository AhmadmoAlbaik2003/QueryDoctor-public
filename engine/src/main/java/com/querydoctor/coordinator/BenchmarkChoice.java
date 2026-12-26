package com.querydoctor.coordinator;

import com.querydoctor.model.index.IndexCandidate;
import com.querydoctor.model.index.Recommendation;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/** Picks the recommendations that a benchmark measures. */
final class BenchmarkChoice {

    private BenchmarkChoice() {
    }

    /** Every recommendation, or those that were asked for. */
    static List<Recommendation> choose(List<Recommendation> recommendations, List<String> keys,
            List<String> limitations) {
        if (keys.isEmpty()) {
            return recommendations;
        }
        List<Recommendation> chosen = new ArrayList<>();
        for (String key : keys) {
            Optional<Recommendation> match = recommendations.stream()
                    .filter(r -> names(key, r.candidate())).findFirst();
            match.ifPresentOrElse(chosen::add, () -> limitations.add("The index " + key
                    + " is not recommended on the benchmark database, so it was not measured."));
        }
        return chosen;
    }

    /** The key list alone, or with the table in front, which tells equal keys of two tables apart. */
    private static boolean names(String key, IndexCandidate candidate) {
        return compact(key).equals(compact(candidate.keyList()))
                || compact(key).equals(compact(candidate.relationName() + candidate.keyList()));
    }

    private static String compact(String keyList) {
        return keyList.replaceAll("\\s+", "");
    }
}
