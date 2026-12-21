package com.resumetailor.flow;

import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request;

/** Small JSON client over MockMvc for flow tests. */
public class ApiClient {

    public record Res(int status, JsonNode body) {
        public JsonNode data() {
            return body.path("data");
        }

        public String error() {
            return body.path("error").asString("");
        }
    }

    private final MockMvc mvc;
    private final JsonMapper json;
    public String token;

    public ApiClient(MockMvc mvc, JsonMapper json) {
        this.mvc = mvc;
        this.json = json;
    }

    public static String randomEmail() {
        return "user-" + UUID.randomUUID().toString().substring(0, 8) + "@example.com";
    }

    public Res call(String method, String path, Object body) throws Exception {
        MockHttpServletRequestBuilder b = request(org.springframework.http.HttpMethod.valueOf(method), path);
        if (token != null) {
            b.header("Authorization", "Bearer " + token);
        }
        if (body != null) {
            b.contentType(MediaType.APPLICATION_JSON).content(body instanceof String s ? s : json.writeValueAsString(body));
        }
        MockHttpServletResponse r = mvc.perform(b).andReturn().getResponse();
        String text = r.getContentAsString();
        return new Res(r.getStatus(), text.isEmpty() ? json.createObjectNode() : json.readTree(text));
    }

    public JsonNode ok(String method, String path, Object body) throws Exception {
        Res r = call(method, path, body);
        assertThat(r.status()).as(method + " " + path + " -> " + r.body()).isBetween(200, 299);
        return r.data();
    }

    /** Signs up and keeps the access token. Returns the auth payload. */
    public JsonNode signup(String email, String password, String name) throws Exception {
        JsonNode d = ok("POST", "/api/auth/signup", java.util.Map.of("email", email, "password", password, "name", name));
        token = d.path("accessToken").asString();
        return d;
    }

    /** Polls a run until it finishes. */
    public JsonNode waitForRun(String runId) throws Exception {
        JsonNode run = null;
        for (int i = 0; i < 600; i++) {
            run = ok("GET", "/api/runs/" + runId, null);
            String status = run.path("status").asString();
            if ("done".equals(status) || "failed".equals(status)) {
                return run;
            }
            Thread.sleep(50);
        }
        throw new AssertionError("Run did not finish: " + run);
    }
}
