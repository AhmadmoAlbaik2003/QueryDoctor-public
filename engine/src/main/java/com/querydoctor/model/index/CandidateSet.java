package com.querydoctor.model.index;

import java.util.List;

/** The candidates that a stage passes on, and all that were dropped so far. */
public record CandidateSet(List<IndexCandidate> kept, List<DroppedCandidate> dropped) {

    public CandidateSet {
        kept = List.copyOf(kept);
        dropped = List.copyOf(dropped);
    }
}
