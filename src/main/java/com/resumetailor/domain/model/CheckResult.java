package com.resumetailor.domain.model;

/** One code check on one bullet. message explains a failure (or a warning when ok). */
public record CheckResult(String check, boolean ok, String message) {

    public static CheckResult pass(String check) {
        return new CheckResult(check, true, null);
    }

    public static CheckResult fail(String check, String message) {
        return new CheckResult(check, false, message);
    }
}
