package com.resumetailor.flow;

import com.resumetailor.ai.AiAgent;
import com.resumetailor.ai.AiRequest;
import com.resumetailor.ai.FakeAgent;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/** Records every request sent to the AI, so tests can check nothing personal leaves the app. */
@TestConfiguration
public class RecordingAgentConfig {

    public static final List<AiRequest> REQUESTS = new CopyOnWriteArrayList<>();

    @Bean
    @Primary
    AiAgent recordingAgent(FakeAgent fake) {
        return request -> {
            REQUESTS.add(request);
            return fake.submit(request);
        };
    }
}
