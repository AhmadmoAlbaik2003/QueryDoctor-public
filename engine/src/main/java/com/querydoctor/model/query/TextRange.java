package com.querydoctor.model.query;

/** A part of the submitted SQL, as character offsets. The end is exclusive. */
public record TextRange(int start, int end) {

    public TextRange {
        if (start < 0 || end < start) {
            throw new IllegalArgumentException("invalid range " + start + ".." + end);
        }
    }
}
