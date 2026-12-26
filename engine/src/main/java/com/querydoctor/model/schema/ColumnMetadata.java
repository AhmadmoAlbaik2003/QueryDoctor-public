package com.querydoctor.model.schema;

/** @param btreeKey whether the type has a default B-tree operator class; json, for example, has none */
public record ColumnMetadata(String name, String type, boolean btreeKey) {
}
