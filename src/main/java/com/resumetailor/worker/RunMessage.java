package com.resumetailor.worker;

/** Queue message: ids only; the run's input lives on the RtAiRuns item. */
public record RunMessage(String kind, String userId, String runId, Long revision) {

    public boolean isComplete() {
        return notBlank(kind) && notBlank(userId) && notBlank(runId) && revision != null;
    }

    private static boolean notBlank(String value) {
        return value != null && !value.isBlank();
    }
}
