package com.resumetailor.web.dto;

import com.resumetailor.domain.model.AiRun;
import tools.jackson.databind.JsonNode;

import java.time.Instant;

/** A run as the client sees it. The input (which can hold resume text) is never returned. */
public record RunView(String runId, String kind, String refId, String status, String stage, JsonNode result,
                      AiRun.RunError error, Instant createdAt, Instant updatedAt) {

    public static RunView of(AiRun run) {
        return new RunView(run.runId(), run.kind(), run.refId(), run.status(), run.stage(), run.result(), run.error(),
                run.createdAt(), run.updatedAt());
    }
}
