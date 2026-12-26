package com.querydoctor.coordinator;

import com.querydoctor.db.DatabaseException;
import com.querydoctor.db.DatabaseException.Kind;
import com.querydoctor.db.DatabaseSession;
import com.querydoctor.model.analysis.AnalysisStage;
import java.util.function.Consumer;

/** Lets another thread follow and cancel one analysis. Use a new object for every request. */
public final class AnalysisControl {

    private final Consumer<AnalysisStage> progress;
    private boolean cancelled;
    private DatabaseSession session;

    /** @param progress called at the start of each stage, on the thread of the analysis */
    public AnalysisControl(Consumer<AnalysisStage> progress) {
        this.progress = progress;
    }

    /** Stops the analysis soon, also in the middle of a database call. May be called repeatedly. */
    public synchronized void cancel() {
        cancelled = true;
        if (session != null) {
            session.cancel();
        }
    }

    void enter(AnalysisStage stage) throws DatabaseException {
        throwIfCancelled();
        progress.accept(stage);
    }

    synchronized void throwIfCancelled() throws DatabaseException {
        if (cancelled) {
            throw new DatabaseException(Kind.CANCELLED, "The analysis was cancelled.");
        }
    }

    /** From now on {@link #cancel} also stops this session; {@code null} ends that. */
    synchronized void attach(DatabaseSession current) {
        session = current;
        if (cancelled && session != null) {
            session.cancel();
        }
    }
}
