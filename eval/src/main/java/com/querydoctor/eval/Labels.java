package com.querydoctor.eval;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * One reviewer's label sheet (eval/LABELING.md): for each statement, which problems it has. Each
 * problem column belongs to exactly one rule.
 */
record Labels(String name, Map<String, Map<String, Boolean>> byStatement) {

    /** Sheet column and the rule that looks for that problem, in the order of the sheet. */
    static final Map<String, String> RULES = new LinkedHashMap<>();

    static {
        RULES.put("full_scan_few_rows", "SeqScanSelectiveFilter");
        RULES.put("sort_for_limit", "SortUnderLimit");
        RULES.put("estimate_gap", "RowEstimateGap");
        RULES.put("many_join_lookups", "NestedLoopManyLookups");
        RULES.put("bitmap_scan_could_be_better", "BitmapHeapScan");
        RULES.put("limit_without_order", "LimitWithoutOrder");
        RULES.put("missing_join_condition", "UnjoinedTable");
        RULES.put("not_equal_condition", "NotEqualCondition");
    }

    /** Reads and checks a sheet. Every message names the file, the statement and the column. */
    static Labels read(Path file) throws IOException {
        List<List<String>> rows = Csv.read(file);
        if (rows.isEmpty()) {
            throw new IOException(file + " is empty.");
        }
        List<String> header = rows.get(0).stream().map(String::trim).toList();
        if (!header.contains("id")) {
            throw new IOException(file + " has no column id.");
        }
        for (String column : RULES.keySet()) {
            if (!header.contains(column)) {
                throw new IOException(file + " has no column " + column + ".");
            }
        }
        Map<String, Map<String, Boolean>> labels = new TreeMap<>();
        for (List<String> row : rows.subList(1, rows.size())) {
            String id = cell(row, header.indexOf("id"));
            if (id.isEmpty()) {
                continue;
            }
            if (labels.containsKey(id)) {
                throw new IOException(file + " has the statement " + id + " twice.");
            }
            Map<String, Boolean> problems = new LinkedHashMap<>();
            for (String column : RULES.keySet()) {
                String value = cell(row, header.indexOf(column));
                if (!value.equals("0") && !value.equals("1")) {
                    throw new IOException(file + ", statement " + id + ", column " + column
                            + ": write 1 or 0" + (value.isEmpty() ? ", the cell is empty." : ", not '" + value + "'."));
                }
                problems.put(column, value.equals("1"));
            }
            labels.put(id, problems);
        }
        return new Labels(file.getFileName().toString(), labels);
    }

    private static String cell(List<String> row, int index) {
        return index < row.size() ? row.get(index).trim() : "";
    }

    /** The rules whose problem the statement has. */
    List<String> rules(String statement) {
        List<String> rules = new ArrayList<>();
        byStatement.get(statement).forEach((column, has) -> {
            if (has) {
                rules.add(RULES.get(column));
            }
        });
        return rules;
    }
}
