package com.resumetailor.worker;

import com.resumetailor.config.AppProperties;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import software.amazon.awssdk.services.sqs.SqsClient;
import software.amazon.awssdk.services.sqs.model.SendMessageRequest;
import tools.jackson.databind.json.JsonMapper;

@Component
@ConditionalOnProperty(name = "app.runs.mode", havingValue = "sqs", matchIfMissing = true)
public class SqsRunQueue implements RunQueue {

    private final SqsClient sqs;
    private final JsonMapper json;
    private final String queueUrl;

    public SqsRunQueue(SqsClient sqs, JsonMapper json, AppProperties props) {
        // Fail at startup: an API Lambda without a queue would accept runs that never execute.
        if (!StringUtils.hasText(props.runs().queueUrl())) {
            throw new IllegalStateException("app.runs.queue-url (RUNS_QUEUE_URL) is required when app.runs.mode=sqs");
        }
        this.sqs = sqs;
        this.json = json;
        this.queueUrl = props.runs().queueUrl();
    }

    @Override
    public void send(RunMessage message) {
        sqs.sendMessage(SendMessageRequest.builder().queueUrl(queueUrl)
                .messageBody(json.writeValueAsString(message)).build());
    }
}
