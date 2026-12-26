package com.querydoctor.candidate;

import com.querydoctor.model.index.IndexCandidate;
import com.querydoctor.model.query.Predicate;
import com.querydoctor.model.query.Predicate.Kind;
import com.querydoctor.model.query.QueryFeatures;
import com.querydoctor.model.query.SortKey;
import com.querydoctor.model.query.SqlIdentifiers;
import com.querydoctor.model.query.TableRef;
import com.querydoctor.model.query.TextRange;
import com.querydoctor.model.schema.ColumnMetadata;
import com.querydoctor.model.schema.IndexKey;
import com.querydoctor.model.schema.IndexMetadata;
import com.querydoctor.model.schema.SchemaMetadata;
import com.querydoctor.model.schema.TableMetadata;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * What the query asks of one of its tables: which columns are compared with equality, have a
 * range, are joined, or set the order. From this it derives the canonical form (Section 2.10.3) of a
 * key list and the required patterns (Listing 2.4).
 */
final class TableKeys {

    /** One key of an index on this table, with the bare column name. */
    record Key(String column, boolean descending) {
    }

    private final TableMetadata table;
    private final Set<String> equality = new LinkedHashSet<>();
    private final Set<String> range = new LinkedHashSet<>();
    private final Set<String> join = new LinkedHashSet<>();
    /** ORDER BY without the columns that equality fixes; empty when an index cannot give the order. */
    private final List<Key> order = new ArrayList<>();
    private final Set<String> unsupported = new LinkedHashSet<>();
    private final Set<TextRange> sources = new HashSet<>();
    /** The query reads the table under several aliases, so one alias alone cannot judge a key. */
    private final boolean shared;
    /** This and every other alias of the same table, because one index serves them all. */
    private List<TableKeys> sameTable = List.of(this);

    private TableKeys(TableRef ref, TableMetadata table, QueryFeatures features, boolean shared) {
        this.table = table;
        this.shared = shared;
        for (Predicate predicate : features.predicates()) {
            if (predicate.column().tableAlias().equals(ref.alias())) {
                addCondition(predicate.kind(), predicate.column().column(), predicate.source());
            }
            predicate.joinColumn().filter(c -> c.tableAlias().equals(ref.alias()))
                    .ifPresent(c -> addCondition(Kind.JOIN, c.column(), predicate.source()));
        }
        range.removeAll(equality);
        join.removeAll(equality);
        addOrder(ref, features.sortKeys());
    }

    /** One entry per table of the query that the catalog knows. */
    static List<TableKeys> of(QueryFeatures features, SchemaMetadata metadata) {
        List<TableMetadata> all = features.tables().stream()
                .flatMap(ref -> metadata.find(ref).stream()).toList();
        List<TableKeys> result = new ArrayList<>();
        for (TableRef ref : features.tables()) {
            metadata.find(ref).ifPresent(table -> {
                boolean shared = all.stream().filter(t -> t.oid() == table.oid()).count() > 1;
                result.add(new TableKeys(ref, table, features, shared));
            });
        }
        result.forEach(keys -> keys.sameTable =
                result.stream().filter(other -> other.table.oid() == keys.table.oid()).toList());
        return result;
    }

    private void addCondition(Kind kind, String column, TextRange source) {
        if (kind == Kind.NOT_EQUAL || !isUsable(column)) {
            return;
        }
        switch (kind) {
            case EQUALITY -> equality.add(column);
            case RANGE -> range.add(column);
            default -> join.add(column);
        }
        sources.add(source);
    }

    private void addOrder(TableRef ref, List<SortKey> sortKeys) {
        // An index can only give an order on one table with default null placement.
        boolean possible = sortKeys.stream().allMatch(
                key -> key.column().tableAlias().equals(ref.alias()) && key.hasDefaultNullOrder());
        Set<String> seen = new HashSet<>(equality);
        for (SortKey key : possible ? sortKeys : List.<SortKey>of()) {
            String column = key.column().column();
            if (!seen.add(column)) {
                continue; // Constant or already sorted, so it does not change the order.
            }
            if (!isUsable(column)) {
                order.clear();
                return;
            }
            order.add(new Key(column, key.descending()));
            sources.add(key.source());
        }
    }

    private boolean isUsable(String column) {
        boolean usable = table.columns().stream()
                .filter(c -> c.name().equals(column)).anyMatch(ColumnMetadata::btreeKey);
        if (!usable) {
            unsupported.add(column);
        }
        return usable;
    }

    TableMetadata table() {
        return table;
    }

    Set<String> equality() {
        return equality;
    }

    Set<String> range() {
        return range;
    }

    Set<String> join() {
        return join;
    }

    List<Key> order() {
        return order;
    }

    Set<TextRange> sources() {
        return sources;
    }

    List<TableKeys> sameTable() {
        return sameTable;
    }

    Set<String> unsupportedColumns() {
        return unsupported;
    }

    /**
     * Every column that may become a key. An ORDER BY column comes in the requested direction.
     */
    List<Key> usableKeys() {
        Set<String> columns = new LinkedHashSet<>(equality);
        columns.addAll(range);
        order.forEach(key -> columns.add(key.column()));
        columns.addAll(join);
        return columns.stream().map(this::key).toList();
    }

    private Key key(String column) {
        return order.stream().filter(k -> k.column().equals(column)).findFirst()
                .orElse(new Key(column, false));
    }

