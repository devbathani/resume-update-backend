package com.resumetailor.web;

import com.resumetailor.flow.ApiClient;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.time.Duration;
import java.time.Instant;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/** Email + password auth: signup, login, 30-day access token, rotating refresh token, logout. Needs DynamoDB Local. */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class AuthFlowTest {

    private static final String PASSWORD = "correct-horse-battery";

    @Autowired
    MockMvc mvc;

    @Autowired
    JsonMapper json;

    ApiClient api;

    @BeforeEach
    void setUp() {
        api = new ApiClient(mvc, json);
    }

    @Test
    void healthIsPublicAndOtherRoutesNeedAToken() throws Exception {
        assertThat(api.call("GET", "/api/health", null).status()).isEqualTo(200);
        ApiClient.Res r = api.call("GET", "/api/auth/session", null);
        assertThat(r.status()).isEqualTo(401);
        assertThat(r.error()).isEqualTo("UNAUTHORIZED");
        api.token = "not-a-token";
        assertThat(api.call("GET", "/api/nope", null).status()).isEqualTo(401);
    }

    @Test
    void signupLoginSessionAndDuplicate() throws Exception {
        String email = ApiClient.randomEmail();
        JsonNode auth = api.signup(email.toUpperCase(), PASSWORD, "Test Person");
        assertThat(auth.path("user").path("email").asString()).isEqualTo(email);
        Instant expires = Instant.parse(auth.path("accessTokenExpiresAt").asString());
        assertThat(Duration.between(Instant.now(), expires).toDays()).isBetween(29L, 30L);
        assertThat(auth.path("refreshToken").asString()).contains(".");

        JsonNode session = api.ok("GET", "/api/auth/session", null);
        assertThat(session.path("email").asString()).isEqualTo(email);
        assertThat(session.path("name").asString()).isEqualTo("Test Person");

        // Signup prefilled the profile, so the redactor knows the name and email.
        JsonNode profile = api.ok("GET", "/api/profile", null);
        assertThat(profile.path("name").asString()).isEqualTo("Test Person");

        api.token = null;
        ApiClient.Res dup = api.call("POST", "/api/auth/signup", Map.of("email", email, "password", PASSWORD));
        assertThat(dup.status()).isEqualTo(409);
        assertThat(dup.error()).isEqualTo("EMAIL_TAKEN");

        ApiClient.Res wrong = api.call("POST", "/api/auth/login", Map.of("email", email, "password", "wrong-password"));
        assertThat(wrong.error()).isEqualTo("INVALID_CREDENTIALS");
        ApiClient.Res unknown = api.call("POST", "/api/auth/login", Map.of("email", ApiClient.randomEmail(), "password", PASSWORD));
        assertThat(unknown.error()).isEqualTo("INVALID_CREDENTIALS");

        JsonNode login = api.ok("POST", "/api/auth/login", Map.of("email", " " + email + " ", "password", PASSWORD));
        assertThat(login.path("accessToken").asString()).isNotBlank();
    }

    @Test
    void weakInputIsRejected() throws Exception {
        assertThat(api.call("POST", "/api/auth/signup", Map.of("email", "not-an-email", "password", PASSWORD)).error())
                .isEqualTo("INVALID_REQUEST");
        assertThat(api.call("POST", "/api/auth/signup", Map.of("email", ApiClient.randomEmail(), "password", "short")).error())
                .isEqualTo("INVALID_REQUEST");
        assertThat(api.call("POST", "/api/auth/login", "not json").status()).isEqualTo(400);
    }

    @Test
    void refreshRotatesAndDetectsReuse() throws Exception {
        JsonNode auth = api.signup(ApiClient.randomEmail(), PASSWORD, "Rota Tion");
        String first = auth.path("refreshToken").asString();

        JsonNode refreshed = api.ok("POST", "/api/auth/refresh", Map.of("refreshToken", first));
        String second = refreshed.path("refreshToken").asString();
        assertThat(second).isNotEqualTo(first);
        api.token = refreshed.path("accessToken").asString();
        api.ok("GET", "/api/auth/session", null);

        // The old token right after rotation (another tab): soft failure, session kept.
        ApiClient.Res again = api.call("POST", "/api/auth/refresh", Map.of("refreshToken", first));
        assertThat(again.error()).isEqualTo("REFRESH_TOKEN_ROTATED");
        JsonNode third = api.ok("POST", "/api/auth/refresh", Map.of("refreshToken", second));

        // A forged secret for the same session counts as reuse: the session ends.
        String sessionId = second.split("\\.")[0];
        ApiClient.Res forged = api.call("POST", "/api/auth/refresh", Map.of("refreshToken", sessionId + ".forged"));
        assertThat(forged.error()).isEqualTo("INVALID_REFRESH_TOKEN");
        assertThat(api.call("POST", "/api/auth/refresh", Map.of("refreshToken", third.path("refreshToken").asString()))
                .error()).isEqualTo("INVALID_REFRESH_TOKEN");
    }

    @Test
    void logoutRevokesTheAccessTokenAndRefreshToken() throws Exception {
        JsonNode auth = api.signup(ApiClient.randomEmail(), PASSWORD, "Log Out");
        api.ok("POST", "/api/auth/logout", null);
        ApiClient.Res after = api.call("GET", "/api/auth/session", null);
        assertThat(after.status()).isEqualTo(401);
        api.token = null;
        assertThat(api.call("POST", "/api/auth/refresh", Map.of("refreshToken", auth.path("refreshToken").asString())).error())
                .isEqualTo("INVALID_REFRESH_TOKEN");
    }

    @Test
    void usersCannotSeeEachOthersData() throws Exception {
        api.signup(ApiClient.randomEmail(), PASSWORD, "Alice Able");
        String jobId = api.ok("POST", "/api/jobs", Map.of("source", "text", "text",
                "Backend engineer\nRequirements:\n- 3+ years of Java\n- Experience with AWS Lambda and DynamoDB"))
                .path("jobId").asString();
        String roleId = api.ok("POST", "/api/roles", Map.of("company", "Acme", "title", "Engineer", "start", "2021-01"))
                .path("roleId").asString();

        ApiClient bob = new ApiClient(mvc, json);
        bob.signup(ApiClient.randomEmail(), PASSWORD, "Bob Baker");
        assertThat(bob.call("GET", "/api/jobs/" + jobId, null).status()).isEqualTo(404);
        assertThat(bob.call("PATCH", "/api/roles/" + roleId, Map.of("title", "Hacked")).status()).isEqualTo(404);
        assertThat(bob.call("DELETE", "/api/jobs/" + jobId, null).status()).isEqualTo(404);
        assertThat(bob.ok("GET", "/api/jobs", null).size()).isZero();
        assertThat(api.ok("GET", "/api/jobs/" + jobId, null).path("jobId").asString()).isEqualTo(jobId);
    }
}
