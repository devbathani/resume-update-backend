package com.resumetailor.flow;

import com.resumetailor.ai.AiRequest;
import com.resumetailor.pdf.PdfRenderer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

/**
 * Stages 1–6 through the real API with the fake AI: import (bullets, summary, skill categories) → JD →
 * analyze (ATS keywords) → rewrite every bullet → checks block an invented number → PDF (one page,
 * copyable text, the user's skill categories) → application log. Needs DynamoDB Local (docker compose up -d).
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Import(RecordingAgentConfig.class)
class EndToEndFlowTest {

    static final String NAME = "Asha Verma";
    static final String EMAIL_IN_RESUME = "asha.verma@example.com";
    static final String RESUME = """
            Asha Verma
            Pune, India
            asha.verma@example.com | +91 98765 43210 | linkedin.com/in/ashaverma

            Summary
            Backend engineer with 7+ years who likes small, reliable systems.

            Experience
            Senior Software Engineer | Northwind Labs | Jan 2022 - Present
            - Built an order service with Node.js on AWS Lambda and DynamoDB handling 2M requests a day
            - Cut p95 latency by 40% by adding Redis caching
            - Led a team of 4 engineers to ship a payments integration with Stripe
            - Designed an event pipeline with SQS that processed 500k events daily
            Software Engineer | Contoso Apps | Jul 2019 - Dec 2021
            - Developed React dashboards used by 300 internal users
            - Migrated a monolith to Docker containers on Kubernetes

            Projects
            Resume Bot | Mar 2023 - Jun 2023
            - Built a Telegram bot in Python that summarises job posts

            Skills
            - Languages: JavaScript, TypeScript, Python
            - Cloud & DevOps: AWS (EC2, S3, SQS), Docker
            - Databases: PostgreSQL, Redis

            Education
            Pune University, B.E. Computer Engineering, 2015 - 2019
            """;
    static final String JD = """
            Senior Backend Engineer
            We are hiring at Globex.
            Requirements:
            - 4+ years building backend services with Node.js
            - Experience with AWS Lambda and DynamoDB
            - Experience with Kafka
            - Strong system design skills
            Nice to have:
            - Experience with GraphQL
            """;

    @Autowired
    MockMvc mvc;

    @Autowired
    JsonMapper json;

    ApiClient api;

    @BeforeEach
    void setUp() throws Exception {
        api = new ApiClient(mvc, json);
        api.signup(ApiClient.randomEmail(), "a-long-test-password", NAME);
    }

    @Test
    void fullFlow() throws Exception {
        // Stage 1: header in code, then import on the redacted body.
        JsonNode header = api.ok("POST", "/api/profile/import/header", Map.of("text", RESUME)).path("header");
        assertThat(header.path("name").asString()).isEqualTo(NAME);
        assertThat(header.path("email").asString()).isEqualTo(EMAIL_IN_RESUME);
        assertThat(header.path("phone").asString()).contains("98765");
        api.ok("PUT", "/api/profile", Map.of("name", NAME, "email", EMAIL_IN_RESUME, "phone", header.path("phone").asString(),
                "location", "Pune, India", "links", List.of("linkedin.com/in/ashaverma"), "neverSend", List.of("Project Falcon")));

        RecordingAgentConfig.REQUESTS.clear();
        JsonNode run = api.ok("POST", "/api/profile/import", Map.of("text", RESUME));
        JsonNode done = api.waitForRun(run.path("runId").asString());
        assertThat(done.path("status").asString()).as(done.toString()).isEqualTo("done");
        // Same text again: same run, no duplicate drafts.
        assertThat(api.ok("POST", "/api/profile/import", Map.of("text", RESUME)).path("runId").asString())
                .isEqualTo(run.path("runId").asString());

        JsonNode bank = api.ok("GET", "/api/roles", null);
        assertThat(bank.size()).isEqualTo(3);
        JsonNode northwind = bank.get(0);
        assertThat(northwind.path("role").path("company").asString()).isEqualTo("Northwind Labs");
        assertThat(northwind.path("role").path("start").asString()).isEqualTo("2022-01");
        assertThat(northwind.path("role").path("bulletLimit").asInt()).isEqualTo(4);
        assertThat(northwind.path("facts").size()).isEqualTo(4);
        assertThat(northwind.path("facts").get(0).path("confirmed").asBoolean()).isTrue();
        assertThat(northwind.path("facts").get(0).path("text").asString()).startsWith("Built an order service");
        JsonNode profile = api.ok("GET", "/api/profile", null);
        assertThat(profile.path("education").size()).isEqualTo(1);
        assertThat(profile.path("summary").asString()).contains("small, reliable systems");
        assertThat(categories(profile.path("skillGroups"))).containsExactly("Languages", "Cloud & DevOps", "Databases");
        assertThat(profile.path("skillGroups").get(1).path("items").toString()).contains("AWS (EC2, S3, SQS)");

        // Saving contact details alone keeps the imported education, summary and skills.
        api.ok("PUT", "/api/profile", Map.of("name", NAME, "email", EMAIL_IN_RESUME, "location", "Pune"));
        JsonNode kept = api.ok("GET", "/api/profile", null);
        assertThat(kept.path("education").size()).isEqualTo(1);
        assertThat(kept.path("skillGroups").size()).isEqualTo(3);

        // Re-importing replaces the bullets instead of adding a second copy.
        api.waitForRun(api.ok("POST", "/api/profile/import", Map.of("text", RESUME + "\n")).path("runId").asString());
        assertThat(api.ok("GET", "/api/roles", null).get(0).path("facts").size()).isEqualTo(4);

        // Stage 2: JD → analyze → requirements and ATS keywords, no proof questions.
        String jobId = api.ok("POST", "/api/jobs", Map.of("source", "text", "text", JD)).path("jobId").asString();
        JsonNode analyze = api.waitForRun(api.ok("POST", "/api/jobs/" + jobId + "/analyze", null).path("runId").asString());
        assertThat(analyze.path("status").asString()).as(analyze.toString()).isEqualTo("done");
        JsonNode job = api.ok("GET", "/api/jobs/" + jobId, null);
        assertThat(job.path("title").asString()).isEqualTo("Senior Backend Engineer");
        assertThat(job.path("status").asString()).isEqualTo("ready");
        assertThat(job.path("yearsRequired").asInt()).isEqualTo(4);
        assertThat(job.path("keywordsFound").toString()).contains("Node.js");
        assertThat(job.path("keywordsMissing").toString()).contains("Kafka");
        assertThat(RecordingAgentConfig.REQUESTS.stream().map(AiRequest::operation)).doesNotContain("match", "ask");

        // Stage 4: rewrite every bullet in place → checks.
        JsonNode gen = api.waitForRun(api.ok("POST", "/api/jobs/" + jobId + "/resumes", null).path("runId").asString());
        assertThat(gen.path("status").asString()).as(gen.toString()).isEqualTo("done");
        String versionId = gen.path("result").path("versionId").asString();
        String base = "/api/jobs/" + jobId + "/resumes/" + versionId;
        JsonNode version = api.ok("GET", base, null);
        assertThat(version.path("passing").asBoolean()).as(version.toString()).isTrue();
        JsonNode roles = version.path("content").path("roles");
        assertThat(roles.get(0).path("company").asString()).isEqualTo("Northwind Labs");
        assertThat(roles.get(0).path("bullets").size()).as("every bullet kept").isEqualTo(4);
        assertThat(roles.get(1).path("bullets").size()).isEqualTo(2);
        assertThat(roles.get(0).path("bullets").get(1).path("text").asString()).contains("40%");
        // The fake adds one job keyword to each role's first bullet; it is marked for review.
        JsonNode firstBullet = roles.get(0).path("bullets").get(0);
        assertThat(firstBullet.path("added").size()).as(firstBullet.toString()).isEqualTo(1);
        assertThat(firstBullet.path("text").asString()).contains(firstBullet.path("added").get(0).asString());
        JsonNode groups = version.path("content").path("skillGroups");
        assertThat(categories(groups)).containsExactly("Languages", "Cloud & DevOps", "Databases");
        assertThat(groups.get(0).path("items").get(0).asString()).isEqualTo("JavaScript");
        assertThat(groups.get(0).path("added").size()).isBetween(1, 2);
        // The summary keeps the years the user's own summary states.
        assertThat(version.path("content").path("summary").asString()).contains("7+ years");
        // The summary now opens with the job title; the imported summary already said "Backend engineer", so it isn't flagged.
        assertThat(version.path("content").path("summary").asString()).startsWith("Backend Engineer");
        assertThat(version.path("content").path("summaryAdded").toString()).doesNotContain("Backend Engineer");

        // ATS estimate: the fresh rewrite (job keywords worked in) scores at least as high as the imported resume.
        int before = api.ok("GET", "/api/jobs/" + jobId, null).path("ats").path("score").asInt();
        int after = api.ok("GET", base + "/preview", null).path("ats").path("score").asInt();
        assertThat(before).isBetween(1, 99);
        assertThat(after).isGreaterThanOrEqualTo(before);

        // An invented number is blocked; a made-up skill category is ignored.
        JsonNode first = roles.get(0).path("bullets").get(0);
        List<Map<String, Object>> patchedRoles = rolesPatch(roles, first.path("id").asString(),
                "Built an order service handling 9M requests a day");
        List<Map<String, Object>> newGroups = new ArrayList<>();
        groups.forEach(g -> newGroups.add(Map.of("category", g.path("category").asString(), "items", items(g))));
        newGroups.add(Map.of("category", "Made Up", "items", List.of("Kafka")));
        JsonNode bad = api.ok("PATCH", base, Map.of("roles", patchedRoles, "skillGroups", newGroups));
        assertThat(bad.path("passing").asBoolean()).isFalse();
        assertThat(bad.toString()).contains("Number \\\"9M\\\" is not in the cited facts");
        assertThat(categories(bad.path("content").path("skillGroups"))).doesNotContain("Made Up");
        ApiClient.Res blocked = api.call("POST", base + "/pdf", null);
        assertThat(blocked.status()).isEqualTo(409);
        assertThat(blocked.error()).isEqualTo("CHECKS_FAILING");

        // Removing a skill the job description added clears its highlight with it.
        JsonNode fixed = api.ok("PATCH", base, Map.of(
                "roles", rolesPatch(roles, first.path("id").asString(), first.path("text").asString()),
                "skillGroups", List.of(Map.of("category", "Languages", "items", List.of("JavaScript", "TypeScript", "Python")),
                        Map.of("category", "Cloud & DevOps", "items", items(groups.get(1))),
                        Map.of("category", "Databases", "items", items(groups.get(2))))));
        assertThat(fixed.path("passing").asBoolean()).isTrue();
        assertThat(fixed.path("content").path("skillGroups").get(0).path("added").size()).isZero();

        // Stage 5: preview and PDF: one page, text can be copied.
        JsonNode preview = api.ok("GET", base + "/preview", null);
        assertThat(preview.path("pages").asInt()).isEqualTo(1);
        // The printed version is scored, and read back from the PDF for the searchability checklist.
        assertThat(preview.path("ats").path("parts").size()).isBetween(2, 3);
        assertThat(preview.path("searchability").size()).isEqualTo(6);
        assertThat(preview.path("searchability").toString()).contains("\"key\":\"headings\",\"label\":\"Standard section headings\",\"ok\":true");
        assertThat(preview.path("html").asString()).contains("Northwind Labs");
        JsonNode pdf = api.ok("POST", base + "/pdf", null);
        assertThat(pdf.path("pages").asInt()).isEqualTo(1);
        byte[] bytes = mvc.perform(get(pdf.path("url").asString())).andReturn().getResponse().getContentAsByteArray();
        assertThat(PdfRenderer.pages(bytes)).isEqualTo(1);
        String text = PdfRenderer.text(bytes);
        assertThat(text).contains(NAME, "Northwind Labs", EMAIL_IN_RESUME, "Pune University");
        assertThat(text.toUpperCase()).contains("SUMMARY", "EXPERIENCE", "PROJECTS", "SKILLS", "EDUCATION");
        assertThat(text).contains("Languages: JavaScript, TypeScript, Python", "Cloud & DevOps:");
        assertThat(text).contains("Resume Bot", "2015 - 2019").doesNotContain("Engineer - Resume Bot");
        assertThat(api.ok("GET", base + "/pdf", null).path("url").asString()).startsWith("/api/files/");

        // Stage 6: application log and summary.
        String appId = api.ok("POST", "/api/applications", Map.of("jobId", jobId, "resumeVersionId", versionId,
                "appliedOn", "2026-12-20", "referral", true, "referrer", "A friend")).path("applicationId").asString();
        api.ok("PATCH", "/api/applications/" + appId, Map.of("outcome", "call"));
        JsonNode apps = api.ok("GET", "/api/applications", null);
        assertThat(apps.get(0).path("company").asString()).isEqualTo("Globex");
        JsonNode summary = api.ok("GET", "/api/applications/summary", null);
        assertThat(summary.path("withReferral").path("calls").asInt()).isEqualTo(1);
        assertThat(summary.path("withoutReferral").path("total").asInt()).isZero();

        // Nothing personal reached the model.
        assertNoPersonalData();
    }

    @Test
    void screenshotAndLinkJobs() throws Exception {
        // Screenshot: presigned upload → job → analyze with the image attached.
        byte[] png = {(byte) 0x89, 'P', 'N', 'G', 13, 10, 26, 10, 0, 0, 0, 0};
        JsonNode upload = api.ok("POST", "/api/uploads", Map.of("purpose", "jd-screenshot", "contentType", "image/png",
                "size", png.length));
        mvc.perform(put(upload.path("url").asString()).contentType("image/png").content(png))
                .andReturn().getResponse();
        String imageJob = api.ok("POST", "/api/jobs", Map.of("source", "image", "s3Key", upload.path("key").asString()))
                .path("jobId").asString();
        RecordingAgentConfig.REQUESTS.clear();
        JsonNode run = api.waitForRun(api.ok("POST", "/api/jobs/" + imageJob + "/analyze", null).path("runId").asString());
        assertThat(run.path("status").asString()).as(run.toString()).isEqualTo("done");
        AiRequest extract = RecordingAgentConfig.REQUESTS.stream().filter(r -> r.operation().equals("extract")).findFirst().orElseThrow();
        assertThat(extract.content().toString()).contains("input_image", "data:image/png;base64,");

        // Another user's upload key is refused.
        ApiClient other = new ApiClient(mvc, json);
        other.signup(ApiClient.randomEmail(), "a-long-test-password", "Other Person");
        assertThat(other.call("POST", "/api/jobs", Map.of("source", "image", "s3Key", upload.path("key").asString())).status())
                .isEqualTo(404);

        // Link: private addresses are refused; an unreachable page asks for a paste.
        assertThat(api.call("POST", "/api/jobs", Map.of("source", "link", "url", "http://example.com/job")).error())
                .isEqualTo("LINK_NOT_ALLOWED");
        String linkJob = api.ok("POST", "/api/jobs", Map.of("source", "link", "url", "https://jobs.example.invalid/123"))
                .path("jobId").asString();
        api.waitForRun(api.ok("POST", "/api/jobs/" + linkJob + "/analyze", null).path("runId").asString());
        JsonNode needsPaste = api.ok("GET", "/api/jobs/" + linkJob, null);
        assertThat(needsPaste.path("status").asString()).isEqualTo("needs_paste");
        assertThat(needsPaste.path("error").asString()).contains("Paste");
        api.ok("PATCH", "/api/jobs/" + linkJob, Map.of("rawText", JD));
        JsonNode pasted = api.waitForRun(api.ok("POST", "/api/jobs/" + linkJob + "/analyze", null).path("runId").asString());
        assertThat(pasted.path("status").asString()).isEqualTo("done");
        assertThat(api.ok("GET", "/api/jobs/" + linkJob, null).path("requirements").size()).isEqualTo(5);

        // Links to this machine or a private network are refused when saved, not left to fail later.
        for (String url : List.of("https://127.0.0.1/job", "https://localhost/job", "https://[::1]/job",
                "https://10.0.0.5/job", "https://169.254.169.254/latest/meta-data/")) {
            assertThat(api.call("POST", "/api/jobs", Map.of("source", "link", "url", url)).error()).as(url)
                    .isEqualTo("LINK_NOT_ALLOWED");
        }

        // A failed analysis shows as failed (not stuck on "analyzing") and can be run again.
        String failing = api.ok("POST", "/api/jobs", Map.of("source", "text", "text", JD)).path("jobId").asString();
        RecordingAgentConfig.FAIL_NEXT_EXTRACT.set(true);
        api.waitForRun(api.ok("POST", "/api/jobs/" + failing + "/analyze", null).path("runId").asString());
        JsonNode failed = api.ok("GET", "/api/jobs/" + failing, null);
        assertThat(failed.path("status").asString()).isEqualTo("failed");
        assertThat(failed.path("error").asString()).isNotBlank();
        assertThat(api.ok("GET", "/api/jobs", null).findValuesAsString("status")).doesNotContain("analyzing");
        api.waitForRun(api.ok("POST", "/api/jobs/" + failing + "/analyze?force=true", null).path("runId").asString());
        assertThat(api.ok("GET", "/api/jobs/" + failing, null).path("status").asString()).isEqualTo("ready");

        // A role can't end before it starts, whether created or edited; same year without months is fine.
        assertThat(api.call("POST", "/api/roles", Map.of("company", "Acme", "title", "Intern", "start", "2023-05",
                "end", "2022-06")).status()).isEqualTo(400);
        String acme = api.ok("POST", "/api/roles", Map.of("company", "Acme", "title", "Intern", "start", "2022-01",
                "end", "2022")).path("roleId").asString();
        assertThat(api.call("PATCH", "/api/roles/" + acme, Map.of("start", "2023-01")).status()).isEqualTo(400);
        api.ok("DELETE", "/api/roles/" + acme, null);
    }

    @Test
    void importRedactsTheResumeHeaderEvenWhenTheProfileNameDiffers() throws Exception {
        // Signed up under another name, and the resume repeats its own name in the body.
        ApiClient other = new ApiClient(mvc, json);
        other.signup(ApiClient.randomEmail(), "a-long-test-password", "Test Owner");
        String resume = RESUME.replace("Backend engineer who likes", "Asha Verma is a backend engineer who likes");
        RecordingAgentConfig.REQUESTS.clear();
        JsonNode run = other.waitForRun(other.ok("POST", "/api/profile/import", Map.of("text", resume)).path("runId").asString());
        assertThat(run.path("status").asString()).as(run.toString()).isEqualTo("done");
        assertNoPersonalData();
    }

    private void assertNoPersonalData() {
        assertThat(RecordingAgentConfig.REQUESTS).isNotEmpty();
        for (AiRequest r : RecordingAgentConfig.REQUESTS) {
            String sent = r.content().toString() + r.payload().toString();
            assertThat(sent).as(r.operation()).doesNotContain("Asha", "Verma", EMAIL_IN_RESUME, "98765", "ashaverma");
        }
    }

    private static List<String> categories(JsonNode groups) {
        List<String> out = new ArrayList<>();
        groups.forEach(g -> out.add(g.path("category").asString()));
        return out;
    }

    private static List<String> items(JsonNode group) {
        List<String> out = new ArrayList<>();
        group.path("items").forEach(i -> out.add(i.asString()));
        return out;
    }

    private static List<Map<String, Object>> rolesPatch(JsonNode roles, String bulletId, String newText) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (JsonNode role : roles) {
            List<Map<String, Object>> bullets = new ArrayList<>();
            for (JsonNode b : role.path("bullets")) {
                List<String> ids = new ArrayList<>();
                b.path("factIds").forEach(id -> ids.add(id.asString()));
                bullets.add(Map.of("id", b.path("id").asString(),
                        "text", b.path("id").asString().equals(bulletId) ? newText : b.path("text").asString(), "factIds", ids));
            }
            out.add(Map.of("roleId", role.path("roleId").asString(), "bullets", bullets));
        }
        return out;
    }
}
