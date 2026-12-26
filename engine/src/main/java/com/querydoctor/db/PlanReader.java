package com.querydoctor.db;

import com.querydoctor.db.DatabaseException.Kind;
import com.querydoctor.model.plan.ExecutionPlan;
import com.querydoctor.plan.ExecutionPlanParser;
import com.querydoctor.plan.PlanFormatException;

/** Asks the session for the plan of a checked statement. */
public final class PlanReader {

    private final ExecutionPlanParser parser = new ExecutionPlanParser();

    public ExecutionPlan read(DatabaseSession session, String plannableSql) throws DatabaseException {
        String json = session.explain(plannableSql);
        try {
            return parser.parse(json, session.serverVersion());
        } catch (PlanFormatException e) {
            throw new DatabaseException(Kind.OTHER, e.getMessage());
        }
    }
}
