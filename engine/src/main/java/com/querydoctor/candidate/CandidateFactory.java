package com.querydoctor.candidate;

import com.querydoctor.candidate.TableKeys.Key;
import com.querydoctor.model.index.IndexCandidate;
import com.querydoctor.model.plan.PlanFinding;
import com.querydoctor.model.query.SqlIdentifiers;
import com.querydoctor.model.query.TextRange;
import com.querydoctor.model.schema.IndexKey;
import com.querydoctor.model.schema.TableMetadata;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

/** Turns a key list into an index candidate and says in words what each key is good for. */
final class CandidateFactory {

    private CandidateFactory() {
    }

    static IndexCandidate create(TableKeys keysOfTable, List<Key> keys, List<PlanFinding> findings) {
        TableMetadata table = keysOfTable.table();
        Optional<String> schema = table.schema().equals("public") ? Optional.empty() : Optional.of(table.schema());
        return new IndexCandidate(table.oid(), SqlIdentifiers.qualified(schema, table.name()), "btree",
                keys.stream().map(key -> IndexKey.column(key.column(), key.descending())).toList(),
                List.of(), Optional.empty(), keysOfTable.signature(keys), rationale(keysOfTable, keys, findings));
    }

    private static String rationale(TableKeys table, List<Key> keys, List<PlanFinding> findings) {
        List<String> parts = new ArrayList<>();
        for (Key key : keys) {
            Set<String> uses = new LinkedHashSet<>();
            table.sameTable().forEach(alias -> addUses(alias, key.column(), alias.sortedKeys(keys), uses));
            if (uses.isEmpty()) {
                uses.add("is used without a direct benefit"); // Such as a later ORDER BY column alone.
            }
            parts.add(key.column() + " " + String.join(" and ", uses));
        }
        String rules = findings.stream()
                .filter(f -> f.sources().stream().anyMatch(source -> isFrom(table, source)))
                .map(PlanFinding::ruleId).distinct().collect(Collectors.joining(", "));
        return String.join("; ", parts) + "." + (rules.isEmpty() ? "" : " Related findings: " + rules + ".");
    }

    private static boolean isFrom(TableKeys table, TextRange source) {
        return table.sameTable().stream().anyMatch(alias -> alias.sources().contains(source));
    }

    private static void addUses(TableKeys table, String column, int sorted, Set<String> uses) {
        if (table.equality().contains(column)) {
            uses.add("is compared with =");
        }
        if (table.join().contains(column)) {
            uses.add("joins another table");
        }
        if (table.range().contains(column)) {
            uses.add("has a range condition");
        }
        int position = table.positionInOrder(column);
        if (position >= 0 && position < sorted) {
            uses.add("gives the ORDER BY order");
        }
    }
}
