package com.resumetailor.service;

import com.resumetailor.config.AppProperties;
import com.resumetailor.domain.model.AiRun;
import com.resumetailor.repository.DynamoTable;
import com.resumetailor.repository.Store;
import com.resumetailor.util.Ids;
import com.resumetailor.web.error.ApiException;
import com.resumetailor.web.error.ErrorCode;
import com.resumetailor.worker.RunMessage;
import com.resumetailor.worker.RunQueue;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;

import static com.resumetailor.repository.DynamoTable.n;
import static com.resumetailor.repository.DynamoTable.s;

/**
 * Async AI runs (TECHNICAL_PLAN.md §2.2). The run id is a hash of the input and revision, so a
 * double click starts one run, not two. A run stuck longer than stale-after is reported failed.
 */
@Service
public class RunService {

    private static final Duration KEEP_FOR = Duration.ofDays(1);

    private final Store store;
    private final RunQueue queue;
    private final Clock clock;
    private final Duration staleAfter;

    public RunService(Store store, RunQueue queue, Clock clock, AppProperties props) {
        this.store = store;
        this.queue = queue;
        this.clock = clock;
        this.staleAfter = props.runs().staleAfter();
    }

    public AiRun start(String userId, String kind, String refId, long revision, JsonNode input) {
        String runId = kind.substring(0, 3) + "_" + Ids.sha256(userId + "|" + kind + "|" + refId + "|" + revision)
                .substring(0, 24);
        Instant now = clock.instant();
        AiRun run = new AiRun(userId, runId, kind, refId, "queued", "queued", revision, input, null, null, now, now,
                now.plus(KEEP_FOR).getEpochSecond());
        // New, or replacing one that failed or went stale. An active or finished run is returned as is.
        boolean created = store.runs.put(run, new DynamoTable.Condition(
                "attribute_not_exists(runId) OR #s = :failed OR updatedAt < :stale",
                Map.of("#s", "status"),
                Map.of(":failed", s("failed"), ":stale", n(now.minus(staleAfter).toEpochMilli()))));
        if (!created) {
            return get(userId, runId);
        }
        queue.send(new RunMessage(kind, userId, runId, revision));
        return run;
    }

    /** Active runs older than stale-after are reported as failed (the worker died or the message went to the DLQ). */
    public AiRun get(String userId, String runId) {
        AiRun run = store.runs.get(userId, runId).orElseThrow(() -> new ApiException(ErrorCode.NOT_FOUND));
        if (run.isActive() && run.updatedAt().plus(staleAfter).isBefore(clock.instant())) {
            return withStatus(run, "failed", run.stage(), null,
                    new AiRun.RunError(ErrorCode.RUN_STALE.name(), ErrorCode.RUN_STALE.defaultMessage()));
        }
        return run;
    }

    public AiRun stage(AiRun run, String stage) {
        AiRun next = withStatus(run, "running", stage, null, null);
        store.runs.put(next);
        return next;
    }

    public void complete(AiRun run, JsonNode result) {
        store.runs.put(withStatus(run, "done", "done", result, null));
    }

    public void fail(AiRun run, String code, String message) {
        store.runs.put(withStatus(run, "failed", run.stage(), null, new AiRun.RunError(code, message)));
    }

    private AiRun withStatus(AiRun run, String status, String stage, JsonNode result, AiRun.RunError error) {
        return new AiRun(run.userId(), run.runId(), run.kind(), run.refId(), status, stage, run.revision(),
                run.input(), result, error, run.createdAt(), clock.instant(), run.expiresAt());
    }
}
