package com.resumetailor.domain;

import com.resumetailor.domain.ats.AtsScorer;
import com.resumetailor.domain.matching.Keywords;
import com.resumetailor.domain.model.Requirement;
import com.resumetailor.domain.matching.SkillCatalog;
import com.resumetailor.domain.matching.SkillDictionary;
import com.resumetailor.domain.model.Fact;
import com.resumetailor.domain.model.Profile;
import com.resumetailor.domain.model.Role;
import com.resumetailor.domain.model.WorkStory;
import com.resumetailor.domain.resume.Dates;
import com.resumetailor.domain.resume.ExperienceCalculator;
import com.resumetailor.domain.text.HeaderExtractor;
import com.resumetailor.domain.text.PiiRedactor;
import com.resumetailor.domain.validation.BulletChecks;
import com.resumetailor.domain.validation.Numbers;
import com.resumetailor.integration.JobPageFetcher;
import com.resumetailor.integration.JobPageFetcherAccess;
import com.resumetailor.web.error.ApiException;
import org.junit.jupiter.api.Test;

import tools.jackson.databind.json.JsonMapper;

import java.net.InetAddress;
import java.time.YearMonth;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Pure checks from TECHNICAL_PLAN.md §6, with no Spring or AWS. */
class DomainRulesTest {

    private static Fact fact(String id, String role, String text, boolean confirmed, WorkStory story) {
        return new Fact("u", id, role, text, List.of(), null, "resume", confirmed, story, null, null);
    }

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private static final Profile PROFILE = new Profile("u", "Asha Verma", "asha@example.com", "+91 98765 43210", null,
            List.of(), List.of(), List.of("Project Falcon"), null, null, List.of());

    @Test
    void numbersNormalize() {
        assertThat(Numbers.values("1.2M users, 1,200,000 rows, 40% and 50k req")).containsExactly(1_200_000d, 1_200_000d, 40d, 50_000d);
        assertThat(Numbers.values("p95 latency")).isEmpty();
    }

    @Test
    void inventedNumbersAndForeignFactsAreBlocked() {
        Map<String, Fact> facts = Map.of("f1", fact("f1", "r1", "Cut latency by 40% for 2M requests", true, null),
                "f2", fact("f2", "r1", "Draft fact", false, null), "f3", fact("f3", "r2", "Other role", true, null));
        PiiRedactor redactor = new PiiRedactor(PROFILE);
        assertThat(BulletChecks.allPass(BulletChecks.check("Cut latency by 40% across 2,000,000 requests", List.of("f1"), "r1", facts, redactor))).isTrue();
        assertThat(BulletChecks.failures(BulletChecks.check("Cut latency by 60%", List.of("f1"), "r1", facts, redactor)))
                .contains("\"60%\"");
        assertThat(BulletChecks.failures(BulletChecks.check("Cut latency by 40%", List.of(), "r1", facts, redactor))).contains("no fact");
        assertThat(BulletChecks.failures(BulletChecks.check("Cut latency", List.of("f3"), "r1", facts, redactor))).contains("different role");
        assertThat(BulletChecks.failures(BulletChecks.check("Cut latency for Project Falcon", List.of("f1"), "r1", facts, redactor)))
                .contains("never send");
        assertThat(BulletChecks.failures(BulletChecks.check("latency was cut", List.of("f1"), "r1", facts, redactor)))
                .contains("action verb");
    }

    @Test
    void keywordsMatchWholeTermsAndAliases() {
        SkillCatalog catalog = new SkillDictionary(JSON).base();
        assertThat(Keywords.mentions("Built APIs with Node.js and CI/CD", "node.js", catalog)).isTrue();
        assertThat(Keywords.mentions("Built APIs with Node.js and CI/CD", "CI/CD", catalog)).isTrue();
        assertThat(Keywords.mentions("Wrote JavaScript tooling", "Java", catalog)).isFalse();
        assertThat(Keywords.mentions("Shipped ReactJS screens", "React.js", catalog)).isTrue();
        assertThat(Keywords.mentions("Set up CI/CD with GitHub Actions", "CI/CD pipelines", catalog)).isTrue();
        assertThat(Keywords.exact("Set up CI/CD with GitHub Actions", "CI/CD pipelines")).isFalse();
        assertThat(Keywords.mentions("Worked full-time on web apps", "Full stack development", catalog)).isFalse();
        assertThat(Keywords.mentions("Handled customer support", "Customer experience", catalog)).isFalse();
        assertThat(Keywords.mentions("Built data dashboards", "Data pipelines", catalog)).isFalse();
        assertThat(Keywords.added("Built a payment status tool", "Built a payment status tool in Python with FastAPI",
                List.of("Python", "FastAPI", "Docker"), catalog)).containsExactly("Python", "FastAPI");
    }

