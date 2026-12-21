package com.resumetailor.worker;

import com.resumetailor.ai.AiException;
import com.resumetailor.domain.model.AiRun;
import com.resumetailor.repository.Store;
import com.resumetailor.service.RunService;
import com.resumetailor.web.error.ApiException;
import com.resumetailor.web.error.ErrorCode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Routes a queue message to the {@link RunHandler} for its kind. Step failures are written to the
 * run row instead of thrown, because SQS retries would charge for the AI calls again.
 */
@Component
public class RunDispatcher {

    private static final Logger log = LoggerFactory.getLogger(RunDispatcher.class);

    private final Map<String, RunHandler> handlers;
    private final JsonMapper json;
    private final Store store;
    private final RunService runs;

    public RunDispatcher(List<RunHandler> handlers, JsonMapper json, Store store, RunService runs) {
        this.handlers = handlers.stream().collect(Collectors.toUnmodifiableMap(RunHandler::kind, Function.identity()));
        this.json = json;
        this.store = store;
        this.runs = runs;
    }

    public void dispatch(String body) {
        RunMessage message;
        try {
            message = json.readValue(body, RunMessage.class);
        } catch (JacksonException e) {
            throw new IllegalArgumentException("Run message is not valid JSON");
        }
        if (message == null || !message.isComplete()) {
            throw new IllegalArgumentException("Run message is missing kind, userId, runId or revision");
        }
        RunHandler handler = handlers.get(message.kind());
        if (handler == null) {
            throw new IllegalArgumentException("No handler for run kind '" + message.kind() + "'");
        }
        AiRun run = store.runs.get(message.userId(), message.runId()).orElse(null);
        if (run == null || run.revision() != message.revision() || "done".equals(run.status())) {
            log.info("Run skipped (missing, stale revision or done): runId={}", message.runId());
            return;
        }
        long started = System.currentTimeMillis();
        log.info("Run started: kind={} runId={}", message.kind(), message.runId());
        AiRun[] current = {runs.stage(run, "starting")};
        try {
            var result = handler.execute(current[0], stage -> current[0] = runs.stage(current[0], stage));
            runs.complete(current[0], result);
            log.info("Run done: kind={} runId={} durationMs={}", message.kind(), message.runId(),
                    System.currentTimeMillis() - started);
        } catch (AiException e) {
            log.warn("Run failed: kind={} runId={} code={}", message.kind(), message.runId(), e.code());
            runs.fail(current[0], e.code().name(), e.publicMessage());
        } catch (ApiException e) {
            log.warn("Run failed: kind={} runId={} code={}", message.kind(), message.runId(), e.code());
            runs.fail(current[0], e.code().name(), e.publicMessage());
        } catch (RuntimeException | LinkageError | StackOverflowError e) {
            log.error("Run crashed: kind={} runId={} error={}", message.kind(), message.runId(),
                    e.getClass().getName(), e);
            runs.fail(current[0], ErrorCode.SERVER_ERROR.name(), ErrorCode.SERVER_ERROR.defaultMessage());
        }
    }
}
