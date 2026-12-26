package com.querydoctor.model.query;

import java.util.Optional;

/** A table in the FROM clause. The alias equals the name when the query gives none. */
public record TableRef(Optional<String> schema, String name, String alias) {
}