    @Test
    void atsScoreWeighsExactMustHaveSkillsInBullets() {
        SkillCatalog catalog = new SkillDictionary(JSON).base();
        List<Requirement> reqs = List.of(
                new Requirement("r1", "3+ years with Python and RESTful APIs", "must", List.of(), null, null, null, null, false, null),
                new Requirement("r2", "Kafka is a plus", "nice", List.of(), null, null, null, null, false, null));
        AtsScorer.JobText job = new AtsScorer.JobText("Senior Backend Engineer (Python)",
                List.of("Python", "RESTful APIs", "Kafka", "fintech"), reqs, 3);
        AtsScorer.ResumeText resume = new AtsScorer.ResumeText("Engineer building APIs.", List.of("Backend Engineer"),
                "Built REST APIs in Python for payments.\n", "Python, Docker");

        AtsScorer.AtsScore s = AtsScorer.score(resume, job, catalog, 22);

        Map<String, AtsScorer.KeywordHit> hits = new java.util.HashMap<>();
        s.keywords().forEach(h -> hits.put(h.keyword(), h));
        assertThat(hits.get("Python")).extracting("kind", "must", "match", "where").containsExactly("hard", true, "exact", "experience");
        assertThat(hits.get("RESTful APIs").match()).isEqualTo("alias");
        assertThat(hits.get("Kafka")).extracting("must", "match").containsExactly(false, "none");
        assertThat(hits.get("fintech").kind()).isEqualTo("other");
        // Title: "Backend Engineer" without seniority or brackets, found in a role title.
        assertThat(s.parts().get(1).earned()).isEqualTo(AtsScorer.TITLE_MAX);
        // Hard: Python (must, 2) full, RESTful APIs (must, 2) alias 0.75, Kafka (nice, 1) none → 3.5 / 5 of 60.
        assertThat(s.parts().get(0).earned()).isEqualTo(42);
        assertThat(s.parts().get(2).earned()).isZero();
        assertThat(s.score()).isEqualTo(62);
        assertThat(s.years()).contains("3+ years", "1 year 10 months");
        assertThat(s.tips()).anyMatch(t -> t.contains("\"RESTful APIs\" as the job spells it"));

        List<AtsScorer.Check> checks = AtsScorer.searchability(
                "Ravi\nravi@example.com | +91 90000 11111\nExperience\n" + "x".repeat(250) + "\nSkills\nEducation\n", 1, true);
        assertThat(checks).allMatch(AtsScorer.Check::ok);
        assertThat(AtsScorer.searchability("short", 2, false)).filteredOn(c -> !c.ok()).hasSizeGreaterThan(3);
    }

    @Test
    void redactorRemovesPersonalDetails() {
        PiiRedactor r = new PiiRedactor(PROFILE);
        String out = r.redact("Asha Verma, asha@example.com, +91 98765 43210, github.com/asha, Verma led Project Falcon in 2019-2023");
        assertThat(out).doesNotContain("Asha", "Verma", "asha@example.com", "98765", "github.com", "Falcon");
        assertThat(out).contains("[NAME]", "[EMAIL]", "[PHONE]", "[LINK]", "[CLIENT]", "2019-2023");
        assertThat(r.leaks("Built the API for [NAME]")).contains("[NAME]");
    }

    @Test
    void experienceCountsOverlapsOnce() {
        List<Role> roles = List.of(
                new Role("u", "a", "A", "T", "job", null, "2019-01", "2020-12", 3, 0, null),
                new Role("u", "b", "B", "T", "job", null, "2020-06", "2021-12", 3, 0, null),
                new Role("u", "c", "C", "T", "project", null, "2015-01", "2016-01", 2, 0, null));
        assertThat(ExperienceCalculator.months(roles, YearMonth.of(2026, 12))).isEqualTo(36);
        assertThat(ExperienceCalculator.years(List.of(new Role("u", "d", "D", "T", "job", null, "2024-06", null, 3, 0, null)),
                YearMonth.of(2026, 12))).isEqualTo(2);
    }

    @Test
    void datesAndHeader() {
        assertThat(Dates.normalize("Jan 2022")).isEqualTo("2022-01");
        assertThat(Dates.normalize("03/2021")).isEqualTo("2021-03");
        assertThat(Dates.normalize("Present")).isNull();
        HeaderExtractor.Result r = HeaderExtractor.extract("Asha Verma\nPune, India\nasha@example.com | +91 98765 43210\n\nExperience\nX");
        assertThat(r.header().name()).isEqualTo("Asha Verma");
        assertThat(r.header().location()).isEqualTo("Pune, India");
        assertThat(r.body()).startsWith("Experience");
        // A one-line contact header: the plain-word piece is the location; link labels are not.
        HeaderExtractor.Result oneLine = HeaderExtractor.extract("RAVI MEHTA\nSoftware Engineer — Full Stack (React, Node.js)\n"
                + "LinkedIn | Bengaluru | +91 90000 11111 | ravi@example.com | github.com/ravi\nSUMMARY\nX");
        assertThat(oneLine.header().location()).isEqualTo("Bengaluru");
        assertThat(oneLine.header().email()).isEqualTo("ravi@example.com");
    }

    @Test
    void linkGuardBlocksPrivateAddresses() throws Exception {
        for (String ip : List.of("127.0.0.1", "10.1.2.3", "172.16.0.1", "192.168.1.1", "169.254.169.254", "100.64.0.1", "::1", "fd00::1")) {
            assertThat(JobPageFetcherAccess.isPublic(InetAddress.getByName(ip))).as(ip).isFalse();
        }
        assertThat(JobPageFetcherAccess.isPublic(InetAddress.getByName("8.8.8.8"))).isTrue();
        assertThatThrownBy(() -> JobPageFetcher.validate("http://example.com")).isInstanceOf(ApiException.class);
        assertThatThrownBy(() -> JobPageFetcher.validate("https://user:pw@example.com")).isInstanceOf(ApiException.class);
        assertThat(JobPageFetcher.validate("https://example.com/jobs/1").getHost()).isEqualTo("example.com");
    }
}
