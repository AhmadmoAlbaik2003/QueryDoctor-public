package com.querydoctor.plan;

/** The text is not a usable EXPLAIN (FORMAT JSON) plan. The message never repeats the text. */
public class PlanFormatException extends Exception {

    public PlanFormatException(String reason) {
        super(reason);
    }
}
