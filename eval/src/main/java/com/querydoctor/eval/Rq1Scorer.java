package com.querydoctor.eval;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Agreement between reviewers and accuracy of the rules against the reference labels (Table 3.13). */
final class Rq1Scorer {

    private Rq1Scorer() {
    }

    /** Cohen's kappa of two raters on yes/no decisions. Kappa is NaN when it is not defined. */
    record Agreement(String column, int n, double observed, double expected, double kappa) {
    }

    /** Counts for one rule; "all" adds up every rule. A share without a denominator is NaN. */
    record Score(String rule, int tp, int fp, int fn, int tn) {
        double precision() {
            return ratio(tp, tp + fp);
        }

        double recall() {
            return ratio(tp, tp + fn);
        }

        double f1() {
            return ratio(2 * tp, 2 * tp + fp + fn);
        }
    }

    /** Statements without any labelled problem, and how many of them got no finding at all. */
    record Silence(int problemFree, int silent) {
        double share() {
            return ratio(silent, problemFree);
        }
    }

    static Agreement kappa(String column, List<Boolean> a, List<Boolean> b) {
        if (a.size() != b.size() || a.isEmpty()) {
            throw new IllegalArgumentException("kappa needs two equally long, non-empty lists");
        }
        int n = a.size();
        int agree = 0;
        int yesA = 0;
        int yesB = 0;
        for (int i = 0; i < n; i++) {
            agree += a.get(i) == b.get(i) ? 1 : 0;
            yesA += a.get(i) ? 1 : 0;
            yesB += b.get(i) ? 1 : 0;
        }
        double observed = (double) agree / n;
        double pA = (double) yesA / n;
        double pB = (double) yesB / n;
        double expected = pA * pB + (1 - pA) * (1 - pB);
        double kappa = expected == 1 ? Double.NaN : (observed - expected) / (1 - expected);
        return new Agreement(column, n, observed, expected, kappa);
    }

    /** Kappa per problem column, then over all cells together. Both sheets must have the same statements. */
    static List<Agreement> agreement(Labels a, Labels b) {
        requireSameStatements(a.byStatement().keySet(), b.byStatement().keySet(), a.name(), b.name());
        List<Agreement> result = new ArrayList<>();
        List<Boolean> allA = new ArrayList<>();
        List<Boolean> allB = new ArrayList<>();
        for (String column : Labels.RULES.keySet()) {
            List<Boolean> colA = new ArrayList<>();
            List<Boolean> colB = new ArrayList<>();
            for (String statement : a.byStatement().keySet()) {
                colA.add(a.byStatement().get(statement).get(column));
                colB.add(b.byStatement().get(statement).get(column));
            }
            result.add(kappa(column, colA, colB));
            allA.addAll(colA);
            allB.addAll(colB);
        }
        result.add(kappa("all", allA, allB));
        return result;
    }

    /** Cells where the two sheets differ, as statement and column. */
    static List<List<String>> disagreements(Labels a, Labels b) {
        List<List<String>> cells = new ArrayList<>();
        a.byStatement().forEach((statement, problems) -> problems.forEach((column, value) -> {
            boolean other = b.byStatement().get(statement).get(column);
            if (value != other) {
                cells.add(List.of(statement, column, value ? "1" : "0", other ? "1" : "0"));
            }
        }));
        return cells;
    }

    /**
     * Scores per rule and in all against the reference. A statement with no labelled problem counts
     * as silent only when it got no finding of any rule.
     *
     * @param found rules that fired, by statement; it must cover the same statements as the reference
     */
    static List<Score> score(Labels reference, Map<String, Set<String>> found) {
        requireSameStatements(reference.byStatement().keySet(), found.keySet(), reference.name(), "the findings");
        List<Score> scores = new ArrayList<>();
        int[] all = new int[4];
        for (String rule : Labels.RULES.values()) {
            int[] c = new int[4];
            for (String statement : reference.byStatement().keySet()) {
                boolean labelled = reference.rules(statement).contains(rule);
                boolean fired = found.get(statement).contains(rule);
                c[labelled ? (fired ? 0 : 2) : (fired ? 1 : 3)]++;
            }
            scores.add(new Score(rule, c[0], c[1], c[2], c[3]));
            for (int i = 0; i < 4; i++) {
                all[i] += c[i];
            }
        }
        scores.add(new Score("all", all[0], all[1], all[2], all[3]));
        return scores;
    }

    static Silence silence(Labels reference, Map<String, Set<String>> found) {
        int problemFree = 0;
        int silent = 0;
        for (String statement : reference.byStatement().keySet()) {
            if (reference.rules(statement).isEmpty()) {
                problemFree++;
                silent += found.get(statement).isEmpty() ? 1 : 0;
            }
        }
        return new Silence(problemFree, silent);
    }

    private static void requireSameStatements(Set<String> a, Set<String> b, String nameA, String nameB) {
        if (!a.equals(b)) {
            List<String> onlyA = a.stream().filter(s -> !b.contains(s)).sorted().toList();
            List<String> onlyB = b.stream().filter(s -> !a.contains(s)).sorted().toList();
            throw new IllegalArgumentException(nameA + " and " + nameB + " cover different statements. Only in "
                    + nameA + ": " + onlyA + ". Only in " + nameB + ": " + onlyB + ".");
        }
    }

    private static double ratio(int part, int whole) {
        return whole == 0 ? Double.NaN : (double) part / whole;
    }
}
