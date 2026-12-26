package com.querydoctor.model.analysis;

import com.querydoctor.model.query.TextRange;
import java.util.Optional;

/**
 * Why an analysis stopped early, in words for the user.
 *
 * @param source the part of the SQL behind it, when that is known
 */
public record AnalysisProblem(String message, Optional<TextRange> source) {

    public static AnalysisProblem of(String message) {
        return new AnalysisProblem(message, Optional.empty());
    }

    /** The message of the error could repeat SQL, so only its kind is shown. */
    public static AnalysisProblem unexpected(RuntimeException e) {
        return of("The engine failed unexpectedly (" + e.getClass().getSimpleName() + ").");
    }
}
