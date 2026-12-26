package com.querydoctor.eval;

import com.querydoctor.db.AdvisedIndex;
import java.io.IOException;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * What one tool says about one statement.
 *
 * @param indexes what to build, all together; empty when the tool suggests nothing
 * @param error   why the tool gave no answer, empty when it did
 */
record Advice(Set<AdvisedIndex> indexes, String error) {

    static final List<String> HEADER = List.of("statement", "tool", "table", "columns", "error");

    boolean answered() {
        return error.isEmpty();
    }

    /** Reads the output of {@code eval/rivals/advise.rb}: statement, then tool. */
    static Map<String, Map<String, Advice>> read(Path file) throws IOException {
        List<List<String>> lines = Csv.read(file);
        if (lines.isEmpty() || !lines.get(0).equals(HEADER)) {
            throw new IOException(file + " is not an advice file: its header must be " + String.join(",", HEADER));
        }
        Map<String, Map<String, Advice>> all = new HashMap<>();
        for (List<String> line : lines.subList(1, lines.size())) {
            if (line.size() != HEADER.size()) {
                throw new IOException(file + " is damaged: " + String.join(",", line));
            }
            Advice advice = all.computeIfAbsent(line.get(0), id -> new HashMap<>())
                    .computeIfAbsent(line.get(1), tool -> new Advice(new LinkedHashSet<>(), line.get(4)));
            if (!line.get(2).isEmpty()) {
                advice.indexes().add(new AdvisedIndex(line.get(2), line.get(3)));
            }
        }
        return all;
    }
}
