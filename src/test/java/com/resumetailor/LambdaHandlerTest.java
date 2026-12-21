package com.resumetailor;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;

/** Runs requests through the real Lambda entry point with HTTP API (payload v2) events. */
class LambdaHandlerTest {

    static {
        System.setProperty("spring.profiles.active", "test");
    }

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private final LambdaHandler handler = new LambdaHandler();

    @Test
    void healthThroughLambda() throws Exception {
        JsonNode response = invoke("GET", "/api/health");
        assertThat(response.get("statusCode").asInt()).isEqualTo(200);
        JsonNode body = JSON.readTree(response.get("body").asString());
        assertThat(body.get("data").get("status").asString()).isEqualTo("ok");
    }

    @Test
    void protectedRouteThroughLambdaNeedsToken() throws Exception {
        JsonNode response = invoke("GET", "/api/auth/session");
        assertThat(response.get("statusCode").asInt()).isEqualTo(401);
        assertThat(JSON.readTree(response.get("body").asString()).get("error").asString()).isEqualTo("UNAUTHORIZED");
    }

    private JsonNode invoke(String method, String path) throws Exception {
        String event = """
                {"version":"2.0","routeKey":"$default","rawPath":"%2$s","rawQueryString":"",
                 "headers":{"accept":"application/json","host":"api.test"},
                 "requestContext":{"accountId":"1","apiId":"api","domainName":"api.test","domainPrefix":"api",
                   "http":{"method":"%1$s","path":"%2$s","protocol":"HTTP/1.1","sourceIp":"127.0.0.1","userAgent":"test"},
                   "requestId":"req-1","routeKey":"$default","stage":"$default",
                   "time":"19/Dec/2026:00:00:00 +0000","timeEpoch":1797638400000},
                 "isBase64Encoded":false}
                """.formatted(method, path);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        handler.handleRequest(new ByteArrayInputStream(event.getBytes(StandardCharsets.UTF_8)), out, new TestLambdaContext());
        return JSON.readTree(out.toString(StandardCharsets.UTF_8));
    }
}
