package com.resumetailor.domain.model;

/** Answers to the 7 design questions for a piece of work. All optional. */
public record WorkStory(String problem, String parts, String why, String scale, String failures, String ownership,
                        String outcome) {

    public boolean isEmpty() {
        return blank(problem) && blank(parts) && blank(why) && blank(scale) && blank(failures) && blank(ownership)
                && blank(outcome);
    }

    private static boolean blank(String s) {
        return s == null || s.isBlank();
    }
}
