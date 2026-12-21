package com.resumetailor.flow;

import com.resumetailor.ai.AiAgent;
import com.resumetailor.ai.AiRequest;
import com.resumetailor.ai.FakeAgent;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;

import com.resumetailor.ai.AiException;
import com.resumetailor.web.error.ErrorCode;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;

/** Records every request sent to the AI, so tests can check nothing personal leaves the app. */
@TestConfiguration
public class RecordingAgentConfig {

    public static final List<AiRequest> REQUESTS = new CopyOnWriteArrayList<>();
    /** Set to make the next extract call fail, as a provider timeout would. */
    public static final AtomicBoolean FAIL_NEXT_EXTRACT = new AtomicBoolean();

    @Bean
    @Primary
    AiAgent recordingAgent(FakeAgent fake) {
        return request -> {
            REQUESTS.add(request);
            if ("extract".equals(request.operation()) && FAIL_NEXT_EXTRACT.getAndSet(false)) {
                throw new AiException(ErrorCode.AI_PROVIDER_ERROR, "Test: the provider timed out");
            }
            return fake.submit(request);
        };
    }
}