    /**
     * The required patterns: all equality columns, then the order or one range column. The
     * single-column keys of Listing 2.4 come from the beam search, because as required
     * candidates they would use up a small budget.
     */
    List<List<Key>> requiredPatterns() {
        if (equality.isEmpty()) {
            return List.of();
        }
        List<Key> block = equality.stream().map(column -> new Key(column, false)).toList();
        List<List<Key>> patterns = new ArrayList<>();
        if (!order.isEmpty()) {
            patterns.add(append(block, order));
        }
        for (String column : range) {
            patterns.add(append(block, List.of(new Key(column, false))));
        }
        return patterns.isEmpty() ? List.of(block) : patterns;
    }

    static List<Key> append(List<Key> keys, List<Key> more) {
        List<Key> result = new ArrayList<>(keys);
        result.addAll(more);
        return result;
    }

    /**
     * The representative of all key lists that work the same for this query. An empty result
     * means that the keys cannot help it at all.
     */
    List<Key> canonical(List<Key> keys) {
        if (shared) {
            return keys;
        }
        // 1. The order inside the leading equality block does not matter. Use that of the SQL.
        int block = leadingEquality(keys);
        List<String> sqlOrder = List.copyOf(equality);
        List<Key> result = new ArrayList<>(keys.subList(0, block));
        result.sort(Comparator.comparingInt(key -> sqlOrder.indexOf(key.column())));
        result.replaceAll(key -> new Key(key.column(), false));

        // 2. An index can be read backward, so a fully reversed order is the requested one.
        int sorted = sortedKeys(keys);
        for (Key key : keys.subList(block, keys.size())) {
            int position = positionInOrder(key.column());
            boolean descending = false; // The direction of a key outside the order does not matter.
            if (position >= 0 && position < sorted) {
                descending = order.get(position).descending();
            } else if (position >= 0 && position == sorted) {
                // This key may have ended the order by its wrong direction, so it must stay wrong.
                boolean wrongDirection = sortedKeys(append(result, List.of(order.get(position)))) > sorted;
                descending = wrongDirection && !order.get(position).descending();
            }
            result.add(new Key(key.column(), descending));
        }

        // 3. A trailing key without a condition helps only as part of the order.
        while (!result.isEmpty() && !hasUse(result.get(result.size() - 1), sorted)) {
            result.remove(result.size() - 1);
        }
        return result;
    }

    private boolean hasUse(Key key, int sorted) {
        String column = key.column();
        int position = positionInOrder(column);
        return equality.contains(column) || range.contains(column) || join.contains(column)
                || (position >= 0 && position < sorted);
    }

    int positionInOrder(String column) {
        return order.stream().map(Key::column).toList().indexOf(column);
    }

    int leadingEquality(List<Key> keys) {
        int count = 0;
        while (count < keys.size() && equality.contains(keys.get(count).column())) {
            count++;
        }
        return count;
    }

    /** How many ORDER BY keys the index delivers already sorted, read forward or backward. */
    int sortedKeys(List<Key> keys) {
        int matched = 0;
        boolean backward = false;
        for (Key key : keys) {
            if (equality.contains(key.column())) {
                continue; // Constant in the result, so it does not disturb the order.
            }
            if (matched == order.size() || !order.get(matched).column().equals(key.column())) {
                break;
            }
            boolean reversed = order.get(matched).descending() != key.descending();
            if (matched == 0) {
                backward = reversed;
            } else if (backward != reversed) {
                break;
            }
            matched++;
        }
        return matched;
    }

    /** The existing index that works the same for this query as the given canonical keys. */
    Optional<IndexMetadata> coveredBy(List<Key> canonical, List<IndexMetadata> existing) {
        return existing.stream().filter(this::isOnThisTable)
                .filter(index -> plainKeys(index).map(this::canonical).equals(Optional.of(canonical)))
                .findFirst();
    }

    /** Only a complete, valid B-tree index can replace a candidate. */
    boolean isOnThisTable(IndexMetadata index) {
        return index.tableOid() == table.oid() && index.valid()
                && index.accessMethod().equals("btree") && index.predicate().isEmpty();
    }

    private Optional<List<Key>> plainKeys(IndexMetadata index) {
        List<Key> keys = new ArrayList<>();
        for (IndexKey key : index.keys()) {
            Optional<String> column = table.columns().stream().map(ColumnMetadata::name)
                    .filter(name -> SqlIdentifiers.quote(name).equals(key.expression())).findFirst();
            if (column.isEmpty() || !key.hasDefaultOptions()) {
                return Optional.empty();
            }
            keys.add(new Key(column.get(), key.descending()));
        }
        return Optional.of(keys);
    }

    boolean isTableOf(IndexCandidate candidate) {
        return candidate.relationOid() == table.oid();
    }

    /** The keys of a candidate that was built by {@link CandidateFactory}. */
    List<Key> keysOf(IndexCandidate candidate) {
        return candidate.keys().stream().map(key -> table.columns().stream().map(ColumnMetadata::name)
                .filter(name -> SqlIdentifiers.quote(name).equals(key.expression()))
                .findFirst().map(name -> new Key(name, key.descending())).orElseThrow()).toList();
    }

    String signature(List<Key> keys) {
        return table.oid() + describe(keys);
    }

    static String describe(List<Key> keys) {
        return keys.stream().map(key -> SqlIdentifiers.quote(key.column()) + (key.descending() ? " DESC" : ""))
                .collect(Collectors.joining(", ", "(", ")"));
    }
}
