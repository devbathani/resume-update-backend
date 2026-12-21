package com.resumetailor.worker;

import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Local development and tests: runs execute on two background threads in this process. */
@Component
@ConditionalOnProperty(name = "app.runs.mode", havingValue = "local")
public class LocalRunQueue implements RunQueue {

    private static final Logger log = LoggerFactory.getLogger(LocalRunQueue.class);

    private final ObjectProvider<RunDispatcher> dispatcher;
    private final JsonMapper json;
    private final ExecutorService executor = Executors.newFixedThreadPool(2, r -> {
        Thread thread = new Thread(r, "local-run");
        thread.setDaemon(true);
        return thread;
    });

    public LocalRunQueue(ObjectProvider<RunDispatcher> dispatcher, JsonMapper json) {
        this.dispatcher = dispatcher;
        this.json = json;
    }

    @Override
    public void send(RunMessage message) {
        String body = json.writeValueAsString(message);
        executor.submit(() -> {
            try {
                dispatcher.getObject().dispatch(body);
            } catch (RuntimeException | Error e) {
                log.error("Local run failed: runId={} error={}", message.runId(), e.getClass().getSimpleName(), e);
            }
        });
    }

    @PreDestroy
    void shutdown() {
        executor.shutdownNow();
    }
}
