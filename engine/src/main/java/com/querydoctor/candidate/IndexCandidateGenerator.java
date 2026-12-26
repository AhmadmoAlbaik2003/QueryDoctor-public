package com.querydoctor.candidate;

import com.querydoctor.model.index.CandidateSet;
import com.querydoctor.model.plan.PlanFinding;
import com.querydoctor.model.query.QueryFeatures;
import com.querydoctor.model.schema.SchemaMetadata;
import java.util.List;

/** Proposes indexes for a query. An interface, so that the evaluation can compare strategies. */
public interface IndexCandidateGenerator {

    CandidateSet generate(QueryFeatures features, List<PlanFinding> findings, SchemaMetadata metadata);
}
