package com.querydoctor.candidate;

import com.querydoctor.candidate.TableKeys.Key;
import com.querydoctor.model.query.SqlIdentifiers;
import com.querydoctor.model.schema.IndexMetadata;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** The heuristic score of a key list, from 0 to 1 at best. */
final class KeyScore {

    private static final double W_EQUALITY = 0.35;
    private static final double W_ORDER = 0.25;
    private static final double W_RANGE = 0.20;
    private static final double W_JOIN = 0.10;
    private static final double W_COST = 0.10;

    private KeyScore() {
    }

    /** Equation 3.1. It only steers the search; the planner decides the final ranking. */
    static double of(TableKeys table, List<Key> keys, int maxKeyColumns, List<IndexMetadata> existing) {
        int block = table.leadingEquality(keys);
        double e = table.equality().isEmpty() ? 0 : (double) block / table.equality().size();

        Set<String> lookup = new HashSet<>();
        int next = 0;
        while (next < keys.size() && (table.equality().contains(keys.get(next).column())
                || table.join().contains(keys.get(next).column()))) {
            lookup.add(keys.get(next++).column());
        }
        lookup.retainAll(table.join());
        double j = table.join().isEmpty() ? 0 : (double) lookup.size() / table.join().size();
        double r = next < keys.size() && table.range().contains(keys.get(next).column()) ? 1 : 0;
        double o = table.order().isEmpty() ? 0 : (double) table.sortedKeys(keys) / table.order().size();

        double width = maxKeyColumns == 1 ? 0 : Math.min(1, (keys.size() - 1.0) / (maxKeyColumns - 1));
        double overlap = existing.stream().filter(table::isOnThisTable)
                .mapToDouble(index -> (double) sharedPrefix(keys, index) / keys.size()).max().orElse(0);
        double x = (width + overlap) / 2;
        return W_EQUALITY * e + W_ORDER * o + W_RANGE * r + W_JOIN * j - W_COST * x;
    }

    private static int sharedPrefix(List<Key> keys, IndexMetadata index) {
        int count = 0;
        while (count < keys.size() && count < index.keys().size() && index.keys().get(count).expression()
                .equals(SqlIdentifiers.quote(keys.get(count).column()))) {
            count++;
        }
        return count;
    }
}
