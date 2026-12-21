package com.resumetailor.domain;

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

    private static final Profile PROFILE = new Profile("u", "Asha Verma", "asha@example.com", "+91 98765 43210", null,
            List.of(), List.of(), List.of("Project Falcon"), null);

    @Test
    void numbersNormalize() {
        assertThat(Numbers.values("1.2M users, 1,200,000 rows, 40% and 50k req")).containsExactly(1_200_000d, 1_200_000d, 40d, 50_000d);
        assertThat(Numbers.values("p95 latency")).isEmpty();
    }

    @Test
    void inventedNumbersAndUnconfirmedFactsAreBlocked() {
        Map<String, Fact> facts = Map.of("f1", fact("f1", "r1", "Cut latency by 40% for 2M requests", true, null),
                "f2", fact("f2", "r1", "Draft fact", false, null), "f3", fact("f3", "r2", "Other role", true, null));
        PiiRedactor redactor = new PiiRedactor(PROFILE);
        assertThat(BulletChecks.allPass(BulletChecks.check("Cut latency by 40% across 2,000,000 requests", List.of("f1"), "r1", facts, redactor))).isTrue();
        assertThat(BulletChecks.failures(BulletChecks.check("Cut latency by 60%", List.of("f1"), "r1", facts, redactor)))
                .contains("\"60%\"");
        assertThat(BulletChecks.failures(BulletChecks.check("Cut latency by 40%", List.of(), "r1", facts, redactor))).contains("no fact");
        assertThat(BulletChecks.failures(BulletChecks.check("Cut latency", List.of("f2"), "r1", facts, redactor))).contains("not confirmed");
        assertThat(BulletChecks.failures(BulletChecks.check("Cut latency", List.of("f3"), "r1", facts, redactor))).contains("different role");
        assertThat(BulletChecks.failures(BulletChecks.check("Cut latency for Project Falcon", List.of("f1"), "r1", facts, redactor)))
                .contains("never send");
        assertThat(BulletChecks.failures(BulletChecks.check("latency was cut", List.of("f1"), "r1", facts, redactor)))
                .contains("action verb");
    }

    @Test
    void ownershipNeedsProof() {
        PiiRedactor redactor = new PiiRedactor(PROFILE);
        Map<String, Fact> facts = Map.of("f1", fact("f1", "r1", "Worked on the billing service", true, null),
                "f2", fact("f2", "r1", "Worked on the billing service", true,
                        new WorkStory(null, null, null, null, null, "I wrote the whole retry layer", null)));
        assertThat(BulletChecks.failures(BulletChecks.check("Led the billing service rebuild", List.of("f1"), "r1", facts, redactor)))
                .contains("\"Led\"");
        assertThat(BulletChecks.allPass(BulletChecks.check("Led the billing service rebuild", List.of("f2"), "r1", facts, redactor))).isTrue();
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
