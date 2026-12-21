package com.resumetailor;

import com.amazonaws.services.lambda.runtime.Context;
import com.amazonaws.services.lambda.runtime.RequestHandler;
import com.amazonaws.services.lambda.runtime.events.SQSBatchResponse;
import com.amazonaws.services.lambda.runtime.events.SQSEvent;
import com.resumetailor.worker.RunDispatcher;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;

import java.util.ArrayList;
import java.util.List;

/**
 * SQS entry point for AI runs. Boots the same Spring context without a web server and
 * reports failed messages individually (ReportBatchItemFailures).
 */
public class WorkerHandler implements RequestHandler<SQSEvent, SQSBatchResponse> {

    private static final Logger log = LoggerFactory.getLogger(WorkerHandler.class);
    private static final ConfigurableApplicationContext CONTEXT = new SpringApplicationBuilder(Application.class)
            .web(WebApplicationType.NONE)
            .run();

    private final RunDispatcher dispatcher = CONTEXT.getBean(RunDispatcher.class);

    @Override
    public SQSBatchResponse handleRequest(SQSEvent event, Context context) {
        List<SQSBatchResponse.BatchItemFailure> failures = new ArrayList<>();
        for (SQSEvent.SQSMessage message : event.getRecords()) {
            try {
                dispatcher.dispatch(message.getBody());
            } catch (RuntimeException e) {
                log.error("Run message failed: messageId={} error={}", message.getMessageId(), e.getClass().getSimpleName());
                failures.add(new SQSBatchResponse.BatchItemFailure(message.getMessageId()));
            }
        }
        return new SQSBatchResponse(failures);
    }
}
