package com.querydoctor.model.query;

/** A sample value for one placeholder; the first one in the list belongs to $1. */
public record TypedParameter(String type, String value) {

    /** Leaves the value out, because SQL values must never reach a log (NFR-02). */
    @Override
    public String toString() {
        return "TypedParameter[type=" + type + "]";
    }
}
