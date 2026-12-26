package com.querydoctor.parse;

import com.querydoctor.model.query.TextRange;
import java.util.Optional;

/**
 * The statement is outside the supported subset (Section 3.4.2). The message is shown to
 * the user, so it names the construct but never repeats a value from the SQL.
 */
public class UnsupportedSqlException extends Exception {

    private final transient Optional<TextRange> source;

    public UnsupportedSqlException(String reason, Optional<TextRange> source) {
        super(reason);
        this.source = source;
    }

    public UnsupportedSqlException(String reason) {
        this(reason, Optional.empty());
    }

    /** Where the construct stands in the SQL text, when that is known. */
    public Optional<TextRange> source() {
        return source;
    }
}
